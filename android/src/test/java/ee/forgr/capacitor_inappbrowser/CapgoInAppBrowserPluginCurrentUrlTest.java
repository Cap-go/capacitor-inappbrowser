package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;

import android.content.Context;
import android.webkit.WebView;
import android.widget.FrameLayout;
import androidx.appcompat.app.AppCompatActivity;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CapgoInAppBrowserPluginCurrentUrlTest {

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

    private static WebViewDialog dialogWithTrackedUrl(AppCompatActivity activity, String url) throws Exception {
        Options options = new Options();
        options.setUrl(url);
        WebViewDialog dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null);
        dialog.activity = activity;
        dialog.setContentView(new FrameLayout(activity));
        UrlTrackingWebView webView = new UrlTrackingWebView(activity, url);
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

    private static String currentUrl(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("currentUrl");
        field.setAccessible(true);
        return (String) field.get(plugin);
    }

    private static String activeWebViewId(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("activeWebViewId");
        field.setAccessible(true);
        return (String) field.get(plugin);
    }

    private static class UrlTrackingWebView extends WebView {

        private final String trackedUrl;

        UrlTrackingWebView(Context context, String trackedUrl) {
            super(context);
            this.trackedUrl = trackedUrl;
        }

        @Override
        public String getUrl() {
            return trackedUrl;
        }
    }

    private static class TestCall extends PluginCall {

        TestCall(JSObject data) {
            super(null, "InAppBrowser", "show", "test", data);
        }

        @Override
        public void resolve() {}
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
    }
}
