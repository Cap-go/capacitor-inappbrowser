package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import androidx.appcompat.app.AppCompatActivity;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginResult;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPackageManager;

/**
 * Regression test: openSecureWindow launches on Capacitor's plugin thread while handleOnResume runs on the main thread.
 * If the activity resumes while the fallback browser launch is in progress and that launch then fails, the call must
 * still receive exactly one response and no pending secure-window state may remain.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CapgoInAppBrowserPluginOpenSecureWindowRaceTest {

    @Test
    public void resumeDuringFailingFallbackLaunchSettlesCallExactlyOnce() throws Exception {
        CountDownLatch inFallbackLaunch = new CountDownLatch(1);
        CountDownLatch resumed = new CountDownLatch(1);
        NoBrowserActivity activity = Robolectric.buildActivity(NoBrowserActivity.class).get();
        activity.inFallbackLaunch = inFallbackLaunch;
        activity.resumed = resumed;
        TestPlugin plugin = new TestPlugin(activity);

        JSObject data = new JSObject();
        data.put("authEndpoint", "https://example.com/authorize");
        data.put("redirectUri", "myapp://callback");
        RecordingCall call = new RecordingCall(data);

        AtomicReference<Throwable> pluginThreadError = new AtomicReference<>();
        Thread pluginThread = new Thread(() -> {
            try {
                plugin.openSecureWindow(call);
            } catch (Throwable t) {
                pluginThreadError.set(t);
            }
        }, "CapacitorPlugins-test");
        pluginThread.start();

        // Custom Tabs failed and the plugin thread is now inside the fallback launch: resume the activity on the main thread.
        assertTrue("fallback launch never started", inFallbackLaunch.await(10, TimeUnit.SECONDS));
        plugin.handleOnResume();
        resumed.countDown();

        pluginThread.join(10_000);
        assertTrue("plugin thread did not finish", !pluginThread.isAlive());
        if (pluginThreadError.get() != null) {
            throw new AssertionError("openSecureWindow threw", pluginThreadError.get());
        }

        assertEquals(2, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:OAuth cancelled or no callback received", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
    }

    @Test
    public void failingLaunchWithoutResumeRejectsOnceAndClearsPendingState() throws Exception {
        NoBrowserActivity activity = Robolectric.buildActivity(NoBrowserActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        JSObject data = new JSObject();
        data.put("authEndpoint", "https://example.com/authorize");
        data.put("redirectUri", "myapp://callback");
        RecordingCall call = new RecordingCall(data);

        plugin.openSecureWindow(call);
        plugin.handleOnResume();

        assertEquals(2, activity.launchAttempts);
        assertEquals(1, call.responses.size());
        assertEquals("reject:No browser found to open auth endpoint: https://example.com/authorize", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    @Test
    public void ephemeralRequestSkipsPlainFallbackAndRejectsOnce() throws Exception {
        NoBrowserActivity activity = Robolectric.buildActivity(NoBrowserActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        JSObject data = new JSObject();
        data.put("authEndpoint", "https://example.com/authorize");
        data.put("redirectUri", "myapp://callback");
        data.put("prefersEphemeralWebBrowserSession", true);
        RecordingCall call = new RecordingCall(data);

        plugin.openSecureWindow(call);
        plugin.handleOnResume();

        assertEquals("ephemeral request without an ephemeral Custom Tabs provider must not launch anything", 0, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertTrue(call.responses.get(0).startsWith("reject:"));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    @Test
    public void ephemeralRequestWithOnlyRegularBrowserRejectsOnceWithoutLaunching() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        registerRegularBrowser(activity, "com.example.regularbrowser");
        TestPlugin plugin = new TestPlugin(activity);

        RecordingCall call = new RecordingCall(ephemeralData());
        plugin.openSecureWindow(call);
        plugin.handleOnResume();

        assertEquals("a regular browser cannot isolate the session, nothing may be launched", 0, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals(
            "reject:No Custom Tabs browser supporting ephemeral sessions found to open auth endpoint: https://example.com/authorize",
            call.responses.get(0)
        );
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    @Test
    public void ephemeralRequestTargetsCustomTabsProviderSupportingEphemeralBrowsing() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        registerRegularBrowser(activity, "com.example.regularbrowser");
        registerCustomTabsService(activity, "com.example.plaintabs", false);
        registerCustomTabsService(activity, "com.example.ephemeraltabs", true);
        TestPlugin plugin = new TestPlugin(activity);

        RecordingCall call = new RecordingCall(ephemeralData());
        plugin.openSecureWindow(call);

        assertEquals(1, activity.launchAttempts);
        assertEquals("com.example.ephemeraltabs", activity.lastIntent.getPackage());
        assertTrue("call must stay pending until redirect or resume", call.responses.isEmpty());
    }

    @Test
    public void destroyDuringFailingFallbackLaunchSettlesCallExactlyOnce() throws Exception {
        CountDownLatch inFallbackLaunch = new CountDownLatch(1);
        CountDownLatch resumed = new CountDownLatch(1);
        NoBrowserActivity activity = Robolectric.buildActivity(NoBrowserActivity.class).get();
        activity.inFallbackLaunch = inFallbackLaunch;
        activity.resumed = resumed;
        TestPlugin plugin = new TestPlugin(activity);

        JSObject data = new JSObject();
        data.put("authEndpoint", "https://example.com/authorize");
        data.put("redirectUri", "myapp://callback");
        RecordingCall call = new RecordingCall(data);

        AtomicReference<Throwable> pluginThreadError = new AtomicReference<>();
        Thread pluginThread = new Thread(() -> {
            try {
                plugin.openSecureWindow(call);
            } catch (Throwable t) {
                pluginThreadError.set(t);
            }
        }, "CapacitorPlugins-test");
        pluginThread.start();

        assertTrue("fallback launch never started", inFallbackLaunch.await(10, TimeUnit.SECONDS));
        plugin.handleOnDestroy();
        resumed.countDown();

        pluginThread.join(10_000);
        assertTrue("plugin thread did not finish", !pluginThread.isAlive());
        if (pluginThreadError.get() != null) {
            throw new AssertionError("openSecureWindow threw", pluginThreadError.get());
        }

        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:Plugin destroyed before authentication completed", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    private static JSObject ephemeralData() {
        JSObject data = new JSObject();
        data.put("authEndpoint", "https://example.com/authorize");
        data.put("redirectUri", "myapp://callback");
        data.put("prefersEphemeralWebBrowserSession", true);
        return data;
    }

    private static void registerRegularBrowser(Context context, String packageName) {
        ShadowPackageManager pm = Shadow.extract(context.getPackageManager());
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"));
        view.addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo info = new ResolveInfo();
        info.activityInfo = new ActivityInfo();
        info.activityInfo.packageName = packageName;
        info.activityInfo.name = packageName + ".BrowserActivity";
        pm.addResolveInfoForIntent(view, info);
    }

    private static void registerCustomTabsService(Context context, String packageName, boolean supportsEphemeral) {
        ShadowPackageManager pm = Shadow.extract(context.getPackageManager());
        ComponentName component = new ComponentName(packageName, packageName + ".TabsService");
        pm.addServiceIfNotPresent(component);
        IntentFilter filter = new IntentFilter("android.support.customtabs.action.CustomTabsService");
        if (supportsEphemeral) {
            filter.addCategory("androidx.browser.customtabs.category.EphemeralBrowsing");
        }
        try {
            pm.addIntentFilterForService(component, filter);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void overlappingCallIsRejectedAndFirstCallStillResolves() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);

        JSObject dataA = new JSObject();
        dataA.put("authEndpoint", "https://example.com/authorize?a");
        dataA.put("redirectUri", "myapp://callback-a");
        RecordingCall callA = new RecordingCall(dataA);
        JSObject dataB = new JSObject();
        dataB.put("authEndpoint", "https://example.com/authorize?b");
        dataB.put("redirectUri", "myapp://callback-b");
        RecordingCall callB = new RecordingCall(dataB);

        plugin.openSecureWindow(callA);
        plugin.openSecureWindow(callB);

        assertEquals("only the first call may launch a browser", 1, activity.launchAttempts);
        assertEquals("second call must be rejected exactly once, got " + callB.responses, 1, callB.responses.size());
        assertEquals("reject:An authentication session is already in progress", callB.responses.get(0));
        assertTrue("first call must still be pending", callA.responses.isEmpty());

        plugin.handleOnNewIntent(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("myapp://callback-a?code=1")));

        assertEquals("first call must resolve exactly once, got " + callA.responses, 1, callA.responses.size());
        assertEquals("resolve", callA.responses.get(0));
        assertEquals(1, callB.responses.size());
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
    }

    private static Object readField(CapgoInAppBrowserPlugin plugin, String name) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(plugin);
    }

    /** Activity with no browser installed: every launch throws ActivityNotFoundException. */
    public static class NoBrowserActivity extends AppCompatActivity {

        volatile int launchAttempts = 0;
        CountDownLatch inFallbackLaunch;
        CountDownLatch resumed;

        @Override
        public void startActivity(Intent intent, Bundle options) {
            launchAttempts++;
            if (launchAttempts == 2 && inFallbackLaunch != null) {
                // Fallback ACTION_VIEW launch: let the main thread resume the activity before this launch fails.
                inFallbackLaunch.countDown();
                try {
                    resumed.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            throw new ActivityNotFoundException("No Activity found to handle " + intent);
        }
    }

    /** Activity with a browser installed: every launch succeeds. */
    public static class BrowserActivity extends AppCompatActivity {

        volatile int launchAttempts = 0;
        volatile Intent lastIntent;

        @Override
        public void startActivity(Intent intent, Bundle options) {
            launchAttempts++;
            lastIntent = intent;
        }
    }

    private static class RecordingCall extends PluginCall {

        final List<String> responses = new CopyOnWriteArrayList<>();

        RecordingCall(JSObject data) {
            super(null, "InAppBrowser", "openSecureWindow", "test", data);
        }

        @Override
        public void successCallback(PluginResult successResult) {
            responses.add("resolve");
        }

        @Override
        public void resolve(JSObject data) {
            responses.add("resolve");
        }

        @Override
        public void reject(String msg, String code, Exception ex, JSObject data) {
            responses.add("reject:" + msg);
        }
    }

    private static class TestPlugin extends CapgoInAppBrowserPlugin {

        private final AppCompatActivity host;

        TestPlugin(AppCompatActivity host) {
            this.host = host;
        }

        @Override
        public AppCompatActivity getActivity() {
            return host;
        }

        @Override
        public Context getContext() {
            return host;
        }
    }
}
