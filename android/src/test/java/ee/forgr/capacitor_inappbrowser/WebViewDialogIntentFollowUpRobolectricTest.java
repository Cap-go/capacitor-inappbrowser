package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.activity.ComponentActivity;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class WebViewDialogIntentFollowUpRobolectricTest {

    @Test
    public void doUpdateVisitedHistorySkipsUrlChangeForIntentUrls() throws Exception {
        Fixture fixture = new Fixture(false);
        AtomicBoolean urlChanged = new AtomicBoolean(false);
        fixture.options.setCallbacks(
            new StubCallbacks() {
                @Override
                public void urlChangeEvent(String url) {
                    urlChanged.set(true);
                }
            }
        );
        fixture.showDialog();
        fixture.installClient();
        WebViewClient client = fixture.webView.getWebViewClient();
        client.doUpdateVisitedHistory(fixture.webView, "intent://blocked#Intent;end", false);
        assertFalse(urlChanged.get());
        ShadowLooper.shadowMainLooper().idle();
    }

    @Test
    public void dismissRejectsPendingOpenWhenPresentAfterPageLoad() throws Exception {
        Fixture fixture = new Fixture(true);
        TestCall call = new TestCall(new JSObject());
        fixture.options.setPluginCall(call);
        fixture.showDialog();
        assertTrue(fixture.dialog.isShowing());
        fixture.dialog.dismiss();
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(call.rejected);
        assertFalse(fixture.dialog.isShowing());
    }

    @Test
    public void dismissDoesNotRejectResolvedOpenWebView() throws Exception {
        Fixture fixture = new Fixture(true);
        TestCall call = new TestCall(new JSObject());
        fixture.options.setPluginCall(call);
        setOpenWebViewResolved(fixture.dialog, true);
        fixture.showDialog();
        fixture.dialog.dismiss();
        ShadowLooper.shadowMainLooper().idle();
        assertNull(call.rejected);
    }

    @Test
    public void finalizeFailedOpenWebViewRejectsReleasesAndDismisses() throws Exception {
        Fixture fixture = new Fixture(true);
        TestCall call = new TestCall(new JSObject());
        fixture.options.setPluginCall(call);
        AtomicBoolean released = new AtomicBoolean(false);
        fixture.options.setCallbacks(
            new StubCallbacks() {
                @Override
                public void releaseManagedWebViewRegistration() {
                    released.set(true);
                }
            }
        );
        fixture.showDialog();
        Method finalizeFailed = WebViewDialog.class.getDeclaredMethod("finalizeFailedOpenWebView", String.class);
        finalizeFailed.setAccessible(true);
        finalizeFailed.invoke(fixture.dialog, "Refused non-exported intent URL with no fallback");
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(call.rejected);
        assertTrue(released.get());
        assertFalse(fixture.dialog.isShowing());
    }

    @Test
    public void renderProcessGoneDuringDeferredOpenRetiresRegistration() throws Exception {
        Fixture fixture = new Fixture(true);
        TestPlugin plugin = new TestPlugin();
        fixture.dialog.setInstanceId("wv-render");
        Method register = CapgoInAppBrowserPlugin.class.getDeclaredMethod(
            "registerWebView",
            String.class,
            WebViewDialog.class,
            boolean.class
        );
        register.setAccessible(true);
        register.invoke(plugin, "wv-render", fixture.dialog, true);
        Method buildCallbacks = CapgoInAppBrowserPlugin.class.getDeclaredMethod("buildCallbacks", String.class);
        buildCallbacks.setAccessible(true);
        WebViewCallbacks callbacks = (WebViewCallbacks) buildCallbacks.invoke(plugin, "wv-render");
        TestCall call = new TestCall(new JSObject());
        fixture.options.setPluginCall(call);
        fixture.options.setCallbacks(callbacks);
        fixture.showDialog();
        fixture.installClient();
        assertNotNull(plugin.getDialog("wv-render"));
        fixture.webView.getWebViewClient().onRenderProcessGone(fixture.webView, null);
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(call.rejected);
        assertNull(plugin.getDialog("wv-render"));
    }

    @Test
    public void blockedIntentFallbackFinalizesPendingOpenWebView() throws Exception {
        Fixture fixture = new Fixture(true);
        TestCall call = new TestCall(new JSObject());
        fixture.options.setPluginCall(call);
        fixture.options.setRestrictIntentToBrowsable(true);
        fixture.options.setBlockedHosts(Arrays.asList("blocked.example"));
        AtomicBoolean released = new AtomicBoolean(false);
        fixture.options.setCallbacks(
            new StubCallbacks() {
                @Override
                public void releaseManagedWebViewRegistration() {
                    released.set(true);
                }

                @Override
                public void pageLoadError() {}

                @Override
                public void customSchemeIntercepted(String url, boolean opened) {}
            }
        );
        fixture.showDialog();
        fixture.installClient();
        String intentUrl = buildBlockedFallbackIntentUrl();
        registerNonExportedHostIntentHandler(intentUrl);
        boolean handled = fixture.webView.getWebViewClient().shouldOverrideUrlLoading(fixture.webView, mainFrameRequest(intentUrl));
        assertTrue(handled);
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(call.rejected);
        assertTrue(released.get());
        assertFalse(fixture.dialog.isShowing());
    }

    @Test
    public void pluginUnregistersDialogAfterFinalizeFailedOpenWebView() throws Exception {
        Fixture fixture = new Fixture(true);
        TestPlugin plugin = new TestPlugin();
        fixture.dialog.setInstanceId("wv-intent");
        Method register = CapgoInAppBrowserPlugin.class.getDeclaredMethod(
            "registerWebView",
            String.class,
            WebViewDialog.class,
            boolean.class
        );
        register.setAccessible(true);
        register.invoke(plugin, "wv-intent", fixture.dialog, true);
        Method buildCallbacks = CapgoInAppBrowserPlugin.class.getDeclaredMethod("buildCallbacks", String.class);
        buildCallbacks.setAccessible(true);
        WebViewCallbacks callbacks = (WebViewCallbacks) buildCallbacks.invoke(plugin, "wv-intent");
        TestCall call = new TestCall(new JSObject());
        fixture.options.setPluginCall(call);
        fixture.options.setCallbacks(callbacks);
        fixture.showDialog();
        Method finalizeFailed = WebViewDialog.class.getDeclaredMethod("finalizeFailedOpenWebView", String.class);
        finalizeFailed.setAccessible(true);
        finalizeFailed.invoke(fixture.dialog, "Refused non-exported intent URL with no fallback");
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(call.rejected);
        assertNull(plugin.getDialog("wv-intent"));
    }

    private static String buildBlockedFallbackIntentUrl() {
        String hostPackage = RuntimeEnvironment.getApplication().getPackageName();
        return (
            "intent:#Intent;S.browser_fallback_url=https://blocked.example/;component=" +
            hostPackage +
            "/.Secret;action=android.intent.action.VIEW;end"
        );
    }

    private static void registerNonExportedHostIntentHandler(String intentUrl) throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Intent browseIntent = BrowsableIntentSupport.parseBrowsableIntent(intentUrl);
        ResolveInfo nonExportedHost = new ResolveInfo();
        ActivityInfo activityInfo = new ActivityInfo();
        activityInfo.packageName = context.getPackageName();
        activityInfo.name = context.getPackageName() + ".Secret";
        activityInfo.exported = false;
        nonExportedHost.activityInfo = activityInfo;
        Object shadow = Class.forName("org.robolectric.Shadows")
            .getMethod("shadowOf", android.content.pm.PackageManager.class)
            .invoke(null, context.getPackageManager());
        shadow
            .getClass()
            .getMethod("addResolveInfoForIntent", Intent.class, ResolveInfo.class)
            .invoke(shadow, browseIntent, nonExportedHost);
    }

    private static WebResourceRequest mainFrameRequest(String url) {
        return new WebResourceRequest() {
            @Override
            public Uri getUrl() {
                return Uri.parse(url);
            }

            @Override
            public boolean isForMainFrame() {
                return true;
            }

            @Override
            public boolean isRedirect() {
                return false;
            }

            @Override
            public boolean hasGesture() {
                return false;
            }

            @Override
            public String getMethod() {
                return "GET";
            }

            @Override
            public java.util.Map<String, String> getRequestHeaders() {
                return Collections.emptyMap();
            }
        };
    }

    private static void setOpenWebViewResolved(WebViewDialog dialog, boolean resolved) throws Exception {
        Field field = WebViewDialog.class.getDeclaredField("openWebViewResolved");
        field.setAccessible(true);
        field.setBoolean(dialog, resolved);
    }

    private static class Fixture {

        final Options options;
        final WebViewDialog dialog;
        final TrackingWebView webView;
        final ComponentActivity activity;

        Fixture(boolean presentAfterPageLoad) {
            activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
            options = new Options();
            options.setUrl("https://start.example/");
            options.setPresentAfterPageLoad(presentAfterPageLoad);
            options.setCallbacks(new StubCallbacks());
            dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, noopPermissionHandler(), null);
            dialog.activity = activity;
            dialog.bindToHostActivity();
            webView = new TrackingWebView(activity);
            try {
                Field viewField = WebViewDialog.class.getDeclaredField("_webView");
                viewField.setAccessible(true);
                viewField.set(dialog, webView);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        void installClient() throws Exception {
            Method client = WebViewDialog.class.getDeclaredMethod("setWebViewClient");
            client.setAccessible(true);
            client.invoke(dialog);
        }

        void showDialog() {
            CoordinatorLayout coordinatorLayout = new CoordinatorLayout(activity);
            coordinatorLayout.setId(R.id.coordinator_layout);
            dialog.setContentView(coordinatorLayout);
            dialog.show();
        }
    }

    private static class TrackingWebView extends WebView {

        TrackingWebView(Context context) {
            super(context);
        }
    }

    private static WebViewDialog.PermissionHandler noopPermissionHandler() {
        return new WebViewDialog.PermissionHandler() {
            @Override
            public void handleCameraPermissionRequest(android.webkit.PermissionRequest request) {}

            @Override
            public void handleMicrophonePermissionRequest(android.webkit.PermissionRequest request) {}

            @Override
            public void clearPendingPermissionRequest(android.webkit.PermissionRequest request) {}

            @Override
            public boolean createManagedPopupWindow(
                WebViewDialog parentDialog,
                android.os.Message resultMsg,
                boolean isUserGesture,
                String popupUrl
            ) {
                return false;
            }
        };
    }

    private static class StubCallbacks implements WebViewCallbacks {

        @Override
        public void urlChangeEvent(String url) {}

        @Override
        public void closeEvent(String url) {}

        @Override
        public void hideEvent(String url, JSObject screenshot) {}

        @Override
        public void pageLoaded() {}

        @Override
        public void pageLoadStart() {}

        @Override
        public void pageLoadProgress(double progress) {}

        @Override
        public void pageLoadError() {}

        @Override
        public void customSchemeIntercepted(String url, boolean opened) {}

        @Override
        public void deepLinkPrevented(String url) {}

        @Override
        public void javascriptCallback(String message) {}

        @Override
        public void consoleMessage(String level, String message, String source, Integer line, Integer column) {}

        @Override
        public void buttonNearDoneClicked() {}

        @Override
        public void confirmBtnClicked(String url) {}

        @Override
        public void screenshotTaken(JSObject screenshot) {}

        @Override
        public void downloadStarted(String downloadId, String sourceUrl) {}

        @Override
        public void downloadProgress(String downloadId, long bytesReceived, long bytesExpected, String fileName) {}

        @Override
        public void downloadCancelled(String downloadId, String sourceUrl) {}

        @Override
        public void downloadCompleted(
            String downloadId,
            String sourceUrl,
            String fileName,
            String mimeType,
            String path,
            String localUrl,
            String handledBy
        ) {}

        @Override
        public void downloadFailed(String downloadId, String sourceUrl, String fileName, String mimeType, String error) {}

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
            String webviewId
        ) {}
    }

    private static class TestCall extends PluginCall {

        String rejected;

        TestCall(JSObject data) {
            super(null, "InAppBrowser", "openWebView", "test", data);
        }

        @Override
        public void reject(String message) {
            rejected = message;
        }
    }

    private static class TestPlugin extends CapgoInAppBrowserPlugin {

        WebViewDialog getDialog(String id) {
            try {
                Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("webViewDialogs");
                field.setAccessible(true);
                @SuppressWarnings("unchecked")
                java.util.Map<String, WebViewDialog> dialogs = (java.util.Map<String, WebViewDialog>) field.get(this);
                return dialogs.get(id);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }
}
