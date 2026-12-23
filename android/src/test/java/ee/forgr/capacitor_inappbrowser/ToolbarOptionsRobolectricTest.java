package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.view.View;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ToolbarOptionsRobolectricTest {

    private static Options toolbarOptions() {
        Options options = new Options();
        options.setUrl("https://example.com");
        options.setBackgroundColor("white");
        options.setMaterialPicker(true);
        return options;
    }

    private static WebViewDialog present(Options options) {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        WebViewDialog dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null);
        dialog.activity = activity;
        dialog.presentWebView();
        dialog.show();
        ShadowLooper.idleMainLooper();
        return dialog;
    }

    @Test
    public void closeButtonTextTakesTheIconsPlace() {
        Options options = toolbarOptions();
        options.setCloseButtonText("Done");
        WebViewDialog dialog = present(options);

        TextView textButton = dialog.findViewById(R.id.closeButtonText);
        assertEquals("Done", textButton.getText().toString());
        assertEquals(View.VISIBLE, textButton.getVisibility());
        assertEquals(View.GONE, dialog.findViewById(R.id.closeButton).getVisibility());
    }

    @Test
    public void closeButtonTextRunsTheIconsClickAction() {
        Options options = toolbarOptions();
        options.setCloseButtonText("Done");
        WebViewDialog dialog = present(options);
        boolean[] clicked = { false };
        dialog.findViewById(R.id.closeButton).setOnClickListener((view) -> clicked[0] = true);

        dialog.findViewById(R.id.closeButtonText).performClick();

        assertTrue(clicked[0]);
    }

    @Test
    public void closeButtonKeepsItsIconWithoutText() {
        Options options = toolbarOptions();
        options.setCloseButtonText("");
        WebViewDialog dialog = present(options);

        assertEquals(View.GONE, dialog.findViewById(R.id.closeButtonText).getVisibility());
        assertEquals(View.VISIBLE, dialog.findViewById(R.id.closeButton).getVisibility());
    }

    @Test
    public void popupsInheritCloseButtonText() {
        Options options = toolbarOptions();
        options.setCloseButtonText("Done");

        assertEquals("Done", options.copyForPopup().getCloseButtonText());
    }
}
