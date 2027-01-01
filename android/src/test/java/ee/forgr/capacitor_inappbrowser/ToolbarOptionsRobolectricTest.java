package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.TestWebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toolbar;
import androidx.activity.ComponentActivity;
import java.util.Collections;
import java.util.Map;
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
        return present(Robolectric.buildActivity(ComponentActivity.class).setup().get(), options);
    }

    private static WebViewDialog present(ComponentActivity activity, Options options) {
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
        options.setCloseButtonText("  Done  ");
        WebViewDialog dialog = present(options);

        TextView textButton = dialog.findViewById(R.id.closeButtonText);
        assertEquals("Done", textButton.getText().toString());
        assertEquals(View.VISIBLE, textButton.getVisibility());
        assertEquals(View.GONE, dialog.findViewById(R.id.closeButton).getVisibility());
    }

    @Test
    public void endTextButtonUsesLogicalPaddingWithoutTheIconTranslation() {
        Options options = toolbarOptions();
        options.setCloseButtonPosition("end");
        options.setCloseButtonText("X");
        TextView button = present(options).findViewById(R.id.closeButtonText);
        float density = button.getResources().getDisplayMetrics().density;

        Toolbar.LayoutParams params = (Toolbar.LayoutParams) button.getLayoutParams();
        assertEquals(Gravity.END, params.gravity & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK);
        assertEquals((int) (CloseButtonPositionSupport.END_PADDING_DP * density), button.getPaddingEnd());
        assertEquals(0f, button.getTranslationX(), 0f);
        assertEquals(Math.round(48 * density), button.getMinimumWidth());
        assertEquals(Gravity.CENTER, button.getGravity());
        assertEquals(1, button.getMaxLines());
        assertEquals(TextUtils.TruncateAt.END, button.getEllipsize());
    }

    @Test
    public void textButtonHasABoundedRippleOnTheDefaultToolbar() {
        Options options = toolbarOptions();
        options.setCloseButtonText("Done");
        TextView button = present(options).findViewById(R.id.closeButtonText);

        assertTrue(button.getBackground() instanceof RippleDrawable);
        RippleDrawable ripple = (RippleDrawable) button.getBackground();
        assertTrue(ripple.findDrawableByLayerId(android.R.id.mask) instanceof ColorDrawable);
    }

    @Test
    public void whitespaceOnlyCloseButtonTextKeepsTheIcon() {
        Options options = toolbarOptions();
        options.setCloseButtonText(" \t\n ");
        WebViewDialog dialog = present(options);

        assertEquals(View.GONE, dialog.findViewById(R.id.closeButtonText).getVisibility());
        assertEquals(View.VISIBLE, dialog.findViewById(R.id.closeButton).getVisibility());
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
    public void defaultToolbarButtonsKeepTheirTintAndBackground() {
        WebViewDialog dialog = present(toolbarOptions());

        // Without toolbarColor the layout's own tint and flat background stay untouched
        ImageButton closeButton = dialog.findViewById(R.id.closeButton);
        assertNull(closeButton.getColorFilter());
        assertTrue(closeButton.getBackground() instanceof ColorDrawable);
        assertEquals(0xFFEEEEEF, ((ColorDrawable) closeButton.getBackground()).getColor());
        assertNull(((ImageButton) dialog.findViewById(R.id.reloadButton)).getColorFilter());
        assertNull(((ImageButton) dialog.findViewById(R.id.shareButton)).getColorFilter());
    }

    @Test
    public void toolbarColorStillTintsTheButtons() {
        Options options = toolbarOptions();
        options.setToolbarColor("#000000");
        WebViewDialog dialog = present(options);

        ImageButton button = dialog.findViewById(R.id.closeButton);
        assertNotNull(button.getColorFilter());
        assertTrue(button.getBackground() instanceof RippleDrawable);
    }

    @Test
    public void toolbarTextColorStylesCloseTextAndProgressWithoutToolbarColor() {
        Options options = toolbarOptions();
        options.setToolbarColor("");
        options.setToolbarTextColor("#FF0000");
        options.setCloseButtonText("Done");
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);

        assertEquals(0xFFFF0000, ((TextView) dialog.findViewById(R.id.closeButtonText)).getCurrentTextColor());
        ProgressBar progressBar = dialog.findViewById(R.id.pageLoadProgress);
        assertEquals(0xFFFF0000, progressBar.getProgressTintList().getDefaultColor());
        // Image buttons keep their layout styling when no toolbarColor is set
        ImageButton closeButton = dialog.findViewById(R.id.closeButton);
        assertNull(closeButton.getColorFilter());
        assertTrue(closeButton.getBackground() instanceof ColorDrawable);
    }

    @Test
    public void toolbarTextColorStylesCloseTextAndProgressWhenToolbarColorIsUnset() {
        Options options = toolbarOptions();
        options.setToolbarTextColor("#00FF00");
        options.setCloseButtonText("Done");
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);

        assertEquals(0xFF00FF00, ((TextView) dialog.findViewById(R.id.closeButtonText)).getCurrentTextColor());
        assertEquals(0xFF00FF00, ((ProgressBar) dialog.findViewById(R.id.pageLoadProgress)).getProgressTintList().getDefaultColor());
    }

    @Test
    public void invalidToolbarTextColorKeepsTheDefaultsWithoutToolbarColor() {
        Options options = toolbarOptions();
        options.setToolbarTextColor("not-a-color");
        options.setCloseButtonText("Done");
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);

        assertEquals(0xFF262626, ((TextView) dialog.findViewById(R.id.closeButtonText)).getCurrentTextColor());
        assertEquals(0xFF000000, ((ProgressBar) dialog.findViewById(R.id.pageLoadProgress)).getProgressTintList().getDefaultColor());
    }

    @Test
    public void closeTextAndProgressKeepTheirDefaultsWithoutAnyToolbarColors() {
        Options options = toolbarOptions();
        options.setCloseButtonText("Done");
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);

        assertEquals(0xFF262626, ((TextView) dialog.findViewById(R.id.closeButtonText)).getCurrentTextColor());
        assertEquals(0xFF000000, ((ProgressBar) dialog.findViewById(R.id.pageLoadProgress)).getProgressTintList().getDefaultColor());
    }

    @Test
    public void toolbarTextColorStillWinsWithAToolbarColor() {
        Options options = toolbarOptions();
        options.setToolbarColor("#FFFFFF");
        options.setToolbarTextColor("#0000FF");
        options.setCloseButtonText("Done");
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);

        assertEquals(0xFF0000FF, ((TextView) dialog.findViewById(R.id.closeButtonText)).getCurrentTextColor());
        assertEquals(0xFF0000FF, ((ProgressBar) dialog.findViewById(R.id.pageLoadProgress)).getProgressTintList().getDefaultColor());
        assertNotNull(((ImageButton) dialog.findViewById(R.id.closeButton)).getColorFilter());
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

    private static WebView findWebView(View view) {
        if (view instanceof WebView webView) {
            return webView;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView webView = findWebView(group.getChildAt(i));
                if (webView != null) {
                    return webView;
                }
            }
        }
        return null;
    }

    private static void reportProgress(WebViewDialog dialog, int progress) {
        WebView webView = findWebView(dialog.getWindow().getDecorView());
        webView.getWebChromeClient().onProgressChanged(webView, progress);
    }

    @Test
    public void progressBarFollowsThePageLoad() {
        Options options = toolbarOptions();
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);
        ProgressBar progressBar = dialog.findViewById(R.id.pageLoadProgress);

        reportProgress(dialog, 40);
        assertEquals(View.VISIBLE, progressBar.getVisibility());
        assertEquals(40, progressBar.getProgress());

        reportProgress(dialog, 100);
        assertEquals(View.GONE, progressBar.getVisibility());
    }

    @Test
    public void progressUpdatesOnlyItsOwnBrowserAfterSendToBack() {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        Options options = toolbarOptions();
        options.setShowProgressBar(true);
        WebViewDialog first = present(activity, options);
        ProgressBar firstBar = first.findViewById(R.id.pageLoadProgress);
        WebView firstWebView = findWebView(first.getWindow().getDecorView());
        assertTrue(first.sendToBack(false));

        Options otherOptions = toolbarOptions();
        otherOptions.setShowProgressBar(true);
        WebViewDialog second = present(activity, otherOptions);
        ProgressBar secondBar = second.findViewById(R.id.pageLoadProgress);
        reportProgress(second, 20);
        assertTrue(second.sendToBack(false));

        firstWebView.getWebChromeClient().onProgressChanged(firstWebView, 60);
        assertEquals(View.VISIBLE, firstBar.getVisibility());
        assertEquals(60, firstBar.getProgress());
        assertEquals(20, secondBar.getProgress());

        firstWebView.getWebChromeClient().onProgressChanged(firstWebView, 100);
        assertEquals(View.GONE, firstBar.getVisibility());
        assertEquals(View.VISIBLE, secondBar.getVisibility());
    }

    @Test
    public void progressBarStaysHiddenWithBlankToolbar() {
        Options options = toolbarOptions();
        options.setToolbarType("blank");
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);

        reportProgress(dialog, 40);

        assertEquals(View.GONE, dialog.findViewById(R.id.pageLoadProgress).getVisibility());
    }

    @Test
    public void onlyMainFrameErrorsHideProgress() {
        Options options = toolbarOptions();
        options.setShowProgressBar(true);
        WebViewDialog dialog = present(options);
        ProgressBar bar = dialog.findViewById(R.id.pageLoadProgress);
        WebView webView = findWebView(dialog.getWindow().getDecorView());
        reportProgress(dialog, 40);

        webView.getWebViewClient().onReceivedError(webView, new Request(false), new TestWebResourceError());
        assertEquals(View.VISIBLE, bar.getVisibility());
        webView.getWebViewClient().onReceivedError(webView, new Request(true), new TestWebResourceError());
        assertEquals(View.GONE, bar.getVisibility());
    }

    private record Request(boolean isForMainFrame) implements WebResourceRequest {
        @Override
        public Uri getUrl() {
            return Uri.parse("https://example.com");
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
        public Map<String, String> getRequestHeaders() {
            return Collections.emptyMap();
        }
    }

    @Test
    public void progressBarStaysHiddenByDefault() {
        WebViewDialog dialog = present(toolbarOptions());

        reportProgress(dialog, 40);

        assertEquals(View.GONE, dialog.findViewById(R.id.pageLoadProgress).getVisibility());
    }

    @Test
    public void popupsInheritShowProgressBar() {
        Options options = toolbarOptions();
        options.setShowProgressBar(true);

        assertTrue(options.copyForPopup().getShowProgressBar());
        assertFalse(toolbarOptions().copyForPopup().getShowProgressBar());
    }
}
