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
import android.os.Looper;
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
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;

/**
 * Regression tests: openSecureWindow runs on Capacitor's plugin thread while handleOnResume, handleOnNewIntent and
 * handleOnDestroy run on the main thread. Provider discovery stays on the plugin thread; the ownership check and the
 * browser launch are posted to the main thread. Whatever the ordering, the call must receive exactly one response,
 * no browser may open for a call that was already settled, and no pending secure-window state may remain.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CapgoInAppBrowserPluginOpenSecureWindowRaceTest {

    @Test
    public void resumeWhileLaunchIsQueuedSkipsLaunchAndSettlesCallExactlyOnce() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        RecordingCall call = new RecordingCall(plainData());

        runOnPluginThread(() -> plugin.openSecureWindow(call));
        // The launch is now queued on the main thread; the activity resumes first.
        assertEquals("launch must run on the main thread, not the plugin thread", 0, activity.launchAttempts);
        plugin.handleOnResume();
        ShadowLooper.idleMainLooper();

        assertEquals("a call settled by resume must not open an orphaned browser", 0, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:OAuth cancelled or no callback received", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
    }

    @Test
    public void failingFallbackLaunchFromPluginThreadThenResumeSettlesCallExactlyOnce() throws Exception {
        NoBrowserActivity activity = Robolectric.buildActivity(NoBrowserActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        RecordingCall call = new RecordingCall(plainData());

        runOnPluginThread(() -> plugin.openSecureWindow(call));
        ShadowLooper.idleMainLooper();
        plugin.handleOnResume();

        assertEquals(2, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:No browser found to open auth endpoint: https://example.com/authorize", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    @Test
    public void callQueuedBehindDestroyIsRejectedWithoutLaunching() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        RecordingCall call = new RecordingCall(plainData());

        // Capacitor destroys the plugin and then calls quitSafely(): work already queued on the plugin thread still runs.
        plugin.handleOnDestroy();
        runOnPluginThread(() -> plugin.openSecureWindow(call));
        ShadowLooper.idleMainLooper();

        assertEquals("nothing may launch after destroy", 0, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:Plugin destroyed before authentication completed", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    @Test
    public void destroyWhileLaunchIsQueuedSkipsLaunchAndSettlesCallExactlyOnce() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        TestPlugin plugin = new TestPlugin(activity);
        RecordingCall call = new RecordingCall(plainData());

        runOnPluginThread(() -> plugin.openSecureWindow(call));
        plugin.handleOnDestroy();
        ShadowLooper.idleMainLooper();

        assertEquals("a call rejected by destroy must not open an orphaned browser", 0, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:Plugin destroyed before authentication completed", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    @Test
    public void destroyDuringEphemeralProviderLookupSkipsLaunchAndSettlesCallExactlyOnce() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        registerCustomTabsService(activity, "com.example.ephemeraltabs", true);
        TestPlugin plugin = new TestPlugin(activity);
        plugin.inProviderLookup = new CountDownLatch(1);
        plugin.releaseProviderLookup = new CountDownLatch(1);
        RecordingCall call = new RecordingCall(ephemeralData());

        Thread pluginThread = startPluginThread(() -> plugin.openSecureWindow(call));
        assertTrue("provider lookup never started", plugin.inProviderLookup.await(10, TimeUnit.SECONDS));
        plugin.handleOnDestroy();
        assertEquals("destroy must reject the pending call", 1, call.responses.size());
        plugin.releaseProviderLookup.countDown();
        joinPluginThread(pluginThread);
        ShadowLooper.idleMainLooper();

        assertEquals("lookup finishing after destroy must not open an orphaned browser", 0, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:Plugin destroyed before authentication completed", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
        assertNull(readField(plugin, "openSecureWindowRedirectUri"));
    }

    @Test
    public void resumeDuringEphemeralProviderLookupSkipsLaunchAndSettlesCallExactlyOnce() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        registerCustomTabsService(activity, "com.example.ephemeraltabs", true);
        TestPlugin plugin = new TestPlugin(activity);
        plugin.inProviderLookup = new CountDownLatch(1);
        plugin.releaseProviderLookup = new CountDownLatch(1);
        RecordingCall call = new RecordingCall(ephemeralData());

        Thread pluginThread = startPluginThread(() -> plugin.openSecureWindow(call));
        assertTrue("provider lookup never started", plugin.inProviderLookup.await(10, TimeUnit.SECONDS));
        plugin.handleOnResume();
        plugin.releaseProviderLookup.countDown();
        joinPluginThread(pluginThread);
        ShadowLooper.idleMainLooper();

        assertEquals("lookup finishing after resume must not open an orphaned browser", 0, activity.launchAttempts);
        assertEquals("call must be settled exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("reject:OAuth cancelled or no callback received", call.responses.get(0));
        assertNull(readField(plugin, "openSecureWindowSavedCall"));
    }

    @Test
    public void ephemeralLaunchFromPluginThreadRunsOnMainThreadAndStaysPending() throws Exception {
        BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class).get();
        registerCustomTabsService(activity, "com.example.ephemeraltabs", true);
        TestPlugin plugin = new TestPlugin(activity);
        RecordingCall call = new RecordingCall(ephemeralData());

        runOnPluginThread(() -> plugin.openSecureWindow(call));
        assertEquals(0, activity.launchAttempts);
        ShadowLooper.idleMainLooper();

        assertEquals(1, activity.launchAttempts);
        assertEquals("com.example.ephemeraltabs", activity.lastIntent.getPackage());
        assertEquals(Looper.getMainLooper().getThread(), activity.lastLaunchThread);
        assertTrue("call must stay pending until redirect or resume", call.responses.isEmpty());

        plugin.handleOnNewIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("myapp://callback?code=1")));
        assertEquals("call must resolve exactly once, got " + call.responses, 1, call.responses.size());
        assertEquals("resolve", call.responses.get(0));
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

    private static JSObject plainData() {
        JSObject data = new JSObject();
        data.put("authEndpoint", "https://example.com/authorize");
        data.put("redirectUri", "myapp://callback");
        return data;
    }

    private interface ThrowingRunnable {
        void run() throws Throwable;
    }

    private static final AtomicReference<Throwable> PLUGIN_THREAD_ERROR = new AtomicReference<>();

    /** Starts work on a separate "plugin" thread, like Capacitor's CapacitorPlugins HandlerThread. */
    private static Thread startPluginThread(ThrowingRunnable work) {
        PLUGIN_THREAD_ERROR.set(null);
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (Throwable t) {
                PLUGIN_THREAD_ERROR.set(t);
            }
        }, "CapacitorPlugins-test");
        thread.start();
        return thread;
    }

    private static void joinPluginThread(Thread thread) throws InterruptedException {
        thread.join(10_000);
        assertTrue("plugin thread did not finish", !thread.isAlive());
        if (PLUGIN_THREAD_ERROR.get() != null) {
            throw new AssertionError("plugin thread threw", PLUGIN_THREAD_ERROR.get());
        }
    }

    private static void runOnPluginThread(ThrowingRunnable work) throws InterruptedException {
        joinPluginThread(startPluginThread(work));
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

        @Override
        public void startActivity(Intent intent, Bundle options) {
            launchAttempts++;
            throw new ActivityNotFoundException("No Activity found to handle " + intent);
        }
    }

    /** Activity with a browser installed: every launch succeeds. */
    public static class BrowserActivity extends AppCompatActivity {

        volatile int launchAttempts = 0;
        volatile Intent lastIntent;
        volatile Thread lastLaunchThread;

        @Override
        public void startActivity(Intent intent, Bundle options) {
            launchAttempts++;
            lastIntent = intent;
            lastLaunchThread = Thread.currentThread();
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
        /** When set, the first getContext() call on the plugin thread (the start of provider lookup) pauses here. */
        volatile CountDownLatch inProviderLookup;
        volatile CountDownLatch releaseProviderLookup;

        TestPlugin(AppCompatActivity host) {
            this.host = host;
        }

        @Override
        public AppCompatActivity getActivity() {
            return host;
        }

        @Override
        public Context getContext() {
            CountDownLatch entered = inProviderLookup;
            if (entered != null && Thread.currentThread().getName().equals("CapacitorPlugins-test") && entered.getCount() > 0) {
                entered.countDown();
                try {
                    releaseProviderLookup.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return host;
        }
    }
}
