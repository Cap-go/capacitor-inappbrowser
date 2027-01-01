package ee.forgr.capacitor_inappbrowser;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.Message;
import android.text.TextUtils;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.WebView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.browser.customtabs.CustomTabsServiceConnection;
import androidx.browser.customtabs.CustomTabsSession;
import androidx.core.content.ContextCompat;
import com.getcapacitor.Bridge;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.json.JSONException;
import org.json.JSONObject;

@CapacitorPlugin(
    name = "CapgoInAppBrowser",
    permissions = {
        @Permission(alias = "camera", strings = { Manifest.permission.CAMERA }),
        @Permission(alias = "microphone", strings = { Manifest.permission.RECORD_AUDIO }),
        @Permission(alias = "storage", strings = { Manifest.permission.READ_EXTERNAL_STORAGE })
    }
)
public class CapgoInAppBrowserPlugin extends Plugin implements WebViewDialog.PermissionHandler {

    private static final ExecutorService PROXY_RESPONSE_EXECUTOR = Executors.newFixedThreadPool(
        Math.max(4, Runtime.getRuntime().availableProcessors()),
        (runnable) -> {
            Thread thread = new Thread(runnable, "CapgoInAppBrowser-ProxyResponse");
            thread.setDaemon(true);
            return thread;
        }
    );

    private static final ExecutorService CUSTOM_TABS_LIFECYCLE_EXECUTOR = Executors.newSingleThreadExecutor((runnable) -> {
        Thread thread = new Thread(runnable, "CapgoInAppBrowser-CustomTabsLifecycle");
        thread.setDaemon(true);
        return thread;
    });

    private final CustomTabsLifecycleSupport customTabsLifecycleSupport = new CustomTabsLifecycleSupport(CUSTOM_TABS_LIFECYCLE_EXECUTOR);

    private static final Pattern BLANK_URL = Pattern.compile("\\s*(about:blank([?#].*)?)?\\s*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final String pluginVersion = "8.6.17";

    private boolean resolveClientCertificatePrompt(PluginCall call) {
        String mode = call.getString("clientCertificate");
        return mode != null && "prompt".equalsIgnoreCase(mode);
    }

    public static final String CUSTOM_TAB_PACKAGE_NAME = "com.android.chrome"; // Change when in stable
    private CustomTabsClient customTabsClient;
    private CustomTabsSession currentSession;
    private WebViewDialog webViewDialog = null;
    // Changed on the main thread only. Its monitor guards every change and every read from another thread, so main thread
    // reads need no lock. Take currentUrlLock first when both are needed, and never take another lock while holding it.
    private final Map<String, WebViewDialog> webViewDialogs = new HashMap<>();
    private final Deque<String> webViewStack = new ArrayDeque<>();
    private String activeWebViewId = null;
    // Guards currentUrl, its source state, urlRequests and WebView removal, which plugin calls and UI callbacks update from
    // different threads.
    private final Object currentUrlLock = new Object();
    // Target of clearCookies() without a url. It belongs to the active WebView, unless a Custom Tab or an openWebView() that is
    // not registered yet published it.
    private String currentUrl = "";
    // WebView that supplied currentUrl, or null when it did not come from a managed WebView.
    private String currentUrlWebViewId = null;
    // Counts URLs published by plugin calls.
    private long currentUrlPublications = 0;
    // Number of the plugin call publication that currentUrl still holds, or 0 after a navigation or sync replaced it.
    private long currentUrlPublication = 0;
    // Ids of openWebView() calls whose WebView is not registered yet. Guarded by currentUrlLock.
    private final Set<String> pendingOpens = new HashSet<>();
    // True when currentUrl came from a reported navigation or live WebView URL, false for options/requested fallbacks.
    private boolean currentUrlConfirmed = false;
    // Latest setUrl() of each registered WebView. It becomes the target only while its WebView is active, so requests for other
    // WebViews neither replace the target nor each other.
    private final Map<String, UrlRequest> urlRequests = new HashMap<>();

    /** A setUrl() call for one WebView. */
    private static final class UrlRequest {

        final String url;
        final long publication;
        // Whether the WebView got it. From then on the state of its dialog tells whether the request is pending.
        boolean applied = false;
        // The request of the same WebView that this one replaced, until this one is applied.
        UrlRequest previous;
        // The target that this request replaced, or null. Only kept while the request is queued.
        Target replacedTarget = null;

        UrlRequest(String url, long publication, UrlRequest previous) {
            this.url = url;
            this.publication = publication;
            this.previous = previous;
        }
    }

    /** A former value of currentUrl and its source state. */
    private record Target(String url, String sourceWebViewId, long publication, boolean confirmed) {}

    private PermissionRequest currentPermissionRequest;
    private boolean currentPermissionNeedsCamera = false;
    private boolean currentPermissionNeedsMicrophone = false;

    private ActivityResultLauncher<String[]> webPermissionLauncher;
    private PluginCall pendingCameraPermissionCall;

    private PluginCall openSecureWindowSavedCall;
    private String openSecureWindowRedirectUri;

    @Override
    public void load() {
        super.load();
        webPermissionLauncher = getActivity().registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            this::handleWebPermissionResult
        );
    }

    private List<NativeProxyRule> parseProxyRules(JSArray rawRules, String optionName, PluginCall call) {
        List<NativeProxyRule> parsed = new ArrayList<>();
        if (rawRules == null) {
            return parsed;
        }

        for (int index = 0; index < rawRules.length(); index++) {
            try {
                JSONObject rule = rawRules.getJSONObject(index);
                parsed.add(
                    new NativeProxyRule(
                        rule.optString("id", null),
                        NativeProxyRule.compilePattern(rule.optString("urlRegex", null)),
                        NativeProxyRule.compilePattern(rule.optString("methodRegex", null)),
                        NativeProxyRule.compilePattern(rule.optString("headerRegex", null)),
                        NativeProxyRule.compilePattern(rule.optString("bodyRegex", null)),
                        NativeProxyRule.compilePattern(rule.optString("statusRegex", null)),
                        NativeProxyRule.compilePattern(rule.optString("responseHeaderRegex", null)),
                        NativeProxyRule.compilePattern(rule.optString("responseBodyRegex", null)),
                        rule.optBoolean("mainFrameOnly", false),
                        NativeProxyRule.Action.fromString(rule.optString("action", "continue"))
                    )
                );
            } catch (JSONException | PatternSyntaxException error) {
                call.reject("Invalid " + optionName + " at index " + index + ": " + error.getMessage());
                return null;
            }
        }

        return parsed;
    }

    private WebViewCallbacks buildCallbacks(String webViewId) {
        return new WebViewCallbacks() {
            @Override
            public void releaseManagedWebViewRegistration() {
                unregisterWebView(webViewId);
            }

            @Override
            public void dismissedAfterRendererExit() {
                syncCurrentUrlOnRendererExit(webViewId);
            }

            @Override
            public void requestedNavigationRetired() {
                syncCurrentUrlOnRetiredRequest(webViewId);
            }

            @Override
            public void urlChangeEvent(String url) {
                urlChangeEvent(url, url);
            }

            @Override
            public void urlChangeEvent(String url, String committedUrl) {
                notifyListeners("urlChangeEvent", new JSObject().put("id", webViewId).put("url", url));
                WebViewDialog dialog = registeredDialog(webViewId);
                if (dialog != null && !dialog.isDismissed()) {
                    dialog.clearPendingRequestedNavigation(committedUrl);
                }
                if (webViewId.equals(activeWebViewId)) {
                    String usable = usableUrl(committedUrl);
                    if (!usable.isEmpty()) {
                        syncCurrentUrlOnCommit(webViewId, dialog, usable);
                    }
                }
            }

            @Override
            public void blockedUrlChangeEvent(String url) {
                notifyListeners("urlChangeEvent", new JSObject().put("id", webViewId).put("url", url));
            }

            @Override
            public void closeEvent(String url) {
                notifyListeners("closeEvent", new JSObject().put("id", webViewId).put("url", url));
                unregisterWebView(webViewId);
            }

            @Override
            public void hideEvent(String url, JSObject screenshot) {
                JSObject event = new JSObject().put("id", webViewId).put("url", url);
                if (screenshot != null) {
                    event.put("screenshot", screenshot);
                }
                notifyListeners("hideEvent", event);
            }

            @Override
            public void pageLoaded() {
                notifyListeners("browserPageLoaded", new JSObject().put("id", webViewId));
            }

            @Override
            public void pageLoadStart() {
                notifyListeners("browserPageLoadStart", new JSObject().put("id", webViewId));
            }

            @Override
            public void pageLoadProgress(double progress) {
                notifyListeners("browserPageLoadProgress", new JSObject().put("id", webViewId).put("progress", progress));
            }

            @Override
            public void pageLoadError() {
                notifyListeners("pageLoadError", new JSObject().put("id", webViewId));
            }

            @Override
            public void customSchemeIntercepted(String url, boolean opened) {
                notifyListeners("customSchemeIntercepted", new JSObject().put("id", webViewId).put("url", url).put("opened", opened));
            }

            @Override
            public void deepLinkPrevented(String url) {
                notifyListeners("deepLinkPrevented", new JSObject().put("id", webViewId).put("url", url));
            }

            @Override
            public void buttonNearDoneClicked() {
                notifyListeners("buttonNearDoneClick", new JSObject().put("id", webViewId));
            }

            @Override
            public void confirmBtnClicked(String url) {
                notifyListeners("confirmBtnClicked", new JSObject().put("id", webViewId).put("url", url));
            }

            @Override
            public void screenshotTaken(JSObject screenshot) {
                JSObject event = new JSObject();
                Iterator<String> keys = screenshot.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    event.put(key, screenshot.opt(key));
                }
                event.put("id", webViewId);
                notifyListeners("screenshotTaken", event);
            }

            @Override
            public void downloadStarted(String downloadId, String sourceUrl) {
                JSObject event = new JSObject();
                event.put("id", webViewId);
                event.put("downloadId", downloadId);
                if (sourceUrl != null) {
                    event.put("sourceUrl", sourceUrl);
                }
                notifyListeners("downloadStarted", event);
            }

            @Override
            public void downloadProgress(String downloadId, long bytesReceived, long bytesExpected, String fileName) {
                JSObject event = new JSObject();
                event.put("id", webViewId);
                event.put("downloadId", downloadId);
                event.put("bytesReceived", bytesReceived);
                event.put("bytesExpected", bytesExpected);
                if (fileName != null) {
                    event.put("fileName", fileName);
                }
                notifyListeners("downloadProgress", event);
            }

            @Override
            public void downloadCancelled(String downloadId, String sourceUrl) {
                JSObject event = new JSObject();
                event.put("id", webViewId);
                event.put("downloadId", downloadId);
                if (sourceUrl != null) {
                    event.put("sourceUrl", sourceUrl);
                }
                notifyListeners("downloadCancelled", event);
            }

            @Override
            public void downloadCompleted(
                String downloadId,
                String sourceUrl,
                String fileName,
                String mimeType,
                String path,
                String localUrl,
                String handledBy
            ) {
                JSObject event = new JSObject();
                event.put("id", webViewId);
                if (downloadId != null) {
                    event.put("downloadId", downloadId);
                }
                if (sourceUrl != null) {
                    event.put("sourceUrl", sourceUrl);
                }
                event.put("fileName", fileName);
                if (mimeType != null) {
                    event.put("mimeType", mimeType);
                }
                event.put("path", path);
                event.put("localUrl", localUrl);
                event.put("handledBy", handledBy);
                notifyListeners("downloadCompleted", event);
            }

            @Override
            public void downloadFailed(String downloadId, String sourceUrl, String fileName, String mimeType, String error) {
                JSObject event = new JSObject();
                event.put("id", webViewId);
                if (downloadId != null) {
                    event.put("downloadId", downloadId);
                }
                if (sourceUrl != null) {
                    event.put("sourceUrl", sourceUrl);
                }
                if (fileName != null) {
                    event.put("fileName", fileName);
                }
                if (mimeType != null) {
                    event.put("mimeType", mimeType);
                }
                event.put("error", error);
                notifyListeners("downloadFailed", event);
            }

            @Override
            public void proxyRequestEvent(
                String requestId,
                String phase,
                String url,
                String method,
                String headersJson,
                String body,
                Integer status,
                String responseHeadersJson,
                String responseBody,
                String dialogWebViewId
            ) {
                JSObject event = new JSObject();
                event.put("requestId", requestId);
                event.put("phase", phase);
                event.put("url", url);
                event.put("method", method);
                try {
                    event.put("headers", new JSObject(headersJson));
                } catch (Exception ignored) {
                    event.put("headers", new JSObject());
                }
                event.put("body", body);
                if (status != null) {
                    event.put("status", status);
                }
                if (responseHeadersJson != null) {
                    try {
                        event.put("responseHeaders", new JSObject(responseHeadersJson));
                    } catch (Exception ignored) {
                        event.put("responseHeaders", new JSObject());
                    }
                }
                event.put("responseBody", responseBody);
                event.put("webviewId", dialogWebViewId);
                notifyListeners("proxyRequest", event);
            }

            @Override
            public void javascriptCallback(String message) {
                Log.d("WebViewDialog", "Received message from JavaScript: " + message);
                try {
                    JSONObject jsonMessage = new JSONObject(message);
                    JSObject jsObject = new JSObject();
                    Iterator<String> keys = jsonMessage.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        jsObject.put(key, jsonMessage.get(key));
                    }
                    jsObject.put("id", webViewId);
                    notifyListeners("messageFromWebview", jsObject);
                } catch (JSONException e) {
                    Log.e("WebViewDialog", "Error parsing JSON message: " + e.getMessage());
                    JSObject jsObject = new JSObject();
                    jsObject.put("rawMessage", message);
                    jsObject.put("id", webViewId);
                    notifyListeners("messageFromWebview", jsObject);
                }
            }

