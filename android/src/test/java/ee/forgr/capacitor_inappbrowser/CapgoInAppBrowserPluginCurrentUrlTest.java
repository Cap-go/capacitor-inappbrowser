package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.widget.FrameLayout;
import androidx.appcompat.app.AppCompatActivity;
import com.getcapacitor.Bridge;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginConfig;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CapgoInAppBrowserPluginCurrentUrlTest {

    private static final long THREAD_LIMIT_SECONDS = 10;

    @Test
    public void currentUrlFollowsActiveWebViewAfterShowAndNonActiveRemoval() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog dialogB = dialogWithTrackedUrl(activity, "https://b.example/page");
        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "https://a.example/initial");

        register(plugin, "B", dialogB, true);
        setCurrentUrl(plugin, "https://b.example/page");

        register(plugin, "A", dialogA, true);
        setCurrentUrl(plugin, "https://a.example/initial");

        show(plugin, "B");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));

        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));
    }

    @Test
    public void unregisterActiveWebViewFallsBackToReplacementInitialOptionsUrlWhenWebViewUrlIsEmpty() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog dialogB = dialogWithTrackedUrl(activity, "https://b.example/initial", null);
        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "https://a.example/page", "https://a.example/page");

        register(plugin, "B", dialogB, true);
        register(plugin, "A", dialogA, true);
        setCurrentUrl(plugin, "https://a.example/page");

        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/initial", currentUrl(plugin));
    }

    @Test
    public void unregisterActiveWebViewClearsStaleUrlWhenReplacementHasEmptyWebViewAndOptionsUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog dialogB = dialogWithTrackedUrl(activity, "", null);
        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "https://a.example/page", "https://a.example/page");

        register(plugin, "B", dialogB, true);
        register(plugin, "A", dialogA, true);
        setCurrentUrl(plugin, "https://a.example/page");

        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));
    }

    @Test
    public void showSwitchingToWebViewWithEmptyUrlFallsBackToInitialOptionsUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog dialogB = dialogWithTrackedUrl(activity, "https://b.example/initial", null);
        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "https://a.example/page", "https://a.example/page");

        register(plugin, "B", dialogB, true);
        register(plugin, "A", dialogA, true);
        setCurrentUrl(plugin, "https://a.example/page");

        show(plugin, "B");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/initial", currentUrl(plugin));
    }

    @Test
    public void sameDialogEmptyWebViewUrlPreservesInitialCurrentUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "", null);
        WebViewDialog dialogC = dialogWithTrackedUrl(activity, "https://c.example/other", "https://c.example/other");

        register(plugin, "A", dialogA, true);
        setCurrentUrl(plugin, "https://a.example/initial");

        show(plugin, "A");
        assertEquals("A", activeWebViewId(plugin));
        assertEquals("https://a.example/initial", currentUrl(plugin));

        register(plugin, "C", dialogC, false);
        unregister(plugin, "C");
        assertEquals("A", activeWebViewId(plugin));
        assertEquals("https://a.example/initial", currentUrl(plugin));

        WebViewDialog dialogD = dialogWithTrackedUrl(activity, "https://d.example/initial", null);
        WebViewDialog dialogE = dialogWithTrackedUrl(activity, "https://e.example/other", "https://e.example/other");

        register(plugin, "D", dialogD, true);
        setCurrentUrl(plugin, "https://d.example/updated");

        show(plugin, "D");
        assertEquals("D", activeWebViewId(plugin));
        assertEquals("https://d.example/updated", currentUrl(plugin));

        register(plugin, "E", dialogE, false);
        unregister(plugin, "E");
        assertEquals("D", activeWebViewId(plugin));
        assertEquals("https://d.example/updated", currentUrl(plugin));
    }

    @Test
    public void registerActiveWebViewSyncsCurrentUrlAfterInterleavedActiveRemoval() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog dialogB = dialogWithTrackedUrl(activity, "https://b.example/initial", null);
        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "https://a.example/page", "https://a.example/page");
        WebViewDialog dialogC = dialogWithTrackedUrl(activity, "https://c.example/new", null);

        register(plugin, "B", dialogB, true);
        register(plugin, "A", dialogA, true);

        setCurrentUrl(plugin, "https://c.example/new");

        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/initial", currentUrl(plugin));

        register(plugin, "C", dialogC, true);
        assertEquals("C", activeWebViewId(plugin));
        assertEquals("https://c.example/new", currentUrl(plugin));
    }

    @Test
    public void activePopupWithoutReportedUrlKeepsParentUrlForClearCookies() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";

        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/initial", parentUrl);
        register(plugin, "parent", parent, true);
        setCurrentUrl(plugin, parentUrl);

        // createManagedPopupWindow() registers the popup before presentWebView() creates its WebView.
        WebViewDialog popup = popupWithoutWebView(activity, parent);
        assertEquals("about:blank", popup.getOptions().getUrl());
        assertNull(popup.getManagedWebView());
        register(plugin, "popup", popup, true);

        assertEquals("popup", activeWebViewId(plugin));
        assertEquals(parentUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(parentUrl, "session=secret");
        TestCall call = new TestCall(new JSObject());
        plugin.clearCookies(call);
        ShadowLooper.shadowMainLooper().idle();

        assertNull(call.rejection);
        assertTrue(call.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(parentUrl));
    }

    @Test
    public void unregisterActiveWebViewClearsStaleUrlWhenReplacementIsPopupWithoutReportedUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "https://a.example/page");
        WebViewDialog popup = popupWithoutWebView(activity, dialogA, "A");
        popup.getOptions().setUrl("About:Blank");

        register(plugin, "popup", popup, true);
        register(plugin, "A", dialogA, true);
        setCurrentUrl(plugin, "https://a.example/page");
        assertEquals("https://a.example/page", currentUrl(plugin));

        unregister(plugin, "A");
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));
    }

    @Test
    public void unregisterInactiveParentClearsItsUrlWhileActivePopupHasNoReportedUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";

        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/initial", parentUrl);
        register(plugin, "parent", parent, true);
        register(plugin, "other", dialogWithTrackedUrl(activity, "https://other.example/page"), false);
        register(plugin, "popup", popupWithoutWebView(activity, parent), true);

        // Removing a WebView that did not supply currentUrl keeps the parent URL.
        unregister(plugin, "other");
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals(parentUrl, currentUrl(plugin));

        unregister(plugin, "parent");
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));

        CookieManager.getInstance().setCookie(parentUrl, "session=secret");
        TestCall call = new TestCall(new JSObject());
        plugin.clearCookies(call);
        ShadowLooper.shadowMainLooper().idle();

        assertEquals("Invalid URL", call.rejection);
        assertEquals("session=secret", CookieManager.getInstance().getCookie(parentUrl));
    }

    @Test
    public void unregisterNestedPopupKeepsUrlOfStillRegisteredParent() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        register(plugin, "popup", popupWithoutWebView(activity, parent), true);
        register(plugin, "nested", popupWithoutWebView(activity, parent), true);

        unregister(plugin, "nested");
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals("https://parent.example/page", currentUrl(plugin));

        unregister(plugin, "parent");
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));
    }

    @Test
    public void unregisterDoesNotOverwriteUrlPublishedByAnotherThread() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String openedUrl = "https://opened.example/page";
        AtomicReference<Throwable> writerError = new AtomicReference<>();
        // Same update as open(), which runs on the plugin thread.
        Thread writer = new Thread(() -> {
            try {
                publishCurrentUrl(plugin, openedUrl, null);
            } catch (Throwable error) {
                writerError.set(error);
            }
        });

        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        AtomicBoolean interleave = new AtomicBoolean(false);
        WebViewDialog popup = new WebViewDialog(
            activity,
            android.R.style.Theme_NoTitleBar,
            parent.getOptions().copyForPopup(),
            null,
            null
        ) {
            @Override
            public String getUrl() {
                // unregisterWebView() has checked the URL source here, but has not updated the URL yet.
                if (interleave.compareAndSet(true, false)) {
                    writer.setDaemon(true);
                    writer.start();
                    awaitBlockedOrTerminated(writer);
                }
                return "";
            }
        };
        popup.activity = activity;
        register(plugin, "parent", parent, true);
        register(plugin, "popup", popup, true);

        interleave.set(true);
        unregister(plugin, "parent");
        joinWithinLimit(writer);

        assertNull(writerError.get());
        assertEquals(openedUrl, currentUrl(plugin));
        assertNull(currentUrlWebViewId(plugin));
    }

    @Test
    public void unregisterReadsUrlSourceUnderTheSameLockAsTheUpdate() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String openedUrl = "https://opened.example/page";

        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        register(plugin, "popup", popupWithoutWebView(activity, parent), true);

        AtomicReference<Throwable> unregisterError = new AtomicReference<>();
        Thread remover = new Thread(() -> {
            try {
                unregister(plugin, "parent");
            } catch (Throwable error) {
                unregisterError.set(error);
            }
        });

        Field lockField = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrlLock");
        lockField.setAccessible(true);
        synchronized (lockField.get(plugin)) {
            remover.setDaemon(true);
            remover.start();
            // Once the remover is blocked on the lock, it must not have read the URL source yet.
            awaitBlockedOrTerminated(remover);
            publishCurrentUrl(plugin, openedUrl, null);
        }
        joinWithinLimit(remover);

        assertNull(unregisterError.get());
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals(openedUrl, currentUrl(plugin));
        assertNull(currentUrlWebViewId(plugin));
    }

    @Test
    public void unregisterActiveWebViewKeepsUrlPublishedByCustomTabWhenReplacementHasNoReportedUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String customTabUrl = "https://custom-tab.example/page";
        String replacementUrl = "https://replacement.example/initial";

        register(plugin, "B", dialogWithTrackedUrl(activity, replacementUrl, null), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        // Same update as open(), which launches a Custom Tab instead of a managed WebView.
        publishCurrentUrl(plugin, customTabUrl, null);

        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(customTabUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(customTabUrl, "session=tab");
        CookieManager.getInstance().setCookie(replacementUrl, "session=replacement");
        TestCall call = new TestCall(new JSObject());
        plugin.clearCookies(call);
        ShadowLooper.shadowMainLooper().idle();

        assertNull(call.rejection);
        assertTrue(call.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(customTabUrl));
        assertEquals("session=replacement", CookieManager.getInstance().getCookie(replacementUrl));
    }

    @Test
    public void unregisterUnrelatedWebViewKeepsUrlPublishedByCustomTabWhenActiveHasLiveUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String customTabUrl = "https://custom-tab.example/page";
        String activeUrl = "https://a.example/page";

        register(plugin, "C", dialogWithTrackedUrl(activity, "https://c.example/page"), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, activeUrl), true);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), false);
        publishCurrentUrl(plugin, customTabUrl, null);

        unregister(plugin, "B");
        assertEquals("A", activeWebViewId(plugin));
        assertEquals(customTabUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(customTabUrl, "session=tab");
        CookieManager.getInstance().setCookie(activeUrl, "session=active");
        TestCall call = new TestCall(new JSObject());
        plugin.clearCookies(call);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(call.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(customTabUrl));
        assertEquals("session=active", CookieManager.getInstance().getCookie(activeUrl));

        // Removing the active WebView hands over to the live URL of its replacement.
        unregister(plugin, "A");
        assertEquals("C", activeWebViewId(plugin));
        assertEquals("https://c.example/page", currentUrl(plugin));
    }

    @Test
    public void unregisterActivePopupFollowsLiveUrlOfNewActiveWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        register(plugin, "D", dialogWithTrackedUrl(activity, "https://d.example/page"), false);
        register(plugin, "popup", popupWithoutWebView(activity, parent), true);
        assertEquals("https://parent.example/page", currentUrl(plugin));

        unregister(plugin, "popup");
        assertEquals("D", activeWebViewId(plugin));
        assertEquals("https://d.example/page", currentUrl(plugin));
    }

    @Test
    public void queuedOpenWebViewRegistrationKeepsNewerCustomTabUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String customTabUrl = "https://custom-tab.example/page";

        // openWebView() publishes its URL, then open() publishes a newer one before the queued registration runs.
        publishCurrentUrl(plugin, "https://queued.example/initial", "queued");
        publishCurrentUrl(plugin, customTabUrl, null);
        register(plugin, "queued", dialogWithTrackedUrl(activity, "https://queued.example/initial", null), true);

        assertEquals("queued", activeWebViewId(plugin));
        assertEquals(customTabUrl, currentUrl(plugin));
    }

    @Test
    public void queuedOpenWebViewRegistrationReplacesNewerUrlOfPreviousWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        publishCurrentUrl(plugin, "https://queued.example/initial", "queued");
        // The active WebView publishes a newer URL before the queued registration replaces it.
        publishCurrentUrl(plugin, "https://a.example/newer", "A");
        register(plugin, "queued", dialogWithTrackedUrl(activity, "https://queued.example/initial", null), true);

        assertEquals("queued", activeWebViewId(plugin));
        assertEquals("https://queued.example/initial", currentUrl(plugin));
    }

    @Test
    public void unregisterKeepsUrlOfQueuedOpenWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String queuedUrl = "https://queued.example/initial";

        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        publishCurrentUrl(plugin, queuedUrl, "queued");

        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(queuedUrl, currentUrl(plugin));

        register(plugin, "queued", dialogWithTrackedUrl(activity, queuedUrl, null), true);
        assertEquals("queued", activeWebViewId(plugin));
        assertEquals(queuedUrl, currentUrl(plugin));
    }

    @Test
    public void showWithoutReportedUrlKeepsUrlPublishedByCustomTab() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String customTabUrl = "https://custom-tab.example/page";

        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/initial", null), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        publishCurrentUrl(plugin, customTabUrl, null);

        show(plugin, "B");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(customTabUrl, currentUrl(plugin));
    }

    @Test
    public void sendToBackWithoutReportedUrlKeepsUrlPublishedByCustomTab() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String customTabUrl = "https://custom-tab.example/page";

        register(plugin, "B", layerDialog(activity, "https://b.example/initial", null), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        publishCurrentUrl(plugin, customTabUrl, null);

        TestCall call = callWithId("B");
        plugin.sendToBack(call);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(call.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(customTabUrl, currentUrl(plugin));
    }

    @Test
    public void bringToFrontWithoutReportedUrlKeepsUrlPublishedByCustomTab() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String customTabUrl = "https://custom-tab.example/page";

        register(plugin, "B", layerDialog(activity, "https://b.example/initial", null), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        publishCurrentUrl(plugin, customTabUrl, null);

        TestCall call = callWithId("B");
        plugin.bringToFront(call);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(call.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(customTabUrl, currentUrl(plugin));
    }

    @Test
    public void rejectedOpenWebViewDoesNotPublishItsUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String survivorUrl = "https://survivor.example/page";
        register(plugin, "B", dialogWithTrackedUrl(activity, survivorUrl), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        JSObject data = new JSObject();
        data.put("url", "https://rejected.example/page");
        data.put("closeAction", "invalid");
        TestCall call = new TestCall(data);
        plugin.openWebView(call);
        assertEquals("closeAction must be 'close' or 'hide'", call.rejection);

        // The rejected WebView never registers, so its URL must not outlive the active WebView.
        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(survivorUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(survivorUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(survivorUrl));
    }

    @Test
    public void openWebViewRejectedByLastValidationDoesNotPublishItsUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        JSObject data = new JSObject();
        data.put("url", "https://rejected.example/page");
        data.put("fullscreen", true);
        data.put("toBack", true);
        TestCall call = new TestCall(data);
        plugin.openWebView(call);

        assertEquals("Fullscreen requires a full-size front WebView", call.rejection);
        assertEquals("https://a.example/page", currentUrl(plugin));
    }

    @Test
    public void openDoesNotPublishItsUrlWhenBothLaunchesFail() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String activeUrl = "https://a.example/page";
        LaunchContext launchContext = new LaunchContext(activity, 2);
        plugin.context = launchContext;
        register(plugin, "A", dialogWithTrackedUrl(activity, activeUrl), true);

        TestCall call = callWithUrl("https://failed.example/page");
        plugin.open(call);
        assertEquals("No browser found to open URL: https://failed.example/page", call.rejection);
        assertEquals(2, launchContext.launches);
        assertEquals(activeUrl, currentUrl(plugin));
        assertEquals("A", currentUrlWebViewId(plugin));

        CookieManager.getInstance().setCookie(activeUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(activeUrl));
    }

    @Test
    public void openPublishesItsUrlWhenEitherLaunchSucceeds() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        for (int failures = 0; failures < 2; failures++) {
            String url = "https://opened" + failures + ".example/page";
            LaunchContext launchContext = new LaunchContext(activity, failures);
            plugin.context = launchContext;
            TestCall call = callWithUrl(url);
            plugin.open(call);

            assertTrue(call.resolved);
            assertEquals(failures + 1, launchContext.launches);
            assertEquals(url, currentUrl(plugin));
            assertNull(currentUrlWebViewId(plugin));
        }
    }

    @Test
    public void openWebViewPublishesBeforeItsQueuedRegistrationAndKeepsNewerCustomTabUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        plugin.context = new LaunchContext(activity, 0);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        // Call from another thread, like the plugin thread, so the registration stays queued on the paused main looper.
        TestCall openWebView = callWithUrl("https://queued.example/initial");
        AtomicReference<Throwable> openError = new AtomicReference<>();
        Thread pluginThread = new Thread(() -> {
            try {
                plugin.openWebView(openWebView);
            } catch (Throwable error) {
                openError.set(error);
            }
        });
        pluginThread.setDaemon(true);
        pluginThread.start();
        joinWithinLimit(pluginThread);
        assertNull(openError.get());
        assertNull(openWebView.rejection);
        assertEquals("A", activeWebViewId(plugin));
        assertEquals("https://queued.example/initial", currentUrl(plugin));
        String queuedId = currentUrlWebViewId(plugin);

        TestCall open = callWithUrl("https://custom-tab.example/page");
        plugin.open(open);
        assertTrue(open.resolved);

        // Stands in for the queued registration, which needs a Capacitor bridge to create its dialog.
        register(plugin, queuedId, dialogWithTrackedUrl(activity, "https://queued.example/initial", null), true);
        assertEquals(queuedId, activeWebViewId(plugin));
        assertEquals("https://custom-tab.example/page", currentUrl(plugin));
    }

    @Test
    public void activationReadsUrlSourceUnderTheSameLockAsTheUpdate() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String openedUrl = "https://opened.example/page";

        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        WebViewDialog dialogB = dialogWithTrackedUrl(activity, "https://b.example/initial", null);

        AtomicReference<Throwable> activationError = new AtomicReference<>();
        Thread activator = new Thread(() -> {
            try {
                register(plugin, "B", dialogB, true);
            } catch (Throwable error) {
                activationError.set(error);
            }
        });

        Field lockField = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrlLock");
        lockField.setAccessible(true);
        synchronized (lockField.get(plugin)) {
            activator.setDaemon(true);
            activator.start();
            // Once the activation is blocked on the lock, it must not have decided to replace the URL yet.
            awaitBlockedOrTerminated(activator);
            publishCurrentUrl(plugin, openedUrl, null);
        }
        joinWithinLimit(activator);

        assertNull(activationError.get());
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(openedUrl, currentUrl(plugin));
        assertNull(currentUrlWebViewId(plugin));
    }

    @Test
    public void closeUnrelatedWebViewKeepsActiveUrlAfterBackgroundSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String activeUrl = "https://active.example/page";
        register(plugin, "background", dialogWithTrackedUrl(activity, "https://background.example/page"), false);
        register(plugin, "active", dialogWithTrackedUrl(activity, activeUrl), true);
        register(plugin, "unrelated", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), false);

        TestCall setUrl = setUrlCall("background", "https://background.example/newer");
        plugin.setUrl(setUrl);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(setUrl.resolved);
        assertEquals("https://background.example/newer", requestedUrl(plugin, "background"));
        assertEquals(activeUrl, currentUrl(plugin));

        close(plugin, "unrelated");
        assertEquals("active", activeWebViewId(plugin));
        assertEquals(activeUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(activeUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(activeUrl));
    }

    @Test
    public void lateSetUrlOfClosedWebViewDoesNotSurviveActiveClose() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String survivorUrl = "https://survivor.example/page";
        register(plugin, "survivor", dialogWithTrackedUrl(activity, survivorUrl), true);
        register(plugin, "closed", dialogWithTrackedUrl(activity, "https://closed.example/page"), false);
        register(plugin, "active", dialogWithTrackedUrl(activity, "https://active.example/page"), true);

        // setUrl() reads the bridge after selecting its dialog and before publishing the URL.
        plugin.onNextGetBridge = () -> close(plugin, "closed");
        TestCall setUrl = setUrlCall("closed", "https://late.example/page");
        plugin.setUrl(setUrl);
        ShadowLooper.shadowMainLooper().idle();
        assertNull(plugin.onNextGetBridge);
        assertNull(plugin.getDialog("closed"));
        assertTrue(setUrl.resolved);

        close(plugin, "active");
        assertEquals("survivor", activeWebViewId(plugin));
        assertEquals(survivorUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(survivorUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(survivorUrl));
    }

    @Test
    public void setUrlChecksRegistrationUnderTheSameLockAsTheUpdate() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String activeUrl = "https://active.example/page";
        register(plugin, "active", dialogWithTrackedUrl(activity, activeUrl), true);
        register(plugin, "closed", dialogWithTrackedUrl(activity, "https://closed.example/page"), false);

        AtomicReference<Throwable> setUrlError = new AtomicReference<>();
        Thread pluginThread = new Thread(() -> {
            try {
                plugin.setUrl(setUrlCall("closed", "https://late.example/page"));
            } catch (Throwable error) {
                setUrlError.set(error);
            }
        });

        Field lockField = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrlLock");
        lockField.setAccessible(true);
        synchronized (lockField.get(plugin)) {
            pluginThread.setDaemon(true);
            pluginThread.start();
            // Once setUrl() is blocked on the lock, it must not have checked the registration yet.
            awaitBlockedOrTerminated(pluginThread);
            unregister(plugin, "closed");
        }
        joinWithinLimit(pluginThread);

        assertNull(setUrlError.get());
        assertEquals(activeUrl, currentUrl(plugin));
        assertEquals("active", currentUrlWebViewId(plugin));
    }

    @Test
    public void setUrlPublishesWhileAnotherWebViewIsBeingRegistered() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String requestedUrl = "https://target.example/requested";
        PausingRegistry registry = new PausingRegistry("new");
        Field registryField = CapgoInAppBrowserPlugin.class.getDeclaredField("webViewDialogs");
        registryField.setAccessible(true);
        registryField.set(plugin, registry);
        register(plugin, "target", dialogWithTrackedUrl(activity, "https://target.example/page"), true);
        register(plugin, "active", dialogWithTrackedUrl(activity, "https://active.example/page"), true);
        WebViewDialog newDialog = dialogWithTrackedUrl(activity, "https://new.example/page");

        AtomicReference<Throwable> threadError = new AtomicReference<>();
        Thread registration = new Thread(() -> {
            try {
                register(plugin, "new", newDialog, false);
            } catch (Throwable error) {
                threadError.set(error);
            }
        });
        registration.setDaemon(true);
        // setUrl() asks for the bridge after it resolved its target, but before it checks the registration.
        plugin.onNextGetBridge = () -> {
            registration.start();
            awaitWithinLimit(registry.resizing);
        };
        TestCall setUrl = setUrlCall("target", requestedUrl);
        Thread pluginThread = new Thread(() -> {
            try {
                plugin.setUrl(setUrl);
            } catch (Throwable error) {
                threadError.set(error);
            }
        });
        pluginThread.setDaemon(true);
        pluginThread.start();
        // The registration stays in the middle of its map change until setUrl() waits for it or is done without it.
        awaitWithinLimit(registry.resizing);
        awaitBlockedOrTerminated(pluginThread);
        registry.finishResize.countDown();
        joinWithinLimit(pluginThread);
        joinWithinLimit(registration);

        assertNull(threadError.get());
        assertEquals(newDialog, plugin.getDialog("new"));
        assertEquals("active", activeWebViewId(plugin));
        assertEquals(requestedUrl, requestedUrl(plugin, "target"));

        ShadowLooper.shadowMainLooper().idle();
        assertTrue(setUrl.resolved);
        // The request belongs to a WebView that is not active, so it only becomes the target with its WebView.
        assertClearCookiesClearsOnly(plugin, "https://active.example/page", requestedUrl);
        ((UrlTrackingWebView) plugin.getDialog("target").getManagedWebView()).trackedUrl = requestedUrl;
        show(plugin, "target");
        CookieManager.getInstance().setCookie(requestedUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertNull(clear.rejection);
        assertEquals("session=del", CookieManager.getInstance().getCookie(requestedUrl));
    }

    @Test
    public void setUrlFindsItsWebViewWhileAnotherIsBeingRegistered() throws Exception {
        assertCallSucceedsDuringRegistryChange(false, setUrlCall("target", "https://target.example/requested"), TestPlugin::setUrl);
    }

    @Test
    public void setUrlFindsItsWebViewWhileAnotherIsBeingRemoved() throws Exception {
        assertCallSucceedsDuringRegistryChange(true, setUrlCall("target", "https://target.example/requested"), TestPlugin::setUrl);
    }

    @Test
    public void clearCookiesFindsItsWebViewWhileAnotherIsBeingRegistered() throws Exception {
        assertCallSucceedsDuringRegistryChange(false, setUrlCall("target", "https://target.example/page"), TestPlugin::clearCookies);
    }

    @Test
    public void clearCookiesOfAllWebViewsFindsThemWhileAnotherIsBeingRegistered() throws Exception {
        assertCallSucceedsDuringRegistryChange(false, callWithUrl("https://target.example/page"), TestPlugin::clearCookies);
    }

    @Test
    public void handleProxyRequestFindsItsWebViewWhileAnotherIsBeingRegistered() throws Exception {
        JSObject data = new JSObject();
        data.put("webviewId", "target");
        data.put("requestId", "request");
        data.put("decision", new JSObject());
        assertCallSucceedsDuringRegistryChange(false, new TestCall(data), TestPlugin::handleProxyRequest);
    }

    @Test
    public void closeUnrelatedWebViewRestoresLiveUrlWhenActiveSetUrlDidNotNavigate() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String liveUrl = "https://active.example/page";
        register(plugin, "active", dialogWithTrackedUrl(activity, liveUrl), true);
        register(plugin, "unrelated", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), false);

        // The live URL never changes, like a navigation to a blocked host.
        TestCall setUrl = setUrlCall("active", "https://blocked.example/page");
        plugin.setUrl(setUrl);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(setUrl.resolved);
        assertEquals("https://blocked.example/page", currentUrl(plugin));

        close(plugin, "unrelated");
        assertEquals("active", activeWebViewId(plugin));
        assertEquals(liveUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(liveUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNull(clear.rejection);
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(liveUrl));
    }

    @Test
    public void closeActiveWebViewAfterCustomTabFollowsLiveUrlOfReplacement() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String replacementUrl = "https://replacement.example/page";
        plugin.context = new LaunchContext(activity, 0);
        register(plugin, "replacement", dialogWithTrackedUrl(activity, replacementUrl), true);
        register(plugin, "active", dialogWithTrackedUrl(activity, "https://active.example/page"), true);

        TestCall open = callWithUrl("https://custom-tab.example/page");
        plugin.open(open);
        assertTrue(open.resolved);
        assertEquals("https://custom-tab.example/page", currentUrl(plugin));

        close(plugin, "active");
        assertEquals("replacement", activeWebViewId(plugin));
        assertEquals(replacementUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(replacementUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNull(clear.rejection);
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(replacementUrl));
    }

    @Test
    public void queuedShowKeepsNewerSetUrlOfActivatedWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String newerUrl = "https://b.example/newer";
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/initial", null), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        // Both calls run on the plugin thread before the main looper runs either of their queued updates.
        TestCall activate = callWithId("B");
        TestCall setUrl = setUrlCall("B", newerUrl);
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(setUrl);
        });
        assertEquals("A", activeWebViewId(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertTrue(setUrl.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(newerUrl, currentUrl(plugin));
    }

    @Test
    public void queuedSendToBackKeepsNewerSetUrlOfActivatedWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String newerUrl = "https://b.example/newer";
        register(plugin, "B", layerDialog(activity, "https://b.example/initial", null), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        // Both calls run on the plugin thread before the main looper runs either of their queued updates.
        TestCall activate = callWithId("B");
        TestCall setUrl = setUrlCall("B", newerUrl);
        runOnPluginThread(() -> {
            plugin.sendToBack(activate);
            plugin.setUrl(setUrl);
        });
        assertEquals("A", activeWebViewId(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertTrue(setUrl.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(newerUrl, currentUrl(plugin));
    }

    @Test
    public void queuedBringToFrontKeepsNewerSetUrlOfActivatedWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String newerUrl = "https://b.example/newer";
        register(plugin, "B", layerDialog(activity, "https://b.example/initial", null), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        // Both calls run on the plugin thread before the main looper runs either of their queued updates.
        TestCall activate = callWithId("B");
        TestCall setUrl = setUrlCall("B", newerUrl);
        runOnPluginThread(() -> {
            plugin.bringToFront(activate);
            plugin.setUrl(setUrl);
        });
        assertEquals("A", activeWebViewId(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertTrue(setUrl.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(newerUrl, currentUrl(plugin));
    }

    @Test
    public void showAfterSetUrlKeepsPendingUrlOfActivatedWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/initial", null), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        plugin.setUrl(setUrlCall("B", "https://b.example/newer"));
        show(plugin, "B");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/newer", currentUrl(plugin));
    }

    @Test
    public void queuedShowTargetsActivatedWebViewAndKeepsNewerSetUrlOfOtherOne() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(setUrlCall("A", "https://a.example/newer"));
        });
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));
        assertEquals("https://a.example/newer", requestedUrl(plugin, "A"));
    }

    @Test
    public void queuedShowSyncsUrlWhenNewerSetUrlWebViewWasRemoved() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), false);
        register(plugin, "C", dialogWithTrackedUrl(activity, "https://c.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(setUrlCall("C", "https://c.example/newer"));
        });
        assertEquals("https://c.example/newer", requestedUrl(plugin, "C"));
        unregister(plugin, "C");
        assertNull(requestedUrl(plugin, "C"));
        assertEquals("https://a.example/page", currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));
    }

    @Test
    public void queuedShowReplacesUrlOfNavigationInPreviousWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> plugin.show(activate));
        // A page navigation is not a plugin call, so it does not take precedence over the queued show().
        Method buildCallbacks = CapgoInAppBrowserPlugin.class.getDeclaredMethod("buildCallbacks", String.class);
        buildCallbacks.setAccessible(true);
        ((WebViewCallbacks) buildCallbacks.invoke(plugin, "A")).urlChangeEvent("https://a.example/navigated");
        assertEquals("https://a.example/navigated", currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));
    }

    @Test
    public void blankSetUrlKeepsClearCookiesTargetAfterUnrelatedClose() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String activeUrl = "https://a.example/initial";
        register(plugin, "A", dialogWithTrackedUrl(activity, activeUrl, null), true);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), false);

        TestCall setUrl = setUrlCall("A", "   ");
        plugin.setUrl(setUrl);
        close(plugin, "B");
        assertEquals("A", activeWebViewId(plugin));
        assertEquals(activeUrl, currentUrl(plugin));
        assertEquals("Invalid URL", setUrl.rejection);
        assertFalse(setUrl.resolved);

        CookieManager.getInstance().setCookie(activeUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNull(clear.rejection);
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(activeUrl));
    }

    @Test
    public void queuedShowFollowsLiveUrlAfterNavigationReplacedNewerSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(setUrlCall("A", "https://a.example/newer"));
        });
        assertEquals("https://a.example/newer", currentUrl(plugin));
        reportNavigation(plugin, "A", "https://a.example/navigated");
        assertEquals("https://a.example/navigated", currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));
    }

    @Test
    public void queuedSendToBackFollowsLiveUrlAfterNavigationReplacedNewerSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", layerDialog(activity, "https://b.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            plugin.sendToBack(activate);
            plugin.setUrl(setUrlCall("A", "https://a.example/newer"));
        });
        assertEquals("https://a.example/newer", currentUrl(plugin));
        reportNavigation(plugin, "A", "https://a.example/navigated");
        assertEquals("https://a.example/navigated", currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));
    }

    @Test
    public void queuedBringToFrontFollowsLiveUrlAfterNavigationReplacedNewerSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", layerDialog(activity, "https://b.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            plugin.bringToFront(activate);
            plugin.setUrl(setUrlCall("A", "https://a.example/newer"));
        });
        assertEquals("https://a.example/newer", currentUrl(plugin));
        reportNavigation(plugin, "A", "https://a.example/navigated");
        assertEquals("https://a.example/navigated", currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));
    }

    @Test
    public void queuedShowFollowsLiveUrlAfterNewerSetUrlWebViewClosedAndActiveNavigated() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String activatedUrl = "https://b.example/page";
        register(plugin, "B", dialogWithTrackedUrl(activity, activatedUrl), false);
        register(plugin, "C", dialogWithTrackedUrl(activity, "https://c.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(setUrlCall("C", "https://c.example/newer"));
        });
        // On the main thread close() runs at once, while the queued show() still waits for the looper.
        TestCall close = callWithId("C");
        plugin.close(close);
        assertTrue(close.resolved);
        assertNull(plugin.getDialog("C"));
        reportNavigation(plugin, "A", "https://a.example/navigated");
        assertEquals("A", activeWebViewId(plugin));
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(activatedUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(activatedUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(activatedUrl));
    }

    @Test
    public void publicationIsCountedUnderTheSameLockAsTheUpdate() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String openedUrl = "https://opened.example/page";
        plugin.context = new LaunchContext(activity, 0);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/page"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall open = callWithUrl(openedUrl);
        AtomicReference<Throwable> openError = new AtomicReference<>();
        Thread opener = new Thread(() -> {
            try {
                plugin.open(open);
            } catch (Throwable error) {
                openError.set(error);
            }
        });
        opener.setDaemon(true);

        Field lockField = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrlLock");
        lockField.setAccessible(true);
        Object lock = lockField.get(plugin);
        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            synchronized (lock) {
                opener.start();
                // Once open() is blocked on the lock, it must not have counted its publication yet, so show() is older.
                awaitBlockedOrTerminated(opener);
                plugin.show(activate);
            }
        });
        joinWithinLimit(opener);
        assertNull(openError.get());
        assertTrue(open.resolved);
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(openedUrl, currentUrl(plugin));
    }

    @Test
    public void queuedOpenWebViewRegistrationReplacesNavigationOfPreviousWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String queuedUrl = "https://queued.example/initial";
        String navigatedUrl = "https://a.example/navigated";
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall openWebView = callWithUrl(queuedUrl);
        runOnPluginThread(() -> plugin.openWebView(openWebView));
        assertNull(openWebView.rejection);
        assertEquals(queuedUrl, currentUrl(plugin));
        String queuedId = currentUrlWebViewId(plugin);

        reportNavigation(plugin, "A", navigatedUrl);
        assertEquals(navigatedUrl, currentUrl(plugin));

        // Stands in for the queued registration, which needs a Capacitor bridge to create its dialog.
        register(plugin, queuedId, dialogWithTrackedUrl(activity, queuedUrl, null), true);
        assertEquals(queuedId, activeWebViewId(plugin));
        assertEquals(queuedUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(queuedUrl, "session=queued");
        CookieManager.getInstance().setCookie(navigatedUrl, "session=previous");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(queuedUrl));
        assertEquals("session=previous", CookieManager.getInstance().getCookie(navigatedUrl));
    }

    @Test
    public void queuedOpenWebViewRegistrationReplacesNewerRealSetUrlOfPreviousWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall openWebView = callWithUrl("https://queued.example/initial");
        AtomicReference<String> queuedId = new AtomicReference<>();
        runOnPluginThread(() -> {
            plugin.openWebView(openWebView);
            queuedId.set(currentUrlWebViewIdUnchecked(plugin));
            plugin.setUrl(setUrlCall("A", "https://a.example/newer"));
        });
        assertNull(openWebView.rejection);
        register(plugin, queuedId.get(), dialogWithTrackedUrl(activity, "https://queued.example/initial", null), true);

        assertEquals(queuedId.get(), activeWebViewId(plugin));
        assertEquals("https://queued.example/initial", currentUrl(plugin));
        assertEquals("https://a.example/newer", requestedUrl(plugin, "A"));
    }

    @Test
    public void queuedShowKeepsSetUrlOfActivatedWebViewAfterNavigationOfPreviousOne() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/initial", null), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall activate = callWithId("B");
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(setUrlCall("B", "https://b.example/newer"));
        });
        assertEquals("https://a.example/page", currentUrl(plugin));
        reportNavigation(plugin, "A", "https://a.example/navigated");
        assertEquals("https://a.example/navigated", currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();

        // The navigation of A says nothing about the URL requested in B.
        assertTrue(activate.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/newer", currentUrl(plugin));

        reportNavigation(plugin, "B", "https://b.example/newer");
        assertEquals("https://b.example/newer", currentUrl(plugin));
    }

    @Test
    public void closeActiveWebViewSkipsWebViewDismissedAfterRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://b.example/initial", "https://b.example/page");
        register(plugin, "C", dialogWithTrackedUrl(activity, "https://c.example/page"), true);
        register(plugin, "B", crashed, true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        exitRenderer(crashed);
        assertEquals("https://a.example/page", currentUrl(plugin));

        close(plugin, "A");
        assertEquals("https://c.example/page", currentUrl(plugin));
        assertEquals("C", activeWebViewId(plugin));
    }

    @Test
    public void closeActiveWebViewClearsItsUrlWhenOnlyDismissedWebViewRemains() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String crashedUrl = "https://b.example/initial";
        WebViewDialog crashed = dialogWithTrackedUrl(activity, crashedUrl, "https://b.example/page");
        register(plugin, "B", crashed, true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        exitRenderer(crashed);

        close(plugin, "A");
        assertEquals("", currentUrl(plugin));

        CookieManager.getInstance().setCookie(crashedUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertEquals("Invalid URL", clear.rejection);
        assertEquals("session=secret", CookieManager.getInstance().getCookie(crashedUrl));

        // The dismissed WebView stays registered, so close() without an id still releases it.
        TestCall closeRemaining = new TestCall(new JSObject());
        plugin.close(closeRemaining);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(closeRemaining.resolved);
        assertNull(activeWebViewId(plugin));
        assertNull(plugin.getDialog("B"));
    }

    @Test
    public void showOfWebViewDismissedAfterRendererExitKeepsUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://b.example/initial", "https://b.example/page");
        register(plugin, "B", crashed, true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        exitRenderer(crashed);

        show(plugin, "B");
        assertEquals("https://a.example/page", currentUrl(plugin));
    }

    @Test
    public void queuedShowFollowsLiveUrlAfterSetUrlOfDismissedWebView() throws Exception {
        assertQueuedActivationIgnoresSetUrlOfDismissedWebView(TestPlugin::show);
    }

    @Test
    public void queuedSendToBackFollowsLiveUrlAfterSetUrlOfDismissedWebView() throws Exception {
        assertQueuedActivationIgnoresSetUrlOfDismissedWebView(TestPlugin::sendToBack);
    }

    @Test
    public void queuedBringToFrontFollowsLiveUrlAfterSetUrlOfDismissedWebView() throws Exception {
        assertQueuedActivationIgnoresSetUrlOfDismissedWebView(TestPlugin::bringToFront);
    }

    @Test
    public void queuedShowFollowsLiveUrlWhenRendererExitsAfterNewerSetUrl() throws Exception {
        assertQueuedActivationIgnoresSetUrlBeforeRendererExit(TestPlugin::show);
    }

    @Test
    public void queuedSendToBackFollowsLiveUrlWhenRendererExitsAfterNewerSetUrl() throws Exception {
        assertQueuedActivationIgnoresSetUrlBeforeRendererExit(TestPlugin::sendToBack);
    }

    @Test
    public void queuedBringToFrontFollowsLiveUrlWhenRendererExitsAfterNewerSetUrl() throws Exception {
        assertQueuedActivationIgnoresSetUrlBeforeRendererExit(TestPlugin::bringToFront);
    }

    @Test
    public void setUrlOfDismissedWebViewKeepsUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://c.example/page");
        register(plugin, "C", crashed, true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        exitRenderer(crashed);

        plugin.setUrl(setUrlCall("C", "https://c.example/requested"));
        assertEquals("https://a.example/page", currentUrl(plugin));
    }

    @Test
    public void queuedOpenWebViewRegistrationReplacesSetUrlOfWebViewDismissedSince() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String queuedUrl = "https://queued.example/initial";
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://c.example/page");
        register(plugin, "C", crashed, true);

        AtomicReference<String> queuedId = new AtomicReference<>();
        runOnPluginThread(() -> {
            plugin.openWebView(callWithUrl(queuedUrl));
            queuedId.set(currentUrlWebViewIdUnchecked(plugin));
            plugin.setUrl(setUrlCall("C", "https://c.example/requested"));
        });
        assertEquals("https://c.example/requested", currentUrl(plugin));
        exitRenderer(crashed);

        // Stands in for the queued registration, which needs a Capacitor bridge to create its dialog.
        register(plugin, queuedId.get(), dialogWithTrackedUrl(activity, queuedUrl, null), true);
        assertEquals(queuedUrl, currentUrl(plugin));
    }

    @Test
    public void rendererExitBetweenQueuedShowAndSetUrlLoadRestoresLiveUrl() throws Exception {
        assertRendererExitAfterActivationRestoresLiveUrl(TestPlugin::show, true);
    }

    @Test
    public void rendererExitBetweenQueuedSendToBackAndSetUrlLoadRestoresLiveUrl() throws Exception {
        assertRendererExitAfterActivationRestoresLiveUrl(TestPlugin::sendToBack, true);
    }

    @Test
    public void rendererExitBetweenQueuedBringToFrontAndSetUrlLoadRestoresLiveUrl() throws Exception {
        assertRendererExitAfterActivationRestoresLiveUrl(TestPlugin::bringToFront, true);
    }

    @Test
    public void rendererExitAfterSetUrlLoadRestoresLiveUrl() throws Exception {
        assertRendererExitAfterActivationRestoresLiveUrl(TestPlugin::show, false);
    }

    @Test
    public void rendererExitKeepsUrlThatTheExitedWebViewDidNotSupply() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://c.example/page");
        register(plugin, "C", crashed, true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        connectCallbacks(plugin, crashed);
        publishCurrentUrl(plugin, "https://opened.example/page", null);

        exitRenderer(crashed);
        assertEquals("https://opened.example/page", currentUrl(plugin));
    }

    @Test
    public void rendererExitOfParentKeepsItsUrlForActivePopupWithoutUrlUntilParentCloses() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "parent", parent, true);
        connectCallbacks(plugin, parent);
        reportNavigation(plugin, "parent", parentUrl);
        register(plugin, "popup", popupWithoutWebView(activity, parent), true);

        // The popup shares the origin of its opener, and the parent stays registered because no closeEvent was sent.
        exitRenderer(parent);
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals(parentUrl, currentUrl(plugin));
        CookieManager.getInstance().setCookie(parentUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNull(clear.rejection);
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(parentUrl));

        close(plugin, "parent");
        assertEquals("", currentUrl(plugin));
        TestCall clearAfterClose = new TestCall(new JSObject());
        plugin.clearCookies(clearAfterClose);
        assertEquals("Invalid URL", clearAfterClose.rejection);
    }

    @Test
    public void rendererExitOfActiveWebViewKeepsItsUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://a.example/page");
        register(plugin, "A", crashed, true);
        connectCallbacks(plugin, crashed);

        exitRenderer(crashed);
        assertEquals("A", activeWebViewId(plugin));
        assertEquals("https://a.example/page", currentUrl(plugin));
    }

    @Test
    public void rendererExitReadsUrlSourceUnderTheSameLockAsTheUpdate() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String openedUrl = "https://opened.example/page";
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://c.example/page");
        register(plugin, "C", crashed, true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        connectCallbacks(plugin, crashed);
        plugin.setUrl(setUrlCall("C", "https://c.example/requested"));

        AtomicReference<Throwable> exitError = new AtomicReference<>();
        Thread exit = new Thread(() -> {
            try {
                exitRenderer(crashed);
            } catch (Throwable error) {
                exitError.set(error);
            }
        });

        Field lockField = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrlLock");
        lockField.setAccessible(true);
        synchronized (lockField.get(plugin)) {
            exit.setDaemon(true);
            exit.start();
            // Once the renderer exit is blocked on the lock, it must not have decided to replace the URL yet.
            awaitBlockedOrTerminated(exit);
            publishCurrentUrl(plugin, openedUrl, null);
        }
        joinWithinLimit(exit);

        assertNull(exitError.get());
        assertEquals(openedUrl, currentUrl(plugin));
        assertNull(currentUrlWebViewId(plugin));
    }

    @Test
    public void activePopupWithLiveAboutBlankKeepsParentUrlForClearCookies() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        register(plugin, "parent", dialogWithTrackedUrl(activity, parentUrl), true);
        WebViewDialog popup = dialogWithTrackedUrl(activity, "about:blank", "About:Blank");
        popup.getOptions().setOpenerWebViewId("parent");
        register(plugin, "popup", popup, false);

        show(plugin, "popup");
        assertEquals("popup", activeWebViewId(plugin));
        assertEquals(parentUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(parentUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertNull(clear.rejection);
        assertEquals("session=del", CookieManager.getInstance().getCookie(parentUrl));
    }

    @Test
    public void showBlankNonPopupClearsPreviousCurrentUrlForClearCookies() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String urlA = "https://a.example/page";
        register(plugin, "blank", dialogWithTrackedUrl(activity, "about:blank", "about:blank"), false);
        register(plugin, "A", dialogWithTrackedUrl(activity, urlA), false);

        show(plugin, "A");
        assertEquals("A", activeWebViewId(plugin));
        assertEquals(urlA, currentUrl(plugin));

        show(plugin, "blank");
        assertEquals("blank", activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));

        CookieManager.getInstance().setCookie(urlA, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(clear.rejection);
        assertFalse(clear.resolved);
        assertEquals("session=secret", CookieManager.getInstance().getCookie(urlA));
    }

    @Test
    public void closePopupFallingBackToBlankNonPopupClearsParentNavigationUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "parent", parent, true);
        register(plugin, "blank", dialogWithTrackedUrl(activity, "about:blank", "about:blank"), true);
        show(plugin, "parent");
        reportNavigation(plugin, "parent", parentUrl);
        String popupId = openPopup(plugin, parent);
        assertEquals(parentUrl, currentUrl(plugin));

        close(plugin, popupId);
        assertEquals("blank", activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));

        CookieManager.getInstance().setCookie(parentUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(clear.rejection);
        assertFalse(clear.resolved);
        assertEquals("session=secret", CookieManager.getInstance().getCookie(parentUrl));
    }

    @Test
    public void blankNestedPopupDropsUncommittedSetUrlAfterOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String requestedUrl = "https://requested.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        assertEquals("about:blank", popupB.getUrl());
        show(plugin, "A");
        show(plugin, "C");
        assertEquals("C", activeWebViewId(plugin));
        // C was opened while B was blank, so it never shared the requested URL.
        assertEquals(parentUrl, currentUrl(plugin));

        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals("C", activeWebViewId(plugin));
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, requestedUrl);
    }

    @Test
    public void blockedHostOnBlankPopupDoesNotBecomeCookieTargetAfterRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String blockedUrl = "https://blocked.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        popupB.getOptions().setBlockedHosts(Collections.singletonList("blocked.example"));
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        installWebViewClient(popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        show(plugin, "B");
        WebView popupBWebView = popupB.getManagedWebView();
        assertTrue(popupBWebView.getWebViewClient().shouldOverrideUrlLoading(popupBWebView, mainFrameRequest(blockedUrl)));
        assertEquals(parentUrl, currentUrl(plugin));

        plugin.setUrl(setUrlCall("B", blockedUrl));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(popupBWebView.getWebViewClient().shouldOverrideUrlLoading(popupBWebView, mainFrameRequest(blockedUrl)));
        show(plugin, "C");

        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, blockedUrl);
    }

    @Test
    public void pendingSetUrlVisibleInGetUrlDropsAfterOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String requestedUrl = "https://requested.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) popupB.getManagedWebView()).trackedUrl = requestedUrl;
        assertEquals(requestedUrl, popupB.getUrl());
        show(plugin, "A");
        show(plugin, "C");
        // C was opened while B was blank, so it never shared the requested URL.
        assertEquals(parentUrl, currentUrl(plugin));

        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, requestedUrl);
    }

    @Test
    public void backgroundCommittedSetUrlSurvivesOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String committedUrl = "https://committed.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        installWebViewClient(popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", committedUrl));
        ShadowLooper.shadowMainLooper().idle();
        WebView popupBWebView = popupB.getManagedWebView();
        Object shadow = Shadow.extract(popupBWebView);
        shadow.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadow, committedUrl);
        ((UrlTrackingWebView) popupBWebView).trackedUrl = committedUrl;
        popupBWebView.getWebViewClient().doUpdateVisitedHistory(popupBWebView, committedUrl, false);

        // C was opened before B committed, so it keeps sharing the parent page.
        show(plugin, "A");
        show(plugin, "C");
        assertEquals("C", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, committedUrl);

        // D is opened by the committed page.
        WebViewDialog popupD = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupD.getOptions().setOpenerWebViewId("B");
        register(plugin, "D", popupD, true);
        exitRenderer(popupB);
        assertEquals("D", activeWebViewId(plugin));
        assertEquals(committedUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, committedUrl, parentUrl);
    }

    @Test
    public void showAndUnrelatedCloseKeepPendingSetUrlOverCommittedUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String oldUrl = "https://old.example/page";
        String newUrl = "https://new.example/page";
        WebViewDialog dialogA = dialogWithTrackedUrl(activity, "https://a.example/page");
        register(plugin, "A", dialogA, true);
        WebViewDialog dialogB = dialogWithTrackedUrl(activity, oldUrl, oldUrl);
        register(plugin, "B", dialogB, true);
        installWebViewClient(dialogB);
        WebView webViewB = dialogB.getManagedWebView();
        Object shadowB = Shadow.extract(webViewB);
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, oldUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, oldUrl, false);

        plugin.setUrl(setUrlCall("B", newUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) webViewB).trackedUrl = newUrl;

        show(plugin, "B");
        assertEquals(newUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, newUrl, oldUrl);

        close(plugin, "A");
        assertEquals(newUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, newUrl, oldUrl);
    }

    @Test
    public void normalizedPendingSetUrlDropsAfterOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String requestedUrl = "https://REQUESTED.EXAMPLE";
        String normalizedUrl = "https://requested.example/";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) popupB.getManagedWebView()).trackedUrl = normalizedUrl;
        show(plugin, "A");
        show(plugin, "C");
        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, normalizedUrl);

        WebViewDialog spaced = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "D", spaced, false);
        plugin.setUrl(setUrlCall("D", "https://REQUESTED.EXAMPLE/my page"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(spaced.isUncommittedLiveUrl("https://requested.example/my%20page"));
    }

    @Test
    public void canonicalizedPendingUrlFormsDropAfterOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String requestedUrl = "https://R.example:443/{a}?q=é";
        String normalizedUrl = "https://r.example/%7Ba%7D?q=%C3%A9";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) popupB.getManagedWebView()).trackedUrl = normalizedUrl;
        show(plugin, "A");
        show(plugin, "C");
        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, normalizedUrl);

        WebViewDialog portHttp = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "D", portHttp, false);
        plugin.setUrl(setUrlCall("D", "http://r.example:80/p"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(portHttp.isUncommittedLiveUrl("http://r.example/p"));

        WebViewDialog portHttps = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "E", portHttps, false);
        plugin.setUrl(setUrlCall("E", "https://r.example:443/p"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(portHttps.isUncommittedLiveUrl("https://r.example/p"));

        WebViewDialog idn = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "F", idn, false);
        plugin.setUrl(setUrlCall("F", "https://bücher.example/p"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(idn.isUncommittedLiveUrl("https://xn--bcher-kva.example/p"));

        WebViewDialog query = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "G", query, false);
        plugin.setUrl(setUrlCall("G", "https://r.example/?q=é"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(query.isUncommittedLiveUrl("https://r.example/?q=%C3%A9"));

        WebViewDialog braces = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "H", braces, false);
        plugin.setUrl(setUrlCall("H", "https://R.example/{a}"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(braces.isUncommittedLiveUrl("https://r.example/%7Ba%7D"));
    }

    @Test
    public void canonicalizedPendingUrlDotSegmentsBackslashesAndQueryApostropheMatch() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        WebViewDialog parentDot = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "A", parentDot, false);
        installWebViewClient(parentDot);
        plugin.setUrl(setUrlCall("A", "https://r.example/a/../b"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(parentDot.isUncommittedLiveUrl("https://r.example/b"));
        assertFalse(parentDot.isUncommittedLiveUrl("about:blank"));
        WebView parentDotWebView = parentDot.getManagedWebView();
        Object shadowParentDot = Shadow.extract(parentDotWebView);
        shadowParentDot.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowParentDot, "https://r.example/b");
        parentDotWebView.getWebViewClient().doUpdateVisitedHistory(parentDotWebView, "https://r.example/b", false);
        assertFalse(parentDot.isUncommittedLiveUrl("https://r.example/b"));

        WebViewDialog currentDot = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "B", currentDot, false);
        plugin.setUrl(setUrlCall("B", "https://r.example/./p"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(currentDot.isUncommittedLiveUrl("https://r.example/p"));

        String priorUrl = "https://prior.example/page";
        WebViewDialog backslash = dialogWithTrackedUrl(activity, priorUrl, priorUrl);
        register(plugin, "C", backslash, false);
        plugin.setUrl(setUrlCall("C", "https://r.example/a\\b"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(backslash.isUncommittedLiveUrl("https://r.example/a/b"));
        assertFalse(backslash.isUncommittedLiveUrl(priorUrl));

        WebViewDialog backslashDotDot = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "D", backslashDotDot, false);
        plugin.setUrl(setUrlCall("D", "https://r.example/a\\..\\b"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(backslashDotDot.isUncommittedLiveUrl("https://r.example/b"));

        WebViewDialog trailingSingleDot = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "E", trailingSingleDot, false);
        plugin.setUrl(setUrlCall("E", "https://r.example/a/."));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(trailingSingleDot.isUncommittedLiveUrl("https://r.example/a/"));

        WebViewDialog trailingDoubleDot = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "F", trailingDoubleDot, false);
        plugin.setUrl(setUrlCall("F", "https://r.example/a/b/.."));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(trailingDoubleDot.isUncommittedLiveUrl("https://r.example/a/"));

        WebViewDialog rootDoubleDot = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "G", rootDoubleDot, false);
        plugin.setUrl(setUrlCall("G", "https://r.example/a/.."));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(rootDoubleDot.isUncommittedLiveUrl("https://r.example/"));

        WebViewDialog queryApostrophe = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        register(plugin, "H", queryApostrophe, false);
        plugin.setUrl(setUrlCall("H", "https://r.example/?q=it's"));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(queryApostrophe.isUncommittedLiveUrl("https://r.example/?q=it%27s"));
    }

    @Test
    public void ipv6PendingSetUrlDropsAfterOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String requestedUrl = "https://[2001:0db8:0:0:0:0:0:1]/page";
        String normalizedUrl = "https://[2001:db8::1]/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) popupB.getManagedWebView()).trackedUrl = normalizedUrl;
        show(plugin, "A");
        show(plugin, "C");
        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, normalizedUrl);
    }

    @Test
    public void unicodeUts46HostPendingSetUrlDropsAfterOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String requestedUrl = "https://straße.example/page";
        String normalizedUrl = "https://xn--strae-oqa.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) popupB.getManagedWebView()).trackedUrl = normalizedUrl;
        show(plugin, "A");
        show(plugin, "C");
        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, normalizedUrl);
    }

    @Test
    public void backToBackUncommittedSetUrlCallsDropAfterOpenerRendererExit() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String firstUrl = "https://first.example/page";
        String secondUrl = "https://second.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", firstUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) popupB.getManagedWebView()).trackedUrl = firstUrl;
        plugin.setUrl(setUrlCall("B", secondUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) popupB.getManagedWebView()).trackedUrl = secondUrl;
        show(plugin, "A");
        show(plugin, "C");
        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(parentUrl, "session=target");
        CookieManager.getInstance().setCookie(firstUrl, "session=first");
        CookieManager.getInstance().setCookie(secondUrl, "session=second");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNull(clear.rejection);
        assertTrue(clear.resolved);
        assertEquals("session=del", CookieManager.getInstance().getCookie(parentUrl));
        assertEquals("session=first", CookieManager.getInstance().getCookie(firstUrl));
        assertEquals("session=second", CookieManager.getInstance().getCookie(secondUrl));
    }

    @Test
    public void lateAboutBlankCommitDoesNotConfirmPendingSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String requestedUrl = "https://requested.example";
        String normalizedUrl = "https://requested.example/";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        installWebViewClient(popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, true);

        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        WebView popupBWebView = popupB.getManagedWebView();
        ((UrlTrackingWebView) popupBWebView).trackedUrl = normalizedUrl;
        Object shadowB = Shadow.extract(popupBWebView);
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, "about:blank");
        popupBWebView.getWebViewClient().doUpdateVisitedHistory(popupBWebView, "about:blank", false);
        show(plugin, "A");
        show(plugin, "C");
        exitRenderer(popupB);
        assertFalse(popupB.hasShownPage());
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, normalizedUrl);
    }

    @Test
    public void latePreviousUrlCommitDoesNotConfirmPendingSetUrlForBlankPopup() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String oldUrl = "https://old.example/page";
        String nextUrl = "https://next.example/page";
        WebViewDialog other = dialogWithTrackedUrl(activity, "https://other.example/page");
        register(plugin, "A", other, true);
        WebViewDialog openerB = dialogWithTrackedUrl(activity, oldUrl, oldUrl);
        register(plugin, "B", openerB, true);
        connectCallbacks(plugin, openerB);
        installWebViewClient(openerB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, false);

        plugin.setUrl(setUrlCall("B", nextUrl));
        ShadowLooper.shadowMainLooper().idle();
        WebView webViewB = openerB.getManagedWebView();
        ((UrlTrackingWebView) webViewB).trackedUrl = nextUrl;

        // Late doUpdateVisitedHistory(old) runs after setUrl(B, next) already moved getUrl() to next.
        Object shadowB = Shadow.extract(webViewB);
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, oldUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, oldUrl, false);

        assertEquals(oldUrl, openerB.getLastCommittedUrl());
        assertTrue(openerB.isUncommittedLiveUrl(nextUrl));
        assertFalse(openerB.isUncommittedLiveUrl(oldUrl));

        show(plugin, "C");
        assertEquals("C", activeWebViewId(plugin));
        assertEquals(oldUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, oldUrl, nextUrl);

        // Once next actually commits, pending state clears. C keeps the page that opened it, and a new popup gets next.
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, nextUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, nextUrl, false);
        assertFalse(openerB.isUncommittedLiveUrl(nextUrl));
        assertEquals(nextUrl, openerB.getLastCommittedUrl());

        show(plugin, "A");
        show(plugin, "C");
        assertEquals(oldUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, oldUrl, nextUrl);

        WebViewDialog popupD = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupD.getOptions().setOpenerWebViewId("B");
        register(plugin, "D", popupD, false);
        show(plugin, "D");
        assertEquals(nextUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, nextUrl, oldUrl);
    }

    @Test
    public void latePreviousUrlCommitBeforeLiveUrlUpdatesDoesNotConfirmPendingSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String oldUrl = "https://old.example/page";
        String nextUrl = "https://next.example/page";
        WebViewDialog openerB = dialogWithTrackedUrl(activity, oldUrl, oldUrl);
        register(plugin, "B", openerB, true);
        connectCallbacks(plugin, openerB);
        installWebViewClient(openerB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, false);

        plugin.setUrl(setUrlCall("B", nextUrl));
        ShadowLooper.shadowMainLooper().idle();
        WebView webViewB = openerB.getManagedWebView();

        // Late doUpdateVisitedHistory(old) runs while getUrl() still reports old, before loadUrl(next) updates it.
        Object shadowB = Shadow.extract(webViewB);
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, oldUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, oldUrl, false);
        ((UrlTrackingWebView) webViewB).trackedUrl = nextUrl;

        assertEquals(oldUrl, openerB.getLastCommittedUrl());
        assertTrue(openerB.isUncommittedLiveUrl(nextUrl));

        show(plugin, "C");
        assertEquals(oldUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, oldUrl, nextUrl);
    }

    @Test
    public void lateNonMatchingCommitRecordsCommittedFallbackWhileKeepingPendingSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        String oldUrl = "https://old.example/page";
        String nextUrl = "https://next.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "A", parent, true);
        WebViewDialog popupB = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupB.getOptions().setOpenerWebViewId("A");
        register(plugin, "B", popupB, true);
        connectCallbacks(plugin, popupB);
        installWebViewClient(popupB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, false);

        // setUrl(B, next) runs while B was still reporting about:blank, then getUrl() moves to next.
        plugin.setUrl(setUrlCall("B", nextUrl));
        ShadowLooper.shadowMainLooper().idle();
        WebView webViewB = popupB.getManagedWebView();
        ((UrlTrackingWebView) webViewB).trackedUrl = nextUrl;

        // A prior navigation to old commits late while next is still uncommitted.
        Object shadowB = Shadow.extract(webViewB);
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, oldUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, oldUrl, false);

        assertTrue(popupB.hasShownPage());
        assertEquals(oldUrl, popupB.getLastCommittedUrl());
        assertTrue(popupB.isUncommittedLiveUrl(nextUrl));
        assertFalse(popupB.isUncommittedLiveUrl(oldUrl));

        // C was opened while B was blank, so it keeps sharing the parent page.
        show(plugin, "C");
        assertEquals(parentUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, oldUrl);

        // D is opened by the committed old page.
        WebViewDialog popupD = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupD.getOptions().setOpenerWebViewId("B");
        register(plugin, "D", popupD, false);
        show(plugin, "D");
        assertEquals(oldUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, oldUrl, nextUrl);

        // Renderer exit before next commits still preserves committed oldUrl, never uncommitted nextUrl.
        exitRenderer(popupB);
        assertEquals(oldUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, oldUrl, nextUrl);
    }

    @Test
    public void pendingSetUrlServerAndJsRedirectsCommitAndClearPendingState() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String oldUrl = "https://old.example/page";
        String requestedUrl = "https://next.example/start";
        String redirectedUrl = "https://redirected.example/final";
        String jsRedirectUrl = "https://js-redirect.example/done";
        WebViewDialog other = dialogWithTrackedUrl(activity, "https://other.example/page");
        register(plugin, "A", other, true);
        WebViewDialog openerB = dialogWithTrackedUrl(activity, oldUrl, oldUrl);
        register(plugin, "B", openerB, true);
        connectCallbacks(plugin, openerB);
        installWebViewClient(openerB);
        WebViewDialog popupC = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupC.getOptions().setOpenerWebViewId("B");
        register(plugin, "C", popupC, false);

        // Commit initial old page.
        WebView webViewB = openerB.getManagedWebView();
        Object shadowB = Shadow.extract(webViewB);
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, oldUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, oldUrl, false);

        // setUrl(B, requestedUrl) starts pending navigation.
        plugin.setUrl(setUrlCall("B", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        ((UrlTrackingWebView) webViewB).trackedUrl = requestedUrl;
        assertTrue(openerB.isUncommittedLiveUrl(requestedUrl));

        // Server 302 redirects requestedUrl -> redirectedUrl and commits with getUrl() == redirectedUrl.
        ((UrlTrackingWebView) webViewB).trackedUrl = redirectedUrl;
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, redirectedUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, redirectedUrl, false);

        assertFalse(openerB.isUncommittedLiveUrl(redirectedUrl));
        assertEquals(redirectedUrl, openerB.getLastCommittedUrl());

        // C was opened by the old page and D by the redirected one.
        show(plugin, "C");
        assertEquals(oldUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, oldUrl, redirectedUrl);
        WebViewDialog popupD = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupD.getOptions().setOpenerWebViewId("B");
        register(plugin, "D", popupD, false);
        show(plugin, "D");
        assertEquals(redirectedUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, redirectedUrl, requestedUrl);

        // Subsequent JS redirect commits jsRedirectUrl, which only a popup opened afterwards inherits.
        ((UrlTrackingWebView) webViewB).trackedUrl = jsRedirectUrl;
        shadowB.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadowB, jsRedirectUrl);
        webViewB.getWebViewClient().doUpdateVisitedHistory(webViewB, jsRedirectUrl, false);

        assertFalse(openerB.isUncommittedLiveUrl(jsRedirectUrl));
        assertEquals(jsRedirectUrl, openerB.getLastCommittedUrl());

        show(plugin, "A");
        show(plugin, "D");
        assertEquals(redirectedUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, redirectedUrl, jsRedirectUrl);
        WebViewDialog popupE = dialogWithTrackedUrl(activity, "about:blank", "about:blank");
        popupE.getOptions().setOpenerWebViewId("B");
        register(plugin, "E", popupE, false);
        show(plugin, "E");
        assertEquals(jsRedirectUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, jsRedirectUrl, redirectedUrl);
    }

    @Test
    public void closeActiveWebViewUsesInitialUrlOfReplacementWithLiveAboutBlank() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "B", dialogWithTrackedUrl(activity, "https://b.example/initial", "about:blank"), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        close(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/initial", currentUrl(plugin));
    }

    @Test
    public void closePopupUsesInitialUrlOfReplacementInsteadOfParentNavigation() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        register(plugin, "D", dialogWithTrackedUrl(activity, "https://d.example/initial", null), true);
        show(plugin, "parent");
        reportNavigation(plugin, "parent", "https://parent.example/page");
        String popupId = openPopup(plugin, parent);
        assertEquals("https://parent.example/page", currentUrl(plugin));

        close(plugin, popupId);
        assertEquals("D", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://d.example/initial", "https://parent.example/page");
    }

    @Test
    public void closePopupKeepsSetUrlOfParentWhenReplacementHasNoLiveUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        register(plugin, "D", dialogWithTrackedUrl(activity, "https://d.example/initial", null), true);
        show(plugin, "parent");
        String popupId = openPopup(plugin, parent);
        plugin.setUrl(setUrlCall("parent", "https://parent.example/requested"));

        close(plugin, popupId);
        assertEquals("D", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://parent.example/requested", "https://d.example/initial");
    }

    @Test
    public void closeNestedPopupKeepsUrlOfParentForBlankPopup() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        reportNavigation(plugin, "parent", "https://parent.example/page");
        String popupId = openPopup(plugin, parent);
        String nestedId = openPopup(plugin, plugin.getDialog(popupId));
        assertEquals("https://parent.example/page", currentUrl(plugin));

        close(plugin, nestedId);
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://parent.example/page", "https://other.example/page");
    }

    @Test
    public void showBlankPopupUsesUrlOfItsOpenerInsteadOfUnrelatedWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        String popupId = openPopup(plugin, parent);
        register(plugin, "X", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), true);
        reportNavigation(plugin, "X", "https://unrelated.example/page");

        show(plugin, popupId);
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://parent.example/page", "https://unrelated.example/page");

        // The URL still belongs to the opener, so closing that clears it.
        close(plugin, "parent");
        assertEquals("", currentUrl(plugin));
    }

    @Test
    public void showNestedBlankPopupUsesUrlOfFirstOpenerWithUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        String popupId = openPopup(plugin, parent);
        String nestedId = openPopup(plugin, plugin.getDialog(popupId));
        register(plugin, "X", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), true);

        show(plugin, nestedId);
        assertClearCookiesClearsOnly(plugin, "https://parent.example/page", "https://unrelated.example/page");
    }

    @Test
    public void showBlankPopupOfClosedOpenerDoesNotTargetUnrelatedWebView() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String unrelatedUrl = "https://unrelated.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        String popupId = openPopup(plugin, parent);
        register(plugin, "X", dialogWithTrackedUrl(activity, unrelatedUrl), true);
        close(plugin, "parent");
        assertEquals(unrelatedUrl, currentUrl(plugin));

        show(plugin, popupId);
        CookieManager.getInstance().setCookie(unrelatedUrl, "session=unrelated");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertEquals("session=unrelated", CookieManager.getInstance().getCookie(unrelatedUrl));
        assertEquals("Invalid URL", clear.rejection);
    }

    @Test
    public void popupOpenedByInactiveWebViewUsesUrlOfItsOpener() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        register(plugin, "X", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), true);

        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, "https://parent.example/page", "https://unrelated.example/page");
    }

    @Test
    public void closeActiveWebViewUsesOpenerUrlOfBlankPopupReplacement() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        String popupId = openPopup(plugin, parent);
        register(plugin, "X", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), true);

        close(plugin, "X");
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://parent.example/page", "https://unrelated.example/page");
    }

    @Test
    public void showBlankPopupKeepsUrlPublishedByCustomTab() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        String popupId = openPopup(plugin, parent);
        show(plugin, "parent");
        publishCurrentUrl(plugin, "https://opened.example/page", null);

        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, "https://opened.example/page", "https://parent.example/page");
    }

    @Test
    public void showBlankPopupUsesPageThatOpenedItAfterInactiveOpenerNavigated() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://page1.example/page");
        register(plugin, "parent", parent, true);
        reportNavigation(plugin, "parent", "https://page1.example/page");
        String popupId = openPopup(plugin, parent);
        openPopup(plugin, parent);
        navigateInactive(plugin, parent, "https://page2.example/page");
        assertEquals("https://page1.example/page", currentUrl(plugin));

        show(plugin, popupId);
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://page1.example/page", "https://page2.example/page");

        // A popup opened by the new page inherits that one.
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, "https://page2.example/page", "https://page1.example/page");
    }

    @Test
    public void showBlankPopupUsesPageThatOpenedItInsteadOfLaterSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://page1.example/page");
        register(plugin, "parent", parent, true);
        String popupId = openPopup(plugin, parent);
        openPopup(plugin, parent);
        plugin.setUrl(setUrlCall("parent", "https://requested.example/page"));
        ShadowLooper.shadowMainLooper().idle();
        navigateInactive(plugin, parent, "https://page2.example/page");

        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, "https://page1.example/page", "https://requested.example/page");
        assertClearCookiesClearsOnly(plugin, "https://page1.example/page", "https://page2.example/page");

        // A popup opened by the new page inherits that one.
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, "https://page2.example/page", "https://requested.example/page");
    }

    @Test
    public void rendererExitOfOpenerDropsSetUrlThatNeverLoaded() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        exitOpenerBeforeSetUrlLoads(plugin, "https://requested.example/page");

        // The popup keeps the page it shares with its opener until the opener is closed.
        assertClearCookiesClearsOnly(plugin, "https://parent.example/page", "https://requested.example/page");
        close(plugin, "parent");
        assertClearCookiesRejectsAndKeeps(plugin, "https://requested.example/page");
    }

    @Test
    public void closePopupUsesInitialUrlOfReplacementAfterOpenerExitedBeforeSetUrlLoaded() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        register(plugin, "D", dialogWithTrackedUrl(activity, "https://waiting.example/initial", null), true);
        String popupId = exitOpenerBeforeSetUrlLoads(plugin, "https://requested.example/page");

        close(plugin, popupId);
        assertEquals("D", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://waiting.example/initial", "https://requested.example/page");
    }

    @Test
    public void closeActiveWebViewReplacesSetUrlOfWebViewDismissedSince() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://c.example/page");
        register(plugin, "C", crashed, true);
        connectCallbacks(plugin, crashed);
        register(plugin, "D", dialogWithTrackedUrl(activity, "https://d.example/initial", null), true);
        // Not a popup, so there is no opener to fall back to.
        register(plugin, "blank", dialogWithTrackedUrl(activity, "about:blank"), true);
        plugin.setUrl(setUrlCall("C", "https://c.example/requested"));
        exitRenderer(crashed);

        close(plugin, "blank");
        assertEquals("D", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://d.example/initial", "https://c.example/requested");
    }

    @Test
    public void rendererExitOfOpenerKeepsItsReportedUrlForBlankPopupUntilOpenerCloses() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "parent", parent, true);
        connectCallbacks(plugin, parent);
        reportNavigation(plugin, "parent", parentUrl);
        String popupId = openPopup(plugin, parent);

        exitRenderer(parent);
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, "https://other.example/page");

        close(plugin, "parent");
        assertClearCookiesRejectsAndKeeps(plugin, parentUrl);
    }

    @Test
    public void showNestedBlankPopupDoesNotSkipItsExitedOpener() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        WebViewDialog popup = plugin.getDialog(openPopup(plugin, parent));
        // The popup leaves the origin of its opener before it opens the nested one.
        commitPage(popup, "https://elsewhere.example/page");
        String nestedId = openPopup(plugin, popup);
        register(plugin, "X", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), true);
        exitRenderer(popup);

        show(plugin, nestedId);
        assertClearCookiesRejectsAndKeeps(plugin, "https://parent.example/page");
    }

    @Test
    public void rendererExitOfBlankOpenerAndItsOpenerKeepsReportedUrlForNestedPopup() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String parentUrl = "https://parent.example/page";
        WebViewDialog parent = dialogWithTrackedUrl(activity, parentUrl);
        register(plugin, "parent", parent, true);
        connectCallbacks(plugin, parent);
        reportNavigation(plugin, "parent", parentUrl);
        WebViewDialog popup = plugin.getDialog(openPopup(plugin, parent));
        String nestedId = openPopup(plugin, popup);

        exitRenderer(popup);
        exitRenderer(parent);
        assertEquals(nestedId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, parentUrl, "https://other.example/page");

        close(plugin, "parent");
        assertClearCookiesRejectsAndKeeps(plugin, parentUrl);
    }

    @Test
    public void rendererExitOfBlankOpenerKeepsPageOfItsOpenerOverItsUnloadedSetUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        String popupId = openPopup(plugin, parent);
        WebViewDialog popup = plugin.getDialog(popupId);
        String nestedId = openPopup(plugin, popup);
        // Off the main thread, so the URL is published but not loaded before the renderer exits.
        runOnPluginThread(() -> plugin.setUrl(setUrlCall(popupId, "https://requested.example/page")));
        assertEquals("https://requested.example/page", requestedUrl(plugin, popupId));

        exitRenderer(popup);
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(nestedId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://parent.example/page", "https://requested.example/page");
    }

    @Test
    public void showNestedBlankPopupDoesNotSkipExitedOpenerThatReturnedToBlank() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://parent.example/page");
        register(plugin, "parent", parent, true);
        WebViewDialog popup = plugin.getDialog(openPopup(plugin, parent));
        WebView popupWebView = popup.getManagedWebView();
        popupWebView.getWebViewClient().doUpdateVisitedHistory(popupWebView, "https://elsewhere.example/page", false);
        String nestedId = openPopup(plugin, popup);
        assertEquals("about:blank", popup.getUrl());
        register(plugin, "X", dialogWithTrackedUrl(activity, "https://unrelated.example/page"), true);
        exitRenderer(popup);

        show(plugin, nestedId);
        assertClearCookiesRejectsAndKeeps(plugin, "https://parent.example/page");
    }

    @Test
    public void blankPopupKeepsReportedUrlOfOpenOpenerWithoutLiveUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, "https://initial.example/page", null);
        register(plugin, "parent", parent, true);
        reportNavigation(plugin, "parent", "https://reported.example/page");

        String popupId = openPopup(plugin, parent);
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, "https://reported.example/page", "https://initial.example/page");
    }

    private static final String PARENT_URL = "https://parent.example/page";
    private static final String OWN_URL = "https://own.example/page";
    private static final String NEXT_URL = "https://next.example/page";

    private static TestPlugin pluginWithParent() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        WebViewDialog parent = dialogWithTrackedUrl(activity, PARENT_URL);
        register(plugin, "parent", parent, true);
        connectCallbacks(plugin, parent);
        return plugin;
    }

    /** Reactivating the popup must resolve to the same target as before. */
    private static void assertRejectsNowAndAfterReactivation(TestPlugin plugin, String popupId, String keptUrl) throws Exception {
        assertEquals(popupId, activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));
        assertClearCookiesRejectsAndKeeps(plugin, keptUrl);
        show(plugin, "parent");
        show(plugin, popupId);
        assertEquals(popupId, activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));
        assertClearCookiesRejectsAndKeeps(plugin, keptUrl);
    }

    @Test
    public void nestedBlankPopupsKeepUrlOfOpenerFromWhenTheyWereOpened() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        String popupId = openPopup(plugin, parent);
        navigateInactive(plugin, parent, NEXT_URL);
        // Opened after the navigation, but by a blank popup that still shares the previous page.
        String nestedId = openPopup(plugin, plugin.getDialog(popupId));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);

        for (String id : new String[] { popupId, nestedId }) {
            show(plugin, "parent");
            assertEquals(NEXT_URL, currentUrl(plugin));
            show(plugin, id);
            assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        }
        // The middle popup loading its own page does not move the nested one either.
        WebView popupWebView = plugin.getDialog(popupId).getManagedWebView();
        popupWebView.getWebViewClient().doUpdateVisitedHistory(popupWebView, "https://own.example/page", false);
        show(plugin, "parent");
        show(plugin, nestedId);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, "https://own.example/page");
    }

    @Test
    public void rendererExitOfNavigatedOpenerKeepsInheritedUrlOfActiveBlankPopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        installWebViewClient(parent);
        openPopup(plugin, parent);
        WebView parentWebView = parent.getManagedWebView();
        ((UrlTrackingWebView) parentWebView).trackedUrl = NEXT_URL;
        Object shadow = Shadow.extract(parentWebView);
        shadow.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadow, NEXT_URL);
        parentWebView.getWebViewClient().doUpdateVisitedHistory(parentWebView, NEXT_URL, false);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());

        exitRenderer(parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void popupDoesNotInheritUncommittedSetUrlOfItsOpener() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        plugin.setUrl(setUrlCall("parent", NEXT_URL));
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(NEXT_URL, currentUrl(plugin));

        String popupId = openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void popupOpenedByNavigatedOpenerInheritsItsLivePage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        navigateInactive(plugin, parent, NEXT_URL);
        String popupId = openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void popupThatReturnedToBlankKeepsItsOwnCommittedUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        WebView popupWebView = plugin.getDialog(popupId).getManagedWebView();
        popupWebView.getWebViewClient().doUpdateVisitedHistory(popupWebView, "https://own.example/page", false);
        assertEquals("about:blank", popupWebView.getUrl());

        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, "https://own.example/page", PARENT_URL);
    }

    @Test
    public void popupThatReturnedToBlankAfterSetUrlKeepsItsOwnCommittedUrl() throws Exception {
        String ownUrl = "https://own.example/page";
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        WebViewDialog popup = plugin.getDialog(popupId);

        plugin.setUrl(setUrlCall(popupId, NEXT_URL));
        ShadowLooper.shadowMainLooper().idle();
        commitPage(popup, NEXT_URL);
        assertFalse(popup.hasPendingRequestedNavigation());
        commitPage(popup, ownUrl);
        commitPage(popup, "about:blank");
        assertEquals("about:blank", popup.getUrl());
        assertEquals(ownUrl, popup.getLastCommittedUrl());
        // setUrl() wrote its destination into the options, which a normal navigation does not change.
        assertEquals(NEXT_URL, popup.getOptions().getUrl());

        show(plugin, "parent");
        assertEquals(PARENT_URL, currentUrl(plugin));
        show(plugin, popupId);
        assertEquals(ownUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, ownUrl, NEXT_URL);
    }

    @Test
    public void webViewThatReturnedToBlankKeepsItsOwnCommittedUrl() throws Exception {
        String ownUrl = "https://own.example/page";
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, NEXT_URL);
        register(plugin, "other", other, true);
        connectCallbacks(plugin, other);
        installWebViewClient(other);
        commitPage(other, NEXT_URL);
        commitPage(other, ownUrl);
        commitPage(other, "about:blank");
        assertEquals(ownUrl, other.getLastCommittedUrl());

        show(plugin, "parent");
        show(plugin, "other");
        assertEquals(ownUrl, currentUrl(plugin));
        assertClearCookiesClearsOnly(plugin, ownUrl, NEXT_URL);
    }

    @Test
    public void redirectBackToOriginalThenBlank() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String id = openPopup(plugin, plugin.getDialog("parent"));
        WebViewDialog popup = plugin.getDialog(id);
        String own = "https://own.example/page";
        commitPage(popup, own);
        plugin.setUrl(setUrlCall(id, NEXT_URL));
        ShadowLooper.shadowMainLooper().idle();
        WebView view = popup.getManagedWebView();
        reportLiveUrl(view, NEXT_URL);
        view.getWebViewClient().onPageStarted(view, NEXT_URL, null);
        commitPage(popup, own);
        view.getWebViewClient().onPageFinished(view, own);
        ShadowLooper.shadowMainLooper().idle();
        commitPage(popup, "about:blank");
        assertEquals(own, popup.getLastCommittedUrl());
        show(plugin, "parent");
        show(plugin, id);
        assertClearCookiesClearsOnly(plugin, own, NEXT_URL);
    }

    @Test
    public void serverRedirectBackToOriginalRetiresPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        // WebView reports no start for the requested URL here, only the redirect and then the final page.
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(OWN_URL, true));
        ((UrlTrackingWebView) view).trackedUrl = OWN_URL;
        view.getWebViewClient().onPageStarted(view, OWN_URL, null);
        commitPage(other, OWN_URL);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());

        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void redirectBackToOriginalRetiresPendingSetUrlOfOrdinaryWebView() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        startPage(other, NEXT_URL);
        commitPage(other, OWN_URL);
        assertTrue(other.hasPendingRequestedNavigation());
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);

        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void redirectBackToOriginalLeftForBlankBeforeItFinishedRetiresPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        commitPage(other, OWN_URL);
        commitPage(other, "about:blank");
        assertFalse(other.hasPendingRequestedNavigation());
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void lateCallbacksOfOriginalBeforeRequestedNavigationStartsKeepPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        // Once while getUrl() still reports the original page, once after it moved to the requested one.
        for (String liveUrl : new String[] { OWN_URL, NEXT_URL }) {
            ((UrlTrackingWebView) view).trackedUrl = liveUrl;
            view.getWebViewClient().onPageStarted(view, OWN_URL, null);
            view.getWebViewClient().doUpdateVisitedHistory(view, OWN_URL, false);
            view.getWebViewClient().onPageFinished(view, OWN_URL);
            assertTrue(other.hasPendingRequestedNavigation());
        }
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void lateCallbacksOfOriginalBeforeRequestedNavigationFinishesKeepPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        startPage(other, NEXT_URL);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertTrue(other.hasPendingRequestedNavigation());
        view.getWebViewClient().doUpdateVisitedHistory(view, OWN_URL, false);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertTrue(other.hasPendingRequestedNavigation());

        commitPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertEquals(NEXT_URL, other.getLastCommittedUrl());
    }

    @Test
    public void newerSetUrlStaysPendingAfterOlderOneStarted() throws Exception {
        String newerUrl = "https://newer.example/page";
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        startPage(other, NEXT_URL);
        commitPage(other, OWN_URL);
        plugin.setUrl(setUrlCall("other", newerUrl));
        ShadowLooper.shadowMainLooper().idle();
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        view.getWebViewClient().doUpdateVisitedHistory(view, OWN_URL, false);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertTrue(other.hasPendingRequestedNavigation());

        // The start of the older request arrives late and says nothing about the newer one.
        ((UrlTrackingWebView) view).trackedUrl = newerUrl;
        view.getWebViewClient().onPageStarted(view, NEXT_URL, null);
        commitPage(other, OWN_URL);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertTrue(other.hasPendingRequestedNavigation());

        startPage(other, newerUrl);
        commitPage(other, OWN_URL);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());
    }

    @Test
    public void explicitBlankSetUrlRetiresPendingSetUrlOfOrdinaryWebView() throws Exception {
        for (String blankUrl : new String[] { "about:blank", "ABOUT:Blank", "  about:blank " }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithPendingSetUrl(plugin);
            setUrlAndIdle(plugin, "other", blankUrl);
            assertFalse(other.hasPendingRequestedNavigation());
            commitPage(other, "about:blank");
            assertEquals(OWN_URL, other.getLastCommittedUrl());
            assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
        }
    }

    @Test
    public void explicitBlankSetUrlRetiresStartedPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        setUrlAndIdle(plugin, "other", "about:blank");
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void explicitBlankSetUrlRetiresPendingSetUrlOfPopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        WebViewDialog popup = plugin.getDialog(popupId);
        commitPage(popup, OWN_URL);
        setUrlAndIdle(plugin, popupId, NEXT_URL);
        assertTrue(popup.hasPendingRequestedNavigation());
        setUrlAndIdle(plugin, popupId, "about:blank");
        assertFalse(popup.hasPendingRequestedNavigation());
        commitPage(popup, "about:blank");
        assertEquals(OWN_URL, popup.getLastCommittedUrl());

        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void explicitBlankSetUrlOfPopupWithoutOwnPageKeepsInheritedUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        WebViewDialog popup = plugin.getDialog(popupId);
        setUrlAndIdle(plugin, popupId, NEXT_URL);
        setUrlAndIdle(plugin, popupId, "about:blank");
        assertFalse(popup.hasPendingRequestedNavigation());
        commitPage(popup, "about:blank");

        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void explicitBlankSetUrlWithoutPendingRequestKeepsCommittedUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        commitPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        setUrlAndIdle(plugin, "other", "about:blank");
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void lateBlankCallbackKeepsPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        // Once while getUrl() reports the requested page, once while it reports the placeholder.
        for (String liveUrl : new String[] { NEXT_URL, "about:blank" }) {
            ((UrlTrackingWebView) view).trackedUrl = liveUrl;
            view.getWebViewClient().doUpdateVisitedHistory(view, "about:blank", false);
            assertTrue(other.hasPendingRequestedNavigation());
        }
        assertReactivatedOtherTargets(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void rejectedWhitespaceSetUrlKeepsPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        for (String invalidUrl : new String[] { "", "   " }) {
            TestCall call = setUrlCall("other", invalidUrl);
            plugin.setUrl(call);
            ShadowLooper.shadowMainLooper().idle();
            assertEquals("Invalid URL", call.rejection);
            assertTrue(other.hasPendingRequestedNavigation());
        }
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void setUrlAfterExplicitBlankStaysPendingThroughLateCallbacks() throws Exception {
        String newerUrl = "https://newer.example/page";
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        startPage(other, NEXT_URL);
        setUrlAndIdle(plugin, "other", "about:blank");
        commitPage(other, "about:blank");
        setUrlAndIdle(plugin, "other", newerUrl);
        ((UrlTrackingWebView) view).trackedUrl = newerUrl;

        for (String lateUrl : new String[] { "about:blank", NEXT_URL, OWN_URL }) {
            view.getWebViewClient().onPageStarted(view, lateUrl, null);
            view.getWebViewClient().doUpdateVisitedHistory(view, lateUrl, false);
            view.getWebViewClient().onPageFinished(view, lateUrl);
            assertTrue(other.hasPendingRequestedNavigation());
        }
        assertReactivatedOtherTargets(plugin, newerUrl, OWN_URL);

        startPage(other, newerUrl);
        commitPage(other, newerUrl);
        assertFalse(other.hasPendingRequestedNavigation());
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, newerUrl, OWN_URL);
    }

    @Test
    public void setUrlAfterExplicitBlankThatRedirectsToOriginalTargetsOriginal() throws Exception {
        String newerUrl = "https://newer.example/page";
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        setUrlAndIdle(plugin, "other", "about:blank");
        commitPage(other, "about:blank");
        setUrlAndIdle(plugin, "other", newerUrl);
        assertTrue(other.hasPendingRequestedNavigation());

        startPage(other, newerUrl);
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(OWN_URL, true));
        commitPage(other, OWN_URL);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, newerUrl);
    }

    @Test
    public void sameUrlSetUrlKeepsItsPageAsTargetAfterBlank() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin, OWN_URL);
        WebView view = other.getManagedWebView();
        startPage(other, OWN_URL);
        commitPage(other, OWN_URL);
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void blankPopupWithPendingSetUrlKeepsRequestedUrlOverItsCommittedUrl() throws Exception {
        String ownUrl = "https://own.example/page";
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        WebViewDialog popup = plugin.getDialog(popupId);
        commitPage(popup, ownUrl);
        commitPage(popup, "about:blank");
        plugin.setUrl(setUrlCall(popupId, NEXT_URL));
        ShadowLooper.shadowMainLooper().idle();
        // The WebView still reports the placeholder until the requested page commits.
        reportLiveUrl(popup.getManagedWebView(), "about:blank");
        assertTrue(popup.hasPendingRequestedNavigation());

        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, ownUrl);
    }

    private static final String NEWER_URL = "https://newer.example/page";

    private static void finishPage(WebViewDialog dialog, String url) {
        WebView webView = dialog.getManagedWebView();
        webView.getWebViewClient().onPageFinished(webView, url);
        ShadowLooper.shadowMainLooper().idle();
    }

    /** The document of a request that a newer setUrl() replaced opens a popup, once getUrl() already reports the newer URL. */
    private static void assertPopupOfSupersededPageInheritsIt(TestPlugin plugin, WebViewDialog other, String supersededUrl)
        throws Exception {
        assertTrue(other.hasPendingRequestedNavigation());
        assertEquals(supersededUrl, other.getLastCommittedUrl());
        assertFalse(other.isUncommittedLiveUrl(supersededUrl));
        ((UrlTrackingWebView) other.getManagedWebView()).trackedUrl = NEWER_URL;
        assertTrue(other.isUncommittedLiveUrl(NEWER_URL));

        String popupId = openPopup(plugin, other);
        assertClearCookiesClearsOnly(plugin, supersededUrl, NEWER_URL);
        startPage(other, NEWER_URL);
        commitPage(other, NEWER_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertEquals(NEWER_URL, other.getLastCommittedUrl());
        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, supersededUrl, NEWER_URL);
    }

    @Test
    public void supersededCommitDoesNotConfirmNewerSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        setUrlAndIdle(plugin, "other", NEWER_URL);
        // The callbacks of the first request arrive late, while getUrl() still reports its page.
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        finishPage(other, NEXT_URL);
        assertPopupOfSupersededPageInheritsIt(plugin, other, NEXT_URL);
    }

    @Test
    public void supersededCommitOfNormalizedUrlDoesNotConfirmNewerSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin, "HTTPS://Next.example");
        setUrlAndIdle(plugin, "other", NEWER_URL);
        commitPage(other, "https://next.example/");
        assertPopupOfSupersededPageInheritsIt(plugin, other, "https://next.example/");
    }

    @Test
    public void supersededCommitOfRedirectTargetDoesNotConfirmNewerSetUrl() throws Exception {
        String redirectedUrl = "https://redirected.example/final";
        for (boolean redirectReported : new boolean[] { true, false }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithPendingSetUrl(plugin);
            WebView view = other.getManagedWebView();
            if (redirectReported) {
                view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(redirectedUrl, true));
            } else {
                // Only getUrl() shows where the first request went.
                ((UrlTrackingWebView) view).trackedUrl = redirectedUrl;
            }
            setUrlAndIdle(plugin, "other", NEWER_URL);
            commitPage(other, redirectedUrl);
            assertPopupOfSupersededPageInheritsIt(plugin, other, redirectedUrl);
        }
    }

    @Test
    public void newerSetUrlThatRedirectsToSupersededUrlIsConfirmed() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        setUrlAndIdle(plugin, "other", NEWER_URL);
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(NEXT_URL, true));
        commitPage(other, NEXT_URL);
        finishPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, NEXT_URL, NEWER_URL);
    }

    @Test
    public void setUrlRequestedAgainIsConfirmedByItsCommit() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        setUrlAndIdle(plugin, "other", NEWER_URL);
        setUrlAndIdle(plugin, "other", NEXT_URL);
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertEquals(NEXT_URL, other.getLastCommittedUrl());
    }

    @Test
    public void linkToSupersededUrlAfterReturningToOriginalIsConfirmed() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        // Replaces the first request with the page that is already shown, which then loads completely.
        setUrlAndIdle(plugin, "other", OWN_URL);
        startPage(other, OWN_URL);
        commitPage(other, OWN_URL);
        finishPage(other, OWN_URL);
        // A link on that page leads to the URL of the replaced request.
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        finishPage(other, NEXT_URL);
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void linkToSupersededUrlAfterNewerSetUrlNeverCommittedIsConfirmed() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        // The newer request never commits, for example because it is a download, so the original page stays.
        setUrlAndIdle(plugin, "other", NEWER_URL);
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(NEXT_URL));
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        finishPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, NEXT_URL, NEWER_URL);
    }

    @Test
    public void supersededCommitWithoutItsExplicitDefaultPortDoesNotConfirmNewerSetUrl() throws Exception {
        String[][] urls = { { "https://next.example:443/page", NEXT_URL }, { "http://next.example:80/page", "http://next.example/page" } };
        for (String[] url : urls) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithPendingSetUrl(plugin, url[0]);
            setUrlAndIdle(plugin, "other", NEWER_URL);
            commitPage(other, url[1]);
            finishPage(other, url[1]);
            assertPopupOfSupersededPageInheritsIt(plugin, other, url[1]);
        }
    }

    @Test
    public void nonDefaultPortStaysPartOfTheSupersededUrl() throws Exception {
        for (String base : new String[] { "https://next.example:8443/page", "http://next.example:8080/page" }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithPendingSetUrl(plugin, base);
            setUrlAndIdle(plugin, "other", NEWER_URL);
            commitPage(other, base);
            assertPopupOfSupersededPageInheritsIt(plugin, other, base);

            // Without the port it is another site, so it can only be where the newer request ended.
            plugin = pluginWithParent();
            other = otherWithPendingSetUrl(plugin, base);
            setUrlAndIdle(plugin, "other", NEWER_URL);
            commitPage(other, base.replaceFirst(":\\d+/", "/"));
            assertFalse(other.hasPendingRequestedNavigation());
        }
    }

    /** The first request started without committing, and a newer one replaced it while getUrl() still reports the first. */
    private static WebViewDialog otherWithSupersededLiveUrl(TestPlugin plugin, boolean blankBetween) throws Exception {
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        if (blankBetween) {
            setUrlAndIdle(plugin, "other", "about:blank");
        }
        setUrlAndIdle(plugin, "other", NEWER_URL);
        assertEquals(NEXT_URL, other.getUrl());
        assertTrue(other.isUncommittedLiveUrl(NEXT_URL));
        assertEquals(NEWER_URL, currentUrl(plugin));
        return other;
    }

    @Test
    public void reactivationKeepsNewerSetUrlOverSupersededLiveUrl() throws Exception {
        for (boolean blankBetween : new boolean[] { true, false }) {
            TestPlugin plugin = pluginWithParent();
            otherWithSupersededLiveUrl(plugin, blankBetween);
            assertReactivatedOtherTargets(plugin, NEWER_URL, NEXT_URL);
        }
    }

    @Test
    public void unrelatedCloseKeepsNewerSetUrlOverSupersededLiveUrl() throws Exception {
        for (boolean blankBetween : new boolean[] { true, false }) {
            TestPlugin plugin = pluginWithParent();
            otherWithSupersededLiveUrl(plugin, blankBetween);
            close(plugin, "parent");
            assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
        }
    }

    @Test
    public void unrelatedCloseKeepsNewerSetUrlOverSupersededLiveUrlAndBackgroundSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String backgroundUrl = "https://background.example/page";
        register(plugin, "unrelated", dialogWithTrackedUrl(plugin.host, "https://unrelated.example/page"), true);
        otherWithSupersededLiveUrl(plugin, false);
        setUrlAndIdle(plugin, "parent", backgroundUrl);
        assertEquals(backgroundUrl, requestedUrl(plugin, "parent"));

        close(plugin, "unrelated");
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
        assertEquals("other", currentUrlWebViewId(plugin));
    }

    @Test
    public void unrelatedCloseKeepsQueuedSetUrlOverSupersededLiveUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String queuedUrl = "https://queued.example/page";
        otherWithSupersededLiveUrl(plugin, false);
        TestCall closeParent = callWithId("parent");
        TestCall setUrl = setUrlCall("other", queuedUrl);
        runOnPluginThread(() -> {
            plugin.close(closeParent);
            plugin.setUrl(setUrl);
        });
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(closeParent.resolved);
        assertTrue(setUrl.resolved);
        assertClearCookiesClearsOnly(plugin, queuedUrl, NEXT_URL);
        assertEquals(queuedUrl, currentUrl(plugin));
    }

    @Test
    public void liveUrlOfCurrentPendingRequestAndItsRedirectsStaysTheTarget() throws Exception {
        String redirectedUrl = "https://redirected.example/final";
        // The last one is a redirect back to the URL of the replaced request.
        for (String liveUrl : new String[] { NEWER_URL, redirectedUrl, NEXT_URL }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithSupersededLiveUrl(plugin, false);
            WebView view = other.getManagedWebView();
            if (!liveUrl.equals(NEWER_URL)) {
                view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(liveUrl, true));
            }
            startPage(other, liveUrl);
            assertTrue(other.hasPendingRequestedNavigation());
            assertTrue(other.isUncommittedLiveUrl(liveUrl));
            assertReactivatedOtherTargets(plugin, liveUrl, OWN_URL);
            close(plugin, "parent");
            assertClearCookiesClearsOnly(plugin, liveUrl, OWN_URL);
        }
    }

    @Test
    public void redirectToAnotherPageDoesNotLetSupersededFinishConfirmNewerSetUrl() throws Exception {
        String redirectedUrl = "https://redirect.example/page";
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        setUrlAndIdle(plugin, "other", NEWER_URL);
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(redirectedUrl, true));
        commitPage(other, NEXT_URL);
        finishPage(other, NEXT_URL);
        assertTrue(other.hasPendingRequestedNavigation());
        ((UrlTrackingWebView) view).trackedUrl = redirectedUrl;
        String popupId = openPopup(plugin, other);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, redirectedUrl);

        startPage(other, redirectedUrl);
        commitPage(other, redirectedUrl);
        assertFalse(other.hasPendingRequestedNavigation());
        assertReactivatedOtherTargets(plugin, redirectedUrl, NEXT_URL);
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, redirectedUrl);
    }

    @Test
    public void redirectThroughAnotherPageBackToSupersededUrlIsConfirmed() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        setUrlAndIdle(plugin, "other", NEWER_URL);
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest("https://redirect.example/page", true));
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(NEXT_URL, true));
        commitPage(other, NEXT_URL);
        finishPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, NEXT_URL, NEWER_URL);
    }

    /** Queues close(parent) followed by setUrl(url) for the active WebView, before the main thread runs either of them. */
    private static void queueParentCloseAndSetUrl(TestPlugin plugin, String url) throws Exception {
        TestCall closeParent = callWithId("parent");
        TestCall setUrl = setUrlCall("other", url);
        runOnPluginThread(() -> {
            plugin.close(closeParent);
            plugin.setUrl(setUrl);
        });
        // The close runs first and must not touch the newer publication.
        ShadowLooper.shadowMainLooper().runOneTask();
        assertTrue(closeParent.resolved);
        assertFalse(setUrl.resolved);
        assertEquals(url, currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(setUrl.resolved);
    }

    @Test
    public void queuedUnrelatedCloseKeepsNewerSetUrlOverStartedRequest() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        queueParentCloseAndSetUrl(plugin, NEWER_URL);
        assertTrue(other.isSupersededLiveUrl(NEXT_URL));
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void queuedUnrelatedCloseKeepsExplicitBlankOverStartedRequest() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        queueParentCloseAndSetUrl(plugin, "about:blank");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        commitPage(other, "about:blank");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void unrelatedCloseAfterSetUrlWasAppliedStillFollowsTheLiveUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        otherWithPendingSetUrl(plugin);
        assertEquals(NEXT_URL, currentUrl(plugin));
        close(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void supersededCommitInWebViewFormDoesNotConfirmNewerSetUrl() throws Exception {
        String[][] urls = {
            { "https://b\u00fccher.example/page", "https://xn--bcher-kva.example/page" },
            { "https://stra\u00dfe.example/page", "https://xn--strae-oqa.example/page" },
            { "https://next.example/page?q=\u00e9", "https://next.example/page?q=%C3%A9" },
            { "https://b\u00fccher.example:443/page?q=a b", "https://xn--bcher-kva.example/page?q=a%20b" }
        };
        for (String[] url : urls) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithPendingSetUrl(plugin, url[0]);
            setUrlAndIdle(plugin, "other", NEWER_URL);
            commitPage(other, url[1]);
            finishPage(other, url[1]);
            assertPopupOfSupersededPageInheritsIt(plugin, other, url[1]);
        }
    }

    @Test
    public void internationalizedHostKeepsItsNonDefaultPort() {
        assertEquals(
            "https://xn--bcher-kva.example:8443/page",
            BundledAssetSupport.canonicalHistoryUrl("https://B\u00fccher.example:8443/page")
        );
        assertEquals("http://xn--bcher-kva.example/page", BundledAssetSupport.canonicalHistoryUrl("http://b%C3%BCcher.example:80/page"));
    }

    @Test
    public void blockedRedirectToSupersededUrlDoesNotBelongToNewerSetUrl() throws Exception {
        for (boolean blocked : new boolean[] { true, false }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithSupersededLiveUrl(plugin, false);
            if (blocked) {
                other.getOptions().setBlockedHosts(Collections.singletonList("next.example"));
            }
            WebView view = other.getManagedWebView();
            assertEquals(blocked, view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(NEXT_URL, true)));
            assertEquals(blocked, other.isSupersededLiveUrl(NEXT_URL));
            close(plugin, "parent");
            // An allowed redirect makes the live URL part of the newer request.
            assertClearCookiesClearsOnly(plugin, blocked ? NEWER_URL : NEXT_URL, blocked ? NEXT_URL : NEWER_URL);
        }
    }

    @Test
    public void blockedLinkToSupersededUrlDoesNotLetItsLateCommitConfirmNewerSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        setUrlAndIdle(plugin, "other", NEWER_URL);
        other.getOptions().setBlockedHosts(Collections.singletonList("next.example"));
        WebView view = other.getManagedWebView();
        assertTrue(view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(NEXT_URL)));
        commitPage(other, NEXT_URL);
        finishPage(other, NEXT_URL);
        assertPopupOfSupersededPageInheritsIt(plugin, other, NEXT_URL);
    }

    @Test
    public void redirectToRefusedIntentWithFallbackToOriginalRetiresPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        other.getOptions().setRestrictIntentToBrowsable(true);
        WebView view = other.getManagedWebView();
        // An activity that is not exported, so the intent is refused.
        ShadowPackageManager packageManager = Shadow.extract(view.getContext().getPackageManager());
        ComponentName component = new ComponentName("com.example.closed", "com.example.closed.HiddenActivity");
        packageManager.addActivityIfNotPresent(component).exported = false;
        IntentFilter filter = new IntentFilter(Intent.ACTION_VIEW);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        filter.addCategory(Intent.CATEGORY_BROWSABLE);
        filter.addDataScheme("closed");
        packageManager.addIntentFilterForActivity(component, filter);
        String intent = "intent://open#Intent;scheme=closed;S.browser_fallback_url=" + Uri.encode(OWN_URL) + ";end";
        assertTrue(view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(intent, true)));
        ShadowLooper.shadowMainLooper().idle();
        commitPage(other, OWN_URL);
        finishPage(other, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void redirectToAnotherPageDoesNotLetLateFinishOfOriginalRetireSetUrl() throws Exception {
        String redirectedUrl = "https://redirect.example/page";
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        assertFalse(view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(redirectedUrl, true)));
        // The callbacks of the original page arrive late, while it is still the live URL.
        commitPage(other, OWN_URL);
        finishPage(other, OWN_URL);
        assertTrue(other.hasPendingRequestedNavigation());
        ((UrlTrackingWebView) view).trackedUrl = redirectedUrl;
        assertTrue(other.isUncommittedLiveUrl(redirectedUrl));
        openPopup(plugin, other);
        assertClearCookiesClearsOnly(plugin, OWN_URL, redirectedUrl);

        commitPage(other, redirectedUrl);
        assertFalse(other.hasPendingRequestedNavigation());
        assertReactivatedOtherTargets(plugin, redirectedUrl, OWN_URL);
    }

    @Test
    public void redirectThroughAnotherPageBackToOriginalRetiresPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest("https://redirect.example/page", true));
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(OWN_URL, true));
        commitPage(other, OWN_URL);
        finishPage(other, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());
    }

    @Test
    public void firstLoadThatOnlyStartedIsNotConfirmedByUnrelatedClose() throws Exception {
        for (boolean committed : new boolean[] { false, true }) {
            TestPlugin plugin = pluginWithParent();
            publishCurrentUrl(plugin, NEXT_URL, "other");
            WebViewDialog other = dialogWithTrackedUrl(plugin.host, NEXT_URL, null);
            other.getOptions().setTitle("Other");
            register(plugin, "other", other, true);
            connectCallbacks(plugin, other);
            installWebViewClient(other);
            startPage(other, NEXT_URL);
            if (committed) {
                commitPage(other, NEXT_URL);
            }
            close(plugin, "parent");
            assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);

            exitRenderer(other);
            if (committed) {
                assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
            } else {
                assertEquals("", other.getLastCommittedUrl());
                assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
            }
        }
    }

    /** The parent is active, and the other WebView has not loaded any page yet. */
    private static WebViewDialog inactiveOtherWithoutPage(TestPlugin plugin) throws Exception {
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, "about:blank");
        other.getOptions().setTitle("Other");
        register(plugin, "other", other, false);
        connectCallbacks(plugin, other);
        installWebViewClient(other);
        assertEquals("parent", activeWebViewId(plugin));
        return other;
    }

    @Test
    public void setUrlOfInactiveWebViewKeepsTargetOfActiveOneUntilActivated() throws Exception {
        for (boolean committed : new boolean[] { false, true }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = inactiveOtherWithoutPage(plugin);
            setUrlAndIdle(plugin, "other", NEXT_URL);
            assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
            if (committed) {
                startPage(other, NEXT_URL);
                commitPage(other, NEXT_URL);
                assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
            }
            show(plugin, "other");
            assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
            show(plugin, "parent");
            assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        }
    }

    @Test
    public void queuedSetUrlOfInactiveWebViewIsNeverTheTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        inactiveOtherWithoutPage(plugin);
        TestCall setUrl = setUrlCall("other", NEXT_URL);
        runOnPluginThread(() -> plugin.setUrl(setUrl));
        assertFalse(setUrl.resolved);
        CookieManager.getInstance().setCookie(PARENT_URL, "session=target");
        CookieManager.getInstance().setCookie(NEXT_URL, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertEquals("session=del", CookieManager.getInstance().getCookie(PARENT_URL));
        assertEquals("session=other", CookieManager.getInstance().getCookie(NEXT_URL));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(setUrl.resolved);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void setUrlOfInactiveWebViewKeepsEveryKindOfActiveTarget() throws Exception {
        String tabUrl = "https://tab.example/page";
        TestPlugin plugin = pluginWithParent();
        inactiveOtherWithoutPage(plugin);
        publishCurrentUrl(plugin, tabUrl, null);
        setUrlAndIdle(plugin, "other", NEXT_URL);
        setUrlAndIdle(plugin, "other", NEWER_URL);
        assertClearCookiesClearsOnly(plugin, tabUrl, NEWER_URL);
        // Closing the inactive WebView leaves the target alone, too.
        close(plugin, "other");
        assertEquals(tabUrl, currentUrl(plugin));

        // A pending request of the active WebView stays the target.
        plugin = pluginWithParent();
        inactiveOtherWithoutPage(plugin);
        setUrlAndIdle(plugin, "parent", tabUrl);
        setUrlAndIdle(plugin, "other", NEXT_URL);
        assertClearCookiesClearsOnly(plugin, tabUrl, NEXT_URL);

        // An explicit about:blank of the active WebView still returns to its page while the other request is queued.
        TestCall blank = setUrlCall("parent", "about:blank");
        TestCall setUrl = setUrlCall("other", NEWER_URL);
        TestPlugin queued = plugin;
        runOnPluginThread(() -> {
            queued.setUrl(blank);
            queued.setUrl(setUrl);
        });
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(blank.resolved);
        assertTrue(setUrl.resolved);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEWER_URL);
    }

    @Test
    public void queuedCloseShowAndSetUrlOfInactiveWebViewTargetsTheRequestedUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        inactiveOtherWithoutPage(plugin);
        register(plugin, "unrelated", dialogWithTrackedUrl(plugin.host, "https://unrelated.example/page"), false);
        TestCall closeUnrelated = callWithId("unrelated");
        TestCall activate = callWithId("other");
        TestCall setUrl = setUrlCall("other", NEXT_URL);
        runOnPluginThread(() -> {
            plugin.close(closeUnrelated);
            plugin.show(activate);
            plugin.setUrl(setUrl);
        });
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(activate.resolved);
        assertTrue(setUrl.resolved);
        assertEquals("other", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void closeActiveWebViewUsesCommittedPageOfReplacementThatReturnedToBlank() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = inactiveOtherWithoutPage(plugin);
        show(plugin, "other");
        commitPage(other, OWN_URL);
        commitPage(other, "about:blank");
        register(plugin, "top", dialogWithTrackedUrl(plugin.host, "https://top.example/page"), true);
        setUrlAndIdle(plugin, "parent", NEXT_URL);
        close(plugin, "top");

        assertEquals("other", activeWebViewId(plugin));
        assertEquals(OWN_URL, other.getLastCommittedUrl());
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void closeActiveWebViewUsesInheritedPageOfBlankPopupReplacementOverSetUrlOfItsOpener() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        register(plugin, "top", dialogWithTrackedUrl(plugin.host, "https://top.example/page"), true);
        setUrlAndIdle(plugin, "parent", NEXT_URL);
        close(plugin, "top");

        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void rendererExitBeforeFirstCommitDropsUrlInheritedByBlankPopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, NEXT_URL, null);
        other.getOptions().setTitle("Other");
        publishCurrentUrl(plugin, NEXT_URL, "other");
        register(plugin, "other", other, true);
        connectCallbacks(plugin, other);
        installWebViewClient(other);
        startPage(other, NEXT_URL);
        openPopup(plugin, other);
        assertTrue(other.isFirstLoadUncommitted());
        exitRenderer(other);

        assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
    }

    @Test
    public void nestedPopupOfPopupBeforeItsFirstCommitInheritsThePageOfTheFirstOpener() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = plugin.getDialog(openPopup(plugin, plugin.getDialog("parent")));
        popup.getOptions().setTitle("Popup");
        // getUrl() reports the page before it commits.
        reportLiveUrl(popup.getManagedWebView(), NEXT_URL);
        popup.getManagedWebView().getWebViewClient().onPageStarted(popup.getManagedWebView(), NEXT_URL, null);
        assertTrue(popup.isFirstLoadUncommitted());
        openPopup(plugin, popup);

        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    private static void assertSupersededCommitKeepsNewerSetUrl(String requestedUrl, String webViewUrl) throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin, requestedUrl);
        setUrlAndIdle(plugin, "other", NEWER_URL);
        commitPage(other, webViewUrl);
        finishPage(other, webViewUrl);
        // getUrl() reports the newer request before it commits.
        ((UrlTrackingWebView) other.getManagedWebView()).trackedUrl = NEWER_URL;
        openPopup(plugin, other);

        assertClearCookiesClearsOnly(plugin, webViewUrl, NEWER_URL);
    }

    @Test
    public void supersededCommitWithCompressedIpv6DoesNotConfirmNewerSetUrl() throws Exception {
        assertSupersededCommitKeepsNewerSetUrl("https://[2001:0db8:0:0:0:0:0:1]/page", "https://[2001:db8::1]/page");
    }

    @Test
    public void supersededCommitWithExpandedIpv4DoesNotConfirmNewerSetUrl() throws Exception {
        assertSupersededCommitKeepsNewerSetUrl("https://127.1/page", "https://127.0.0.1/page");
        // Fullwidth digits.
        assertSupersededCommitKeepsNewerSetUrl("https://\uff11\uff12\uff17.1/page", "https://127.0.0.1/page");
    }

    @Test
    public void supersededCommitWithParentSegmentsAboveRootDoesNotConfirmNewerSetUrl() throws Exception {
        assertSupersededCommitKeepsNewerSetUrl("https://next.example/../../page", "https://next.example/page");
    }

    private interface Activation {
        void run(TestPlugin plugin, PluginCall call) throws Exception;
    }

    private static void assertQueuedActivationTargetsActivatedOverSetUrlOfFormerActive(Activation activation) throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", layerDialog(plugin.host, OWN_URL), false);
        TestCall activate = callWithId("other");
        TestCall setUrl = setUrlCall("parent", NEXT_URL);
        runOnPluginThread(() -> {
            try {
                activation.run(plugin, activate);
            } catch (Exception error) {
                throw new AssertionError(error);
            }
            plugin.setUrl(setUrl);
        });
        ShadowLooper.shadowMainLooper().idle();

        assertTrue(activate.resolved);
        assertTrue(setUrl.resolved);
        assertEquals("other", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void queuedShowTargetsActivatedWebViewOverNewerSetUrlOfFormerActiveOne() throws Exception {
        assertQueuedActivationTargetsActivatedOverSetUrlOfFormerActive(TestPlugin::show);
    }

    @Test
    public void queuedSendToBackTargetsActivatedWebViewOverNewerSetUrlOfFormerActiveOne() throws Exception {
        assertQueuedActivationTargetsActivatedOverSetUrlOfFormerActive(TestPlugin::sendToBack);
    }

    @Test
    public void queuedBringToFrontTargetsActivatedWebViewOverNewerSetUrlOfFormerActiveOne() throws Exception {
        assertQueuedActivationTargetsActivatedOverSetUrlOfFormerActive(TestPlugin::bringToFront);
    }

    @Test
    public void queuedShowTargetsActivatedWebViewOverSetUrlsOfFormerActiveAndInactiveOnes() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        register(plugin, "third", dialogWithTrackedUrl(plugin.host, "https://third.example/page"), false);
        runOnPluginThread(() -> {
            plugin.show(callWithId("other"));
            plugin.setUrl(setUrlCall("parent", NEXT_URL));
            plugin.setUrl(setUrlCall("third", NEWER_URL));
        });
        ShadowLooper.shadowMainLooper().idle();

        assertEquals("other", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEWER_URL);
    }

    @Test
    public void queuedShowsKeepNewerSetUrlOfTheWebViewActivatedLast() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        runOnPluginThread(() -> {
            plugin.show(callWithId("other"));
            plugin.show(callWithId("parent"));
            plugin.setUrl(setUrlCall("parent", NEXT_URL));
        });
        ShadowLooper.shadowMainLooper().idle();

        assertEquals("parent", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void queuedOpenWebViewRegistrationTargetsItsUrlOverNewerSetUrlOfFormerActiveOne() throws Exception {
        TestPlugin plugin = pluginWithParent();
        publishCurrentUrl(plugin, OWN_URL, "queued");
        runOnPluginThread(() -> plugin.setUrl(setUrlCall("parent", NEXT_URL)));
        register(plugin, "queued", dialogWithTrackedUrl(plugin.host, OWN_URL, null), true);
        ShadowLooper.shadowMainLooper().idle();

        assertEquals("queued", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void setUrlOfInactiveOpenerKeepsInheritedUrlOfActiveBlankPopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        parent.getOptions().setTitle("Parent");
        installWebViewClient(parent);
        commitPage(parent, PARENT_URL);
        String popupId = openPopup(plugin, parent);
        setUrlAndIdle(plugin, "parent", NEXT_URL);
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void popupOpenedWhileInactiveSetUrlIsPendingInheritsItsOpener() throws Exception {
        TestPlugin plugin = pluginWithParent();
        inactiveOtherWithoutPage(plugin);
        setUrlAndIdle(plugin, "other", NEXT_URL);
        openPopup(plugin, plugin.getDialog("parent"));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void rendererExitOfActiveWebViewReplacesUncommittedSetUrlWithItsCommittedPage() throws Exception {
        for (boolean started : new boolean[] { false, true }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithPendingSetUrl(plugin);
            if (started) {
                startPage(other, NEXT_URL);
            }
            assertEquals(NEXT_URL, currentUrl(plugin));

            exitRenderer(other);
            assertEquals("other", activeWebViewId(plugin));
            assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
            close(plugin, "other");
            assertEquals(PARENT_URL, currentUrl(plugin));
        }
    }

    @Test
    public void rendererExitOfActiveWebViewDropsUrlThatNeverCommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        // openWebView() publishes its URL before it registers the WebView, whose first page never commits.
        publishCurrentUrl(plugin, NEXT_URL, "other");
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, NEXT_URL, null);
        register(plugin, "other", other, true);
        connectCallbacks(plugin, other);
        assertEquals(NEXT_URL, currentUrl(plugin));

        exitRenderer(other);
        assertEquals("other", activeWebViewId(plugin));
        assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
        assertEquals("", currentUrl(plugin));
    }

    @Test
    public void rendererExitOfActiveWebViewKeepsCommittedSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);

        exitRenderer(other);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void popupWhileBlankSupersedesStartedRequest() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        assertTrue(other.isUncommittedLiveUrl(NEXT_URL));
        setUrlAndIdle(plugin, "other", "about:blank");
        assertEquals(OWN_URL, other.getLastCommittedUrl());
        assertEquals(NEXT_URL, other.getUrl());
        String id = openPopup(plugin, other);
        commitPage(other, "about:blank");
        show(plugin, "parent");
        show(plugin, id);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void blankThatSupersedesStartedRequestTargetsCommittedPageBeforeItCommits() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        setUrlAndIdle(plugin, "other", "about:blank");
        assertEquals(NEXT_URL, other.getUrl());
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void setUrlAfterUncommittedBlankKeepsCanceledRequestUnconfirmed() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        setUrlAndIdle(plugin, "other", "about:blank");
        setUrlAndIdle(plugin, "other", NEWER_URL);
        assertEquals(NEXT_URL, other.getUrl());
        assertTrue(other.isUncommittedLiveUrl(NEXT_URL));
        String popupId = openPopup(plugin, other);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        show(plugin, "parent");
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);

        // The canceled request did commit after all, but it confirms nothing about the newest one.
        commitPage(other, NEXT_URL);
        assertPopupOfSupersededPageInheritsIt(plugin, other, NEXT_URL);
    }

    @Test
    public void requestThatCommitsAfterBlankSupersededItIsInherited() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        setUrlAndIdle(plugin, "other", "about:blank");
        commitPage(other, NEXT_URL);
        assertFalse(other.isUncommittedLiveUrl(NEXT_URL));
        openPopup(plugin, other);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void popupOfStartedButUncommittedRequestInheritsCommittedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        startPage(other, NEXT_URL);
        openPopup(plugin, other);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void explicitBlankTargetsCommittedPageWithoutReactivation() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        setUrlAndIdle(plugin, "other", "about:blank");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        commitPage(other, "about:blank");
        finishPage(other, "about:blank");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void explicitBlankOfPopupTargetsInheritedPageWithoutReactivation() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        setUrlAndIdle(plugin, popupId, NEXT_URL);
        setUrlAndIdle(plugin, popupId, "about:blank");
        commitPage(plugin.getDialog(popupId), "about:blank");
        assertEquals(popupId, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void explicitBlankOfInactiveWebViewTargetsActiveOne() throws Exception {
        TestPlugin plugin = pluginWithParent();
        otherWithPendingSetUrl(plugin);
        show(plugin, "parent");
        setUrlAndIdle(plugin, "other", "about:blank");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);
    }

    @Test
    public void explicitBlankKeepsNewerPublications() throws Exception {
        String tabUrl = "https://tab.example/page";
        TestPlugin plugin = pluginWithParent();
        otherWithPendingSetUrl(plugin);
        runOnPluginThread(() -> {
            plugin.setUrl(setUrlCall("other", "about:blank"));
            plugin.setUrl(setUrlCall("other", NEWER_URL));
        });
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(NEWER_URL, currentUrl(plugin));

        TestCall blank = setUrlCall("other", "about:blank");
        runOnPluginThread(() -> plugin.setUrl(blank));
        publishCurrentUrl(plugin, tabUrl, null);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(blank.resolved);
        assertEquals(tabUrl, currentUrl(plugin));
    }

    @Test
    public void lateBlankCallbackKeepsPublishedSetUrlWithoutReactivation() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        for (String blankUrl : new String[] { "about:blank", "about:blank#section" }) {
            commitPage(other, blankUrl);
            assertTrue(other.hasPendingRequestedNavigation());
            assertEquals(NEXT_URL, currentUrl(plugin));
        }
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void explicitBlankWithFragmentOrQueryKeepsCommittedPage() throws Exception {
        for (String blankUrl : new String[] { "about:blank#section", "about:blank?mode=test", " About:Blank?mode=test#section " }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithPendingSetUrl(plugin);
            setUrlAndIdle(plugin, "other", blankUrl);
            assertFalse(other.hasPendingRequestedNavigation());
            commitPage(other, blankUrl.trim());
            assertEquals(OWN_URL, other.getLastCommittedUrl());
            assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
            assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
        }
    }

    @Test
    public void popupThatReportsBlankFragmentKeepsInheritedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        WebViewDialog popup = plugin.getDialog(popupId);
        for (String blankUrl : new String[] { "about:blank#section", "about:blank" }) {
            commitPage(popup, blankUrl);
            assertEquals("", popup.getLastCommittedUrl());
            show(plugin, "parent");
            show(plugin, popupId);
            assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        }
    }

    @Test
    public void usableUrlTreatsOnlyTheBlankPageAsEmpty() {
        for (String blankUrl : new String[] {
            "about:blank",
            " ABOUT:blank ",
            "about:blank#",
            "about:blank?a=b",
            "about:blank#a?b",
            "",
            " "
        }) {
            assertEquals("", CapgoInAppBrowserPlugin.usableUrl(blankUrl));
        }
        assertEquals("", CapgoInAppBrowserPlugin.usableUrl(null));
        for (String url : new String[] { "about:blankly", "about:srcdoc", "https://own.example/about:blank", OWN_URL }) {
            assertEquals(url, CapgoInAppBrowserPlugin.usableUrl(url));
        }
    }

    @Test
    public void explicitBlankAfterHtmlDataUrlKeepsCommittedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin, "data:text/html;base64,PHA+aGk8L3A+");
        commitPage(other, "about:blank");
        finishPage(other, "about:blank");
        setUrlAndIdle(plugin, "other", "about:blank");
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void setUrlAfterPaddedBlankThatRedirectsTwiceToOriginalTargetsOriginal() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        setUrlAndIdle(plugin, "other", "  About:BLANK ");
        setUrlAndIdle(plugin, "other", NEWER_URL);
        commitPage(other, "about:blank");
        assertTrue(other.hasPendingRequestedNavigation());
        for (String redirectUrl : new String[] { "https://hop.example/", OWN_URL }) {
            view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(redirectUrl, true));
        }
        commitPage(other, OWN_URL);
        finishPage(other, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        commitPage(other, "about:blank");
        assertReactivatedOtherTargets(plugin, OWN_URL, NEWER_URL);
    }

    @Test
    public void closeIntermediateBlankOpenerClearsInheritedUrlOfActivePopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        String nestedId = openPopup(plugin, plugin.getDialog(popupId));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);

        close(plugin, popupId);
        assertNull(plugin.getDialog(popupId));
        assertRejectsNowAndAfterReactivation(plugin, nestedId, PARENT_URL);
    }

    @Test
    public void closeDistantIntermediateBlankOpenerClearsInheritedUrlOfActivePopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String firstId = openPopup(plugin, plugin.getDialog("parent"));
        String secondId = openPopup(plugin, plugin.getDialog(firstId));
        String thirdId = openPopup(plugin, plugin.getDialog(secondId));
        // Requested in an opener, so it is not a target of its own once the chain is broken.
        plugin.setUrl(setUrlCall(secondId, NEXT_URL));
        ShadowLooper.shadowMainLooper().idle();

        close(plugin, firstId);
        assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
        assertRejectsNowAndAfterReactivation(plugin, thirdId, PARENT_URL);
    }

    @Test
    public void closeActiveIntermediateBlankOpenerClearsInheritedUrlOfItsPopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String popupId = openPopup(plugin, plugin.getDialog("parent"));
        String nestedId = openPopup(plugin, plugin.getDialog(popupId));
        show(plugin, popupId);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);

        close(plugin, popupId);
        assertRejectsNowAndAfterReactivation(plugin, nestedId, PARENT_URL);
    }

    @Test
    public void closeIntermediateBlankOpenerKeepsUnrelatedUrls() throws Exception {
        String unrelatedUrl = "https://unrelated.example/page";
        // Custom Tab and pending openWebView().
        for (String source : new String[] { null, "pending" }) {
            TestPlugin plugin = pluginWithParent();
            register(plugin, "X", dialogWithTrackedUrl(plugin.host, "https://x.example/page"), false);
            String popupId = openPopup(plugin, plugin.getDialog("parent"));
            String nestedId = openPopup(plugin, plugin.getDialog(popupId));
            publishCurrentUrl(plugin, unrelatedUrl, source);

            close(plugin, popupId);
            assertEquals(nestedId, activeWebViewId(plugin));
            assertClearCookiesClearsOnly(plugin, unrelatedUrl, PARENT_URL);
        }
    }

    @Test
    public void closeUnrelatedWebViewKeepsInheritedUrlOfNestedPopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        String siblingId = openPopup(plugin, parent);
        String popupId = openPopup(plugin, parent);
        openPopup(plugin, plugin.getDialog(popupId));

        close(plugin, siblingId);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void destroyClearsRegistryUnderTheSameLockAsReadsFromOtherThreads() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        TestCall setUrl = setUrlCall("A", "https://a.example/requested");
        AtomicReference<Throwable> readerError = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                plugin.setUrl(setUrl);
            } catch (Throwable error) {
                readerError.set(error);
            }
        });
        reader.setDaemon(true);
        AtomicBoolean clearing = new AtomicBoolean();
        AtomicBoolean readDuringClear = new AtomicBoolean();
        HashMap<String, WebViewDialog> registry = new HashMap<>() {
            @Override
            public void clear() {
                clearing.set(true);
                reader.start();
                // The clear stays unfinished until the read waits for it or is done without it.
                awaitBlockedOrTerminated(reader);
                super.clear();
                clearing.set(false);
            }

            @Override
            public WebViewDialog get(Object key) {
                if (clearing.get()) {
                    readDuringClear.set(true);
                }
                return super.get(key);
            }
        };
        Field registryField = CapgoInAppBrowserPlugin.class.getDeclaredField("webViewDialogs");
        registryField.setAccessible(true);
        registryField.set(plugin, registry);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        plugin.handleOnDestroy();
        joinWithinLimit(reader);

        assertNull(readerError.get());
        assertFalse("setUrl() read the registry while it was being cleared", readDuringClear.get());
        assertTrue(registry.isEmpty());
        assertEquals("WebView is not initialized", setUrl.rejection);
    }

    @Test
    public void blankOpenWebViewKeepsClearCookiesTargetAfterQueuedClose() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String survivorUrl = "https://b.example/page";
        register(plugin, "B", dialogWithTrackedUrl(activity, survivorUrl), true);
        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);

        TestCall close = callWithId("A");
        TestCall openWebView = callWithUrl("   ");
        runOnPluginThread(() -> {
            plugin.close(close);
            plugin.openWebView(openWebView);
        });
        // Runs only the queued close, before any registration that openWebView queued.
        ShadowLooper.shadowMainLooper().runOneTask();
        assertTrue(close.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(survivorUrl, currentUrl(plugin));
        assertEquals("Invalid URL", openWebView.rejection);

        CookieManager.getInstance().setCookie(survivorUrl, "session=secret");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertNull(clear.rejection);
        assertEquals("session=del", CookieManager.getInstance().getCookie(survivorUrl));
    }

    @Test
    public void unregisterLastWebViewClearsUrlItSupplied() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String url = "https://a.example/page";

        register(plugin, "A", dialogWithTrackedUrl(activity, url), true);
        assertEquals(url, currentUrl(plugin));

        unregister(plugin, "A");
        assertNull(activeWebViewId(plugin));
        assertEquals("", currentUrl(plugin));
        assertNull(currentUrlWebViewId(plugin));

        CookieManager.getInstance().setCookie(url, "session=secret");
        TestCall call = new TestCall(new JSObject());
        plugin.clearCookies(call);
        ShadowLooper.shadowMainLooper().idle();

        assertEquals("Invalid URL", call.rejection);
        assertEquals("session=secret", CookieManager.getInstance().getCookie(url));
    }

    @Test
    public void unregisterLastWebViewKeepsUrlItDidNotSupply() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        register(plugin, "A", dialogWithTrackedUrl(activity, "https://a.example/page"), true);
        publishCurrentUrl(plugin, "https://opened.example/page", null);

        unregister(plugin, "A");
        assertNull(activeWebViewId(plugin));
        assertEquals("https://opened.example/page", currentUrl(plugin));
    }

    @Test
    public void sendToBackAndBringToFrontSyncCurrentUrl() throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        register(plugin, "B", layerDialog(activity, "https://b.example/page"), true);
        register(plugin, "A", layerDialog(activity, "https://a.example/page"), true);
        setCurrentUrl(plugin, "https://a.example/page");
        assertEquals("https://a.example/page", currentUrl(plugin));

        TestCall sendToBack = callWithId("B");
        plugin.sendToBack(sendToBack);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(sendToBack.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals("https://b.example/page", currentUrl(plugin));

        TestCall bringToFront = callWithId("A");
        plugin.bringToFront(bringToFront);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(bringToFront.resolved);
        assertEquals("A", activeWebViewId(plugin));
        assertEquals("https://a.example/page", currentUrl(plugin));
    }

    private static void assertQueuedActivationIgnoresSetUrlOfDismissedWebView(BiConsumer<TestPlugin, PluginCall> activation)
        throws Exception {
        assertQueuedActivationFollowsLiveUrl(activation, true);
    }

    private static void assertQueuedActivationIgnoresSetUrlBeforeRendererExit(BiConsumer<TestPlugin, PluginCall> activation)
        throws Exception {
        assertQueuedActivationFollowsLiveUrl(activation, false);
    }

    /** Queues the activation of B, then calls setUrl() for C, whose renderer exits before that call or right after it. */
    private static void assertQueuedActivationFollowsLiveUrl(BiConsumer<TestPlugin, PluginCall> activation, boolean exitBeforeSetUrl)
        throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String liveUrl = "https://b.example/page";
        String requestedUrl = "https://c.example/requested";
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://c.example/page");
        register(plugin, "C", crashed, true);
        register(plugin, "B", layerDialog(activity, liveUrl), true);
        register(plugin, "A", layerDialog(activity, "https://a.example/page"), true);
        if (exitBeforeSetUrl) {
            exitRenderer(crashed);
        }

        TestCall activate = callWithId("B");
        TestCall setUrl = setUrlCall("C", requestedUrl);
        runOnPluginThread(() -> {
            activation.accept(plugin, activate);
            plugin.setUrl(setUrl);
        });
        if (!exitBeforeSetUrl) {
            assertEquals(requestedUrl, requestedUrl(plugin, "C"));
            exitRenderer(crashed);
        }
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(activate.resolved);
        assertTrue(setUrl.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(liveUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(liveUrl, "session=live");
        CookieManager.getInstance().setCookie(requestedUrl, "session=requested");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertNull(clear.rejection);
        assertEquals("session=del", CookieManager.getInstance().getCookie(liveUrl));
        assertEquals("session=requested", CookieManager.getInstance().getCookie(requestedUrl));
    }

    /** Makes the call from another thread while the registry is in the middle of adding or removing an unrelated WebView. */
    private static void assertCallSucceedsDuringRegistryChange(boolean removal, TestCall call, BiConsumer<TestPlugin, PluginCall> method)
        throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        PausingRegistry registry = new PausingRegistry("other");
        Field registryField = CapgoInAppBrowserPlugin.class.getDeclaredField("webViewDialogs");
        registryField.setAccessible(true);
        registryField.set(plugin, registry);
        register(plugin, "target", dialogWithTrackedUrl(activity, "https://target.example/page"), true);
        WebViewDialog other = dialogWithTrackedUrl(activity, "https://other.example/page");
        if (removal) {
            registry.addWithoutPause("other", other);
        }

        AtomicReference<Throwable> threadError = new AtomicReference<>();
        Thread change = new Thread(() -> {
            try {
                if (removal) {
                    unregister(plugin, "other");
                } else {
                    register(plugin, "other", other, false);
                }
            } catch (Throwable error) {
                threadError.set(error);
            }
        });
        Thread pluginThread = new Thread(() -> {
            try {
                method.accept(plugin, call);
            } catch (Throwable error) {
                threadError.set(error);
            }
        });
        change.setDaemon(true);
        pluginThread.setDaemon(true);
        change.start();
        awaitWithinLimit(registry.resizing);
        pluginThread.start();
        // The change stays unfinished until the call waits for it or is done without it.
        awaitBlockedOrTerminated(pluginThread);
        registry.finishResize.countDown();
        joinWithinLimit(pluginThread);
        joinWithinLimit(change);
        ShadowLooper.shadowMainLooper().idle();

        assertNull(threadError.get());
        assertEquals(removal ? null : other, plugin.getDialog("other"));
        assertNull(call.rejection);
        assertTrue(call.resolved);
    }

    /** Runs the queued activation of B, then exits the renderer of C before or after the load that setUrl() queued. */
    private static void assertRendererExitAfterActivationRestoresLiveUrl(
        BiConsumer<TestPlugin, PluginCall> activation,
        boolean exitBeforeLoad
    ) throws Exception {
        AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        String liveUrl = "https://b.example/page";
        String requestedUrl = "https://c.example/requested";
        WebViewDialog crashed = dialogWithTrackedUrl(activity, "https://c.example/page");
        register(plugin, "C", crashed, true);
        register(plugin, "B", layerDialog(activity, liveUrl), true);
        register(plugin, "A", layerDialog(activity, "https://a.example/page"), true);
        connectCallbacks(plugin, crashed);

        TestCall activate = callWithId("B");
        TestCall setUrl = setUrlCall("C", requestedUrl);
        runOnPluginThread(() -> {
            activation.accept(plugin, activate);
            plugin.setUrl(setUrl);
        });
        // Runs only the queued activation. The newer URL stays with C while C can still load it.
        ShadowLooper.shadowMainLooper().runOneTask();
        assertTrue(activate.resolved);
        assertFalse(setUrl.resolved);
        assertEquals("B", activeWebViewId(plugin));
        assertEquals(requestedUrl, requestedUrl(plugin, "C"));
        assertEquals(liveUrl, currentUrl(plugin));

        if (exitBeforeLoad) {
            exitRenderer(crashed);
            ShadowLooper.shadowMainLooper().idle();
        } else {
            ShadowLooper.shadowMainLooper().idle();
            exitRenderer(crashed);
        }
        assertTrue(setUrl.resolved);
        assertEquals(liveUrl, currentUrl(plugin));

        CookieManager.getInstance().setCookie(liveUrl, "session=live");
        CookieManager.getInstance().setCookie(requestedUrl, "session=requested");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        assertNull(clear.rejection);
        assertEquals("session=del", CookieManager.getInstance().getCookie(liveUrl));
        assertEquals("session=requested", CookieManager.getInstance().getCookie(requestedUrl));
    }

    @Test
    public void closePopupUsesLastPageOfOpenerThatReturnedToBlank() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        installWebViewClient(parent);
        commitPage(parent, PARENT_URL);
        String id = openPopup(plugin, parent);
        commitPage(parent, NEXT_URL);
        commitPage(parent, "about:blank");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        close(plugin, id);
        assertEquals("parent", activeWebViewId(plugin));
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void queuedShowKeepsSetUrlOfActivatedWebViewOverNewerOneOfFormerActive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, OWN_URL, null);
        register(plugin, "other", other, false);
        TestCall activate = callWithId("other");
        TestCall requested = setUrlCall("other", NEXT_URL);
        TestCall old = setUrlCall("parent", NEWER_URL);
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(requested);
            plugin.setUrl(old);
        });
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(activate.resolved && requested.resolved && old.resolved);
        assertEquals("other", activeWebViewId(plugin));
        assertTrue(other.hasPendingRequestedNavigation());
        assertEquals(NEXT_URL, other.getOptions().getUrl());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void popupOfLaterPageThatOnlyStartedInheritsCommittedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        parent.getOptions().setTitle("Parent");
        installWebViewClient(parent);
        commitPage(parent, PARENT_URL);
        startPage(parent, NEXT_URL);
        assertEquals(PARENT_URL, parent.getLastCommittedUrl());
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void popupOfInactiveOpenerInheritsItsPageWhileUnrelatedWebViewLoads() throws Exception {
        TestPlugin plugin = pluginWithParent();
        publishCurrentUrl(plugin, OWN_URL, "other");
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL, null), true);
        String id = openPopup(plugin, plugin.getDialog("parent"));
        assertEquals(PARENT_URL, plugin.getDialog(id).getOptions().getInheritedUrl().url);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);
    }

    @Test
    public void popupOfLaterPageInheritsItOnceCommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        parent.getOptions().setTitle("Parent");
        installWebViewClient(parent);
        commitPage(parent, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void closePopupUsesLivePageOfNavigatedOpener() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        installWebViewClient(parent);
        commitPage(parent, PARENT_URL);
        String id = openPopup(plugin, parent);
        commitPage(parent, NEXT_URL);
        close(plugin, id);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void queuedShowKeepsSetUrlOfActivatedWebViewWithoutLiveUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL, null), false);
        runOnPluginThread(() -> {
            plugin.show(callWithId("other"));
            plugin.setUrl(setUrlCall("other", NEXT_URL));
        });
        ShadowLooper.shadowMainLooper().idle();
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void popupOfInactiveOpenerInheritsItsPageAfterUnrelatedWebViewCommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        publishCurrentUrl(plugin, OWN_URL, "other");
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, OWN_URL, null);
        register(plugin, "other", other, true);
        connectCallbacks(plugin, other);
        installWebViewClient(other);
        commitPage(other, OWN_URL);
        openPopup(plugin, plugin.getDialog("parent"));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);
    }

    @Test
    public void rendererExitAfterLaterPageOnlyStartedKeepsCommittedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = inactiveOtherWithoutPage(plugin);
        show(plugin, "other");
        commitPage(other, OWN_URL);
        startPage(other, NEXT_URL);
        close(plugin, "parent");
        assertEquals(OWN_URL, other.getLastCommittedUrl());
        exitRenderer(other);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void queuedShowKeepsSetUrlOfActivatedWebViewOverOlderOneOfFormerActive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL, null), false);
        runOnPluginThread(() -> {
            plugin.show(callWithId("other"));
            plugin.setUrl(setUrlCall("parent", NEWER_URL));
            plugin.setUrl(setUrlCall("other", NEXT_URL));
        });
        ShadowLooper.shadowMainLooper().idle();
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void popupOfInactiveOpenerInheritsItsPageWhileRealOpenWebViewLoads() throws Exception {
        TestPlugin plugin = pluginWithParent();
        plugin.host.setTheme(com.google.android.material.R.style.Theme_MaterialComponents_DayNight_NoActionBar);
        plugin.bridge = bridgeWithWebView(plugin.host);
        JSObject data = new JSObject();
        data.put("url", OWN_URL);
        TestCall open = new TestCall(data) {
            @Override
            public void resolve(JSObject result) {
                super.resolve();
            }
        };
        plugin.openWebView(open);
        assertNull(open.rejection);
        assertTrue(open.resolved);
        assertFalse("parent".equals(activeWebViewId(plugin)));
        assertEquals("", plugin.getDialog(activeWebViewId(plugin)).getLastCommittedUrl());
        String id = openPopup(plugin, plugin.getDialog("parent"));
        assertEquals(PARENT_URL, plugin.getDialog(id).getOptions().getInheritedUrl().url);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);
    }

    @Test
    public void rendererExitAfterLaterPageCommittedKeepsIt() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = inactiveOtherWithoutPage(plugin);
        show(plugin, "other");
        commitPage(other, OWN_URL);
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        close(plugin, "parent");
        exitRenderer(other);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void queuedActivationsKeepTheLatestSetUrlOfEachWebView() throws Exception {
        TestPlugin plugin = pluginWithParent();
        String firstUrl = "https://first.example/page";
        String thirdUrl = "https://third.example/requested";
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL, null), false);
        register(plugin, "third", dialogWithTrackedUrl(plugin.host, "https://third.example/initial", null), false);
        runOnPluginThread(() -> {
            plugin.show(callWithId("third"));
            plugin.show(callWithId("other"));
            plugin.setUrl(setUrlCall("other", firstUrl));
            plugin.setUrl(setUrlCall("third", thirdUrl));
            plugin.setUrl(setUrlCall("other", NEXT_URL));
            plugin.setUrl(setUrlCall("parent", NEWER_URL));
        });
        // The first activation runs before any request is loaded.
        ShadowLooper.shadowMainLooper().runOneTask();
        assertEquals("third", activeWebViewId(plugin));
        assertEquals(thirdUrl, currentUrl(plugin));
        ShadowLooper.shadowMainLooper().runOneTask();
        assertEquals("other", activeWebViewId(plugin));
        assertEquals(NEXT_URL, currentUrl(plugin));
        // Loading the replaced request does not end the newer one of the same WebView.
        ShadowLooper.shadowMainLooper().runOneTask();
        show(plugin, "other");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, firstUrl);
        show(plugin, "third");
        assertClearCookiesClearsOnly(plugin, thirdUrl, NEXT_URL);
    }

    @Test
    public void queuedShowPrefersTheNewerOfSetUrlAndCustomTab() throws Exception {
        String tabUrl = "https://tab.example/page";
        for (boolean tabIsNewer : new boolean[] { false, true }) {
            TestPlugin plugin = pluginWithParent();
            register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL, null), false);
            TestCall activate = callWithId("other");
            TestCall setUrl = setUrlCall("other", NEXT_URL);
            runOnPluginThread(() -> {
                plugin.show(activate);
                if (tabIsNewer) {
                    plugin.setUrl(setUrl);
                }
            });
            publishCurrentUrl(plugin, tabUrl, null);
            if (!tabIsNewer) {
                runOnPluginThread(() -> plugin.setUrl(setUrl));
            }
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(setUrl.resolved);
            assertEquals("other", activeWebViewId(plugin));
            assertClearCookiesClearsOnly(plugin, tabIsNewer ? tabUrl : NEXT_URL, tabIsNewer ? NEXT_URL : tabUrl);
        }
    }

    @Test
    public void popupKeepsUrlOfOpenWebViewThatIsNotRegisteredYet() throws Exception {
        TestPlugin plugin = pluginWithParent();
        publishCurrentUrl(plugin, OWN_URL, "queued");
        openPopup(plugin, plugin.getDialog("parent"));
        assertClearCookiesClearsOnly(plugin, OWN_URL, PARENT_URL);
        register(plugin, "queued", dialogWithTrackedUrl(plugin.host, OWN_URL, null), true);
        assertClearCookiesClearsOnly(plugin, OWN_URL, PARENT_URL);
    }

    @Test
    public void closePopupPrefersOwnPendingSetUrlOfReplacementWithoutPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        inactiveOtherWithoutPage(plugin);
        setUrlAndIdle(plugin, "other", OWN_URL);
        register(plugin, "top", dialogWithTrackedUrl(plugin.host, "https://top.example/page"), true);
        setUrlAndIdle(plugin, "parent", NEXT_URL);
        close(plugin, "top");
        assertEquals("other", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void closePopupUsesRequestedUrlOfOpenerWithoutLivePage() throws Exception {
        for (boolean queued : new boolean[] { false, true }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog parent = plugin.getDialog("parent");
            installWebViewClient(parent);
            commitPage(parent, PARENT_URL);
            String id = openPopup(plugin, parent);
            commitPage(parent, "about:blank");
            TestCall setUrl = setUrlCall("parent", NEXT_URL);
            if (queued) {
                TestCall closePopup = callWithId(id);
                // Opening the popup posted its own messages, which must not take the place of the queued close.
                ShadowLooper.shadowMainLooper().idle();
                runOnPluginThread(() -> {
                    plugin.close(closePopup);
                    plugin.setUrl(setUrl);
                });
                ShadowLooper.shadowMainLooper().runOneTask();
                assertFalse(setUrl.resolved);
            } else {
                setUrlAndIdle(plugin, "parent", NEXT_URL);
                close(plugin, id);
            }
            assertEquals("parent", activeWebViewId(plugin));
            assertEquals(NEXT_URL, currentUrl(plugin));
            assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        }
    }

    /** The parent committed a page, and then an ordinary navigation started without committing. */
    private static WebViewDialog parentWithStartedNavigation(TestPlugin plugin) throws Exception {
        WebViewDialog parent = plugin.getDialog("parent");
        parent.getOptions().setTitle("Parent");
        installWebViewClient(parent);
        commitPage(parent, PARENT_URL);
        startPage(parent, NEXT_URL);
        assertTrue(parent.isUncommittedLiveUrl(NEXT_URL));
        return parent;
    }

    @Test
    public void startedNavigationIsNoTargetForReactivationAndUnrelatedClose() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        WebViewDialog parent = parentWithStartedNavigation(plugin);
        show(plugin, "other");
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        close(plugin, "other");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        commitPage(parent, NEXT_URL);
        assertFalse(parent.isUncommittedLiveUrl(NEXT_URL));
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void lateCommitOfPreviousPageKeepsStartedNavigationUncommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithStartedNavigation(plugin);
        for (String late : new String[] { PARENT_URL + "#section", "about:blank" }) {
            WebView view = parent.getManagedWebView();
            view.getWebViewClient().doUpdateVisitedHistory(view, late, false);
            assertTrue(parent.isUncommittedLiveUrl(NEXT_URL));
        }
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void htmlLoadedWithBaseUrlIsCommittedByItsDataUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        WebViewDialog parent = parentWithStartedNavigation(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertFalse(parent.isUncommittedLiveUrl(NEXT_URL));
        close(plugin, "other");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void setUrlThatReplacesStartedNavigationKeepsItUncommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithStartedNavigation(plugin);
        setUrlAndIdle(plugin, "parent", NEWER_URL);
        assertEquals(PARENT_URL, parent.getConfirmedFallbackUrl());
        assertTrue(parent.isUncommittedLiveUrl(NEXT_URL));
        String id = openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        close(plugin, id);
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
        // Its late commit does not confirm the newer request.
        commitPage(parent, NEXT_URL);
        assertTrue(parent.hasPendingRequestedNavigation());
        commitPage(parent, NEWER_URL);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void explicitBlankThatReplacesStartedNavigationKeepsCommittedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithStartedNavigation(plugin);
        setUrlAndIdle(plugin, "parent", "about:blank");
        assertEquals(NEXT_URL, parent.getUrl());
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void popupWhoseFirstPageOnlyStartedKeepsInheritedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        String id = openPopup(plugin, plugin.getDialog("parent"));
        WebViewDialog popup = plugin.getDialog(id);
        popup.getOptions().setTitle("Popup");
        WebView view = popup.getManagedWebView();
        reportLiveUrl(view, NEXT_URL);
        view.getWebViewClient().onPageStarted(view, NEXT_URL, null);
        show(plugin, "parent");
        show(plugin, id);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        close(plugin, "other");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        commitPage(popup, NEXT_URL);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    /** The active popup of the parent reports its first URL and its start, but no commit. */
    private static WebViewDialog popupWithStartedFirstPage(TestPlugin plugin) throws Exception {
        WebViewDialog popup = plugin.getDialog(openPopup(plugin, plugin.getDialog("parent")));
        popup.getOptions().setTitle("Popup");
        WebView view = popup.getManagedWebView();
        reportLiveUrl(view, NEXT_URL);
        view.getWebViewClient().onPageStarted(view, NEXT_URL, null);
        assertTrue(popup.isFirstLoadUncommitted());
        return popup;
    }

    @Test
    public void closeOpenerRejectsFirstPageOfPopupThatOnlyStarted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        close(plugin, "parent");
        assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
        show(plugin, "other");
        show(plugin, popup.getInstanceId());
        assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
        close(plugin, "other");
        assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
        commitPage(popup, NEXT_URL);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void closeOpenerKeepsFirstPageThatPopupCommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        commitPage(popup, NEXT_URL);
        close(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void setUrlOfPopupWithoutOpenerIsTargetBeforeItCommits() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        close(plugin, "parent");
        setUrlAndIdle(plugin, popup.getInstanceId(), NEWER_URL);
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void popupOfPopupWithoutOpenerInheritsNoUncommittedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        close(plugin, "parent");
        openPopup(plugin, popup);
        assertClearCookiesRejectsAndKeeps(plugin, NEXT_URL);
    }

    private static WebViewDialog parentWithCommittedPage(TestPlugin plugin) throws Exception {
        WebViewDialog parent = plugin.getDialog("parent");
        parent.getOptions().setTitle("Parent");
        installWebViewClient(parent);
        commitPage(parent, PARENT_URL);
        return parent;
    }

    private static void reportStart(WebViewDialog dialog, String url) {
        WebView view = dialog.getManagedWebView();
        view.getWebViewClient().onPageStarted(view, url, null);
    }

    private static void reportHistory(WebViewDialog dialog, String url) {
        WebView view = dialog.getManagedWebView();
        view.getWebViewClient().doUpdateVisitedHistory(view, url, false);
    }

    /** getUrl() reports the later page, which must not become the page that a popup inherits. */
    private static void assertPopupInheritsParentPageOnceLive(TestPlugin plugin, WebViewDialog parent, String liveUrl) throws Exception {
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = liveUrl;
        assertEquals(PARENT_URL, parent.getLastCommittedUrl());
        assertTrue(parent.isUncommittedLiveUrl(liveUrl));
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, liveUrl);
    }

    @Test
    public void popupInheritsCommittedPageWhenStartedPageBecomesLiveLater() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        reportStart(parent, NEXT_URL);
        assertPopupInheritsParentPageOnceLive(plugin, parent, NEXT_URL);
    }

    @Test
    public void popupInheritsCommittedPageAfterLateHistoryBeforeStartedPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        reportStart(parent, NEXT_URL);
        reportHistory(parent, PARENT_URL);
        assertPopupInheritsParentPageOnceLive(plugin, parent, NEXT_URL);
    }

    @Test
    public void popupInheritsCommittedPageWhenLiveUrlIsAheadOfItsStart() throws Exception {
        TestPlugin plugin = pluginWithParent();
        assertPopupInheritsParentPageOnceLive(plugin, parentWithCommittedPage(plugin), NEXT_URL);
    }

    @Test
    public void popupInheritsCommittedPageWhenAnotherPageStartsOverTheLiveOne() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        startPage(parent, NEXT_URL);
        reportStart(parent, NEWER_URL);
        reportHistory(parent, PARENT_URL);
        assertPopupInheritsParentPageOnceLive(plugin, parent, NEXT_URL);
        // The later page may also become live without its own commit.
        show(plugin, "parent");
        assertPopupInheritsParentPageOnceLive(plugin, parent, NEWER_URL);
    }

    @Test
    public void popupInheritsLaterPageOnceItCommittedAfterLateHistory() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        reportStart(parent, NEXT_URL);
        reportHistory(parent, PARENT_URL);
        commitPage(parent, NEXT_URL);
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void setUrlSupersedesStartedPageAfterLateHistory() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        reportStart(parent, NEXT_URL);
        reportHistory(parent, PARENT_URL);
        setUrlAndIdle(plugin, "parent", NEWER_URL);
        // The late commit of the replaced page does not confirm the request.
        commitPage(parent, NEXT_URL);
        assertTrue(parent.hasPendingRequestedNavigation());
        commitPage(parent, NEWER_URL);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void htmlOfInitialProxyLoadCommitsAsItsBaseUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        parent.getOptions().setTitle("Parent");
        installWebViewClient(parent);
        loadHtmlWithBaseUrl(parent, PARENT_URL);
        reportLiveUrl(parent.getManagedWebView(), PARENT_URL);
        reportStart(parent, PARENT_URL);
        reportHistory(parent, "data:text/html;charset=utf-8;base64,");
        assertEquals(PARENT_URL, parent.getLastCommittedUrl());
        assertFalse(parent.isUncommittedLiveUrl(PARENT_URL));
        assertPopupInheritsParentPageOnceLive(plugin, parent, NEXT_URL);
    }

    private static final String HTML_HISTORY = "data:text/html;charset=utf-8;base64,";
    private static final String FAILURE_HISTORY = "data:text/plain;charset=utf-8;base64,";
    private static final String INLINE_HTML = "data:text/html;base64,PHA+SGk8L3A+";
    private static final String PREVIEW_URL = "https://download-preview.local/";
    private static final String DIRECT_HISTORY = "data:text/html,second";

    /** The legacy proxy loaded the first page of the parent as HTML with a base URL, which committed. */
    private static WebViewDialog parentWithProxyPage(TestPlugin plugin, String base) throws Exception {
        return parentWithProxyPage(plugin, base, "text/html", HTML_HISTORY);
    }

    private static WebViewDialog parentWithProxyPage(TestPlugin plugin, String base, String mimeType, String history) throws Exception {
        WebViewDialog parent = plugin.getDialog("parent");
        parent.getOptions().setTitle("Parent");
        installWebViewClient(parent);
        loadHtmlWithBaseUrl(parent, base, mimeType);
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = base;
        reportLiveUrl(parent.getManagedWebView(), base);
        reportStart(parent, base);
        reportHistory(parent, history);
        assertEquals(base, parent.getLastCommittedUrl());
        return parent;
    }

    @Test
    public void clearCookiesRightAfterInitialProxyLoadTargetsItsBaseUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        parentWithProxyPage(plugin, NEXT_URL);
        CookieManager.getInstance().setCookie(NEXT_URL, "session=target");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNull(clear.rejection);
        assertEquals("session=del", CookieManager.getInstance().getCookie(NEXT_URL));
    }

    @Test
    public void popupInheritsBaseUrlOfInitialProxyLoad() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, NEXT_URL);
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void popupOfDataUrlAfterInitialProxyLoadLeavesProxyPageAlone() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", DIRECT_HISTORY);
        startPage(parent, DIRECT_HISTORY);
        commitPage(parent, DIRECT_HISTORY);
        openPopup(plugin, parent);
        CookieManager.getInstance().setCookie(PARENT_URL, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertEquals("session=other", CookieManager.getInstance().getCookie(PARENT_URL));
        assertEquals(DIRECT_HISTORY, parent.getLastCommittedUrl());
        assertFalse(parent.hasPendingRequestedNavigation());
    }

    @Test
    public void dataUrlWithoutProxyCommitsAsItself() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", DIRECT_HISTORY);
        startPage(parent, DIRECT_HISTORY);
        commitPage(parent, DIRECT_HISTORY);
        assertEquals(DIRECT_HISTORY, parent.getLastCommittedUrl());
        assertFalse(parent.hasPendingRequestedNavigation());
        openPopup(plugin, parent);
        assertEquals(DIRECT_HISTORY, currentUrl(plugin));
    }

    @Test
    public void dataUrlAfterInitialProxyLoadAndBlankCommitsAsItself() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", "about:blank");
        commitPage(parent, "about:blank");
        setUrlAndIdle(plugin, "parent", DIRECT_HISTORY);
        startPage(parent, DIRECT_HISTORY);
        commitPage(parent, DIRECT_HISTORY);
        assertEquals(DIRECT_HISTORY, parent.getLastCommittedUrl());
    }

    @Test
    public void showKeepsSetUrlOfPopupWhoseFirstPageOnlyStarted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        close(plugin, "parent");
        setUrlAndIdle(plugin, popup.getInstanceId(), NEWER_URL);
        assertEquals(NEWER_URL, currentUrl(plugin));
        reportLiveUrl(popup.getManagedWebView(), NEXT_URL);
        assertTrue(popup.isFirstLoadUncommitted());
        show(plugin, popup.getInstanceId());
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void showKeepsLiveSetUrlOfPopupWhoseFirstPageOnlyStarted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        close(plugin, "parent");
        setUrlAndIdle(plugin, popup.getInstanceId(), NEWER_URL);
        reportLiveUrl(popup.getManagedWebView(), NEWER_URL);
        show(plugin, popup.getInstanceId());
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void lateDataUrlCommitDoesNotRecordStartedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", DIRECT_HISTORY);
        startPage(parent, DIRECT_HISTORY);
        startPage(parent, NEXT_URL);
        reportHistory(parent, DIRECT_HISTORY);
        openPopup(plugin, parent);
        CookieManager.getInstance().setCookie(NEXT_URL, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertEquals("session=other", CookieManager.getInstance().getCookie(NEXT_URL));
        assertEquals(DIRECT_HISTORY, parent.getLastCommittedUrl());
    }

    @Test
    public void dataUrlAfterInitialProxyLoadAndOtherPageCommitsAsItself() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        setUrlAndIdle(plugin, "parent", DIRECT_HISTORY);
        startPage(parent, DIRECT_HISTORY);
        commitPage(parent, DIRECT_HISTORY);
        assertEquals(DIRECT_HISTORY, parent.getLastCommittedUrl());
        assertFalse(parent.hasPendingRequestedNavigation());
    }

    @Test
    public void unrelatedCloseKeepsSetUrlOfPopupWhoseFirstPageOnlyStarted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        close(plugin, "parent");
        setUrlAndIdle(plugin, popup.getInstanceId(), NEWER_URL);
        reportLiveUrl(popup.getManagedWebView(), NEXT_URL);
        close(plugin, "other");
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void failurePageOfInitialProxyLoadTargetsItsBaseUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL, "text/plain", FAILURE_HISTORY);
        assertEquals(PARENT_URL, parent.getLastCommittedUrl());
        assertEquals(PARENT_URL, currentUrl(plugin));
    }

    @Test
    public void setUrlAfterOverlappingStartsIsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        startPage(parent, NEXT_URL);
        reportStart(parent, OWN_URL);
        reportHistory(parent, PARENT_URL);
        setUrlAndIdle(plugin, "parent", NEWER_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void dataUrlAfterInitialProxyLoadCommitsAsItself() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", DIRECT_HISTORY);
        startPage(parent, DIRECT_HISTORY);
        commitPage(parent, DIRECT_HISTORY);
        assertEquals(DIRECT_HISTORY, parent.getLastCommittedUrl());
        assertFalse(parent.hasPendingRequestedNavigation());
    }

    @Test
    public void redirectAfterInitialProxyLoadReplacesItsBaseUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, NEXT_URL);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        parent
            .getManagedWebView()
            .getWebViewClient()
            .shouldOverrideUrlLoading(parent.getManagedWebView(), mainFrameRequest(NEWER_URL, true));
        startPage(parent, NEWER_URL);
        commitPage(parent, NEWER_URL);
        assertFalse(parent.hasPendingRequestedNavigation());
        openPopup(plugin, parent);
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    private static void loadHtmlWithBaseUrl(WebViewDialog dialog, String base) throws Exception {
        loadHtmlWithBaseUrl(dialog, base, "text/html");
    }

    private static void loadHtmlWithBaseUrl(WebViewDialog dialog, String base, String mimeType) throws Exception {
        loadHtml(dialog, base, mimeType, base);
    }

    private static void loadHtml(WebViewDialog dialog, String base, String mimeType, String historyUrl) throws Exception {
        Method load = WebViewDialog.class.getDeclaredMethod(
            "loadHtmlWithBaseUrl",
            WebView.class,
            String.class,
            String.class,
            String.class,
            String.class,
            String.class
        );
        load.setAccessible(true);
        load.invoke(dialog, dialog.getManagedWebView(), base, "<p>Page</p>", mimeType, "utf-8", historyUrl);
    }

    @Test
    public void proxyPageKeepsItsBaseUrlForLaterCommitsOfTheSamePage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, NEXT_URL);
        // A navigation within the document while another page only started.
        startPage(parent, OWN_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        commitPage(parent, OWN_URL);
        // Back to the proxy page, which getUrl() reports with its base URL.
        startPage(parent, NEXT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void proxyPageThatNeverCommittedIsForgottenOnceTheNewerPageCommits() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        startPage(parent, OWN_URL);
        commitPage(parent, OWN_URL);
        assertFalse(parent.hasPendingRequestedNavigation());
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
    }

    @Test
    public void proxyPageCommitsAsItsBaseUrlAfterLateCommitOfEarlierSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        // The callbacks of the earlier page arrive after the HTML was loaded.
        startPage(parent, OWN_URL);
        commitPage(parent, OWN_URL);
        startPage(parent, NEXT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void lateCommitOfProxyPageDoesNotConfirmNewerSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = NEXT_URL;
        reportStart(parent, HTML_HISTORY);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        assertTrue(parent.hasPendingRequestedNavigation());
        startPage(parent, OWN_URL);
        commitPage(parent, OWN_URL);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void inlineHtmlAfterProxyPageDoesNotTakeItsBaseUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, NEXT_URL);
        // Loaded with about:blank as its base URL, while getUrl() still reports the proxy page.
        setUrlAndIdle(plugin, "parent", "data:text/html;base64,PHA+SGk8L3A+");
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        CookieManager.getInstance().setCookie(NEXT_URL, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertNotNull(clear.rejection);
        assertEquals("session=other", CookieManager.getInstance().getCookie(NEXT_URL));
    }

    @Test
    public void urlChangeEventOfProxyPageKeepsItsDataUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = plugin.getDialog("parent");
        WebViewCallbacks target = parent.getOptions().getCallbacks();
        List<String> reported = new ArrayList<>();
        parent.getOptions().setCallbacks(
            (WebViewCallbacks) java.lang.reflect.Proxy.newProxyInstance(
                WebViewCallbacks.class.getClassLoader(),
                new Class<?>[] { WebViewCallbacks.class },
                (proxy, method, args) -> {
                    if (method.getName().equals("urlChangeEvent")) {
                        reported.add(args[0] + " " + args[1]);
                    }
                    return method.invoke(target, args);
                }
            )
        );
        parentWithProxyPage(plugin, NEXT_URL);
        assertEquals(Collections.singletonList(HTML_HISTORY + " " + NEXT_URL), reported);
        assertEquals(NEXT_URL, currentUrl(plugin));
    }

    /** clearCookies() without a URL rejects and leaves this site alone. */
    private static void assertClearCookiesHasNoSite(TestPlugin plugin, String site) throws Exception {
        CookieManager.getInstance().setCookie(site, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertEquals("target=" + currentUrl(plugin), "session=other", CookieManager.getInstance().getCookie(site));
        assertNotNull(clear.rejection);
    }

    @Test
    public void directEmptyDataUrlHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", "data:,");
        startPage(parent, "data:,");
        commitPage(parent, "data:,");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        assertEquals("data:,", parent.getLastCommittedUrl());
    }

    @Test
    public void lateCommitOfDirectEmptyDataUrlHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", "data:,");
        startPage(parent, "data:,");
        startPage(parent, NEXT_URL);
        reportHistory(parent, "data:,");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        assertEquals("data:,", parent.getLastCommittedUrl());
    }

    @Test
    public void directEmptyDataUrlHasNoSiteWhileProxyPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", "data:,");
        reportStart(parent, "data:,");
        reportHistory(parent, "data:,");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        assertEquals("data:,", parent.getLastCommittedUrl());
    }

    @Test
    public void lateInlineHtmlStartAndCommitKeepNewerSetUrlPending() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        setUrlAndIdle(plugin, "parent", NEWER_URL);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        show(plugin, "other");
        show(plugin, "parent");
        assertEquals(NEWER_URL, currentUrl(plugin));
        assertTrue(parent.hasPendingRequestedNavigation());
    }

    @Test
    public void inlineHtmlCommitEndsItsOwnRequest() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void lateProxyPageCommitKeepsPendingInlineHtml() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        startPage(parent, NEXT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        assertTrue(parent.hasPendingRequestedNavigation());
    }

    @Test
    public void lateInlineHtmlCommitDoesNotTakeBaseOfDownloadPreview() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        loadHtmlWithBaseUrl(parent, PREVIEW_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
    }

    @Test
    public void directEmptyDataUrlDoesNotTakeBaseThatNeverCommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        startPage(parent, OWN_URL);
        commitPage(parent, OWN_URL);
        setUrlAndIdle(plugin, "parent", "data:,");
        startPage(parent, "data:,");
        startPage(parent, NEXT_URL);
        reportHistory(parent, "data:,");
        assertClearCookiesHasNoSite(plugin, NEXT_URL);
    }

    @Test
    public void proxyPageKeepsItsSiteOnReloadAndHistoryReturn() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        WebView view = parent.getManagedWebView();
        reportStart(parent, PARENT_URL);
        view.getWebViewClient().doUpdateVisitedHistory(view, HTML_HISTORY, true);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        startPage(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void closingOpenerKeepsSetUrlOfPopupWhileItsStartedPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        setUrlAndIdle(plugin, popup.getInstanceId(), NEWER_URL);
        reportLiveUrl(popup.getManagedWebView(), NEXT_URL);
        close(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
        commitPage(popup, NEWER_URL);
        assertFalse(popup.hasPendingRequestedNavigation());
    }

    @Test
    public void showAfterInlineHtmlCommitHasNoSiteWhileProxyPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        show(plugin, "parent");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void unrelatedCloseAfterInlineHtmlCommitHasNoSiteWhileProxyPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        close(plugin, "other");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void showAfterInlineHtmlCommitHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        show(plugin, "parent");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void downloadPreviewCommitsAsItsBaseWhileNewerPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        loadHtmlWithBaseUrl(parent, PREVIEW_URL);
        startPage(parent, PREVIEW_URL);
        startPage(parent, NEXT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(PREVIEW_URL, parent.getLastCommittedUrl());
        assertClearCookiesClearsOnly(plugin, PREVIEW_URL, NEXT_URL);
    }

    @Test
    public void closingOpenerKeepsLiveSetUrlOfPopup() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog popup = popupWithStartedFirstPage(plugin);
        setUrlAndIdle(plugin, popup.getInstanceId(), NEWER_URL);
        reportLiveUrl(popup.getManagedWebView(), NEWER_URL);
        close(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void lateCommitOfDirectEmptyTextDataUrlHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        String data = "data:text/plain,";
        setUrlAndIdle(plugin, "parent", data);
        startPage(parent, data);
        startPage(parent, NEXT_URL);
        reportHistory(parent, data);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void proxyFailurePageDoesNotTakeBaseOfInlineHtml() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL, "text/plain");
        startPage(parent, NEXT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportHistory(parent, FAILURE_HISTORY);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        assertTrue(parent.hasPendingRequestedNavigation());
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, NEXT_URL);
    }

    @Test
    public void lateCommitOfStartedInlineHtmlKeepsNewerSetUrlAsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        setUrlAndIdle(plugin, "parent", NEWER_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        assertTrue("New request should still be pending", parent.hasPendingRequestedNavigation());
        show(plugin, "other");
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEWER_URL, PARENT_URL);
    }

    @Test
    public void popupOfLateDirectEmptyDataUrlHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", "data:,");
        startPage(parent, "data:,");
        startPage(parent, NEXT_URL);
        reportHistory(parent, "data:,");
        openPopup(plugin, parent);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void directDataUrlDoesNotTakeBaseThatNeverCommitted() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        startPage(parent, OWN_URL);
        commitPage(parent, OWN_URL);
        setUrlAndIdle(plugin, "parent", DIRECT_HISTORY);
        startPage(parent, DIRECT_HISTORY);
        startPage(parent, NEXT_URL);
        reportHistory(parent, DIRECT_HISTORY);
        assertClearCookiesHasNoSite(plugin, NEXT_URL);
    }

    @Test
    public void showAfterDirectEmptyDataUrlCommitHasNoSiteWhileProxyPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", "data:,");
        reportHistory(parent, "data:,");
        assertFalse(parent.hasPendingRequestedNavigation());
        show(plugin, "parent");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void laterCommitOfInlineHtmlHasNoSiteWhileProxyPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportHistory(parent, HTML_HISTORY);
        // A navigation within the inline document.
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        // Back to the proxy page.
        startPage(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void inlineHtmlThatReplacedInlineHtmlStaysPendingUntilItsOwnCommit() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        setUrlAndIdle(plugin, "parent", "data:text/html;base64,PHA+Tm88L3A+");
        reportHistory(parent, HTML_HISTORY);
        assertTrue(parent.hasPendingRequestedNavigation());
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void downloadPreviewDoesNotTakeBaseOfCanceledProxyPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        loadHtmlWithBaseUrl(parent, PREVIEW_URL);
        startPage(parent, PREVIEW_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PREVIEW_URL, NEXT_URL);
    }

    @Test
    public void historyReturnToProxyPageDoesNotTakeBaseThatALinkCanceled() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        startPage(parent, OWN_URL);
        commitPage(parent, OWN_URL);
        startPage(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void proxyPageKeepsItsBaseAfterLateRedirectOfEarlierSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        startPage(parent, NEWER_URL);
        commitPage(parent, NEWER_URL);
        startPage(parent, NEXT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, NEWER_URL);
    }

    @Test
    public void inlineHtmlStartIsNotTakenByDownloadPreviewWithoutHistoryUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        loadDownloadPreview(parent);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PREVIEW_URL);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
    }

    @Test
    public void inlineHtmlStartIsNotTakenByPreviewWithHistoryUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        loadHtmlWithBaseUrl(parent, PREVIEW_URL);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PREVIEW_URL);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
    }

    @Test
    public void historyReturnToInlineHtmlHasNoSiteWhileProxyPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        startPage(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(PARENT_URL, parent.getLastCommittedUrl());
        reportStart(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void historyReturnToProxyPageCommitsAsItsBaseWhilePreviousPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        reportStart(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(PARENT_URL, parent.getLastCommittedUrl());
    }

    @Test
    public void repeatedCommitOfDirectHtmlDataUrlHasNoSiteWhileProxyPageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", HTML_HISTORY);
        reportStart(parent, HTML_HISTORY);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void inlineHtmlHasNoSiteAfterLateRedirectOfEarlierSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", OWN_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, NEWER_URL);
        commitPage(parent, NEWER_URL);
        reportStart(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        show(plugin, "parent");
        assertClearCookiesHasNoSite(plugin, NEWER_URL);
    }

    @Test
    public void laterCommitOfInlineHtmlHasNoSiteAfterUnrelatedStart() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        reportStart(parent, NEXT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void historyReturnToProxyPageStaysTargetOnceItIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        reportStart(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = PARENT_URL;
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void repeatedCommitOfDirectTextDataUrlHasNoSiteWhileFailurePageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL, "text/plain", FAILURE_HISTORY);
        setUrlAndIdle(plugin, "parent", FAILURE_HISTORY);
        reportStart(parent, FAILURE_HISTORY);
        reportHistory(parent, FAILURE_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        reportHistory(parent, FAILURE_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void repeatedCommitOfOtherTextDataUrlHasNoSiteWhileFailurePageIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL, "text/plain", FAILURE_HISTORY);
        setUrlAndIdle(plugin, "parent", "data:text/plain,");
        reportStart(parent, "data:text/plain,");
        reportHistory(parent, "data:text/plain,");
        reportHistory(parent, "data:text/plain,");
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void historyReturnToInlineHtmlHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        startPage(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    /** Loads the preview with the arguments that the plugin uses, so without a history URL. */
    private static void loadDownloadPreview(WebViewDialog dialog) throws Exception {
        loadHtml(dialog, PREVIEW_URL, "text/html", null);
    }

    @Test
    public void downloadPreviewCommitsAsItsBaseAfterCanceledInlineHtml() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        loadDownloadPreview(parent);
        // getUrl() reports about:blank for a page without a history URL.
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = "about:blank";
        reportStart(parent, PREVIEW_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(PREVIEW_URL, parent.getLastCommittedUrl());
        reportHistory(parent, HTML_HISTORY);
        assertEquals(PREVIEW_URL, parent.getLastCommittedUrl());
        assertClearCookiesClearsOnly(plugin, PREVIEW_URL, PARENT_URL);
    }

    @Test
    public void repeatedCommitsAfterHistoryReturnsKeepTheirDocument() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportStart(parent, "about:blank");
        for (int round = 0; round < 2; round++) {
            for (int commit = 0; commit < 2; commit++) {
                reportHistory(parent, HTML_HISTORY);
                assertClearCookiesHasNoSite(plugin, PARENT_URL);
            }
            reportStart(parent, PARENT_URL);
            for (int commit = 0; commit < 2; commit++) {
                reportHistory(parent, HTML_HISTORY);
                assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
            }
            reportStart(parent, "about:blank");
        }
    }

    @Test
    public void inlineHtmlAfterCanceledReloadOfProxyPageHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        reportStart(parent, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportStart(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void canceledHistoryReturnIsForgottenOnceAnotherPageCommits() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        startPage(parent, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(HTML_HISTORY, parent.getLastCommittedUrl());
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void historyReturnToProxyPageAfterBlankPageCommitsAsItsBase() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        startPage(parent, "about:blank");
        commitPage(parent, "about:blank");
        // Only getUrl() tells about the return.
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = PARENT_URL;
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    private static TestCall openWebViewCall(String url, boolean hidden) {
        JSObject data = new JSObject();
        data.put("url", url);
        data.put("hidden", hidden);
        return new TestCall(data) {
            @Override
            public void resolve(JSObject result) {
                super.resolve();
            }
        };
    }

    private static void prepareForOpenWebView(TestPlugin plugin) throws Exception {
        plugin.host.setTheme(com.google.android.material.R.style.Theme_MaterialComponents_DayNight_NoActionBar);
        plugin.bridge = bridgeWithWebView(plugin.host);
    }

    /** The only registered WebView that was opened with this URL. */
    private static String idOfWebViewWithUrl(TestPlugin plugin, String url) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("webViewDialogs");
        field.setAccessible(true);
        String found = null;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) field.get(plugin)).entrySet()) {
            if (url.equals(((WebViewDialog) entry.getValue()).getOptions().getUrl())) {
                assertNull(found);
                found = (String) entry.getKey();
            }
        }
        assertNotNull(found);
        return found;
    }

    /** Clears without running the queued UI work, which holds the registration of an opened WebView. */
    private static void assertClearCookiesBeforeUiWorkClearsOnly(TestPlugin plugin, String clearedUrl, String keptUrl) throws Exception {
        CookieManager.getInstance().setCookie(clearedUrl, "session=target");
        CookieManager.getInstance().setCookie(keptUrl, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        // The cookies are cleared even if there is no registered WebView to run a script in.
        assertEquals(activeWebViewId(plugin) != null ? null : "WebView is not initialized", clear.rejection);
        assertEquals("session=other", CookieManager.getInstance().getCookie(keptUrl));
        assertEquals("session=del", CookieManager.getInstance().getCookie(clearedUrl));
    }

    @Test
    public void hiddenOpenWebViewKeepsActiveWebViewAsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        prepareForOpenWebView(plugin);
        TestCall open = openWebViewCall(OWN_URL, true);
        runOnPluginThread(() -> plugin.openWebView(open));
        assertNull(open.rejection);
        assertEquals("parent", activeWebViewId(plugin));
        assertEquals("parent", currentUrlWebViewId(plugin));
        assertEquals(PARENT_URL, currentUrl(plugin));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, PARENT_URL, OWN_URL);
        assertFalse(open.resolved);

        ShadowLooper.shadowMainLooper().idle();
        assertTrue(open.resolved);
        assertEquals("parent", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);

        String hidden = idOfWebViewWithUrl(plugin, OWN_URL);
        assertTrue(plugin.getDialog(hidden).getOptions().isHidden());
        assertFalse(plugin.getDialog(hidden).isActiveForBackNavigation());
        show(plugin, hidden);
        assertEquals(hidden, activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, PARENT_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);
    }

    @Test
    public void visibleOpenWebViewBecomesTargetBeforeAndAfterItsRegistration() throws Exception {
        TestPlugin plugin = pluginWithParent();
        prepareForOpenWebView(plugin);
        TestCall open = openWebViewCall(OWN_URL, false);
        runOnPluginThread(() -> plugin.openWebView(open));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, OWN_URL, PARENT_URL);
        assertClearCookiesClearsOnly(plugin, OWN_URL, PARENT_URL);
        assertEquals(idOfWebViewWithUrl(plugin, OWN_URL), activeWebViewId(plugin));
    }

    @Test
    public void firstHiddenOpenWebViewIsTarget() throws Exception {
        TestPlugin plugin = new TestPlugin(Robolectric.buildActivity(AppCompatActivity.class).get());
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(OWN_URL, true)));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, OWN_URL, NEXT_URL);
        ShadowLooper.shadowMainLooper().idle();
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        String first = idOfWebViewWithUrl(plugin, OWN_URL);
        assertEquals(first, activeWebViewId(plugin));

        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(NEXT_URL, true)));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, OWN_URL, NEXT_URL);
        ShadowLooper.shadowMainLooper().idle();
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        assertEquals(first, activeWebViewId(plugin));
    }

    @Test
    public void hiddenOpenWebViewKeepsEarlierOpenThatIsNotRegisteredYet() throws Exception {
        for (boolean firstHidden : new boolean[] { false, true }) {
            TestPlugin plugin = new TestPlugin(Robolectric.buildActivity(AppCompatActivity.class).get());
            prepareForOpenWebView(plugin);
            runOnPluginThread(() -> {
                plugin.openWebView(openWebViewCall(OWN_URL, firstHidden));
                plugin.openWebView(openWebViewCall(NEXT_URL, true));
            });
            assertClearCookiesBeforeUiWorkClearsOnly(plugin, OWN_URL, NEXT_URL);
            ShadowLooper.shadowMainLooper().idle();
            assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
            assertEquals(idOfWebViewWithUrl(plugin, OWN_URL), activeWebViewId(plugin));
        }
    }

    @Test
    public void closingActiveWebViewMakesHiddenOpenWebViewTheTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(OWN_URL, true)));
        // The active WebView is gone before the hidden one is registered.
        unregister(plugin, "parent");
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(idOfWebViewWithUrl(plugin, OWN_URL), activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, PARENT_URL);
    }

    private static void runOnPluginThreadUnchecked(Runnable calls) {
        try {
            runOnPluginThread(calls);
        } catch (InterruptedException error) {
            throw new AssertionError(error);
        }
    }

    private static void assertNoPendingOpens(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("pendingOpens");
        field.setAccessible(true);
        assertEquals(Collections.emptySet(), field.get(plugin));
    }

    /** Creating the dialog reads the bridge, so the next open fails there. Runs on the main thread. */
    private static void failNextDialogCreation(TestPlugin plugin, Runnable before) {
        plugin.onNextGetBridge = () -> {
            before.run();
            throw new IllegalStateException("creation failed");
        };
    }

    private static void idleExpectingFailedCreation() {
        try {
            ShadowLooper.shadowMainLooper().idle();
        } catch (RuntimeException error) {
            Throwable cause = error;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            assertEquals("creation failed", cause.getMessage());
            return;
        }
        throw new AssertionError("The creation did not fail");
    }

    @Test
    public void hiddenOpenWebViewDuringFirstRegistrationKeepsFirstOneAsTarget() throws Exception {
        for (boolean firstHidden : new boolean[] { false, true }) {
            TestPlugin plugin = new TestPlugin(Robolectric.buildActivity(AppCompatActivity.class).get());
            prepareForOpenWebView(plugin);
            runOnPluginThread(() -> plugin.openWebView(openWebViewCall(OWN_URL, firstHidden)));
            plugin.onNextGetBridge = () -> runOnPluginThreadUnchecked(() -> plugin.openWebView(openWebViewCall(NEXT_URL, true)));
            ShadowLooper.shadowMainLooper().idle();
            assertEquals(idOfWebViewWithUrl(plugin, OWN_URL), activeWebViewId(plugin));
            assertTrue(plugin.getDialog(idOfWebViewWithUrl(plugin, NEXT_URL)).getOptions().isHidden());
            assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
            assertNoPendingOpens(plugin);
        }
    }

    @Test
    public void visibleOpenWebViewDuringFirstRegistrationBecomesTarget() throws Exception {
        TestPlugin plugin = new TestPlugin(Robolectric.buildActivity(AppCompatActivity.class).get());
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(OWN_URL, false)));
        plugin.onNextGetBridge = () -> runOnPluginThreadUnchecked(() -> plugin.openWebView(openWebViewCall(NEXT_URL, false)));
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(idOfWebViewWithUrl(plugin, NEXT_URL), activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
        assertNoPendingOpens(plugin);
    }

    @Test
    public void failedFirstOpenWebViewLeavesNoTargetAndLetsHiddenOneBecomeIt() throws Exception {
        TestPlugin plugin = new TestPlugin(Robolectric.buildActivity(AppCompatActivity.class).get());
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(OWN_URL, false)));
        failNextDialogCreation(plugin, () -> {});
        idleExpectingFailedCreation();
        assertNoPendingOpens(plugin);
        assertNull(activeWebViewId(plugin));
        assertClearCookiesRejectsAndKeeps(plugin, OWN_URL);

        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(NEXT_URL, true)));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, NEXT_URL, OWN_URL);
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(idOfWebViewWithUrl(plugin, NEXT_URL), activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
        assertNoPendingOpens(plugin);
    }

    @Test
    public void hiddenOpenWebViewDuringFailedFirstCreationBecomesTarget() throws Exception {
        TestPlugin plugin = new TestPlugin(Robolectric.buildActivity(AppCompatActivity.class).get());
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(OWN_URL, false)));
        failNextDialogCreation(plugin, () -> runOnPluginThreadUnchecked(() -> plugin.openWebView(openWebViewCall(NEXT_URL, true))));
        idleExpectingFailedCreation();
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(idOfWebViewWithUrl(plugin, NEXT_URL), activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
        assertNoPendingOpens(plugin);
    }

    @Test
    public void failedOpenWebViewReturnsTargetToActiveWebView() throws Exception {
        TestPlugin plugin = pluginWithParent();
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(OWN_URL, false)));
        failNextDialogCreation(plugin, () -> {});
        idleExpectingFailedCreation();
        assertNoPendingOpens(plugin);
        assertEquals("parent", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);
    }

    @Test
    public void failedOpenWebViewKeepsNewerPublication() throws Exception {
        TestPlugin plugin = pluginWithParent();
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> {
            plugin.openWebView(openWebViewCall(OWN_URL, false));
            plugin.setUrl(setUrlCall("parent", NEXT_URL));
        });
        failNextDialogCreation(plugin, () -> {});
        idleExpectingFailedCreation();
        assertNoPendingOpens(plugin);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void openWebViewThatCannotBeQueuedLeavesNoReservation() throws Exception {
        TestPlugin plugin = new TestPlugin(Robolectric.buildActivity(AppCompatActivity.class).get());
        prepareForOpenWebView(plugin);
        plugin.activityUnavailable = true;
        AtomicBoolean failed = new AtomicBoolean();
        runOnPluginThread(() -> {
            try {
                plugin.openWebView(openWebViewCall(OWN_URL, false));
            } catch (RuntimeException error) {
                failed.set(true);
            }
        });
        plugin.activityUnavailable = false;
        assertTrue(failed.get());
        assertNoPendingOpens(plugin);
        assertClearCookiesRejectsAndKeeps(plugin, OWN_URL);

        runOnPluginThread(() -> plugin.openWebView(openWebViewCall(NEXT_URL, true)));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, NEXT_URL, OWN_URL);
        ShadowLooper.shadowMainLooper().idle();
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void repeatedCommitBeforeQueuedSetUrlAppliesKeepsItAsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        TestCall next = setUrlCall("parent", NEXT_URL);
        runOnPluginThread(() -> plugin.setUrl(next));
        reportHistory(parent, PARENT_URL);
        // Until the call reaches the WebView, the page it still shows is the target.
        assertEquals(PARENT_URL, currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(next.resolved);
        assertTrue(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void lateDataCommitBeforeQueuedSetUrlAppliesKeepsItAsTarget() throws Exception {
        for (String data : new String[] { "data:text/html,<p>late</p>", "data:text/plain,late" }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog parent = parentWithCommittedPage(plugin);
            setUrlAndIdle(plugin, "parent", data);
            reportStart(parent, data);
            TestCall next = setUrlCall("parent", NEXT_URL);
            runOnPluginThread(() -> plugin.setUrl(next));
            reportHistory(parent, data);
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(next.resolved);
            assertTrue(parent.hasPendingRequestedNavigation());
            assertEquals(NEXT_URL, parent.getOptions().getUrl());
            assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        }
    }

    @Test
    public void commitBeforeQueuedSetUrlAppliesKeepsNewestSetUrlAsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        runOnPluginThread(() -> {
            plugin.setUrl(setUrlCall("parent", OWN_URL));
            plugin.setUrl(setUrlCall("parent", NEXT_URL));
        });
        reportHistory(parent, PARENT_URL);
        // Until the call reaches the WebView, the page it still shows is the target.
        assertEquals(PARENT_URL, currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void commitBeforeQueuedSetUrlAppliesKeepsNewerOpenWebViewAsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        prepareForOpenWebView(plugin);
        runOnPluginThread(() -> {
            plugin.setUrl(setUrlCall("parent", NEXT_URL));
            plugin.openWebView(openWebViewCall(OWN_URL, false));
        });
        reportHistory(parent, PARENT_URL);
        // Until the call reaches the WebView, the page it still shows is the target.
        assertEquals(PARENT_URL, currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();
        assertEquals(idOfWebViewWithUrl(plugin, OWN_URL), activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void commitBeforeQueuedSetUrlAppliesDoesNotOutliveActivationOfAnotherWebView() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        register(plugin, "other", dialogWithTrackedUrl(plugin.host, OWN_URL), false);
        runOnPluginThread(() -> {
            plugin.show(callWithId("other"));
            plugin.setUrl(setUrlCall("parent", NEXT_URL));
        });
        reportHistory(parent, PARENT_URL);
        // Until the call reaches the WebView, the page it still shows is the target.
        assertEquals(PARENT_URL, currentUrl(plugin));
        ShadowLooper.shadowMainLooper().idle();
        assertEquals("other", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        reportHistory(parent, PARENT_URL);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void commitBeforeQueuedBlankSetUrlAppliesReturnsTargetToCommittedPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        TestCall blank = setUrlCall("parent", "about:blank");
        runOnPluginThread(() -> plugin.setUrl(blank));
        reportHistory(parent, PARENT_URL);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(blank.resolved);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    /** Requests this data: URL and then NEXT_URL, and reports the start and the commit of the first one only. */
    private static WebViewDialog parentWithLateDataCommit(TestPlugin plugin, String data, String history) throws Exception {
        WebViewDialog parent = parentWithCommittedPage(plugin);
        TestCall first = setUrlCall("parent", data);
        TestCall second = setUrlCall("parent", NEXT_URL);
        runOnPluginThread(() -> {
            plugin.setUrl(first);
            plugin.setUrl(second);
        });
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(first.resolved && second.resolved);
        assertEquals(NEXT_URL, currentUrl(plugin));
        reportStart(parent, data);
        reportHistory(parent, history);
        assertTrue(parent.hasPendingRequestedNavigation());
        assertEquals(NEXT_URL, parent.getOptions().getUrl());
        assertEquals(history, parent.getLastCommittedUrl());
        return parent;
    }

    private static void assertLateDataCommitKeepsNewerSetUrlAsTarget(String data, String history) throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithLateDataCommit(plugin, data, history);
        // Right away, without activating the WebView again.
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        reportHistory(parent, history);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        // The late page is live now.
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = history;
        reportHistory(parent, history);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void lateHtmlDataCommitKeepsNewerSetUrlAsTarget() throws Exception {
        assertLateDataCommitKeepsNewerSetUrlAsTarget("data:text/html,<p>1</p>", "data:text/html,<p>1</p>");
    }

    @Test
    public void lateTextDataCommitKeepsNewerSetUrlAsTarget() throws Exception {
        assertLateDataCommitKeepsNewerSetUrlAsTarget("data:text/plain,1", "data:text/plain,1");
    }

    @Test
    public void lateInlineHtmlCommitKeepsNewerSetUrlAsTargetRightAway() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        setUrlAndIdle(plugin, "parent", NEXT_URL);
        reportStart(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertTrue(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void newerSetUrlIsTargetOnceItCommittedAfterReplacedDataUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithLateDataCommit(plugin, "data:text/html,<p>1</p>", "data:text/html,<p>1</p>");
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        assertEquals(NEXT_URL, parent.getLastCommittedUrl());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void repeatedInlineHtmlCommitDoesNotTakeBaseOfUnstartedDownloadPreview() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        loadDownloadPreview(parent);
        startPage(parent, "about:blank");
        for (int commit = 0; commit < 3; commit++) {
            reportHistory(parent, HTML_HISTORY);
            assertClearCookiesHasNoSite(plugin, PREVIEW_URL);
        }
        // The preview is still known once it starts.
        reportStart(parent, PREVIEW_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PREVIEW_URL, PARENT_URL);
    }

    @Test
    public void inlineHtmlThatBecomesLiveDoesNotTakeBaseOfUnstartedDownloadPreview() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        loadDownloadPreview(parent);
        reportStart(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        // Both documents report about:blank, so this says nothing about the preview.
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = "about:blank";
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PREVIEW_URL);
    }

    @Test
    public void downloadPreviewCommitsAsItsBaseOnceItStartsAfterInlineHtml() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        loadDownloadPreview(parent);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PREVIEW_URL);
        reportStart(parent, PREVIEW_URL);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PREVIEW_URL, PARENT_URL);
    }

    @Test
    public void unstartedHtmlCommitsAsItsBaseOnceOnlyItIsLive() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        loadHtmlWithBaseUrl(parent, NEXT_URL);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, NEXT_URL);
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = NEXT_URL;
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, NEXT_URL, PARENT_URL);
    }

    @Test
    public void historyReturnFromDownloadPreviewToInlineHtmlHasNoSite() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        startPage(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        loadDownloadPreview(parent);
        reportStart(parent, PREVIEW_URL);
        reportHistory(parent, HTML_HISTORY);
        assertEquals(PREVIEW_URL, parent.getLastCommittedUrl());
        reportStart(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PREVIEW_URL);
    }

    /** Returns to the proxy page from an ordinary one, which getUrl() keeps reporting, and then loads this data: URL. */
    private static void assertDataUrlHasNoSiteAroundLiveUrlCatchUp(String mimeType, String data, boolean caughtUpBefore) throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL, mimeType, data);
        UrlTrackingWebView view = (UrlTrackingWebView) parent.getManagedWebView();
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        reportStart(parent, PARENT_URL);
        reportHistory(parent, data);
        assertEquals(PARENT_URL, parent.getLastCommittedUrl());
        if (caughtUpBefore) {
            view.trackedUrl = PARENT_URL;
        }
        setUrlAndIdle(plugin, "parent", data);
        reportStart(parent, data);
        reportHistory(parent, data);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        view.trackedUrl = PARENT_URL;
        for (int commit = 0; commit < 2; commit++) {
            reportHistory(parent, data);
            assertClearCookiesHasNoSite(plugin, PARENT_URL);
        }
        view.trackedUrl = data;
        reportHistory(parent, data);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        // A start tells about a real return.
        startPage(parent, PARENT_URL);
        reportHistory(parent, data);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void directHtmlDataUrlHasNoSiteAfterLiveUrlCatchesUpWithProxyPage() throws Exception {
        assertDataUrlHasNoSiteAroundLiveUrlCatchUp("text/html", HTML_HISTORY, false);
    }

    @Test
    public void directTextDataUrlHasNoSiteAfterLiveUrlCatchesUpWithFailurePage() throws Exception {
        assertDataUrlHasNoSiteAroundLiveUrlCatchUp("text/plain", FAILURE_HISTORY, false);
    }

    @Test
    public void directDataUrlHasNoSiteIfLiveUrlCaughtUpBeforeIt() throws Exception {
        assertDataUrlHasNoSiteAroundLiveUrlCatchUp("text/html", HTML_HISTORY, true);
        assertDataUrlHasNoSiteAroundLiveUrlCatchUp("text/plain", FAILURE_HISTORY, true);
    }

    @Test
    public void inlineHtmlHasNoSiteAfterLiveUrlCatchesUpWithProxyPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        startPage(parent, NEXT_URL);
        commitPage(parent, NEXT_URL);
        reportStart(parent, PARENT_URL);
        reportHistory(parent, HTML_HISTORY);
        setUrlAndIdle(plugin, "parent", INLINE_HTML);
        reportStart(parent, "about:blank");
        reportHistory(parent, HTML_HISTORY);
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = PARENT_URL;
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
    }

    @Test
    public void liveUrlAloneTellsAboutReturnOnceItReportedTheDataUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithProxyPage(plugin, PARENT_URL);
        setUrlAndIdle(plugin, "parent", HTML_HISTORY);
        startPage(parent, HTML_HISTORY);
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesHasNoSite(plugin, PARENT_URL);
        ((UrlTrackingWebView) parent.getManagedWebView()).trackedUrl = PARENT_URL;
        reportHistory(parent, HTML_HISTORY);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    /** The server redirects the pending setUrl() of the other WebView back to the page it started from. */
    private static void redirectBackToOwnPage(WebViewDialog other) throws Exception {
        WebView view = other.getManagedWebView();
        view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(OWN_URL, true));
        startPage(other, OWN_URL);
        commitPage(other, OWN_URL);
    }

    private static void finishOwnPage(WebViewDialog other) {
        WebView view = other.getManagedWebView();
        view.getWebViewClient().onPageFinished(view, OWN_URL);
        assertFalse(other.hasPendingRequestedNavigation());
    }

    @Test
    public void redirectBackToOriginalTargetsItOnceFinished() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        redirectBackToOwnPage(other);
        finishOwnPage(other);
        assertEquals("other", activeWebViewId(plugin));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void redirectBackToOriginalLeftForBlankTargetsItRightAway() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        redirectBackToOwnPage(other);
        commitPage(other, "about:blank");
        assertFalse(other.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void retiredSetUrlKeepsNewerQueuedSetUrlAsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        redirectBackToOwnPage(other);
        runOnPluginThread(() -> plugin.setUrl(setUrlCall("other", NEWER_URL)));
        finishOwnPage(other);
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, NEWER_URL, OWN_URL);
    }

    @Test
    public void retiredSetUrlKeepsCustomTabAsTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        redirectBackToOwnPage(other);
        publishCurrentUrl(plugin, NEWER_URL, null);
        finishOwnPage(other);
        assertClearCookiesClearsOnly(plugin, NEWER_URL, OWN_URL);
    }

    @Test
    public void retiredSetUrlOfInactiveWebViewKeepsTargetOfActiveOne() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        redirectBackToOwnPage(other);
        show(plugin, "parent");
        finishOwnPage(other);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, OWN_URL);
        show(plugin, "other");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void pageNavigationToOriginalRetiresPendingSetUrl() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        WebView view = other.getManagedWebView();
        assertFalse(view.getWebViewClient().shouldOverrideUrlLoading(view, mainFrameRequest(OWN_URL, false)));
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
        startPage(other, OWN_URL);
        commitPage(other, OWN_URL);
        finishOwnPage(other);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void undispatchedSetUrlLeavesNoTarget() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        failSetUrlDispatch(plugin, "parent", NEXT_URL);
        assertFalse(parent.hasPendingRequestedNavigation());
        assertNull(requestedUrl(plugin, "parent"));
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        show(plugin, "parent");
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
    }

    @Test
    public void undispatchedSetUrlRestoresCustomTab() throws Exception {
        TestPlugin plugin = pluginWithParent();
        parentWithCommittedPage(plugin);
        publishCurrentUrl(plugin, NEWER_URL, null);
        failSetUrlDispatch(plugin, "parent", NEXT_URL);
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void undispatchedSetUrlRestoresEarlierQueuedOne() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        TestCall earlier = setUrlCall("parent", NEWER_URL);
        runOnPluginThread(() -> plugin.setUrl(earlier));
        failSetUrlDispatch(plugin, "parent", NEXT_URL);
        assertEquals(NEWER_URL, requestedUrl(plugin, "parent"));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, NEWER_URL, NEXT_URL);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(earlier.resolved);
        assertTrue(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void undispatchedSetUrlOfInactiveWebViewIsNoTargetOnceActivated() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, OWN_URL);
        register(plugin, "other", other, false);
        failSetUrlDispatch(plugin, "other", NEXT_URL);
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        show(plugin, "other");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    private static void failSetUrlDispatch(TestPlugin plugin, String id, String url) throws Exception {
        AtomicBoolean failed = new AtomicBoolean();
        plugin.activityUnavailable = true;
        runOnPluginThread(() -> {
            try {
                plugin.setUrl(setUrlCall(id, url));
            } catch (RuntimeException error) {
                failed.set(true);
            }
        });
        plugin.activityUnavailable = false;
        assertTrue(failed.get());
    }

    /** Queues the calls in order, and fails only the first of them when it is applied. */
    private static void failFirstQueuedSetUrl(TestPlugin plugin, WebViewDialog dialog, TestCall... calls) throws Exception {
        runOnPluginThread(() -> {
            for (TestCall call : calls) {
                plugin.setUrl(call);
            }
        });
        UrlTrackingWebView view = (UrlTrackingWebView) dialog.getManagedWebView();
        view.rejectCopy = true;
        ShadowLooper.shadowMainLooper().runOneTask();
        view.rejectCopy = false;
        assertTrue(calls[0].rejection != null);
        assertFalse(calls[0].resolved);
    }

    @Test
    public void rejectedSetUrlLeavesNoTarget() throws Exception {
        for (boolean committedWhileQueued : new boolean[] { false, true }) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog parent = parentWithCommittedPage(plugin);
            TestCall next = setUrlCall("parent", NEXT_URL);
            runOnPluginThread(() -> plugin.setUrl(next));
            if (committedWhileQueued) {
                reportHistory(parent, PARENT_URL);
            }
            UrlTrackingWebView view = (UrlTrackingWebView) parent.getManagedWebView();
            view.rejectCopy = true;
            ShadowLooper.shadowMainLooper().idle();
            view.rejectCopy = false;
            assertTrue(next.rejection != null);
            assertFalse(parent.hasPendingRequestedNavigation());
            assertEquals(PARENT_URL, parent.getOptions().getUrl());
            assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
            show(plugin, "parent");
            assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        }
    }

    /** Fails the next setUrl() once, when it changes the WebView settings after it copied the history. */
    private static void failSetUrlOnSettings(TestPlugin plugin, WebViewDialog dialog, String url) {
        UrlTrackingWebView view = (UrlTrackingWebView) dialog.getManagedWebView();
        view.historyCopied = false;
        view.rejectNextSettings = true;
        TestCall call = setUrlCall(dialog.getInstanceId(), url);
        plugin.setUrl(call);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(view.historyCopied);
        assertFalse(view.rejectNextSettings);
        assertTrue(call.rejection != null);
        assertFalse(call.resolved);
    }

    @Test
    public void setUrlRejectedBySettingsKeepsInitialUrlOfWebViewWithoutPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, OWN_URL, null);
        register(plugin, "other", other, true);
        connectCallbacks(plugin, other);
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);

        failSetUrlOnSettings(plugin, other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertEquals(OWN_URL, other.getOptions().getUrl());
        assertNull(requestedUrl(plugin, "other"));
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
        assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);

        // The same request works once the settings do.
        TestCall retry = setUrlCall("other", NEXT_URL);
        plugin.setUrl(retry);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(retry.resolved);
        assertTrue(other.hasPendingRequestedNavigation());
        assertReactivatedOtherTargets(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void setUrlRejectedBySettingsKeepsEarlierPendingOne() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        // WebView reports the URL of a load before it commits.
        ((UrlTrackingWebView) other.getManagedWebView()).trackedUrl = NEXT_URL;
        failSetUrlOnSettings(plugin, other, NEWER_URL);
        assertTrue(other.hasPendingRequestedNavigation());
        assertEquals(NEXT_URL, other.getOptions().getUrl());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, NEWER_URL);
        assertReactivatedOtherTargets(plugin, NEXT_URL, NEWER_URL);
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertReactivatedOtherTargets(plugin, NEXT_URL, NEWER_URL);
    }

    @Test
    public void setUrlRejectedBySettingsOfInactiveWebViewIsNoTargetOnceActivated() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, OWN_URL, null);
        register(plugin, "other", other, false);
        failSetUrlOnSettings(plugin, other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, PARENT_URL, NEXT_URL);
        show(plugin, "other");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    @Test
    public void rejectedSetUrlKeepsNewerQueuedOne() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        failFirstQueuedSetUrl(plugin, parent, setUrlCall("parent", NEXT_URL), setUrlCall("parent", NEWER_URL));
        assertClearCookiesBeforeUiWorkClearsOnly(plugin, NEWER_URL, NEXT_URL);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(parent.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEWER_URL, NEXT_URL);
    }

    @Test
    public void rejectedSetUrlRestoresPendingOneOfTheSameWebView() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin);
        failFirstQueuedSetUrl(plugin, other, setUrlCall("other", NEWER_URL));
        assertTrue(other.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, NEWER_URL);
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertReactivatedOtherTargets(plugin, NEXT_URL, NEWER_URL);
    }

    @Test
    public void rejectedSetUrlsRestoreCustomTab() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog parent = parentWithCommittedPage(plugin);
        publishCurrentUrl(plugin, OWN_URL, null);
        UrlTrackingWebView view = (UrlTrackingWebView) parent.getManagedWebView();
        runOnPluginThread(() -> {
            plugin.setUrl(setUrlCall("parent", NEXT_URL));
            plugin.setUrl(setUrlCall("parent", NEWER_URL));
        });
        view.rejectCopy = true;
        ShadowLooper.shadowMainLooper().idle();
        view.rejectCopy = false;
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    /** Loads inline HTML from OWN_URL. WebView may report its commit with a data: URL without content, or as about:blank. */
    private static WebViewDialog otherWithInlineHtml(TestPlugin plugin, String committedUrl) throws Exception {
        WebViewDialog other = otherWithPendingSetUrl(plugin, INLINE_HTML);
        startPage(other, "about:blank");
        reportHistory(other, committedUrl);
        assertFalse(other.hasPendingRequestedNavigation());
        assertClearCookiesHasNoSite(plugin, OWN_URL);
        return other;
    }

    private static final String[] INLINE_COMMITS = { "about:blank", "data:text/html;charset=utf-8;base64," };

    @Test
    public void backFromInlineHtmlTargetsThePage() throws Exception {
        for (String committedUrl : INLINE_COMMITS) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithInlineHtml(plugin, committedUrl);
            startPage(other, OWN_URL);
            commitPage(other, OWN_URL);
            assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
            assertReactivatedOtherTargets(plugin, OWN_URL, NEXT_URL);
        }
    }

    @Test
    public void returnToInlineHtmlHasNoSite() throws Exception {
        for (String committedUrl : INLINE_COMMITS) {
            TestPlugin plugin = pluginWithParent();
            WebViewDialog other = otherWithInlineHtml(plugin, committedUrl);
            startPage(other, NEXT_URL);
            commitPage(other, NEXT_URL);
            assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
            startPage(other, "about:blank");
            commitPage(other, "about:blank");
            assertClearCookiesHasNoSite(plugin, NEXT_URL);
            show(plugin, "parent");
            show(plugin, "other");
            assertClearCookiesHasNoSite(plugin, NEXT_URL);
        }
    }

    @Test
    public void lateReturnToInlineHtmlKeepsNewerSetUrlPending() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithInlineHtml(plugin, "about:blank");
        startPage(other, OWN_URL);
        commitPage(other, OWN_URL);
        startPage(other, "about:blank");
        setUrlAndIdle(plugin, "other", NEXT_URL);
        commitPage(other, "about:blank");
        assertTrue(other.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void lateInlineHtmlCommitAsBlankKeepsNewerSetUrlPending() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithPendingSetUrl(plugin, INLINE_HTML);
        startPage(other, "about:blank");
        setUrlAndIdle(plugin, "other", NEXT_URL);
        reportHistory(other, "about:blank");
        reportHistory(other, "about:blank");
        assertTrue(other.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
        startPage(other, NEXT_URL);
        commitPage(other, NEXT_URL);
        assertFalse(other.hasPendingRequestedNavigation());
        assertClearCookiesClearsOnly(plugin, NEXT_URL, OWN_URL);
    }

    @Test
    public void explicitBlankAfterInlineHtmlKeepsLastPage() throws Exception {
        TestPlugin plugin = pluginWithParent();
        WebViewDialog other = otherWithInlineHtml(plugin, "about:blank");
        startPage(other, OWN_URL);
        commitPage(other, OWN_URL);
        setUrlAndIdle(plugin, "other", "about:blank");
        startPage(other, "about:blank");
        commitPage(other, "about:blank");
        assertClearCookiesClearsOnly(plugin, OWN_URL, NEXT_URL);
    }

    /** Connects the dialog to the plugin the way openWebView() does through the options. */
    private static void connectCallbacks(TestPlugin plugin, WebViewDialog dialog) throws Exception {
        Method buildCallbacks = CapgoInAppBrowserPlugin.class.getDeclaredMethod("buildCallbacks", String.class);
        buildCallbacks.setAccessible(true);
        dialog.getOptions().setCallbacks((WebViewCallbacks) buildCallbacks.invoke(plugin, dialog.getInstanceId()));
    }

    /** Opens a popup the way a page does, and lets its WebView report the about:blank placeholder. Returns the popup id. */
    private static String openPopup(TestPlugin plugin, WebViewDialog opener) throws Exception {
        plugin.bridge = bridgeWithWebView(plugin.host);
        // The browser layout and the window of the host need a Material theme, like in an app.
        plugin.host.setTheme(com.google.android.material.R.style.Theme_MaterialComponents_DayNight_NoActionBar);
        Message resultMsg = Message.obtain(new Handler(Looper.getMainLooper()));
        resultMsg.obj = opener.getManagedWebView().new WebViewTransport();
        assertTrue(plugin.createManagedPopupWindow(opener, resultMsg, true, null));
        plugin.bridge = null;
        String id = activeWebViewId(plugin);
        WebView webView = plugin.getDialog(id).getManagedWebView();
        reportLiveUrl(webView, "about:blank");
        return id;
    }

    private static void reportLiveUrl(WebView webView, String url) throws Exception {
        // Reflection, because the compile classpath lacks a class that Shadows refers to.
        Object shadow = Shadow.extract(webView);
        shadow.getClass().getMethod("pushEntryToHistory", String.class).invoke(shadow, url);
        assertEquals(url, webView.getUrl());
    }

    /** Commits a page through the installed WebView client, so the live URL and the committed URL both follow it. */
    private static void commitPage(WebViewDialog dialog, String url) throws Exception {
        WebView webView = dialog.getManagedWebView();
        if (webView instanceof UrlTrackingWebView tracking) {
            tracking.trackedUrl = url;
        }
        reportLiveUrl(webView, url);
        webView.getWebViewClient().doUpdateVisitedHistory(webView, url, false);
    }

    /** Reports the start of a page that is already the live URL. */
    private static void startPage(WebViewDialog dialog, String url) {
        WebView webView = dialog.getManagedWebView();
        ((UrlTrackingWebView) webView).trackedUrl = url;
        webView.getWebViewClient().onPageStarted(webView, url, null);
    }

    private static void setUrlAndIdle(TestPlugin plugin, String id, String url) {
        TestCall call = setUrlCall(id, url);
        plugin.setUrl(call);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(call.resolved);
    }

    private static WebViewDialog otherWithPendingSetUrl(TestPlugin plugin) throws Exception {
        return otherWithPendingSetUrl(plugin, NEXT_URL);
    }

    /** Registers an ordinary WebView that committed OWN_URL and then got a setUrl() call. */
    private static WebViewDialog otherWithPendingSetUrl(TestPlugin plugin, String requestedUrl) throws Exception {
        WebViewDialog other = dialogWithTrackedUrl(plugin.host, OWN_URL);
        // Without a title, a page start sets one on the toolbar, which this dialog does not have.
        other.getOptions().setTitle("Other");
        register(plugin, "other", other, true);
        connectCallbacks(plugin, other);
        installWebViewClient(other);
        // The page finish must not present the dialog, which has no browser layout here.
        Field initialized = WebViewDialog.class.getDeclaredField("isInitialized");
        initialized.setAccessible(true);
        initialized.set(other, true);
        commitPage(other, OWN_URL);
        plugin.setUrl(setUrlCall("other", requestedUrl));
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(other.hasPendingRequestedNavigation());
        return other;
    }

    private static void assertReactivatedOtherTargets(TestPlugin plugin, String clearedUrl, String keptUrl) {
        show(plugin, "parent");
        show(plugin, "other");
        assertClearCookiesClearsOnly(plugin, clearedUrl, keptUrl);
    }

    private static void navigateInactive(TestPlugin plugin, WebViewDialog dialog, String url) throws Exception {
        ((UrlTrackingWebView) dialog.getManagedWebView()).trackedUrl = url;
        reportNavigation(plugin, dialog.getInstanceId(), url);
    }

    /**
     * Queues the activation of a blank popup, then setUrl() for its opener, and exits the renderer of the opener between the
     * two. Returns the popup id.
     */
    private static String exitOpenerBeforeSetUrlLoads(TestPlugin plugin, String requestedUrl) throws Exception {
        WebViewDialog opener = dialogWithTrackedUrl(plugin.host, "https://parent.example/page");
        register(plugin, "parent", opener, true);
        connectCallbacks(plugin, opener);
        reportNavigation(plugin, "parent", "https://parent.example/page");
        String popupId = openPopup(plugin, opener);
        show(plugin, "parent");

        TestCall activate = callWithId(popupId);
        TestCall setUrl = setUrlCall("parent", requestedUrl);
        runOnPluginThread(() -> {
            plugin.show(activate);
            plugin.setUrl(setUrl);
        });
        // Runs only the queued activation.
        ShadowLooper.shadowMainLooper().runOneTask();
        assertTrue(activate.resolved);
        assertFalse(setUrl.resolved);
        assertEquals(popupId, activeWebViewId(plugin));
        assertEquals(requestedUrl, requestedUrl(plugin, "parent"));

        exitRenderer(opener);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(setUrl.resolved);
        return popupId;
    }

    private static void assertClearCookiesRejectsAndKeeps(TestPlugin plugin, String keptUrl) {
        CookieManager.getInstance().setCookie(keptUrl, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertEquals("session=other", CookieManager.getInstance().getCookie(keptUrl));
        assertEquals("Invalid URL", clear.rejection);
    }

    /** The real Bridge starts a whole Capacitor app, so this one only has the WebView that creating a dialog reads. */
    private static Bridge bridgeWithWebView(AppCompatActivity activity) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafe = unsafeClass.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        Bridge bridge = (Bridge) unsafeClass.getMethod("allocateInstance", Class.class).invoke(unsafe.get(null), Bridge.class);
        Field webView = Bridge.class.getDeclaredField("webView");
        webView.setAccessible(true);
        webView.set(bridge, new WebView(activity));
        return bridge;
    }

    private static void assertClearCookiesClearsOnly(TestPlugin plugin, String clearedUrl, String keptUrl) {
        CookieManager.getInstance().setCookie(clearedUrl, "session=target");
        CookieManager.getInstance().setCookie(keptUrl, "session=other");
        TestCall clear = new TestCall(new JSObject());
        plugin.clearCookies(clear);
        ShadowLooper.shadowMainLooper().idle();
        assertEquals("session=other", CookieManager.getInstance().getCookie(keptUrl));
        assertEquals("session=del", CookieManager.getInstance().getCookie(clearedUrl));
        assertNull(clear.rejection);
        assertTrue(clear.resolved);
    }

    private static WebViewDialog popupWithoutWebView(AppCompatActivity activity, WebViewDialog parent) {
        return popupWithoutWebView(activity, parent, "parent");
    }

    private static WebViewDialog popupWithoutWebView(AppCompatActivity activity, WebViewDialog parent, String openerId) {
        Options options = parent.getOptions().copyForPopup();
        options.setOpenerWebViewId(openerId);
        WebViewDialog popup = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null);
        popup.activity = activity;
        return popup;
    }

    private static WebViewDialog layerDialog(AppCompatActivity activity, String url) throws Exception {
        return layerDialog(activity, url, url);
    }

    private static WebViewDialog layerDialog(AppCompatActivity activity, String url, String webViewUrl) throws Exception {
        Options options = new Options();
        options.setUrl(url);
        WebViewDialog dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null) {
            @Override
            public boolean sendToBack(boolean transparentBackground) {
                return true;
            }

            @Override
            public void bringToFrontLayer() {}
        };
        dialog.activity = activity;
        Field viewField = WebViewDialog.class.getDeclaredField("_webView");
        viewField.setAccessible(true);
        viewField.set(dialog, new UrlTrackingWebView(activity, webViewUrl));
        return dialog;
    }

    /** Waits until the thread is blocked on a lock or done, and fails the test if neither happens in time. */
    private static void awaitBlockedOrTerminated(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(THREAD_LIMIT_SECONDS);
        while (thread.getState() != Thread.State.BLOCKED && thread.getState() != Thread.State.TERMINATED) {
            if (System.nanoTime() - deadline > 0) {
                throw new AssertionError("Thread neither blocked nor finished in time, state: " + thread.getState());
            }
            Thread.yield();
        }
    }

    private static void awaitWithinLimit(CountDownLatch latch) {
        try {
            assertTrue("Latch was not released in time", latch.await(THREAD_LIMIT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException error) {
            throw new AssertionError(error);
        }
    }

    private static void joinWithinLimit(Thread thread) throws InterruptedException {
        thread.join(TimeUnit.SECONDS.toMillis(THREAD_LIMIT_SECONDS));
        assertFalse("Thread did not finish in time, state: " + thread.getState(), thread.isAlive());
    }

    /** Invokes the callback that the WebView client uses to report a navigation. */
    private static void reportNavigation(TestPlugin plugin, String id, String url) throws Exception {
        Method buildCallbacks = CapgoInAppBrowserPlugin.class.getDeclaredMethod("buildCallbacks", String.class);
        buildCallbacks.setAccessible(true);
        ((WebViewCallbacks) buildCallbacks.invoke(plugin, id)).urlChangeEvent(url);
    }

    private static void installWebViewClient(WebViewDialog dialog) throws Exception {
        Method setWebViewClient = WebViewDialog.class.getDeclaredMethod("setWebViewClient");
        setWebViewClient.setAccessible(true);
        setWebViewClient.invoke(dialog);
    }

    private static WebResourceRequest mainFrameRequest(String url) {
        return mainFrameRequest(url, false);
    }

    private static WebResourceRequest mainFrameRequest(String url, boolean redirect) {
        Uri uri = Uri.parse(url);
        return new WebResourceRequest() {
            @Override
            public Uri getUrl() {
                return uri;
            }

            @Override
            public boolean isForMainFrame() {
                return true;
            }

            @Override
            public boolean isRedirect() {
                return redirect;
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
            public Map<String, String> getRequestHeaders() {
                return Collections.emptyMap();
            }
        };
    }

    /** Runs the renderer exit callback of the real WebView client, which dismisses the dialog without unregistering it. */
    private static void exitRenderer(WebViewDialog dialog) throws Exception {
        installWebViewClient(dialog);
        WebView webView = dialog.getManagedWebView();
        assertTrue(webView.getWebViewClient().onRenderProcessGone(webView, null));
        assertNull(dialog.getManagedWebView());
    }

    /** Runs plugin calls off the main thread, so their UI updates stay queued until the main looper runs. */
    private static void runOnPluginThread(Runnable calls) throws InterruptedException {
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                calls.run();
            } catch (Throwable failure) {
                error.set(failure);
            }
        });
        thread.setDaemon(true);
        thread.start();
        joinWithinLimit(thread);
        assertNull(error.get());
    }

    private static void close(TestPlugin plugin, String id) {
        TestCall call = callWithId(id);
        plugin.close(call);
        ShadowLooper.shadowMainLooper().idle();
        assertTrue(call.resolved);
    }

    private static TestCall setUrlCall(String id, String url) {
        JSObject data = new JSObject();
        data.put("id", id);
        data.put("url", url);
        return new TestCall(data);
    }

    private static TestCall callWithUrl(String url) {
        JSObject data = new JSObject();
        data.put("url", url);
        return new TestCall(data);
    }

    private static TestCall callWithId(String id) {
        JSObject data = new JSObject();
        data.put("id", id);
        return new TestCall(data);
    }

    private static WebViewDialog dialogWithTrackedUrl(AppCompatActivity activity, String url) throws Exception {
        return dialogWithTrackedUrl(activity, url, url);
    }

    private static WebViewDialog dialogWithTrackedUrl(AppCompatActivity activity, String optionsUrl, String webViewUrl) throws Exception {
        Options options = new Options();
        options.setUrl(optionsUrl);
        WebViewDialog dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null);
        dialog.activity = activity;
        dialog.setContentView(new FrameLayout(activity));
        UrlTrackingWebView webView = new UrlTrackingWebView(activity, webViewUrl);
        Field viewField = WebViewDialog.class.getDeclaredField("_webView");
        viewField.setAccessible(true);
        viewField.set(dialog, webView);
        return dialog;
    }

    private static void show(TestPlugin plugin, String id) {
        JSObject data = new JSObject();
        data.put("id", id);
        TestCall call = new TestCall(data);
        plugin.show(call);
        ShadowLooper.shadowMainLooper().idle();
    }

    private static void register(TestPlugin plugin, String id, WebViewDialog dialog, boolean makeActive) throws Exception {
        dialog.setInstanceId(id);
        Method register = CapgoInAppBrowserPlugin.class.getDeclaredMethod(
            "registerWebView",
            String.class,
            WebViewDialog.class,
            boolean.class
        );
        register.setAccessible(true);
        register.invoke(plugin, id, dialog, makeActive);
    }

    private static void unregister(TestPlugin plugin, String id) throws Exception {
        Method unregister = CapgoInAppBrowserPlugin.class.getDeclaredMethod("unregisterWebView", String.class);
        unregister.setAccessible(true);
        unregister.invoke(plugin, id);
    }

    private static void setCurrentUrl(TestPlugin plugin, String url) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrl");
        field.setAccessible(true);
        field.set(plugin, url);
    }

    private static void publishCurrentUrl(TestPlugin plugin, String url, String sourceWebViewId) throws Exception {
        Method setCurrentUrl = CapgoInAppBrowserPlugin.class.getDeclaredMethod("setCurrentUrl", String.class, String.class);
        setCurrentUrl.setAccessible(true);
        setCurrentUrl.invoke(plugin, url, sourceWebViewId);
    }

    private static String currentUrlWebViewId(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrlWebViewId");
        field.setAccessible(true);
        return (String) field.get(plugin);
    }

    private static String currentUrlWebViewIdUnchecked(TestPlugin plugin) {
        try {
            return currentUrlWebViewId(plugin);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static String currentUrl(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrl");
        field.setAccessible(true);
        return (String) field.get(plugin);
    }

    /** URL of the latest setUrl() for this WebView, or null without one. */
    private static String requestedUrl(TestPlugin plugin, String id) throws Exception {
        Field requests = CapgoInAppBrowserPlugin.class.getDeclaredField("urlRequests");
        requests.setAccessible(true);
        Object request = ((Map<?, ?>) requests.get(plugin)).get(id);
        if (request == null) {
            return null;
        }
        Field url = request.getClass().getDeclaredField("url");
        url.setAccessible(true);
        return (String) url.get(request);
    }

    private static String activeWebViewId(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("activeWebViewId");
        field.setAccessible(true);
        return (String) field.get(plugin);
    }

    /**
     * Pauses while adding or removing one key. Until that finishes, reads miss existing entries, the way a HashMap behaves
     * while it moves its entries to a larger table. The real map has no point where a test can pause it. A HashMap also gives
     * no guarantee for reads during a removal, so those get the same worst case.
     */
    private static class PausingRegistry extends HashMap<String, WebViewDialog> {

        private final String pausedKey;
        private final CountDownLatch resizing = new CountDownLatch(1);
        private final CountDownLatch finishResize = new CountDownLatch(1);
        private volatile boolean entriesMoving;

        PausingRegistry(String pausedKey) {
            this.pausedKey = pausedKey;
        }

        @Override
        public WebViewDialog put(String key, WebViewDialog dialog) {
            if (!pausedKey.equals(key)) {
                return super.put(key, dialog);
            }
            entriesMoving = true;
            resizing.countDown();
            awaitWithinLimit(finishResize);
            WebViewDialog previous = super.put(key, dialog);
            entriesMoving = false;
            return previous;
        }

        @Override
        public WebViewDialog remove(Object key) {
            if (!pausedKey.equals(key)) {
                return super.remove(key);
            }
            entriesMoving = true;
            resizing.countDown();
            awaitWithinLimit(finishResize);
            WebViewDialog removed = super.remove(key);
            entriesMoving = false;
            return removed;
        }

        void addWithoutPause(String key, WebViewDialog dialog) {
            super.put(key, dialog);
        }

        @Override
        public WebViewDialog get(Object key) {
            return entriesMoving ? null : super.get(key);
        }

        @Override
        public Collection<WebViewDialog> values() {
            return entriesMoving ? Collections.emptyList() : super.values();
        }

        @Override
        public Set<Map.Entry<String, WebViewDialog>> entrySet() {
            return entriesMoving ? Collections.emptySet() : super.entrySet();
        }
    }

    private static class UrlTrackingWebView extends WebView {

        private String trackedUrl;

        UrlTrackingWebView(Context context, String trackedUrl) {
            super(context);
            this.trackedUrl = trackedUrl;
        }

        @Override
        public String getUrl() {
            return trackedUrl;
        }

        private boolean rejectCopy;
        private boolean rejectNextSettings;
        private boolean historyCopied;

        @Override
        public android.webkit.WebBackForwardList copyBackForwardList() {
            if (rejectCopy) {
                throw new IllegalStateException("simulated failure applying navigation");
            }
            historyCopied = true;
            return super.copyBackForwardList();
        }

        @Override
        public android.webkit.WebSettings getSettings() {
            if (rejectNextSettings) {
                rejectNextSettings = false;
                throw new IllegalStateException("simulated failure changing settings");
            }
            return super.getSettings();
        }
    }

    /** Fails the first launches the way Android does when no activity can handle the intent. */
    private static class LaunchContext extends ContextWrapper {

        private final int failures;
        private int launches;

        LaunchContext(Context base, int failures) {
            super(base);
            this.failures = failures;
        }

        @Override
        public void startActivity(Intent intent) {
            startActivity(intent, null);
        }

        @Override
        public void startActivity(Intent intent, Bundle options) {
            launches++;
            if (launches <= failures) {
                throw new ActivityNotFoundException();
            }
        }
    }

    private static class TestCall extends PluginCall {

        private boolean resolved;
        private String rejection;

        TestCall(JSObject data) {
            super(null, "InAppBrowser", "show", "test", data);
        }

        @Override
        public void resolve() {
            resolved = true;
        }

        @Override
        public void reject(String msg) {
            rejection = msg;
        }
    }

    private static class TestPlugin extends CapgoInAppBrowserPlugin {

        private final AppCompatActivity host;
        private Context context;
        private Runnable onNextGetBridge;
        private Bridge bridge;
        private boolean activityUnavailable;

        TestPlugin(AppCompatActivity host) {
            this.host = host;
            this.context = host;
        }

        @Override
        public Context getContext() {
            return context;
        }

        @Override
        public Bridge getBridge() {
            Runnable action = onNextGetBridge;
            onNextGetBridge = null;
            if (action != null) {
                action.run();
            }
            return bridge;
        }

        private WebViewDialog getDialog(String id) throws Exception {
            Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("webViewDialogs");
            field.setAccessible(true);
            return (WebViewDialog) ((Map<?, ?>) field.get(this)).get(id);
        }

        @Override
        public PluginConfig getConfig() {
            try {
                Constructor<PluginConfig> constructor = PluginConfig.class.getDeclaredConstructor(JSONObject.class);
                constructor.setAccessible(true);
                return constructor.newInstance(new JSONObject());
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        }

        @Override
        public AppCompatActivity getActivity() {
            return activityUnavailable ? null : host;
        }
    }
}
