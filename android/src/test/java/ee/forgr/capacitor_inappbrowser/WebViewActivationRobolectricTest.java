package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.appcompat.app.AppCompatActivity;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class WebViewActivationRobolectricTest {

    private static class TestPlugin extends CapgoInAppBrowserPlugin {

        AppCompatActivity host = Robolectric.buildActivity(AppCompatActivity.class).get();

        @Override
        public AppCompatActivity getActivity() {
            return host;
        }
    }

    private static WebViewDialog createDialog(TestPlugin plugin, String id) throws Exception {
        Options options = new Options();
        options.setUrl("https://example.com/activation");
        WebViewDialog dialog = new WebViewDialog(plugin.getActivity(), android.R.style.Theme_NoTitleBar, options, null, null);
        dialog.activity = plugin.getActivity();
        dialog.setInstanceId(id);
        return dialog;
    }

    private static void registerWebView(TestPlugin plugin, WebViewDialog dialog, boolean makeActive) throws Exception {
        Method register = CapgoInAppBrowserPlugin.class.getDeclaredMethod(
            "registerWebView",
            String.class,
            WebViewDialog.class,
            boolean.class
        );
        register.setAccessible(true);
        register.invoke(plugin, dialog.getInstanceId(), dialog, makeActive);
    }

    private static void unregisterWebView(TestPlugin plugin, String id) throws Exception {
        Method unregister = CapgoInAppBrowserPlugin.class.getDeclaredMethod("unregisterWebView", String.class);
        unregister.setAccessible(true);
        unregister.invoke(plugin, id);
    }

    private static String readActiveWebViewId(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("activeWebViewId");
        field.setAccessible(true);
        return (String) field.get(plugin);
    }

    @Test
    public void closingActiveRestoresPriorActiveAndKeepsActivationHistory() throws Exception {
        TestPlugin plugin = new TestPlugin();
        WebViewDialog first = createDialog(plugin, "first");
        WebViewDialog second = createDialog(plugin, "second");
        registerWebView(plugin, first, true);
        registerWebView(plugin, second, true);
        assertEquals("second", readActiveWebViewId(plugin));

        unregisterWebView(plugin, "second");
        assertEquals("first", readActiveWebViewId(plugin));

        WebViewDialog third = createDialog(plugin, "third");
        registerWebView(plugin, third, true);
        unregisterWebView(plugin, "third");
        assertEquals("first", readActiveWebViewId(plugin));
    }

    @Test
    public void closingActiveParentFallsBackToRemainingRegisteredWebView() throws Exception {
        TestPlugin plugin = new TestPlugin();
        WebViewDialog parent = createDialog(plugin, "parent");
        WebViewDialog hiddenPopup = createDialog(plugin, "popup");
        registerWebView(plugin, parent, true);
        registerWebView(plugin, hiddenPopup, false);
        assertEquals("parent", readActiveWebViewId(plugin));

        unregisterWebView(plugin, "parent");
        assertEquals("popup", readActiveWebViewId(plugin));
    }

    @Test
    public void unregisteringInactiveWebViewDoesNotChangeActiveTarget() throws Exception {
        TestPlugin plugin = new TestPlugin();
        WebViewDialog parent = createDialog(plugin, "parent");
        WebViewDialog hiddenPopup = createDialog(plugin, "popup");
        registerWebView(plugin, parent, true);
        registerWebView(plugin, hiddenPopup, false);

        unregisterWebView(plugin, "popup");
        assertEquals("parent", readActiveWebViewId(plugin));
        unregisterWebView(plugin, "missing");
        assertEquals("parent", readActiveWebViewId(plugin));
    }

    @Test
    public void unregisteringLastWebViewClearsActiveTarget() throws Exception {
        TestPlugin plugin = new TestPlugin();
        WebViewDialog only = createDialog(plugin, "only");
        registerWebView(plugin, only, true);
        unregisterWebView(plugin, "only");
        assertNull(readActiveWebViewId(plugin));
    }
}
