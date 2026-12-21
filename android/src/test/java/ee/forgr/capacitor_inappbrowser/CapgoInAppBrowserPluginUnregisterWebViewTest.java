package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.activity.ComponentActivity;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CapgoInAppBrowserPluginUnregisterWebViewTest {

    @Test
    public void unregisterNonActiveWebViewKeepsCurrentActiveSelection() throws Exception {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        TestPlugin plugin = new TestPlugin();

        WebViewDialog dialogB = minimalDialog(activity);
        WebViewDialog dialogC = minimalDialog(activity);
        WebViewDialog dialogA = minimalDialog(activity);

        register(plugin, "B", dialogB, true);
        register(plugin, "C", dialogC, false);
        assertEquals("B", activeWebViewId(plugin));

        register(plugin, "A", dialogA, false);
        unregister(plugin, "A");
        assertEquals("B", activeWebViewId(plugin));
    }

    @Test
    public void unregisterActiveWebViewSelectsNewestRemainingRegistration() throws Exception {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        TestPlugin plugin = new TestPlugin();

        WebViewDialog dialogB = minimalDialog(activity);
        WebViewDialog dialogC = minimalDialog(activity);

        register(plugin, "B", dialogB, true);
        register(plugin, "C", dialogC, false);
        assertEquals("B", activeWebViewId(plugin));

        unregister(plugin, "B");
        assertEquals("C", activeWebViewId(plugin));
        assertNull(plugin.getDialog("B"));
    }

    private static WebViewDialog minimalDialog(ComponentActivity activity) {
        Options options = new Options();
        options.setUrl("https://example.com/");
        WebViewDialog dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null);
        dialog.activity = activity;
        return dialog;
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

    private static String activeWebViewId(TestPlugin plugin) throws Exception {
        Field field = CapgoInAppBrowserPlugin.class.getDeclaredField("activeWebViewId");
        field.setAccessible(true);
        return (String) field.get(plugin);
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