            @Override
            public void consoleMessage(String level, String message, String source, Integer line, Integer column) {
                notifyListeners("consoleMessage", ConsoleMessageEventHelper.create(webViewId, level, message, source, line, column));
            }
        };
    }

    private WebViewDialog createManagedDialog(String webViewId, Options options, boolean makeActive) {
        if (fullscreenPaused) options.setFullscreen(false);
        WebViewDialog dialog = new WebViewDialog(
            getContext(),
            android.R.style.Theme_NoTitleBar,
            options,
            CapgoInAppBrowserPlugin.this,
            getBridge().getWebView()
        );
        dialog.setFullscreenChangeListener((enabled) -> {
            JSObject event = new JSObject();
            event.put("id", webViewId);
            event.put("enabled", enabled);
            notifyListeners("fullscreenChange", event);
        });
        dialog.setInstanceId(webViewId);
        dialog.activity = CapgoInAppBrowserPlugin.this.getActivity();
        dialog.setBundledAssetLocalUrl(getBridge() != null ? getBridge().getLocalUrl() : null);
        if (options.getServeBundledAssets()) {
            dialog.preserveBundledAssetNavigationIntent(options.getUrl(), true);
        }
        dialog.bindToHostActivity();
        registerWebView(webViewId, dialog, makeActive);
        return dialog;
    }

    private boolean applyBundledAssetOptions(Options options, String url) {
        Bridge bridge = getBridge();
        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve(url, bridge);
        if (resolution == null) {
            return false;
        }
        options.setUrl(resolution.url);
        if (resolution.needsAssetLoader) {
            BundledAssetSupport.LocalConfig localConfig = BundledAssetSupport.parseLocalConfig(
                bridge != null ? bridge.getLocalUrl() : null
            );
            options.setBundledAssetHost(localConfig != null ? localConfig.host : "localhost");
            options.setBundledAssetScheme(localConfig != null ? BundledAssetSupport.assetLoaderScheme(localConfig) : "https");
            options.setServeBundledAssets(true);
        } else {
            options.setServeBundledAssets(false);
        }
        return true;
    }

    private void notifyPopupWindowOpened(String popupId, String parentId, String popupUrl, boolean visible) {
        JSObject event = new JSObject();
        event.put("id", popupId);
        if (parentId != null && !parentId.isEmpty()) {
            event.put("parentId", parentId);
        }
        if (popupUrl != null && !popupUrl.isEmpty()) {
            event.put("url", popupUrl);
        }
        event.put("visible", visible);
        notifyListeners("popupWindowOpened", event);
    }

    @Override
    public boolean createManagedPopupWindow(WebViewDialog parentDialog, Message resultMsg, boolean isUserGesture, String popupUrl) {
        if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport) || parentDialog == null) {
            return false;
        }

        Options parentOptions = parentDialog.getOptions();
        if (parentOptions == null) {
            return false;
        }

        String popupWebViewId = UUID.randomUUID().toString();
        Options popupOptions = parentOptions.copyForPopup();
        popupOptions.setCallbacks(buildCallbacks(popupWebViewId));
        popupOptions.setPluginCall(null);
        popupOptions.setOpenerWebViewId(parentDialog.getInstanceId());

        boolean shouldActivatePopup = ActiveWebViewSupport.shouldActivateNewWebView(popupOptions.isHidden(), activeWebViewId != null);
        WebViewDialog popupDialog = createManagedDialog(popupWebViewId, popupOptions, shouldActivatePopup);
        if (popupOptions.isHidden()) {
            popupDialog.setHidden(true);
        }
        popupDialog.presentWebView();

        WebView popupWebView = popupDialog.getManagedWebView();
        if (popupWebView == null) {
            unregisterWebView(popupWebViewId);
            return false;
        }

        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popupWebView);
        resultMsg.sendToTarget();
        notifyPopupWindowOpened(popupWebViewId, parentDialog.getInstanceId(), popupUrl, !popupOptions.isHidden());
        return true;
    }

    private void registerWebView(String id, WebViewDialog dialog, boolean makeActive) {
        synchronized (webViewDialogs) {
            webViewDialogs.put(id, dialog);
        }
        if (usableUrl(dialog.getUrl()).isEmpty()) {
            dialog.expectFirstCommit();
        }
        captureInheritedUrl(dialog);
        webViewStack.remove(id);
        webViewStack.addLast(id);
        if (makeActive || activeWebViewId == null || webViewDialog == null) {
            setActiveWebView(id, dialog, null);
        } else {
            dialog.setActiveForBackNavigation(false);
        }
    }

    /** publicationsAtCall is currentUrlPublications when the activating plugin call was made, or null when registering. */
    private void setActiveWebView(String id, WebViewDialog dialog, Long publicationsAtCall) {
        synchronized (currentUrlLock) {
            boolean activeChanged = !java.util.Objects.equals(activeWebViewId, id) || webViewDialog != dialog;
            activeWebViewId = id;
            webViewDialog = dialog;
            if (activeChanged) {
                forgetReplacedTargets();
            }
            syncCurrentUrlOnActivation(activeChanged, publicationsAtCall);
        }
        syncActiveWebViewBackNavigation();
    }

    /** Publishes the URL of a plugin call. */
    private void setCurrentUrl(String url, String sourceWebViewId) {
        synchronized (currentUrlLock) {
            currentUrlPublications++;
            updateCurrentUrl(url, sourceWebViewId);
            currentUrlPublication = currentUrlPublications;
        }
    }

    /**
     * Publishes the URL of an openWebView() call. A hidden WebView is not activated while another one is active, so its URL is
     * only the target if it is the first one, counting those that are not registered yet.
     */
    private void publishOpenedUrl(String url, String webViewId, boolean hidden) {
        synchronized (currentUrlLock) {
            if (ActiveWebViewSupport.shouldActivateNewWebView(hidden, activeWebViewId != null || !pendingOpens.isEmpty())) {
                setCurrentUrl(url, webViewId);
            }
            pendingOpens.add(webViewId);
        }
    }

    /**
     * Ends an openWebView() call once its WebView is registered or could not be. Later calls for the same id do nothing. A URL
     * published for a WebView that was never registered gives way to the target of the active one.
     */
    private void finishPendingOpen(String webViewId) {
        synchronized (currentUrlLock) {
            boolean failed = pendingOpens.remove(webViewId) && registeredDialog(webViewId) == null;
            if (failed && webViewId.equals(currentUrlWebViewId)) {
                syncCurrentUrlOnRemoval(webViewId, false);
            }
        }
    }

    private long getCurrentUrlPublications() {
        synchronized (currentUrlLock) {
            return currentUrlPublications;
        }
    }

    /**
     * Records a setUrl() call only while the dialog is registered and not dismissed, so a late call cannot outlive the removal
     * of its WebView and a navigation that cannot run does not count. Returns the number of the publication, or 0 without one.
     * The URL is published right away only for the active WebView. Another one keeps it until it is activated.
     */
    private long requestUrlIfRegistered(String url, WebViewDialog dialog) {
        synchronized (currentUrlLock) {
            String id = dialog.getInstanceId();
            if (registeredDialog(id) != dialog || dialog.isDismissed()) {
                return 0;
            }
            Target replacedTarget = null;
            if (activeWebViewId == null || activeWebViewId.equals(id)) {
                replacedTarget = new Target(currentUrl, currentUrlWebViewId, currentUrlPublication, currentUrlConfirmed);
                setCurrentUrl(url, id);
            } else {
                currentUrlPublications++;
            }
            UrlRequest request = new UrlRequest(url, currentUrlPublications, urlRequests.get(id));
            request.replacedTarget = replacedTarget;
            urlRequests.put(id, request);
            return currentUrlPublications;
        }
    }

    /**
     * Marks a setUrl() call as handed to its WebView. Unless a newer call for the same WebView replaced it, a page that committed
     * while the call was queued became the target of the active WebView, so the requested URL takes over again, unless a newer
     * publication is current.
     */
    private void markUrlRequestApplied(String id, long publication) {
        synchronized (currentUrlLock) {
            UrlRequest latest = urlRequests.get(id);
            UrlRequest request = latest;
            while (request != null && request.publication != publication) {
                request = request.previous;
            }
            if (request == null) {
                return;
            }
            if (request == latest && id.equals(activeWebViewId) && queuedUrlRequest(id) != null && currentUrlPublication < publication) {
                updateCurrentUrl(request, id);
            }
            request.applied = true;
            request.previous = null;
            request.replacedTarget = null;
        }
    }

    /**
     * Drops a setUrl() call that failed before its WebView got it. The one it replaced counts again, and so does the target it
     * replaced, unless something newer is current. Newer calls for the same WebView stay. Main thread, or the plugin thread if
     * the call could not be queued.
     */
    private void cancelUrlRequest(String id, long publication) {
        synchronized (currentUrlLock) {
            UrlRequest newer = null;
            UrlRequest request = urlRequests.get(id);
            while (request != null && request.publication != publication) {
                newer = request;
                request = request.previous;
            }
            if (request == null || request.applied) {
                return;
            }
            if (newer != null) {
                newer.previous = request.previous;
                if (newer.replacedTarget != null && newer.replacedTarget.publication() == publication) {
                    newer.replacedTarget = request.replacedTarget;
                }
            } else if (request.previous != null) {
                urlRequests.put(id, request.previous);
            } else {
                urlRequests.remove(id);
            }
            if (currentUrlPublication != publication) {
                return;
            }
            // Only the main thread may ask the active WebView. Without it, nothing changed the target since the call.
            boolean canSync = Looper.myLooper() == Looper.getMainLooper();
            Target replaced = request.replacedTarget;
            if (replaced != null && isRestorable(replaced, canSync)) {
                updateCurrentUrl(replaced.url(), replaced.sourceWebViewId(), replaced.confirmed());
                currentUrlPublication = replaced.publication();
            } else if (canSync && isPendingAgain(id, replaced)) {
                // Its WebView still loads the request, so getUrl() may report the page before it.
                updateCurrentUrl(urlRequests.get(id), id);
            } else if (canSync) {
                syncCurrentUrlFromActiveWebView();
            } else {
                updateCurrentUrl("", id);
            }
        }
    }

    /** Whether the replaced target was the latest setUrl() of this active WebView, and still is pending. */
    private boolean isPendingAgain(String id, Target replaced) {
        UrlRequest request = urlRequests.get(id);
        return (
            replaced != null &&
            request != null &&
            request.publication == replaced.publication() &&
            id.equals(activeWebViewId) &&
            webViewDialog.hasPendingRequestedNavigation()
        );
    }

    /** A Custom Tab or a pending open has no state to recompute its target from. */
    private boolean isRestorable(Target target, boolean canSync) {
        String sourceId = target.sourceWebViewId();
        if (sourceId == null) {
            return !canSync || !target.url().isEmpty();
        }
        return pendingOpens.contains(sourceId) || (!canSync && registeredDialog(sourceId) != null);
    }

    /** Another WebView became active, so a target from before that no longer returns. Must be called with currentUrlLock held. */
    private void forgetReplacedTargets() {
        for (UrlRequest latest : urlRequests.values()) {
            for (UrlRequest request = latest; request != null; request = request.previous) {
                request.replacedTarget = null;
            }
        }
    }

    /**
     * The setUrl() of a WebView ended without a commit of its own, so the page it ended on is the target again. Keeps the target
     * of another active WebView, a Custom Tab, a pending open or a newer setUrl() that is still queued.
     */
    private void syncCurrentUrlOnRetiredRequest(String id) {
        synchronized (currentUrlLock) {
            if (id.equals(activeWebViewId) && id.equals(currentUrlWebViewId) && queuedUrlRequest(id) == null) {
                syncCurrentUrlFromActiveWebView();
            }
        }
    }

    /** Recomputes the target from the state of the active WebView. Must be called with currentUrlLock held. */
    private void syncCurrentUrlFromActiveWebView() {
        if (webViewDialog == null) {
            updateCurrentUrl("", null);
        } else if (!syncCurrentUrlFromPage() && !syncCurrentUrlFromFallback()) {
            updateCurrentUrl("", activeWebViewId);
        }
    }

    /** The setUrl() call that this WebView did not get yet, or null. Main thread only, with currentUrlLock held. */
    private UrlRequest queuedUrlRequest(String id) {
        UrlRequest request = urlRequests.get(id);
        WebViewDialog dialog = webViewDialogs.get(id);
        return request != null && !request.applied && dialog != null && !dialog.isDismissed() ? request : null;
    }

    /** Whether currentUrl came from a registered WebView that is not active. Main thread only, with currentUrlLock held. */
    private boolean isCurrentUrlOfOtherWebView() {
        return webViewDialogs.containsKey(currentUrlWebViewId) && !currentUrlWebViewId.equals(activeWebViewId);
    }

    private void updateCurrentUrl(UrlRequest request, String sourceWebViewId) {
        updateCurrentUrl(request.url, sourceWebViewId);
        currentUrlPublication = request.publication;
    }

    /**
     * An explicit about:blank has no site of its own, so it gives way to the target of the active WebView, unless something
     * replaced its publication since the call.
     */
    private void syncCurrentUrlAfterBlankRequest(long publication) {
        synchronized (currentUrlLock) {
            if (publication == 0 || webViewDialog == null || currentUrlPublication != publication) {
                return;
            }
            if (!syncCurrentUrlFromPage() && !syncCurrentUrlFromFallback() && !webViewDialog.isDismissed()) {
                updateCurrentUrl("", activeWebViewId);
            }
        }
    }

    private void updateCurrentUrl(String url, String sourceWebViewId) {
        updateCurrentUrl(url, sourceWebViewId, false);
    }

    private void updateCurrentUrl(String url, String sourceWebViewId, boolean confirmed) {
        synchronized (currentUrlLock) {
            currentUrl = url;
            currentUrlWebViewId = sourceWebViewId;
            currentUrlPublication = 0;
            currentUrlConfirmed = confirmed;
        }
    }

    /**
     * The active WebView committed a page. If its setUrl() is still pending afterwards, that was a late commit of an older
     * navigation, so the requested URL stays the target.
     */
    private void syncCurrentUrlOnCommit(String id, WebViewDialog dialog, String committedUrl) {
        synchronized (currentUrlLock) {
            String requested = dialog != null && dialog.hasPendingRequestedNavigation() ? initialUrl(dialog) : "";
            if (requested.isEmpty()) {
                updateCurrentUrl(committedUrl, id, true);
            } else if (currentUrl.isEmpty() || currentUrlConfirmed || !id.equals(currentUrlWebViewId)) {
                // Otherwise it already is the request, a newer one, or a URL that it redirected to.
                updateCurrentUrl(requested, id);
            }
        }
    }

    private String getCurrentUrl() {
        synchronized (currentUrlLock) {
            return currentUrl;
        }
    }

    /** Follows the active WebView: the setUrl() call that is still on its way to it, or else its live URL. */
    private boolean syncCurrentUrlFromPage() {
        // The live URL and state of the WebView do not know about a queued request yet.
        UrlRequest request = queuedUrlRequest(activeWebViewId);
        if (request != null) {
            updateCurrentUrl(request, activeWebViewId);
            return true;
        }
        return syncCurrentUrlFromLiveUrl();
    }

    private boolean syncCurrentUrlFromLiveUrl() {
        String url = usableUrl(webViewDialog.getUrl());
        boolean uncommitted = webViewDialog.isUncommittedLiveUrl(url);
        // An uncommitted URL is a target only while it is requested, not once about:blank replaced the request, and not for an
        // ordinary navigation, whose page may still never replace the current one. That includes the first page of a popup,
        // even if the WebView that it inherited its URL from was closed.
        if (url.isEmpty() || (!webViewDialog.hasPendingRequestedNavigation() && (uncommitted || activeIsPopupWithoutPage()))) {
            return false;
        }
        if (webViewDialog.isSupersededLiveUrl(url)) {
            // getUrl() still reports a request that a newer setUrl() replaced, so the newer one is the target. Its own
            // publication, or an even newer one of this WebView, is already current.
            if (currentUrlPublication == 0 || !activeWebViewId.equals(currentUrlWebViewId)) {
                updateCurrentUrl(initialUrl(webViewDialog), activeWebViewId);
            }
            return true;
        }
        // A live URL may also belong to a first load that did not commit yet, unless this WebView reported it.
        boolean reported = currentUrlConfirmed && activeWebViewId.equals(currentUrlWebViewId) && url.equals(currentUrl);
        boolean confirmed = !uncommitted && (reported || !webViewDialog.isFirstLoadUncommitted());
        updateCurrentUrl(url, activeWebViewId, confirmed);
        return true;
    }

    /**
     * Falls back to the last page the active WebView committed, or else its initial URL. A popup that has neither uses the URL
     * it inherited when it was opened instead, or none if that is gone. Returns false if the active WebView was dismissed or
     * has none of these and no opener.
     */
    private boolean syncCurrentUrlFromFallback() {
        if (webViewDialog.isDismissed()) {
            return false;
        }
        // It returned to about:blank after this page. The options may still hold the URL of an earlier open or setUrl(), so
        // they only win while a setUrl() is pending.
        String committed = webViewDialog.getLastCommittedUrl();
        if (!committed.isEmpty() && !webViewDialog.hasPendingRequestedNavigation()) {
            updateCurrentUrl(committed, activeWebViewId, true);
            return true;
        }
        String url = initialUrl(webViewDialog);
        if (!url.isEmpty()) {
            updateCurrentUrl(url, activeWebViewId);
            return true;
        }
        Options.InheritedUrl inherited = inheritedUrl(webViewDialog);
        if (inherited == null) {
            return false;
        }
        if (!committed.isEmpty()) {
            updateCurrentUrl(committed, activeWebViewId, true);
        } else if (isInheritedUrlUsable(inherited)) {
            updateCurrentUrl(inherited.url, inherited.sourceId(), inherited.confirmed);
        } else {
            updateCurrentUrl("", activeWebViewId);
        }
        return true;
    }

    /** An inherited URL is gone once any WebView between the popup and the one that supplied the URL was closed. */
    private boolean isInheritedUrlUsable(Options.InheritedUrl inherited) {
        if (inherited.url.isEmpty() || !webViewDialogs.keySet().containsAll(inherited.openerIds)) {
            return false;
        }
        String sourceId = inherited.sourceId();
        WebViewDialog source = webViewDialogs.get(sourceId);
        if (!source.isDismissed()) {
            return true;
        }
        // Its page is gone. Keep the URL only while it is current, and never one that was only requested or from options.
        return (
            inherited.confirmed && sourceId.equals(currentUrlWebViewId) && (currentUrlConfirmed || !source.getLastCommittedUrl().isEmpty())
        );
    }

    private boolean activeIsPopupWithoutPage() {
        return webViewDialog.isFirstLoadUncommitted() && inheritedUrl(webViewDialog) != null;
    }

    /** Whether the active WebView is a popup without a page of its own yet, so it shares the one it inherited. */
    private boolean activeSharesInheritedPage() {
        return activeIsPopupWithoutPage() && isInheritedUrlUsable(inheritedUrl(webViewDialog));
    }

    /** Whether the active WebView shows a page, returned to about:blank after one, shares one or was asked to load one. */
    private boolean activeHasKnownSite() {
        return (
            !usableUrl(webViewDialog.getUrl()).isEmpty() ||
            !webViewDialog.getLastCommittedUrl().isEmpty() ||
            webViewDialog.hasPendingRequestedNavigation() ||
            activeSharesInheritedPage()
        );
    }

    /**
     * For a replacement of the closed active WebView that never had a page nor shares one: the newest plugin call wins if it was
     * a setUrl() that another WebView did not finish loading yet.
     */
    private boolean syncCurrentUrlFromNewestRequest() {
        if (activeHasKnownSite()) {
            return false;
        }
        for (Map.Entry<String, UrlRequest> entry : urlRequests.entrySet()) {
            UrlRequest request = entry.getValue();
            WebViewDialog dialog = webViewDialogs.get(entry.getKey());
            if (request.publication == currentUrlPublications && !usableUrl(request.url).isEmpty() && !dialog.isDismissed()) {
                if (request.applied && !dialog.hasPendingRequestedNavigation()) {
                    return false;
                }
                updateCurrentUrl(request, entry.getKey());
                return true;
            }
        }
        return false;
    }

    /**
     * Records the URL a popup inherits from its opener. The first document of a popup keeps the origin its opener had at that
     * moment, so a later navigation of the opener must not change it.
     */
    private void captureInheritedUrl(WebViewDialog popup) {
        String openerId = openerId(popup);
        if (openerId == null) {
            return;
        }
        synchronized (currentUrlLock) {
            WebViewDialog opener = webViewDialogs.get(openerId);
            popup
                .getOptions()
                .setInheritedUrl(
                    opener != null
                        ? inheritedUrlFrom(opener, openerId)
                        : new Options.InheritedUrl("", false, Collections.singletonList(openerId))
                );
        }
    }

    /** Must be called with currentUrlLock held. */
    private Options.InheritedUrl inheritedUrlFrom(WebViewDialog opener, String openerId) {
        String url = liveUrl(opener);
        String uncommittedUrl = "";
        if (opener.isFirstLoadUncommitted() && !(openerId.equals(currentUrlWebViewId) && currentUrlConfirmed && url.equals(currentUrl))) {
            // Its first load only started, so the document that opens the popup is still the one from before it.
            uncommittedUrl = url;
            url = "";
        }
        if (url.isEmpty()) {
            url = opener.getLastCommittedUrl();
        }
        if (url.isEmpty() && openerId.equals(currentUrlWebViewId) && currentUrlConfirmed) {
            url = currentUrl;
        }
        boolean confirmed = !url.isEmpty();
        if (!confirmed) {
            Options.InheritedUrl inherited = inheritedUrl(opener);
            if (inherited != null) {
                // The opener is a popup that is still blank, so it shares the origin and cookies of its own opener.
                List<String> openerIds = new ArrayList<>();
                openerIds.add(openerId);
                openerIds.addAll(inherited.openerIds);
                return new Options.InheritedUrl(inherited.url, inherited.confirmed, openerIds);
            }
            // The options hold a URL requested through setUrl() before it commits, which the popup never shared.
            url = opener.hasPendingRequestedNavigation() ? "" : initialUrl(opener);
            if (url.isEmpty()) {
                url = uncommittedUrl;
            }
        }
        return new Options.InheritedUrl(url, confirmed, Collections.singletonList(openerId));
    }

    private static Options.InheritedUrl inheritedUrl(WebViewDialog dialog) {
        Options options = dialog.getOptions();
        return options != null ? options.getInheritedUrl() : null;
    }

    /** Whether the active WebView is a popup that inherited its URL from or through this WebView, which may be closed. */
    private boolean activeInheritsThrough(String id) {
        Options.InheritedUrl inherited = webViewDialog != null ? inheritedUrl(webViewDialog) : null;
        return inherited != null && inherited.openerIds.contains(id);
    }

    private static String openerId(WebViewDialog dialog) {
        Options options = dialog.getOptions();
        return options != null ? options.getOpenerWebViewId() : null;
    }

    private static String liveUrl(WebViewDialog dialog) {
        String url = usableUrl(dialog.getUrl());
        if (!url.isEmpty() && dialog.isUncommittedLiveUrl(url)) {
            return dialog.getConfirmedFallbackUrl();
        }
        return url;
    }

    /** Initial URL of the WebView, or empty if it was dismissed. */
    private static String initialUrl(WebViewDialog dialog) {
        Options options = dialog.getOptions();
        return options != null && !dialog.isDismissed() ? usableUrl(options.getUrl()) : "";
    }

    /** Treats the about:blank placeholder that popups use until they report a URL as empty, with any query or fragment. */
    static String usableUrl(String url) {
        return url == null || BLANK_URL.matcher(url).matches() ? "" : url;
    }

    private void syncCurrentUrlOnActivation(boolean activeChanged, Long publicationsAtCall) {
        synchronized (currentUrlLock) {
            if (webViewDialog == null) {
                return;
            }
            boolean registering = publicationsAtCall == null;
            // The URL of another registered WebView is never the target of this one, no matter which call was first.
            boolean ofOtherWebView = isCurrentUrlOfOtherWebView();
            if (!registering && !ofOtherWebView) {
                // Keep a URL that a plugin call published after the activating call and any setUrl() of this WebView were made.
                UrlRequest request = queuedUrlRequest(activeWebViewId);
                long latest = request != null ? Math.max(request.publication, publicationsAtCall) : publicationsAtCall;
                if (currentUrlPublication > latest) {
                    return;
                }
            }
            if (syncCurrentUrlFromPage() || !activeChanged) {
                return;
            }
            // openWebView() publishes its URL before registering, so a plugin call publication that is still current is its
            // own, that of a newer openWebView() which is not registered yet, or a Custom Tab. Navigations do not count.
            // Other activations only replace the URL of a registered WebView, not one from a Custom Tab or pending open.
            boolean keepCurrentUrl = registering
                ? currentUrlPublication > 0 && !ofOtherWebView
                : !webViewDialogs.containsKey(currentUrlWebViewId);
            if (keepCurrentUrl && !currentUrl.isEmpty()) {
                return;
            }
            if (!syncCurrentUrlFromFallback() && !webViewDialog.isDismissed()) {
                updateCurrentUrl("", activeWebViewId);
            }
        }
    }

    /**
     * Returns currentUrl to the active WebView if the exited one supplied it, since a URL requested there can no longer load.
     * Without a fallback, a page that was reported stays the target, and a URL that was only requested gives way to the last
     * page the active WebView committed, or to none.
     */
    private void syncCurrentUrlOnRendererExit(String exitedId) {
        synchronized (currentUrlLock) {
            urlRequests.remove(exitedId);
            if (webViewDialog == null || !exitedId.equals(currentUrlWebViewId) || syncCurrentUrlFromPage()) {
                return;
            }
            // Without a fallback, keep a reported URL until the exited WebView is closed. An active popup without its own URL
            // shares the origin and cookies its opener had, and no closeEvent told the app that the exited WebView is gone. A
            // URL that was only requested from the opener is dropped, because the popup never shared its origin.
            if (!syncCurrentUrlFromFallback() && !currentUrlConfirmed) {
                String committed = webViewDialog.getLastCommittedUrl();
                updateCurrentUrl(committed, activeWebViewId, !committed.isEmpty());
            }
        }
    }

    /** Must be called with currentUrlLock held. */
    private void syncCurrentUrlOnRemoval(String removedId, boolean activeRemoved) {
        boolean supplierRemoved = java.util.Objects.equals(removedId, currentUrlWebViewId);
        if (webViewDialog == null) {
            if (supplierRemoved) {
                updateCurrentUrl("", null);
            }
            return;
        }
        // A Custom Tab URL (null source) gives way only when the active WebView was removed, and a pending open never does.
        boolean replaceable =
            supplierRemoved || (currentUrlWebViewId == null ? activeRemoved : webViewDialogs.containsKey(currentUrlWebViewId));
        if (!replaceable || syncCurrentUrlFromPage() || (activeRemoved && syncCurrentUrlFromNewestRequest())) {
            return;
        }
        // Without a URL to follow, a Custom Tab stays the target, and so does the URL of the active WebView when an unrelated one
        // was closed. A new active WebView starts from its own fallback, even if it supplied the URL that a closed popup had
        // inherited, because it may have navigated since. A blank popup loses the URL it inherited through the removed WebView.
        boolean recompute = supplierRemoved || (currentUrlWebViewId != null && (activeRemoved || activeInheritsThrough(removedId)));
        if (recompute && !syncCurrentUrlFromFallback() && (supplierRemoved || !webViewDialog.isDismissed())) {
            updateCurrentUrl("", activeWebViewId);
        }
    }

    private void syncActiveWebViewBackNavigation() {
        for (Map.Entry<String, WebViewDialog> entry : webViewDialogs.entrySet()) {
            entry.getValue().setActiveForBackNavigation(java.util.Objects.equals(entry.getKey(), activeWebViewId));
        }
    }

    /** Latest WebView that was not dismissed. Falls back to a dismissed one, so close() without an id can still release it. */
    private String nextActiveWebViewId() {
        Iterator<String> ids = webViewStack.descendingIterator();
        while (ids.hasNext()) {
            String id = ids.next();
            WebViewDialog dialog = webViewDialogs.get(id);
            if (dialog != null && !dialog.isDismissed()) {
                return id;
            }
        }
        return webViewStack.peekLast();
    }

    private void unregisterWebView(String id) {
        // Hold the lock across the removal and the URL update, so another thread cannot publish a URL in between
        // or for the removed WebView.
        synchronized (currentUrlLock) {
            synchronized (webViewDialogs) {
                webViewDialogs.remove(id);
            }
            urlRequests.remove(id);
            webViewStack.remove(id);
            boolean activeRemoved = java.util.Objects.equals(id, activeWebViewId);
            if (activeRemoved) {
                activeWebViewId = nextActiveWebViewId();
                webViewDialog = activeWebViewId != null ? webViewDialogs.get(activeWebViewId) : null;
                forgetReplacedTargets();
            }
            syncCurrentUrlOnRemoval(id, activeRemoved);
        }
        syncActiveWebViewBackNavigation();
    }

    private String resolveTargetId(PluginCall call) {
        String id = call.getString("id");
        return id != null ? id : activeWebViewId;
    }

    private WebViewDialog registeredDialog(String id) {
        synchronized (webViewDialogs) {
            return webViewDialogs.get(id);
        }
    }

    private Map<String, WebViewDialog> registeredDialogsSnapshot() {
        synchronized (webViewDialogs) {
            return new HashMap<>(webViewDialogs);
        }
    }

    private WebViewDialog resolveDialog(String id) {
        if (id != null) {
            return registeredDialog(id);
        }
        if (activeWebViewId != null) {
            WebViewDialog dialog = registeredDialog(activeWebViewId);
            if (dialog != null) {
                return dialog;
            }
        }
        return webViewDialog;
    }

    private double getNumberOption(PluginCall call, String name, double defaultValue) {
        Object value = call.getData().opt(name);
        if (value instanceof Number numberValue) {
            return numberValue.doubleValue();
        }
        return defaultValue;
    }

    private Double getFiniteNumberOption(PluginCall call, String name) {
        Object value = call.getData().opt(name);
        if (value instanceof Number numberValue) {
            double doubleValue = numberValue.doubleValue();
            if (Double.isFinite(doubleValue)) {
                return doubleValue;
            }
        }
        return null;
    }

    private boolean isPointerInputEvent(String type) {
        return (
            "click".equals(type) ||
            "touchstart".equals(type) ||
            "touchmove".equals(type) ||
            "touchend".equals(type) ||
            "touchcancel".equals(type)
        );
    }

    private ArrayList<WebView> cacheWebViewsFor(String targetId) {
        ArrayList<WebView> targetWebViews = new ArrayList<>();
        if (targetId != null) {
            WebViewDialog dialog = webViewDialogs.get(targetId);
            if (dialog != null && dialog.getManagedWebView() != null) {
                targetWebViews.add(dialog.getManagedWebView());
            }
            return targetWebViews;
        }

        for (WebViewDialog dialog : webViewDialogs.values()) {
            WebView managedWebView = dialog.getManagedWebView();
            if (managedWebView != null) {
                targetWebViews.add(managedWebView);
            }
        }

        if (targetWebViews.isEmpty() && getBridge() != null && getBridge().getWebView() != null) {
            targetWebViews.add(getBridge().getWebView());
        }
        return targetWebViews;
    }

    public void handleMicrophonePermissionRequest(PermissionRequest request) {
        if (request == null) {
            return;
        }

        handleWebPermissionRequest(
            request,
            WebViewPermissionSupport.hasResource(request.getResources(), PermissionRequest.RESOURCE_VIDEO_CAPTURE),
            true
        );
    }

    public void handleCameraPermissionRequest(PermissionRequest request) {
        if (request == null) {
            return;
        }

        handleWebPermissionRequest(
            request,
            true,
            WebViewPermissionSupport.hasResource(request.getResources(), PermissionRequest.RESOURCE_AUDIO_CAPTURE)
        );
    }

    private boolean isAndroidPermissionGranted(String permission) {
        return ContextCompat.checkSelfPermission(getContext(), permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void handleWebPermissionRequest(PermissionRequest request, boolean needsCamera, boolean needsMicrophone) {
        if (request == null) {
            return;
        }

        if (!needsCamera && !needsMicrophone) {
            request.deny();
            return;
        }

        if (currentPermissionRequest != null && currentPermissionRequest != request) {
            try {
                currentPermissionRequest.deny();
            } catch (Exception e) {
                Log.w(getLogTag(), "Could not deny previous WebView permission request: " + e.getMessage());
            }
        }

        currentPermissionRequest = request;
        currentPermissionNeedsCamera = needsCamera;
        currentPermissionNeedsMicrophone = needsMicrophone;

        String[] missingPermissions = WebViewPermissionSupport.missingAndroidPermissions(
            needsCamera,
            needsMicrophone,
            isAndroidPermissionGranted(Manifest.permission.CAMERA),
            isAndroidPermissionGranted(Manifest.permission.RECORD_AUDIO)
        );

        if (missingPermissions.length == 0) {
            grantCurrentWebPermissionRequest();
        } else if (webPermissionLauncher != null) {
            webPermissionLauncher.launch(missingPermissions);
        } else {
            denyCurrentWebPermissionRequest();
        }
    }

    private void handleWebPermissionResult(Map<String, Boolean> result) {
        if (currentPermissionRequest != null) {
            boolean cameraGranted = !currentPermissionNeedsCamera || isAndroidPermissionGranted(Manifest.permission.CAMERA);
            boolean microphoneGranted = !currentPermissionNeedsMicrophone || isAndroidPermissionGranted(Manifest.permission.RECORD_AUDIO);

            if (cameraGranted && microphoneGranted) {
                grantCurrentWebPermissionRequest();
            } else {
                denyCurrentWebPermissionRequest();
            }
            return;
        }

        if (pendingCameraPermissionCall != null) {
            PluginCall call = pendingCameraPermissionCall;
            pendingCameraPermissionCall = null;
            if (isAndroidPermissionGranted(Manifest.permission.CAMERA)) {
                call.resolve();
            } else {
                call.reject("Camera permission is required");
            }
        }
    }

    private void grantCurrentWebPermissionRequest() {
        if (currentPermissionRequest != null) {
            currentPermissionRequest.grant(
                WebViewPermissionSupport.grantResources(currentPermissionNeedsCamera, currentPermissionNeedsMicrophone)
            );
            clearCurrentWebPermissionRequest();
        }
    }

    private void denyCurrentWebPermissionRequest() {
        if (currentPermissionRequest != null) {
            currentPermissionRequest.deny();
            clearCurrentWebPermissionRequest();
        }
    }

    @Override
    public void clearPendingPermissionRequest(PermissionRequest request) {
        if (currentPermissionRequest == request) {
            clearCurrentWebPermissionRequest();
        }
    }

    private void clearCurrentWebPermissionRequest() {
        currentPermissionRequest = null;
        currentPermissionNeedsCamera = false;
        currentPermissionNeedsMicrophone = false;
    }

    private final Object customTabsClientLock = new Object();
    private static final long CUSTOM_TABS_CONNECTION_TIMEOUT_MS = 2000;

    CustomTabsServiceConnection connection = new CustomTabsServiceConnection() {
        @Override
        public void onCustomTabsServiceConnected(ComponentName name, CustomTabsClient client) {
            customTabsClient = client;
            synchronized (customTabsClientLock) {
                customTabsClientLock.notifyAll();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            customTabsClient = null;
        }
    };

    private final CustomTabsLifecycleSupport.Binder customTabsBinder = new CustomTabsLifecycleSupport.Binder() {
        @Override
        public boolean bindCustomTabsService() {
            try {
                boolean ok = CustomTabsClient.bindCustomTabsService(getContext(), CUSTOM_TAB_PACKAGE_NAME, connection);
                if (!ok) {
                    Log.e(getLogTag(), "Error binding to custom tabs service");
                }
                return ok;
            } catch (RuntimeException e) {
                Log.e(getLogTag(), "Error binding to custom tabs service", e);
                return false;
            }
        }

        @Override
        public void unbindCustomTabsService() {
            getContext().unbindService(connection);
        }
    };

    @PluginMethod
    public void requestCameraPermission(PluginCall call) {
        if (isAndroidPermissionGranted(Manifest.permission.CAMERA)) {
            call.resolve();
            return;
        }

        if (webPermissionLauncher == null) {
            call.reject("Camera permission request is unavailable");
            return;
        }

        if (pendingCameraPermissionCall != null) {
            pendingCameraPermissionCall.reject("Camera permission request was replaced");
        }

        pendingCameraPermissionCall = call;
        webPermissionLauncher.launch(new String[] { Manifest.permission.CAMERA });
    }

    @PluginMethod
    public void setUrl(PluginCall call) {
        String url = call.getString("url");
        if (url == null || TextUtils.isEmpty(url.trim())) {
            call.reject("Invalid URL");
            return;
        }

        String targetId = call.getString("id");
        WebViewDialog webViewDialog = resolveDialog(targetId);
        if (webViewDialog == null) {
            call.reject("WebView is not initialized");
            return;
        }

        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve(url, getBridge());
        if (resolution == null) {
            call.reject("Invalid bundled asset path");
            return;
        }
        final String resolvedUrl = resolution.url;
        final long publication = requestUrlIfRegistered(resolvedUrl, webViewDialog);
        final String localUrl = getBridge() != null ? getBridge().getLocalUrl() : null;
        final String id = webViewDialog.getInstanceId();
        Runnable apply = () -> {
            try {
                webViewDialog.requestUrl(resolution, localUrl);
            } catch (Exception e) {
                cancelUrlRequest(id, publication);
                Log.e("InAppBrowser", "Error setting URL: " + e.getMessage());
                call.reject("Failed to set URL: " + e.getMessage());
                return;
            }
            markUrlRequestApplied(id, publication);
            if (usableUrl(resolvedUrl).isEmpty()) {
                syncCurrentUrlAfterBlankRequest(publication);
            }
            call.resolve();
        };
        try {
            this.getActivity().runOnUiThread(apply);
        } catch (RuntimeException e) {
            cancelUrlRequest(id, publication);
            throw e;
        }
    }

    private CustomTabColorSchemeParams buildCustomTabColorScheme(int colorInt) {
        return applyCustomTabNavigationBarColor(new CustomTabColorSchemeParams.Builder().setToolbarColor(colorInt), colorInt).build();
    }

    @SuppressWarnings("deprecation")
    private CustomTabColorSchemeParams.Builder applyCustomTabNavigationBarColor(CustomTabColorSchemeParams.Builder builder, int colorInt) {
        // androidx.browser 1.9.0 still exposes only setNavigationBarColor; no non-deprecated replacement.
        return builder.setNavigationBarColor(colorInt);
    }

    @PluginMethod
    public void open(PluginCall call) {
        String url = call.getString("url");
        if (url == null) {
            call.reject("URL is required");
            return;
        }

        // get the deeplink prevention, if provided
        Boolean preventDeeplink = call.getBoolean("preventDeeplink", false);
        Boolean isPresentAfterPageLoad = call.getBoolean("isPresentAfterPageLoad", false);

        if (TextUtils.isEmpty(url)) {
            call.reject("Invalid URL");
            return;
        }

        if (BundledAssetSupport.isLikelyBundledRelativePath(url)) {
            call.reject("Bundled assets require openWebView()");
            return;
        }
        awaitCustomTabsClientIfNeeded();
        CustomTabsIntent.Builder builder = new CustomTabsIntent.Builder(getCustomTabsSession());

        // --- Chrome Custom Tab UI customization ---

        // Toolbar color (applied to both light and dark color schemes)
        String toolbarColor = call.getString("toolbarColor");
        if (toolbarColor != null) {
            try {
                int colorInt = Color.parseColor(toolbarColor);
                CustomTabColorSchemeParams colorParams = buildCustomTabColorScheme(colorInt);
                builder.setDefaultColorSchemeParams(colorParams);
                builder.setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_DARK, colorParams);
            } catch (IllegalArgumentException e) {
                Log.w(getLogTag(), "Invalid toolbarColor value: " + toolbarColor, e);
            }
        }

        // Auto-hide URL bar on scroll
        if (call.getBoolean("urlBarHidingEnabled", false)) {
            builder.setUrlBarHidingEnabled(true);
        }

        // Show page <title> instead of URL
        if (call.getBoolean("showTitle", false)) {
            builder.setShowTitle(true);
        }

        // Replace X close icon with a back arrow
        if (call.getBoolean("showArrow", false)) {
            Drawable arrowDrawable = AppCompatResources.getDrawable(getContext(), R.drawable.arrow_back_enabled);
            if (arrowDrawable != null) {
                Bitmap backArrow = Bitmap.createBitmap(
                    arrowDrawable.getIntrinsicWidth(),
                    arrowDrawable.getIntrinsicHeight(),
                    Bitmap.Config.ARGB_8888
                );
                Canvas canvas = new Canvas(backArrow);
                arrowDrawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
                arrowDrawable.draw(canvas);
                builder.setCloseButtonIcon(backArrow);
            }
        }

        // Remove share action from overflow menu
        if (call.getBoolean("disableShare", false)) {
            builder.setShareState(CustomTabsIntent.SHARE_STATE_OFF);
        }

        CustomTabsIntent tabsIntent = builder.build();

        // Undocumented Chromium flags — these may stop working on future Chrome updates
        if (call.getBoolean("disableBookmark", false)) {
            tabsIntent.intent.putExtra("org.chromium.chrome.browser.customtabs.EXTRA_DISABLE_STAR_BUTTON", true);
        }
        if (call.getBoolean("disableDownload", false)) {
            tabsIntent.intent.putExtra("org.chromium.chrome.browser.customtabs.EXTRA_DISABLE_DOWNLOAD_BUTTON", true);
        }

        tabsIntent.intent.putExtra(Intent.EXTRA_REFERRER, Uri.parse(Intent.URI_ANDROID_APP_SCHEME + "//" + getContext().getPackageName()));
        tabsIntent.intent.putExtra(android.provider.Browser.EXTRA_HEADERS, this.getHeaders(call));

        if (preventDeeplink != false) {
            String browserPackageName = "";
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("http://"));
            ResolveInfo resolveInfo = getContext().getPackageManager().resolveActivity(browserIntent, PackageManager.MATCH_DEFAULT_ONLY);

            if (resolveInfo != null) {
                browserPackageName = resolveInfo.activityInfo.packageName;

                if (!browserPackageName.isEmpty()) {
                    tabsIntent.intent.setPackage(browserPackageName);
                }
            }
        }

        if (isPresentAfterPageLoad) {
            tabsIntent.intent.putExtra("isPresentAfterPageLoad", true);
        }

        Uri targetUri = Uri.parse(url);
        try {
            tabsIntent.launchUrl(getContext(), targetUri);
        } catch (ActivityNotFoundException e) {
            Intent fallback = new Intent(Intent.ACTION_VIEW, targetUri);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Bundle extras = tabsIntent.intent.getExtras();
            if (extras != null) {
                fallback.putExtras(extras);
            }
            if (tabsIntent.intent.getPackage() != null) {
                fallback.setPackage(tabsIntent.intent.getPackage());
            }
            try {
                getContext().startActivity(fallback);
            } catch (ActivityNotFoundException e2) {
                call.reject("No browser found to open URL: " + url);
                return;
            }
        }

        // Publish only after a launch succeeded, so a failed open() leaves currentUrl unchanged.
        setCurrentUrl(url, null);
        call.resolve();
    }

    @PluginMethod
    public void clearCache(PluginCall call) {
        String targetId = call.getString("id");
        this.getActivity().runOnUiThread(() -> {
            ArrayList<WebView> targetWebViews = cacheWebViewsFor(targetId);
            if (targetWebViews.isEmpty()) {
                call.reject("WebView is not initialized");
                return;
            }

            for (WebView targetWebView : targetWebViews) {
                targetWebView.clearCache(true);
            }
            call.resolve();
        });
    }

    @PluginMethod
    public void clearAllCookies(PluginCall call) {
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.removeAllCookies(null);
        cookieManager.flush();
        call.resolve();
    }

    @PluginMethod
    public void clearAllBrowsingData(PluginCall call) {
        this.getActivity().runOnUiThread(() -> {
            try {
                WebView bridgeWebView = getBridge() != null ? getBridge().getWebView() : null;
                ArrayList<WebView> targetWebViews = BrowsingDataClearSupport.managedWebViewsOnly(webViewDialogs.values(), bridgeWebView);

                for (WebView targetWebView : targetWebViews) {
                    targetWebView.stopLoading();
                    targetWebView.clearCache(true);
                    targetWebView.clearHistory();
                    targetWebView.clearFormData();
                    targetWebView.clearSslPreferences();
                    // Clear page storage for currently loaded origins only.
                    // Do not call WebStorage.deleteAllData() — it wipes the Capacitor host WebView.
                    targetWebView.evaluateJavascript(
                        "(function(){try{localStorage.clear();}catch(e){}" + "try{sessionStorage.clear();}catch(e){}})();",
                        null
                    );
                }

                // CookieManager / WebStorage / WebViewDatabase are process-global and shared with
                // the Ionic/Capacitor bridge WebView. Never wipe them here.
                call.resolve();
            } catch (Exception e) {
                Log.e("InAppBrowser", "Error clearing browsing data: " + e.getMessage());
                call.reject("Failed to clear browsing data: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void clearCookies(PluginCall call) {
        String url = call.getString("url", getCurrentUrl());
        if (url == null || TextUtils.isEmpty(url)) {
            call.reject("Invalid URL");
            return;
        }

        Uri uri = Uri.parse(url);
        String host = uri.getHost();
        if (host == null || TextUtils.isEmpty(host)) {
            call.reject("Invalid URL (Host is null)");
            return;
        }

        CookieManager cookieManager = CookieManager.getInstance();
        String cookieString = cookieManager.getCookie(url);
        ArrayList<String> cookiesToRemove = new ArrayList<>();

        if (cookieString != null) {
            String[] cookies = cookieString.split("; ");

            String domain = uri.getHost();

            for (String cookie : cookies) {
                String[] parts = cookie.split("=");
                if (parts.length > 0) {
                    cookiesToRemove.add(parts[0].trim());
                    CookieManager.getInstance().setCookie(url, String.format("%s=del;", parts[0].trim()));
                }
            }
        }

        StringBuilder scriptToRun = new StringBuilder();
        for (String cookieToRemove : cookiesToRemove) {
            scriptToRun.append(
                String.format("window.cookieStore.delete('%s', {name: '%s', domain: '%s'});", cookieToRemove, cookieToRemove, url)
            );
        }

        Log.i("DelCookies", String.format("Script to run:\n%s", scriptToRun));

        String targetId = call.getString("id");
        ArrayList<WebViewDialog> targetDialogs = new ArrayList<>();

        if (targetId != null) {
            WebViewDialog dialog = registeredDialog(targetId);
            if (dialog == null) {
                call.reject("WebView is not initialized");
                return;
            }
            targetDialogs.add(dialog);
        } else {
            targetDialogs.addAll(registeredDialogsSnapshot().values());
        }

        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!targetDialogs.isEmpty()) {
                            for (WebViewDialog dialog : targetDialogs) {
                                dialog.executeScript(scriptToRun.toString());
                            }
                            call.resolve();
                        } else {
                            call.reject("WebView is not initialized");
                        }
                    } catch (Exception e) {
                        Log.e("InAppBrowser", "Error clearing cookies: " + e.getMessage());
                        call.reject("Failed to clear cookies: " + e.getMessage());
                    }
                }
            }
        );
    }

    @PluginMethod
    public void getCookies(PluginCall call) {
        String url = call.getString("url");
        if (url == null || TextUtils.isEmpty(url)) {
            call.reject("Invalid URL");
            return;
        }
        CookieManager cookieManager = CookieManager.getInstance();
        String cookieString = cookieManager.getCookie(url);
        JSObject result = new JSObject();
        if (cookieString != null) {
            String[] cookiePairs = cookieString.split("; ");
            for (String cookie : cookiePairs) {
                String[] parts = cookie.split("=", 2);
                if (parts.length == 2) {
                    result.put(parts[0], parts[1]);
                }
            }
        }
        call.resolve(result);
    }

    @PluginMethod
    public void openWebView(PluginCall call) {
        String url = call.getString("url");
        if (url == null || TextUtils.isEmpty(url.trim())) {
            call.reject("Invalid URL");
            return;
        }
        final String webViewId = UUID.randomUUID().toString();
        final Options options = new Options();
        if (!applyBundledAssetOptions(options, url)) {
            call.reject("Invalid bundled asset path");
            return;
        }
        options.setHeaders(call.getObject("headers"));
        options.setCustomUserAgent(call.getString("customUserAgent"));
        options.setCredentials(call.getObject("credentials"));
        options.setShowReloadButton(Boolean.TRUE.equals(call.getBoolean("showReloadButton", false)));
        options.setCloseButtonText(call.getString("closeButtonText"));
        options.setShowProgressBar(Boolean.TRUE.equals(call.getBoolean("showProgressBar", false)));
        options.setVisibleTitle(Boolean.TRUE.equals(call.getBoolean("visibleTitle", true)));
        if (Boolean.TRUE.equals(options.getVisibleTitle())) {
            options.setTitle(call.getString("title", "New Window"));
        } else {
            options.setTitle(call.getString("title", ""));
        }
        options.setToolbarColor(call.getString("toolbarColor", "#ffffff"));
        options.setBackgroundColor(call.getString("backgroundColor", "white"));
        options.setToolbarTextColor(call.getString("toolbarTextColor"));
        String closeAction = call.getString("closeAction", "close").toLowerCase(Locale.ROOT);
        if (!"close".equals(closeAction) && !"hide".equals(closeAction)) {
            call.reject("closeAction must be 'close' or 'hide'");
            return;
        }
        options.setCloseAction(closeAction);
        String closeButtonPosition = call.getString("closeButtonPosition");
        if (closeButtonPosition != null) {
            closeButtonPosition = closeButtonPosition.toLowerCase(Locale.ROOT);
            if (CloseButtonPositionSupport.gravityFor(closeButtonPosition) == null) {
                call.reject("closeButtonPosition must be 'start' or 'end'");
                return;
            }
        }
        options.setCloseButtonPosition(closeButtonPosition);
        options.setTitleFontFamily(call.getString("titleFontFamily"));
        JSObject titleIconObj = call.getObject("titleIcon");
        if (titleIconObj != null) {
            JSObject androidTitleIconObj = titleIconObj.getJSObject("android");
            if (androidTitleIconObj != null) {
                try {
                    String titleIconType = androidTitleIconObj.getString("iconType", "asset");
                    String titleIconName = androidTitleIconObj.getString("icon", "");
                    if ("vector".equals(titleIconType)) {
                        int resourceId = getContext()
                            .getResources()
                            .getIdentifier(titleIconName, "drawable", getContext().getPackageName());
                        if (resourceId == 0) {
                            Log.e("InAppBrowser", "Title icon vector resource not found: " + titleIconName);
                            call.reject("titleIcon validation failed: vector resource not found: " + titleIconName);
                            return;
                        }
                    }
                    options.setTitleIcon(
                        Options.ButtonNearDone.generateFromAndroidObject(androidTitleIconObj, getContext().getAssets(), "titleIcon.android")
                    );
                } catch (Exception e) {
                    Log.e("InAppBrowser", "Error setting titleIcon: " + e.getMessage(), e);
                    call.reject("titleIcon validation failed: " + e.getMessage());
                    return;
                }
            }
        }
        options.setArrow(Boolean.TRUE.equals(call.getBoolean("showArrow", false)));
        options.setIgnoreUntrustedSSLError(Boolean.TRUE.equals(call.getBoolean("ignoreUntrustedSSLError", false)));
        options.setClientCertificatePrompt(resolveClientCertificatePrompt(call));
        options.setShowScreenshotButton(Boolean.TRUE.equals(call.getBoolean("showScreenshotButton", false)));
        options.setScreenshotOnHide(Boolean.TRUE.equals(call.getBoolean("screenshotOnHide", false)));
        options.setAllowScreenshotsFromWebPage(Boolean.TRUE.equals(call.getBoolean("allowScreenshotsFromWebPage", false)));
        options.setCaptureConsoleLogs(Boolean.TRUE.equals(call.getBoolean("captureConsoleLogs", false)));
        options.setHandleDownloads(Boolean.TRUE.equals(call.getBoolean("handleDownloads", false)));
        String downloadPreview = call.getString("downloadPreview", "inAppBrowser");
        if (downloadPreview != null) {
            String normalizedDownloadPreview = downloadPreview.toLowerCase(Locale.ROOT);
            if ("inappbrowser".equals(normalizedDownloadPreview)) {
                options.setDownloadPreview("inAppBrowser");
            } else if ("systempreview".equals(normalizedDownloadPreview)) {
                options.setDownloadPreview("systemPreview");
            } else {
                call.reject("downloadPreview must be 'inAppBrowser' or 'systemPreview'");
                return;
            }
        }

        options.setPersistWebViewData(call.getBoolean("persistWebViewData", true));
        options.setClearCookiesOnOpen(Boolean.TRUE.equals(call.getBoolean("clearCookiesOnOpen", false)));
        options.setClearCacheOnOpen(Boolean.TRUE.equals(call.getBoolean("clearCacheOnOpen", false)));
        // No-op on Android: CookieManager is already process-global (API parity with iOS).
        options.setUseSharedDataStore(Boolean.TRUE.equals(call.getBoolean("useSharedDataStore", false)));
        // Set text zoom if specified in options (default is 100)
        Integer textZoom = call.getInt("textZoom");
        if (textZoom != null) {
            options.setTextZoom(textZoom);
        }

        options.setProxyRequests(Boolean.TRUE.equals(call.getBoolean("proxyRequests", false)));

        Object rawProxyRequests = call.getData().opt("proxyRequests");
        if (rawProxyRequests instanceof String proxyRequestsStr) {
            try {
                Pattern proxyRequestsPattern = ProxyRequestSupport.compileProxyRequestsPattern(rawProxyRequests);
                if (proxyRequestsPattern != null) {
                    options.setProxyRequestsPattern(proxyRequestsPattern);
                }
            } catch (PatternSyntaxException e) {
                Log.e("WebViewDialog", String.format("Pattern '%s' is not a valid pattern", proxyRequestsStr));
            }
        }

        List<NativeProxyRule> outboundProxyRules = parseProxyRules(call.getArray("outboundProxyRules"), "outboundProxyRules", call);
        if (outboundProxyRules == null) {
            return;
        }
        options.setOutboundProxyRules(outboundProxyRules);

        List<NativeProxyRule> inboundProxyRules = parseProxyRules(call.getArray("inboundProxyRules"), "inboundProxyRules", call);
        if (inboundProxyRules == null) {
            return;
        }
        options.setInboundProxyRules(inboundProxyRules);

        JSObject buttonNearDoneObj = call.getObject("buttonNearDone");
        try {
            // Try to set buttonNearDone if present, with better error handling
            if (buttonNearDoneObj != null) {
                try {
                    // Provide better debugging for buttonNearDone
                    JSObject androidObj = buttonNearDoneObj.getJSObject("android");
                    if (androidObj != null) {
                        String iconType = androidObj.getString("iconType", "asset");
                        String icon = androidObj.getString("icon", "");
                        Log.d("InAppBrowser", "ButtonNearDone config - iconType: " + iconType + ", icon: " + icon);

                        // For vector type, verify if resource exists
                        if ("vector".equals(iconType)) {
                            int resourceId = getContext().getResources().getIdentifier(icon, "drawable", getContext().getPackageName());
                            if (resourceId == 0) {
                                Log.e("InAppBrowser", "Vector resource not found: " + icon);
                                call.reject("buttonNearDone validation failed: vector resource not found: " + icon);
                                return;
                            } else {
                                Log.d("InAppBrowser", "Vector resource found with ID: " + resourceId);
                            }
                        }
                    }

                    // Try to create the ButtonNearDone object
                    Options.ButtonNearDone buttonNearDone = Options.ButtonNearDone.generateFromPluginCall(call, getContext().getAssets());
                    options.setButtonNearDone(buttonNearDone);
                } catch (Exception e) {
                    Log.e("InAppBrowser", "Error setting buttonNearDone: " + e.getMessage(), e);
                    call.reject("buttonNearDone validation failed: " + e.getMessage());
                    return;
                }
            }
        } catch (Exception e) {
            Log.e("InAppBrowser", "Error processing buttonNearDone: " + e.getMessage(), e);
            call.reject("buttonNearDone validation failed: " + e.getMessage());
            return;
        }

        options.setShareDisclaimer(call.getObject("shareDisclaimer", null));
        options.setPreShowScript(call.getString("preShowScript", null));
        options.setPreShowScriptInjectionTime(call.getString("preShowScriptInjectionTime", "pageLoad"));
        options.setShareSubject(call.getString("shareSubject", null));
        options.setToolbarType(call.getString("toolbarType", ""));
        options.setPreventDeeplink(Boolean.TRUE.equals(call.getBoolean("preventDeeplink", false)));
        options.setRestrictIntentToBrowsable(Boolean.TRUE.equals(call.getBoolean("restrictIntentToBrowsable", false)));
        options.setOpenBlankTargetInWebView(Boolean.TRUE.equals(call.getBoolean("openBlankTargetInWebView", false)));

        // Validate preShowScript requires isPresentAfterPageLoad
        if (call.getData().has("preShowScript") && !Boolean.TRUE.equals(call.getBoolean("isPresentAfterPageLoad", false))) {
            call.reject("preShowScript requires isPresentAfterPageLoad to be true");
            return;
        }

        // Validate closeModal options
        if (Boolean.TRUE.equals(call.getBoolean("closeModal", false))) {
            options.setCloseModal(true);
            options.setCloseModalTitle(call.getString("closeModalTitle", "Close"));
            options.setCloseModalDescription(call.getString("closeModalDescription", "Are you sure ?"));
            options.setCloseModalOk(call.getString("closeModalOk", "Ok"));
            options.setCloseModalCancel(call.getString("closeModalCancel", "Cancel"));
            String closeModalURLPatternStr = call.getString("closeModalURLPattern");
            if (closeModalURLPatternStr != null) {
                try {
                    options.setCloseModalURLPattern(Pattern.compile(closeModalURLPatternStr));
                } catch (PatternSyntaxException e) {
                    call.reject("Invalid closeModalURLPattern regex: " + e.getMessage());
                    return;
                }
            }
        } else {
            // Reject if closeModal is false but closeModal options are provided
            if (
                call.getData().has("closeModalTitle") ||
                call.getData().has("closeModalDescription") ||
                call.getData().has("closeModalOk") ||
                call.getData().has("closeModalCancel") ||
                call.getData().has("closeModalURLPattern")
            ) {
                call.reject("closeModal options require closeModal to be true");
                return;
            }
            options.setCloseModal(false);
        }

        // Validate shareDisclaimer requires shareSubject
        if (call.getData().has("shareDisclaimer") && !call.getData().has("shareSubject")) {
            call.reject("shareDisclaimer requires shareSubject to be provided");
            return;
        }

        // Validate buttonNearDone compatibility with toolbar type
        if (buttonNearDoneObj != null && options.getShowScreenshotButton()) {
            call.reject("showScreenshotButton is not compatible with buttonNearDone");
            return;
        }

        if (buttonNearDoneObj != null || options.getShowScreenshotButton()) {
            String toolbarType = options.getToolbarType();
            if (
                TextUtils.equals(toolbarType, "activity") ||
                TextUtils.equals(toolbarType, "navigation") ||
                TextUtils.equals(toolbarType, "blank")
            ) {
                String optionName = options.getShowScreenshotButton() ? "showScreenshotButton" : "buttonNearDone";
                call.reject(optionName + " is not compatible with toolbarType: " + toolbarType);
                return;
            }
        }

        options.setActiveNativeNavigationForWebview(Boolean.TRUE.equals(call.getBoolean("activeNativeNavigationForWebview", false)));
        options.setEnableReloadGesture(Boolean.TRUE.equals(call.getBoolean("enableReloadGesture", false)));
        options.setAllowWebViewFullscreen(!Boolean.FALSE.equals(call.getBoolean("allowWebViewFullscreen", true)));
        options.setDisableGoBackOnNativeApplication(Boolean.TRUE.equals(call.getBoolean("disableGoBackOnNativeApplication", false)));
        options.setPresentAfterPageLoad(Boolean.TRUE.equals(call.getBoolean("isPresentAfterPageLoad", false)));
        options.setPluginCall(call);

        // Set Material Design picker option
        options.setMaterialPicker(Boolean.TRUE.equals(call.getBoolean("materialPicker", false)));

        // Set enabledSafeBottomMargin option
        options.setEnabledSafeMargin(Boolean.TRUE.equals(call.getBoolean("enabledSafeBottomMargin", false)));

        // Set enabledSafeTopMargin option (defaults to true for safe area)
        options.setEnabledSafeTopMargin(call.getBoolean("enabledSafeTopMargin", true));

        // Use system top inset for WebView margin when explicitly enabled
        options.setUseTopInset(Boolean.TRUE.equals(call.getBoolean("useTopInset", false)));

        //    options.getToolbarItemTypes().add(ToolbarItemType.RELOAD); TODO: fix this
        options.setCallbacks(buildCallbacks(webViewId));

        JSArray jsAuthorizedLinks = call.getArray("authorizedAppLinks");
        if (jsAuthorizedLinks != null && jsAuthorizedLinks.length() > 0) {
            List<String> authorizedLinks = new ArrayList<>();
            for (int i = 0; i < jsAuthorizedLinks.length(); i++) {
                try {
                    String link = jsAuthorizedLinks.getString(i);
                    if (link != null && !link.trim().isEmpty()) {
                        authorizedLinks.add(link);
                    }
                } catch (Exception e) {
                    Log.w("InAppBrowserPlugin", "Error reading authorized app link at index " + i, e);
                }
            }
            Log.d("InAppBrowserPlugin", "Parsed authorized app links: " + authorizedLinks);
            options.setAuthorizedAppLinks(authorizedLinks);
        } else {
            Log.d("InAppBrowserPlugin", "No authorized app links provided.");
        }

        JSArray blockedHostsRaw = call.getArray("blockedHosts");
        if (blockedHostsRaw != null && blockedHostsRaw.length() > 0) {
            List<String> blockedHosts = new ArrayList<>();
            for (int i = 0; i < blockedHostsRaw.length(); i++) {
                try {
                    String host = blockedHostsRaw.getString(i);
                    if (host != null && !host.trim().isEmpty()) {
                        blockedHosts.add(host);
                    }
                } catch (Exception e) {
                    Log.w("InAppBrowserPlugin", "Error reading blocked host at index " + i, e);
                }
            }
            Log.d("InAppBrowserPlugin", "Parsed blocked hosts: " + blockedHosts);
            options.setBlockedHosts(blockedHosts);
        } else {
            Log.d("InAppBrowserPlugin", "No blocked hosts provided.");
        }

        Object rawBridgeOrigins = call.getData().opt("javascriptBridgeOrigins");
        String bridgeOriginsValidationError = JavascriptBridgeOriginPolicy.validatePluginOriginsRawValue(rawBridgeOrigins);
        if (bridgeOriginsValidationError != null) {
            call.reject(bridgeOriginsValidationError);
            return;
        }
        options.setJavascriptBridgeOriginPolicy(JavascriptBridgeOriginPolicy.fromPluginArray(call.getArray("javascriptBridgeOrigins")));

        // Set Google Pay support option
        options.setEnableGooglePaySupport(Boolean.TRUE.equals(call.getBoolean("enableGooglePaySupport", false)));
        options.setHiddenPopupWindow(Boolean.TRUE.equals(call.getBoolean("hiddenPopupWindow", false)));
        options.setEnableZoom(Boolean.TRUE.equals(call.getBoolean("enableZoom", false)));
        options.setHiddenPopupWindow(Boolean.TRUE.equals(call.getBoolean("hiddenPopupWindow", false)));

        // Set dimensions if provided
        Integer width = call.getInt("width");
        Integer height = call.getInt("height");
        Integer x = call.getInt("x");
        Integer y = call.getInt("y");

        // Validate dimension parameters
        if (width != null && height == null) {
            call.reject("Height must be specified when width is provided");
            return;
        }

        if (width != null) {
            options.setWidth(width);
        }
        if (height != null) {
            options.setHeight(height);
        }
        if (x != null) {
            options.setX(x);
        }
        if (y != null) {
            options.setY(y);
        }

        options.setFullscreen(Boolean.TRUE.equals(call.getBoolean("fullscreen", false)));
        options.setHidden(Boolean.TRUE.equals(call.getBoolean("hidden", false)));
        options.setToBack(Boolean.TRUE.equals(call.getBoolean("toBack", false)));
        options.setTransparentBackground(call.getBoolean("transparentBackground", true));
        if (options.isFullscreen() && (options.isToBack() || width != null || height != null || x != null || y != null)) {
            call.reject("Fullscreen requires a full-size front WebView");
            return;
        }
        boolean allowWebViewJsVisibilityControl = getConfig().getBoolean("allowWebViewJsVisibilityControl", false);
        options.setAllowWebViewJsVisibilityControl(allowWebViewJsVisibilityControl);
        options.setInvisibilityMode(Options.InvisibilityMode.fromString(call.getString("invisibilityMode", "AWARE")));

        // Set HTTP method and body if provided
        String httpMethod = call.getString("method");
        String httpBody = call.getString("body");
        if (httpMethod != null) {
            options.setHttpMethod(httpMethod);
        }
        if (httpBody != null) {
            options.setHttpBody(httpBody);
        }

        // Publish after all validation, so a rejected call leaves currentUrl unchanged, but before queuing the registration.
        publishOpenedUrl(options.getUrl(), webViewId, options.isHidden());
        try {
            this.getActivity().runOnUiThread(
                new Runnable() {
                    @Override
                    public void run() {
                        WebViewDialog dialog;
                        try {
                            boolean makeActive = ActiveWebViewSupport.shouldActivateNewWebView(options.isHidden(), activeWebViewId != null);
                            dialog = createManagedDialog(webViewId, options, makeActive);
                        } finally {
                            // Only now, so a hidden open during the creation does not count as the first WebView.
                            finishPendingOpen(webViewId);
                        }
                        dialog.presentWebView();
                        if (options.isHidden()) {
                            dialog.setHidden(true);
                        }
                    }
                }
            );
        } catch (RuntimeException e) {
            // The registration may never have been queued.
            finishPendingOpen(webViewId);
            throw e;
        }
    }

    @NonNull
    private static StringBuilder getStringBuilder() {
        Field[] drawables = R.drawable.class.getFields();
        StringBuilder availableResources = new StringBuilder("Available resources: ");
        for (int i = 0; i < Math.min(10, drawables.length); i++) {
            availableResources.append(drawables[i].getName()).append(", ");
        }
        if (drawables.length > 10) {
            availableResources
                .append("... (")
                .append(drawables.length - 10)
                .append(" more)");
        }
        return availableResources;
    }

    @PluginMethod
    public void postMessage(PluginCall call) {
        JSObject eventData = call.getObject("detail");
        // Log event data
        if (eventData == null) {
            call.reject("No event data provided");
            return;
        }

        String targetId = call.getString("id");
        Log.d("InAppBrowserPlugin", "Event data: " + eventData.toString());
        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    if (targetId != null) {
                        WebViewDialog dialog = webViewDialogs.get(targetId);
                        if (dialog == null) {
                            call.reject("WebView is not initialized");
                            return;
                        }
                        dialog.postMessageToJS(eventData);
                        call.resolve();
                        return;
                    }

                    if (!webViewDialogs.isEmpty()) {
                        for (WebViewDialog dialog : webViewDialogs.values()) {
                            dialog.postMessageToJS(eventData);
                        }
                        call.resolve();
                        return;
                    }

                    // TODO: Legacy, can be removed(?)
                    if (webViewDialog != null) {
                        webViewDialog.postMessageToJS(eventData);
                        call.resolve();
                    } else {
                        call.reject("WebView is not initialized");
                    }
                }
            }
        );
    }

    private boolean fullscreenPaused;

    @PluginMethod
    public void setFullscreen(PluginCall call) {
        Object enabled = call.getData().opt("enabled");
        if (!(enabled instanceof Boolean)) {
            call.reject("enabled must be a boolean");
            return;
        }
        String id = resolveTargetId(call);
        getActivity().runOnUiThread(() -> {
            WebViewDialog dialog = resolveDialog(id);
            if (dialog == null) {
                call.reject("WebView is not initialized");
                return;
            }
            if ((Boolean) enabled && (!dialog.isShowing() || fullscreenPaused)) {
                call.reject("Application is in background");
                return;
            }
            try {
                dialog.setFullscreen((Boolean) enabled);
                call.resolve();
            } catch (IllegalStateException error) {
                call.reject(error.getMessage());
            }
        });
    }

    @PluginMethod
    public void getFullscreen(PluginCall call) {
        String id = resolveTargetId(call);
        getActivity().runOnUiThread(() -> {
            WebViewDialog dialog = resolveDialog(id);
            if (dialog == null) {
                call.reject("WebView is not initialized");
                return;
            }
            JSObject result = new JSObject();
            result.put("enabled", dialog.isFullscreen());
            call.resolve(result);
        });
    }

    @PluginMethod
    public void hide(PluginCall call) {
        String targetId = resolveTargetId(call);
        WebViewDialog targetDialog = resolveDialog(targetId);
        if (targetDialog == null) {
            call.reject("WebView is not initialized");
            return;
        }

        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    WebViewDialog dialog = resolveDialog(targetId);
                    if (dialog == null) {
                        call.reject("WebView is not initialized");
                        return;
                    }
                    dialog.clearFullscreen();
                    dialog.setHidden(true);
                    call.resolve();
                }
            }
        );
    }

    @PluginMethod
    public void show(PluginCall call) {
        final long publicationsAtCall = getCurrentUrlPublications();
        String targetId = resolveTargetId(call);
        WebViewDialog targetDialog = resolveDialog(targetId);
        if (targetDialog == null) {
            call.reject("WebView is not initialized");
            return;
        }

        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    WebViewDialog dialog = resolveDialog(targetId);
                    if (dialog == null) {
                        call.reject("WebView is not initialized");
                        return;
                    }
                    if (dialog.getInstanceId() != null) {
                        setActiveWebView(dialog.getInstanceId(), dialog, publicationsAtCall);
                    }
                    dialog.setHidden(false);
                    Options options = dialog.getOptions();
                    if (options != null && options.isToBack()) {
                        if (!dialog.sendToBack(options.getTransparentBackground())) {
                            call.reject("Failed to send webview to back");
                            return;
                        }
                    } else {
                        dialog.bringToFrontLayer();
                    }
                    call.resolve();
                }
            }
        );
    }

    @PluginMethod
    public void sendToBack(PluginCall call) {
        final long publicationsAtCall = getCurrentUrlPublications();
        String targetId = resolveTargetId(call);
        WebViewDialog targetDialog = resolveDialog(targetId);
        if (targetDialog == null) {
            call.reject("WebView is not initialized");
            return;
        }

        boolean transparentBackground = call.getBoolean("transparentBackground", true);
        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    WebViewDialog dialog = resolveDialog(targetId);
                    if (dialog == null) {
                        call.reject("WebView is not initialized");
                        return;
                    }
                    if (!dialog.sendToBack(transparentBackground)) {
                        call.reject("Failed to send webview to back");
                        return;
                    }
                    if (dialog.getInstanceId() != null) {
                        setActiveWebView(dialog.getInstanceId(), dialog, publicationsAtCall);
                    }
                    call.resolve();
                }
            }
        );
    }

    @PluginMethod
    public void bringToFront(PluginCall call) {
        final long publicationsAtCall = getCurrentUrlPublications();
        String targetId = resolveTargetId(call);
        WebViewDialog targetDialog = resolveDialog(targetId);
        if (targetDialog == null) {
            call.reject("WebView is not initialized");
            return;
        }

        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    WebViewDialog dialog = resolveDialog(targetId);
                    if (dialog == null) {
                        call.reject("WebView is not initialized");
                        return;
                    }
                    dialog.bringToFrontLayer();
                    if (dialog.getInstanceId() != null) {
                        setActiveWebView(dialog.getInstanceId(), dialog, publicationsAtCall);
                    }
                    call.resolve();
                }
            }
        );
    }

    @PluginMethod
    public void cancelDownload(PluginCall call) {
        String downloadId = call.getString("downloadId");
        if (TextUtils.isEmpty(downloadId)) {
            call.reject("downloadId is required");
            return;
        }

        getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    for (WebViewDialog dialog : webViewDialogs.values()) {
                        if (dialog.cancelManagedDownload(downloadId)) {
                            break;
                        }
                    }
                    call.resolve();
                }
            }
        );
    }

    @PluginMethod
    public void dispatchInputEvent(PluginCall call) {
        String type = call.getString("type");
        if (type == null || type.trim().isEmpty()) {
            call.reject("Input event type is required");
            return;
        }
        String targetId = resolveTargetId(call);
        WebViewDialog targetDialog = resolveDialog(targetId);
        if (targetDialog == null) {
            call.reject("WebView is not initialized");
            return;
        }

        Double xValue = getFiniteNumberOption(call, "x");
        Double yValue = getFiniteNumberOption(call, "y");
        Double deltaXValue = getFiniteNumberOption(call, "deltaX");
        Double deltaYValue = getFiniteNumberOption(call, "deltaY");
        if ("scroll".equals(type)) {
            if (xValue == null || yValue == null || deltaXValue == null || deltaYValue == null) {
                call.reject("dispatchInputEvent scroll requires finite x, y, deltaX, and deltaY");
                return;
            }
        } else if (isPointerInputEvent(type)) {
            if (xValue == null || yValue == null) {
                call.reject("dispatchInputEvent " + type + " requires finite x and y");
                return;
            }
        } else {
            call.reject("Unsupported input event type: " + type);
            return;
        }

        double x = xValue;
        double y = yValue;
        double deltaX = deltaXValue != null ? deltaXValue : 0d;
        double deltaY = deltaYValue != null ? deltaYValue : 0d;
        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    WebViewDialog dialog = resolveDialog(targetId);
                    if (dialog == null) {
                        call.reject("WebView is not initialized");
                        return;
                    }
                    if (!dialog.dispatchInputEvent(type, x, y, deltaX, deltaY)) {
                        call.reject("Unsupported input event type or invalid input payload: " + type);
                        return;
                    }
                    call.resolve();
                }
            }
        );
    }

    @PluginMethod
    public void executeScript(PluginCall call) {
        String script = call.getString("code");
        if (script == null || script.trim().isEmpty()) {
            call.reject("Script is required");
            return;
        }

        String targetId = call.getString("id");
        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    try {
                        if (targetId != null) {
                            WebViewDialog dialog = webViewDialogs.get(targetId);
                            if (dialog == null) {
                                call.reject("WebView is not initialized");
                                return;
                            }
                            dialog.executeScript(script);
                            call.resolve();
                            return;
                        }

                        if (!webViewDialogs.isEmpty()) {
                            for (WebViewDialog dialog : webViewDialogs.values()) {
                                dialog.executeScript(script);
                            }
                            call.resolve();
                            return;
                        }

                        // TODO: Legacy, can be removed(?)
                        if (webViewDialog != null) {
                            webViewDialog.executeScript(script);
                            call.resolve();
                        } else {
                            call.reject("WebView is not initialized");
                        }
                    } catch (Exception e) {
                        Log.e("InAppBrowser", "Error executing script: " + e.getMessage());
                        call.reject("Failed to execute script: " + e.getMessage());
                    }
                }
            }
        );
    }

    @PluginMethod
    public void takeScreenshot(PluginCall call) {
        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    String targetId = resolveTargetId(call);
                    WebViewDialog dialog = resolveDialog(targetId);
                    if (dialog == null) {
                        call.reject("WebView is not initialized");
                        return;
                    }

                    dialog.takeScreenshot(
                        new WebViewDialog.ScreenshotResultCallback() {
                            @Override
                            public void onSuccess(JSObject screenshot) {
                                call.resolve(screenshot);
                            }

                            @Override
                            public void onError(String message) {
                                call.reject(message);
                            }
                        }
                    );
                }
            }
        );
    }

    @PluginMethod
    public void goBack(PluginCall call) {
        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    String targetId = resolveTargetId(call);
                    WebViewDialog webViewDialog = resolveDialog(targetId);
                    if (webViewDialog != null) {
                        boolean canGoBack = webViewDialog.goBack();
                        JSObject result = new JSObject();
                        result.put("canGoBack", canGoBack);
                        call.resolve(result);
                    } else {
                        JSObject result = new JSObject();
                        result.put("canGoBack", false);
                        call.resolve(result);
                    }
                }
            }
        );
    }

    @PluginMethod
    public void reload(PluginCall call) {
        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    String targetId = resolveTargetId(call);
                    WebViewDialog webViewDialog = resolveDialog(targetId);
                    if (webViewDialog != null) {
                        webViewDialog.reload();
                        call.resolve();
                    } else {
                        call.reject("WebView is not initialized");
                    }
                }
            }
        );
    }

    @PluginMethod
    public void lsuakdchgbbaHandleProxiedRequest(PluginCall call) {
        String requestId = call.getString("id");
        if (requestId == null) {
            Log.e("InAppBrowserProxy", "CRITICAL ERROR, proxy id = null");
            call.resolve();
            return;
        }
        JSObject decision = null;
        if (Boolean.TRUE.equals(call.getBoolean("ok", false))) {
            JSONObject object = call.getObject("result");
            if (object != null) {
                decision = new JSObject();
                decision.put("response", ProxyRequestSupport.normalizeLegacySyntheticResponse(object));
            }
        }
        handleProxyRequestInternal(call.getString("webviewId"), requestId, decision, call);
    }

    @PluginMethod
    public void handleProxyRequest(PluginCall call) {
        String requestId = call.getString("requestId");
        if (requestId == null) {
            call.reject("requestId is required");
            return;
        }

        JSObject decision = call.getObject("decision");
        if (decision == null) {
            decision = call.getObject("response");
        }

        handleProxyRequestInternal(call.getString("webviewId"), requestId, decision, call);
    }

    private void handleProxyRequestInternal(String webviewId, String requestId, JSObject decision, PluginCall call) {
        WebViewDialog dialog = ProxyResponseRouting.resolveTargetDialog(webviewId, requestId, registeredDialogsSnapshot());
        if (dialog == null) {
            if (webviewId == null || webviewId.isBlank()) {
                call.reject("webviewId is required when the proxy request cannot be mapped to a unique WebView");
                return;
            }
            call.reject("Target WebView not found for proxy request");
            return;
        }

        // Resolve immediately so Capacitor can accept the next proxy response while this one is
        // still being applied on a worker thread. Deferring resolve() until after handleProxyResponse
        // serialized parallel proxy completions on Android (issue #548).
        final JSObject decisionForWorker = ProxyRequestSupport.copyProxyDecision(decision);
        call.resolve();
        PROXY_RESPONSE_EXECUTOR.execute(() -> dialog.handleProxyResponse(requestId, decisionForWorker));
    }

    @PluginMethod
    public void close(PluginCall call) {
        String targetId = resolveTargetId(call);
        WebViewDialog dialog = resolveDialog(targetId);
        if (dialog == null) {
            // Fallback: try to bring main activity to foreground
            try {
                Intent intent = new Intent(getContext(), getBridge().getActivity().getClass());
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                getContext().startActivity(intent);
                call.resolve();
            } catch (Exception e) {
                Log.e("InAppBrowser", "Error bringing main activity to foreground: " + e.getMessage());
                call.reject("WebView is not initialized and failed to restore main activity");
            }
            return;
        }

        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    try {
                        if (dialog != null) {
                            String currentUrl = "";
                            try {
                                currentUrl = dialog.getUrl();
                                if (currentUrl == null) {
                                    currentUrl = "";
                                }
                            } catch (Exception e) {
                                Log.e("InAppBrowser", "Error getting URL before close: " + e.getMessage());
                                currentUrl = "";
                            }

                            // Notify listeners about the close event
                            JSObject eventData = new JSObject().put("url", currentUrl);
                            if (targetId != null) {
                                eventData.put("id", targetId);
                            }
                            notifyListeners("closeEvent", eventData);

                            dialog.dismiss();
                            if (targetId != null) {
                                unregisterWebView(targetId);
                            } else {
                                webViewDialog = null;
                            }
                            call.resolve();
                        } else {
                            // Secondary fallback inside UI thread
                            try {
                                Intent intent = new Intent(getContext(), getBridge().getActivity().getClass());
                                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                                getContext().startActivity(intent);
                                call.resolve();
                            } catch (Exception e) {
                                Log.e("InAppBrowser", "Error in secondary fallback: " + e.getMessage());
                                call.reject("WebView is not initialized");
                            }
                        }
                    } catch (Exception e) {
                        Log.e("InAppBrowser", "Error closing WebView: " + e.getMessage());
                        call.reject("Failed to close WebView: " + e.getMessage());
                    }
                }
            }
        );
    }

    private Bundle getHeaders(PluginCall pluginCall) {
        JSObject headersProvided = pluginCall.getObject("headers");
        Bundle headers = new Bundle();
        if (headersProvided != null) {
            Iterator<String> keys = headersProvided.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                headers.putString(key, headersProvided.getString(key));
            }
        }
        return headers;
    }

    protected void handleOnResume() {
        fullscreenPaused = false;
        customTabsLifecycleSupport.onResume(customTabsBinder);

        // If we have a saved call and user returned without callback, reject
        if (openSecureWindowSavedCall != null) {
            openSecureWindowSavedCall.reject("OAuth cancelled or no callback received");
            openSecureWindowSavedCall = null;
        }
    }

    protected void handleOnPause() {
        fullscreenPaused = true;
        for (WebViewDialog dialog : webViewDialogs.values()) dialog.clearFullscreen();
        customTabsLifecycleSupport.onPause(customTabsBinder);
    }

    private void awaitCustomTabsClientIfNeeded() {
        if (customTabsClient != null || !customTabsLifecycleSupport.isBindingOrBound()) {
            return;
        }

        synchronized (customTabsClientLock) {
            long deadline = System.currentTimeMillis() + CUSTOM_TABS_CONNECTION_TIMEOUT_MS;
            while (customTabsClient == null && customTabsLifecycleSupport.isBindingOrBound() && System.currentTimeMillis() < deadline) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                try {
                    customTabsClientLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    public CustomTabsSession getCustomTabsSession() {
        if (customTabsClient == null) {
            return null;
        }

        if (currentSession == null) {
            currentSession = customTabsClient.newSession(
                new CustomTabsCallback() {
                    @Override
                    public void onNavigationEvent(int navigationEvent, Bundle extras) {
                        // Only fire browserPageLoaded for Custom Tabs, not for WebView
                        if (navigationEvent == NAVIGATION_FINISHED && webViewDialogs.isEmpty() && webViewDialog == null) {
                            notifyListeners("browserPageLoaded", new JSObject());
                        }
                    }
                }
            );
        }
        return currentSession;
    }

    @Override
    protected void handleOnDestroy() {
        for (WebViewDialog dialog : webViewDialogs.values()) {
            try {
                dialog.dismiss();
            } catch (Exception e) {
                // Ignore, dialog may already be dismissed
            }
        }
        synchronized (webViewDialogs) {
            webViewDialogs.clear();
        }
        synchronized (currentUrlLock) {
            urlRequests.clear();
        }
        webViewStack.clear();
        activeWebViewId = null;
        webViewDialog = null;
        clearCurrentWebPermissionRequest();
        if (pendingCameraPermissionCall != null) {
            pendingCameraPermissionCall.reject("Plugin destroyed before permission response");
            pendingCameraPermissionCall = null;
        }
        customTabsClient = null;
        currentSession = null;
        openSecureWindowSavedCall = null;
        super.handleOnDestroy();
    }

    @PluginMethod
    public void getPluginVersion(final PluginCall call) {
        try {
            final JSObject ret = new JSObject();
            ret.put("version", this.pluginVersion);
            call.resolve(ret);
        } catch (final Exception e) {
            call.reject("Could not get plugin version", e);
        }
    }

    @PluginMethod
    public void updateDimensions(PluginCall call) {
        String targetId = resolveTargetId(call);
        WebViewDialog webViewDialog = resolveDialog(targetId);
        if (webViewDialog == null) {
            call.reject("WebView is not initialized");
            return;
        }

        Integer width = call.getInt("width");
        Integer height = call.getInt("height");
        Integer x = call.getInt("x");
        Integer y = call.getInt("y");

        this.getActivity().runOnUiThread(
            new Runnable() {
                @Override
                public void run() {
                    try {
                        if (webViewDialog != null) {
                            webViewDialog.updateDimensions(width, height, x, y);
                            call.resolve();
                        } else {
                            call.reject("WebView is not initialized");
                        }
                    } catch (Exception e) {
                        Log.e("InAppBrowser", "Error updating dimensions: " + e.getMessage());
                        call.reject("Failed to update dimensions: " + e.getMessage());
                    }
                }
            }
        );
    }

    @PluginMethod
    public void setEnabledSafeTopMargin(PluginCall call) {
        Boolean enabledValue = call.getBoolean("enabled");
        if (enabledValue == null) {
            call.reject("'enabled' (boolean) is required");
            return;
        }
        boolean enabled = enabledValue;
        String targetId = resolveTargetId(call);
        WebViewDialog dialog = resolveDialog(targetId);
        if (dialog == null) {
            call.reject("WebView is not initialized");
            return;
        }
        this.getActivity().runOnUiThread(() -> {
            try {
                dialog.setEnabledSafeTopMargin(enabled);
                call.resolve();
            } catch (Exception e) {
                Log.e("InAppBrowser", "Error setting safe top margin: " + e.getMessage());
                call.reject("Failed to set safe top margin: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void setEnabledSafeBottomMargin(PluginCall call) {
        Boolean enabledValue = call.getBoolean("enabled");
        if (enabledValue == null) {
            call.reject("'enabled' (boolean) is required");
            return;
        }
        boolean enabled = enabledValue;
        String targetId = resolveTargetId(call);
        WebViewDialog dialog = resolveDialog(targetId);
        if (dialog == null) {
            call.reject("WebView is not initialized");
            return;
        }
        this.getActivity().runOnUiThread(() -> {
            try {
                dialog.setEnabledSafeBottomMargin(enabled);
                call.resolve();
            } catch (Exception e) {
                Log.e("InAppBrowser", "Error setting safe bottom margin: " + e.getMessage());
                call.reject("Failed to set safe bottom margin: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void openSecureWindow(PluginCall call) {
        String authEndpoint = call.getString("authEndpoint");

        if (authEndpoint == null || authEndpoint.isEmpty()) {
            call.reject("Auth endpoint is required");
            return;
        }

        String redirectUri = call.getString("redirectUri");
        if (redirectUri == null || redirectUri.isEmpty()) {
            call.reject("Redirect URI is required");
            return;
        }

        openSecureWindowSavedCall = call;
        openSecureWindowRedirectUri = redirectUri;

        CustomTabsIntent.Builder builder = new CustomTabsIntent.Builder();
        builder.setUrlBarHidingEnabled(true);
        builder.setShareState(CustomTabsIntent.SHARE_STATE_OFF);
        builder.setEphemeralBrowsingEnabled(Boolean.TRUE.equals(call.getBoolean("prefersEphemeralWebBrowserSession", false)));
        CustomTabsIntent customTabsIntent = builder.build();
        customTabsIntent.intent.setFlags(Intent.FLAG_ACTIVITY_NO_HISTORY | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        customTabsIntent.intent.putExtra(CustomTabsIntent.EXTRA_ENABLE_INSTANT_APPS, false);
        customTabsIntent.intent.putExtra(CustomTabsIntent.EXTRA_DISABLE_BACKGROUND_INTERACTION, false);
        customTabsIntent.launchUrl(getActivity(), Uri.parse(authEndpoint));
    }

    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);

        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return;
        }

        Uri uri = intent.getData();
        if (uri == null) {
            return;
        }

        if (openSecureWindowRedirectUri == null) {
            return;
        }

        if (uri.getHost() == null || !uri.toString().startsWith(openSecureWindowRedirectUri)) {
            return;
        }

        try {
            // Resolve the original call with the callback url
            if (openSecureWindowSavedCall != null) {
                final JSObject ret = new JSObject();
                ret.put("redirectedUri", uri.toString());
                openSecureWindowSavedCall.resolve(ret);
                openSecureWindowSavedCall = null;
            }
        } catch (Exception e) {
            if (openSecureWindowSavedCall != null) {
                openSecureWindowSavedCall.reject("Failed to process OAuth callback", e);
                openSecureWindowSavedCall = null;
            }
        }
    }
}
