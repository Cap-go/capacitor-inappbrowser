package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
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
