package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.*;

import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;
import androidx.activity.ComponentActivity;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.button.MaterialButton;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class WebViewFullscreenRobolectricTest {

    private static class Fixture {

        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        Options options = new Options();
        WebViewDialog dialog;
        WebView webView;
        androidx.swiperefreshlayout.widget.SwipeRefreshLayout container;
        View toolbar;
        CoordinatorLayout root;
        List<Boolean> events = new ArrayList<>();

        Fixture(boolean startup, boolean hidden) throws Exception {
            this(startup, hidden, false);
        }

        Fixture(boolean startup, boolean hidden, boolean hostImmersive) throws Exception {
            options.setUrl("https://example.com/start");
            options.setTitle("Browser");
            options.setFullscreen(startup);
            options.setHidden(hidden);
            if (hostImmersive) {
                android.view.Window hostWindow = activity.getWindow();
                WindowCompat.setDecorFitsSystemWindows(hostWindow, false);
                WindowInsetsControllerCompat hostController = WindowCompat.getInsetsController(hostWindow, hostWindow.getDecorView());
                hostController.hide(WindowInsetsCompat.Type.systemBars());
                hostController.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                ViewCompat.dispatchApplyWindowInsets(
                    hostWindow.getDecorView(),
                    new WindowInsetsCompat.Builder()
                        .setVisible(WindowInsetsCompat.Type.statusBars(), false)
                        .setVisible(WindowInsetsCompat.Type.navigationBars(), false)
                        .build()
                );
            }
            dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null);
            dialog.activity = activity;
            root = new CoordinatorLayout(activity);
            root.setId(R.id.coordinator_layout);
            container = new androidx.swiperefreshlayout.widget.SwipeRefreshLayout(activity);
            container.setId(R.id.content_browser_layout);
            container.setPadding(1, 20, 3, 40);
            webView = new WebView(activity);
            container.addView(webView);
            toolbar = new AppBarLayout(new ContextThemeWrapper(activity, R.style.InAppBrowserMaterialTheme));
            toolbar.setLayoutParams(new CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100));
            CoordinatorLayout.LayoutParams contentParams = new CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            );
            contentParams.setBehavior(new AppBarLayout.ScrollingViewBehavior());
            container.setLayoutParams(contentParams);
            toolbar.setId(R.id.app_bar_layout);
            root.addView(toolbar);
            root.addView(container);
            dialog.setContentView(root);
            Field field = WebViewDialog.class.getDeclaredField("_webView");
            field.setAccessible(true);
            field.set(dialog, webView);
            dialog.setFullscreenChangeListener(events::add);
            dialog.show();
        }
    }

    private static WebViewDialog browserLayoutDialog(ComponentActivity activity, Options options, boolean hostImmersive) throws Exception {
        return browserLayoutDialog(activity, options, hostImmersive, true);
    }

    private static WebViewDialog browserLayoutDialog(
        ComponentActivity activity,
        Options options,
        boolean hostImmersive,
        boolean idleMainLooper
    ) throws Exception {
        if (hostImmersive) {
            Window hostWindow = activity.getWindow();
            WindowCompat.setDecorFitsSystemWindows(hostWindow, false);
            WindowInsetsControllerCompat hostController = WindowCompat.getInsetsController(hostWindow, hostWindow.getDecorView());
            hostController.hide(WindowInsetsCompat.Type.systemBars());
            hostController.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            ViewCompat.dispatchApplyWindowInsets(
                hostWindow.getDecorView(),
                new WindowInsetsCompat.Builder()
                    .setVisible(WindowInsetsCompat.Type.statusBars(), false)
                    .setVisible(WindowInsetsCompat.Type.navigationBars(), false)
                    .build()
            );
        }

        options.setMaterialPicker(true);
        if (options.getBackgroundColor() == null) {
            options.setBackgroundColor("white");
        }
        WebViewDialog dialog = new WebViewDialog(activity, android.R.style.Theme_NoTitleBar, options, null, null);
        dialog.activity = activity;
        dialog.presentWebView();
        dialog.show();
        if (idleMainLooper) {
            ShadowLooper.idleMainLooper();
        }
        return dialog;
    }

    @Test
    @Config(sdk = 35)
    public void hiddenHostStatusBarHidesStatusBarColorViewAfterChromeRefresh() throws Exception {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        Options options = new Options();
        options.setUrl("https://example.com");
        options.setBackgroundColor("white");
        options.setMaterialPicker(true);
        WebViewDialog dialog = browserLayoutDialog(activity, options, true);

        View statusBarColorView = dialog.findViewById(R.id.status_bar_color_view);
        assertNotNull(statusBarColorView);
        assertEquals(View.GONE, statusBarColorView.getVisibility());
        assertEquals(0, statusBarColorView.getLayoutParams().height);

        Method refresh = WebViewDialog.class.getDeclaredMethod("refreshEdgeToEdgeChrome");
        refresh.setAccessible(true);
        refresh.invoke(dialog);
        ShadowLooper.idleMainLooper();

        assertEquals(View.GONE, statusBarColorView.getVisibility());
        assertEquals(0, statusBarColorView.getLayoutParams().height);
    }

    @Test
    @Config(sdk = 35)
    public void hiddenHostStatusBarKeepsAppBarTopInsetZeroAfterSafeAreaInsets() throws Exception {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        Options options = new Options();
        options.setUrl("https://example.com");
        options.setBackgroundColor("white");
        options.setMaterialPicker(true);
        options.setEnabledSafeTopMargin(true);
        WebViewDialog dialog = browserLayoutDialog(activity, options, true);

        com.google.android.material.appbar.AppBarLayout appBarLayout = dialog.findViewById(R.id.app_bar_layout);
        assertNotNull(appBarLayout);
        assertEquals(0, appBarLayout.getPaddingTop());

        Method applySafeAreaInsets = WebViewDialog.class.getDeclaredMethod(
            "applySafeAreaInsets",
            Insets.class,
            Insets.class,
            Insets.class,
            Insets.class,
            Insets.class,
            boolean.class,
            boolean.class,
            boolean.class
        );
        applySafeAreaInsets.setAccessible(true);
        View toolbarView = dialog.findViewById(R.id.tool_bar);
        boolean appBarHandlesTopInset = Build.VERSION.SDK_INT >= 35 && toolbarView != null && toolbarView.getParent() == appBarLayout;
        assertTrue(appBarHandlesTopInset);

        applySafeAreaInsets.invoke(
            dialog,
            Insets.of(0, 0, 0, 0),
            Insets.of(0, 0, 0, 0),
            Insets.of(0, 0, 0, 0),
            Insets.of(0, 0, 0, 0),
            Insets.of(0, 0, 0, 0),
            false,
            appBarHandlesTopInset,
            true
        );
        ShadowLooper.idleMainLooper();

        assertEquals(0, appBarLayout.getPaddingTop());
    }

    @Test
    public void hostBarSyncSkippedDuringDialogMediaFullscreen() throws Exception {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        Window hostWindow = activity.getWindow();
        WindowInsetsControllerCompat hostController = WindowCompat.getInsetsController(hostWindow, hostWindow.getDecorView());
        hostController.show(WindowInsetsCompat.Type.statusBars());
        hostController.show(WindowInsetsCompat.Type.navigationBars());
        ViewCompat.dispatchApplyWindowInsets(
            hostWindow.getDecorView(),
            new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                .setVisible(WindowInsetsCompat.Type.statusBars(), true)
                .setVisible(WindowInsetsCompat.Type.navigationBars(), true)
                .build()
        );

        Options options = new Options();
        options.setUrl("https://example.com");
        options.setBackgroundColor("white");
        // idleMainLooper=false: media fullscreen must be active before the posted host sync runs.
        WebViewDialog dialog = browserLayoutDialog(activity, options, false, false);

        Method show = WebViewDialog.class.getDeclaredMethod(
            "showCustomFullscreenView",
            View.class,
            WebChromeClient.CustomViewCallback.class
        );
        show.setAccessible(true);
        show.invoke(dialog, new View(activity), (WebChromeClient.CustomViewCallback) () -> {});

        Field customViewField = WebViewDialog.class.getDeclaredField("customFullscreenView");
        customViewField.setAccessible(true);
        assertNotNull(customViewField.get(dialog));

        ShadowLooper.idleMainLooper();

        Window dialogWindow = dialog.getWindow();
        SystemBarsControllerState afterPostedSync = SystemBarsControllerState.capture(dialogWindow);
        assertFalse(afterPostedSync.isStatusVisible());
        assertFalse(afterPostedSync.isNavigationVisible());
    }

    @Test
    @Config(sdk = 35)
    public void visibleHostStatusBarKeepsStatusBarColorViewAfterChromeRefresh() throws Exception {
        ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
        android.view.Window hostWindow = activity.getWindow();
        WindowInsetsControllerCompat hostController = WindowCompat.getInsetsController(hostWindow, hostWindow.getDecorView());
        hostController.show(WindowInsetsCompat.Type.statusBars());
        ViewCompat.dispatchApplyWindowInsets(
            hostWindow.getDecorView(),
            new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                .setVisible(WindowInsetsCompat.Type.statusBars(), true)
                .build()
        );

        Options options = new Options();
        options.setUrl("https://example.com");
        options.setBackgroundColor("white");
        options.setMaterialPicker(true);
        WebViewDialog dialog = browserLayoutDialog(activity, options, false);

        View statusBarColorView = dialog.findViewById(R.id.status_bar_color_view);
        assertNotNull(statusBarColorView);
        assertEquals(View.VISIBLE, statusBarColorView.getVisibility());

        Method refresh = WebViewDialog.class.getDeclaredMethod("refreshEdgeToEdgeChrome");
        refresh.setAccessible(true);
        refresh.invoke(dialog);
        ShadowLooper.idleMainLooper();

        assertEquals(View.VISIBLE, statusBarColorView.getVisibility());
    }

    @Test
    public void dialogFollowsHostImmersiveBarsAcrossFullscreenToggle() throws Exception {
        Fixture f = new Fixture(false, false, true);
        ShadowLooper.idleMainLooper();
        WindowInsetsControllerCompat dialogController = WindowCompat.getInsetsController(
            f.dialog.getWindow(),
            f.dialog.getWindow().getDecorView()
        );
        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE, dialogController.getSystemBarsBehavior());
        SystemBarsControllerState afterOpen = SystemBarsControllerState.capture(f.dialog.getWindow());
        assertFalse(afterOpen.isStatusVisible());
        assertFalse(afterOpen.isNavigationVisible());

        f.dialog.setFullscreen(true);
        f.dialog.setFullscreen(false);
        ShadowLooper.idleMainLooper();

        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE, dialogController.getSystemBarsBehavior());
        SystemBarsControllerState afterToggle = SystemBarsControllerState.capture(f.dialog.getWindow());
        assertFalse(afterToggle.isStatusVisible());
        assertFalse(afterToggle.isNavigationVisible());
    }

    @Test
    public void transitionsKeepLiveWebViewAndRestoreWindowAndPadding() throws Exception {
        Fixture f = new Fixture(false, false);
        int flags = f.dialog.getWindow().getAttributes().flags;
        boolean decorFitsSystemWindows = SystemUiChromeSupport.getDecorFitsSystemWindows(f.dialog.getWindow());
        Object parent = f.webView.getParent();
        f.dialog.setFullscreen(true);
        f.dialog.setFullscreen(true);
        assertTrue(f.dialog.isFullscreen());
        assertEquals(View.GONE, f.toolbar.getVisibility());
        assertEquals(0, f.container.getPaddingTop());
        assertSame(parent, f.webView.getParent());
        f.dialog.setFullscreen(false);
        f.dialog.setFullscreen(false);
        assertEquals(flags, f.dialog.getWindow().getAttributes().flags);
        assertEquals(decorFitsSystemWindows, SystemUiChromeSupport.getDecorFitsSystemWindows(f.dialog.getWindow()));
        assertEquals(View.VISIBLE, f.toolbar.getVisibility());
        assertEquals(20, f.container.getPaddingTop());
        assertEquals(40, f.container.getPaddingBottom());
        assertEquals(List.of(true, false), f.events);
        assertSame(parent, f.webView.getParent());
    }

    @Test
    public void runtimeFullscreenFillsMeasuredWindowAndRestoresToolbarLayout() throws Exception {
        Fixture f = new Fixture(false, false);
        CoordinatorLayout.LayoutParams params = (CoordinatorLayout.LayoutParams) f.container.getLayoutParams();
        Object behavior = params.getBehavior();
        Object parent = f.webView.getParent();
        for (int[] size : new int[][] { { 400, 800 }, { 800, 400 }, { 400, 800 } }) {
            f.root.measure(
                View.MeasureSpec.makeMeasureSpec(size[0], View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(size[1], View.MeasureSpec.EXACTLY)
            );
            f.root.layout(0, 0, size[0], size[1]);
            assertEquals(100, f.container.getTop());
            assertEquals(size[1] - 100, f.container.getHeight());

            f.dialog.setFullscreen(true);
            f.root.measure(
                View.MeasureSpec.makeMeasureSpec(size[0], View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(size[1], View.MeasureSpec.EXACTLY)
            );
            f.root.layout(0, 0, size[0], size[1]);
            assertEquals("Fullscreen must remove the measured toolbar offset", 0, f.container.getTop());
            assertEquals(size[1], f.container.getHeight());
            assertEquals(size[0], f.container.getWidth());
            assertSame(parent, f.webView.getParent());

            f.dialog.setFullscreen(false);
            f.root.measure(
                View.MeasureSpec.makeMeasureSpec(size[0], View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(size[1], View.MeasureSpec.EXACTLY)
            );
            f.root.layout(0, 0, size[0], size[1]);
            assertEquals(100, f.container.getTop());
            assertEquals(size[1] - 100, f.container.getHeight());
            assertSame(behavior, params.getBehavior());
        }
    }

    @Test
    public void startupEntersAndBackExitsWithoutClosing() throws Exception {
        Fixture f = new Fixture(true, false);
        assertTrue(f.dialog.isFullscreen());
        f.dialog.getOnBackPressedDispatcher().onBackPressed();
        assertFalse(f.dialog.isFullscreen());
        assertTrue(f.dialog.isShowing());
    }

    @Test
    public void hiddenStartupWaitsUntilShownAndBackgroundCancelsPendingEntry() throws Exception {
        Fixture f = new Fixture(true, true);
        assertFalse(f.dialog.isFullscreen());
        assertTrue(f.events.isEmpty());
        f.dialog.setHidden(false);
        assertTrue(f.dialog.isFullscreen());
        f.dialog.clearFullscreen();
        assertFalse(f.options.isFullscreen());
        Fixture pending = new Fixture(true, true);
        pending.dialog.clearFullscreen();
        pending.dialog.setHidden(false);
        assertFalse(pending.dialog.isFullscreen());
    }

    @Test
    public void inactiveHiddenStartupSkipsFullscreenWhenPageShowsItself() throws Exception {
        Fixture pending = new Fixture(true, true);
        pending.dialog.setActiveForBackNavigation(false);
        Fixture active = new Fixture(true, false);

        pending.dialog.setHidden(false);

        assertTrue(pending.dialog.isShowing());
        assertFalse(pending.dialog.isFullscreen());
        assertFalse(pending.options.isFullscreen());
        assertTrue(pending.events.isEmpty());
        assertTrue(active.dialog.isFullscreen());
        pending.dialog.setActiveForBackNavigation(true);
        pending.dialog.setHidden(false);
        assertFalse(pending.dialog.isFullscreen());
    }

    @Test
    public void inactiveStartupSkipsFullscreenAtPresentation() throws Exception {
        Fixture pending = new Fixture(true, true);
        pending.dialog.setActiveForBackNavigation(false);
        pending.options.setHidden(false);

        pending.dialog.onStart();

        assertFalse(pending.dialog.isFullscreen());
        assertFalse(pending.options.isFullscreen());
        assertTrue(pending.events.isEmpty());
    }

    @Test
    public void hideClearsFullscreenWithoutDestroyingWebView() throws Exception {
        Fixture f = new Fixture(true, false);
        Object parent = f.webView.getParent();
        f.dialog.setHidden(true);
        assertFalse(f.dialog.isFullscreen());
        assertSame(parent, f.webView.getParent());
        f.dialog.setHidden(false);
        assertFalse(f.dialog.isFullscreen());
    }

    @Test
    public void exitButtonIsAccessibleAndDoesNotClose() throws Exception {
        Fixture f = new Fixture(true, false);
        Field field = WebViewDialog.class.getDeclaredField("fullscreenExitButton");
        field.setAccessible(true);
        MaterialButton button = (MaterialButton) field.get(f.dialog);
        assertEquals("Exit fullscreen", button.getContentDescription());
        float density = f.activity.getResources().getDisplayMetrics().density;
        assertTrue(button.getLayoutParams().width >= 48 * density);
        assertTrue(button.getLayoutParams().height >= 48 * density);
        assertNotNull(button.getIcon());
        assertEquals("", button.getText().toString());
        assertFalse(button.isCheckable());
        assertTrue(button.getStateListShapeAppearanceModel().isStateful());
        button.performClick();
        assertFalse(f.dialog.isFullscreen());
        assertTrue(f.dialog.isShowing());
    }

    @Test
    public void mediaReturnsToNativeFullscreenThenGlobalExitRestoresBaseline() throws Exception {
        Fixture f = new Fixture(false, false);
        int flags = f.dialog.getWindow().getAttributes().flags;
        f.dialog.setFullscreen(true);
        Method show = WebViewDialog.class.getDeclaredMethod(
            "showCustomFullscreenView",
            View.class,
            WebChromeClient.CustomViewCallback.class
        );
        show.setAccessible(true);
        List<Boolean> hidden = new ArrayList<>();
        show.invoke(f.dialog, new View(f.activity), (WebChromeClient.CustomViewCallback) () -> hidden.add(true));
        Method exit = WebViewDialog.class.getDeclaredMethod("exitCustomFullscreenView");
        exit.setAccessible(true);
        exit.invoke(f.dialog);
        assertTrue(f.dialog.isFullscreen());
        f.dialog.clearFullscreen();
        assertEquals(flags, f.dialog.getWindow().getAttributes().flags);
        assertEquals(1, hidden.size());
    }

    @Test
    public void disallowedWebViewFullscreenRejectsCustomViewAndKeepsToolbar() throws Exception {
        Fixture f = new Fixture(false, false);
        f.options.setAllowWebViewFullscreen(false);
        Method show = WebViewDialog.class.getDeclaredMethod(
            "showCustomFullscreenView",
            View.class,
            WebChromeClient.CustomViewCallback.class
        );
        show.setAccessible(true);
        List<Boolean> hidden = new ArrayList<>();
        View video = new View(f.activity);
        show.invoke(f.dialog, video, (WebChromeClient.CustomViewCallback) () -> hidden.add(true));

        assertEquals(List.of(true), hidden);
        assertNull(video.getParent());
        assertEquals(View.VISIBLE, f.webView.getVisibility());
        assertEquals(View.VISIBLE, f.toolbar.getVisibility());
        assertTrue(f.dialog.isShowing());
    }

    @Test
    @Config(sdk = { 34, 35 })
    public void backExitsMediaFullscreenWithoutDismissing() throws Exception {
        Fixture f = new Fixture(false, false);
        f.dialog.applyBackNavigationPolicy();
        Method show = WebViewDialog.class.getDeclaredMethod(
            "showCustomFullscreenView",
            View.class,
            WebChromeClient.CustomViewCallback.class
        );
        show.setAccessible(true);
        List<Boolean> hidden = new ArrayList<>();
        View video = new View(f.activity);
        show.invoke(f.dialog, video, (WebChromeClient.CustomViewCallback) () -> hidden.add(true));

        f.dialog.getOnBackPressedDispatcher().onBackPressed();

        assertNull(video.getParent());
        assertEquals(View.VISIBLE, f.webView.getVisibility());
        assertEquals(List.of(true), hidden);
        assertTrue(f.dialog.isShowing());
    }

    @Test
    public void backExitsNestedMediaBeforeBrowserFullscreen() throws Exception {
        Fixture f = new Fixture(false, false);
        f.dialog.applyBackNavigationPolicy();
        int flags = f.dialog.getWindow().getAttributes().flags;
        f.dialog.setFullscreen(true);
        Method show = WebViewDialog.class.getDeclaredMethod(
            "showCustomFullscreenView",
            View.class,
            WebChromeClient.CustomViewCallback.class
        );
        show.setAccessible(true);
        List<Boolean> hidden = new ArrayList<>();
        View video = new View(f.activity);
        show.invoke(f.dialog, video, (WebChromeClient.CustomViewCallback) () -> hidden.add(true));

        f.dialog.getOnBackPressedDispatcher().onBackPressed();

        assertTrue("First Back must retain browser fullscreen", f.dialog.isFullscreen());
        assertNull(video.getParent());
        assertEquals(View.VISIBLE, f.webView.getVisibility());
        assertEquals(View.GONE, f.toolbar.getVisibility());
        assertEquals(List.of(true), hidden);
        assertEquals(List.of(true), f.events);
        assertTrue(f.dialog.isShowing());

        f.dialog.getOnBackPressedDispatcher().onBackPressed();

        assertFalse(f.dialog.isFullscreen());
        assertEquals(flags, f.dialog.getWindow().getAttributes().flags);
        assertEquals(View.VISIBLE, f.toolbar.getVisibility());
        assertEquals(List.of(true), hidden);
        assertEquals(List.of(true, false), f.events);
        assertTrue(f.dialog.isShowing());
    }

    private static int publishedSafeAreaBottom(boolean fullscreen, boolean enabledSafeBottomMargin) throws Exception {
        Fixture f = new Fixture(fullscreen, false);
        f.options.setEnabledSafeMargin(enabledSafeBottomMargin);
        ShadowLooper.idleMainLooper();
        assertEquals(fullscreen, f.dialog.isFullscreen());
        WindowInsetsCompat insets = new WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
            .build();
        Method applyInsets = WebViewDialog.class.getDeclaredMethod(
            "applyWindowInsetsToWebView",
            WindowInsetsCompat.class,
            boolean.class,
            View.class
        );
        applyInsets.setAccessible(true);
        applyInsets.invoke(f.dialog, insets, SystemUiChromeSupport.requiresEdgeToEdgeChrome(Build.VERSION.SDK_INT), f.toolbar);
        Field published = WebViewDialog.class.getDeclaredField("injectedSafeAreaBottom");
        published.setAccessible(true);
        return published.getInt(f.dialog);
    }

    private static void showHostStatusBar(ComponentActivity activity) {
        Window hostWindow = activity.getWindow();
        WindowCompat.getInsetsController(hostWindow, hostWindow.getDecorView()).show(WindowInsetsCompat.Type.statusBars());
        ViewCompat.dispatchApplyWindowInsets(
            hostWindow.getDecorView(),
            new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                .setVisible(WindowInsetsCompat.Type.statusBars(), true)
                .build()
        );
    }

    private static int publishedSafeArea(WebViewDialog dialog, String edge) throws Exception {
        Field published = WebViewDialog.class.getDeclaredField("injectedSafeArea" + edge);
        published.setAccessible(true);
        return published.getInt(dialog);
    }

    private static void applyInsets(WebViewDialog dialog, WindowInsetsCompat insets) throws Exception {
        Method applyInsets = WebViewDialog.class.getDeclaredMethod(
            "applyWindowInsetsToWebView",
            WindowInsetsCompat.class,
            boolean.class,
            View.class
        );
        applyInsets.setAccessible(true);
        applyInsets.invoke(
            dialog,
            insets,
            SystemUiChromeSupport.requiresEdgeToEdgeChrome(Build.VERSION.SDK_INT),
            dialog.findViewById(R.id.tool_bar)
        );
    }

    @Test
    @Config(sdk = 35)
    public void visibleToolbarAlreadyClearsTheCssTopInset() throws Exception {
        for (String toolbarType : new String[] { "", "blank" }) {
            ComponentActivity activity = Robolectric.buildActivity(ComponentActivity.class).setup().get();
            showHostStatusBar(activity);
            Options options = new Options();
            options.setUrl("https://example.com");
            options.setToolbarType(toolbarType);
            options.setEnabledSafeTopMargin(false);
            options.setEnabledSafeMargin(false);
            WebViewDialog dialog = browserLayoutDialog(activity, options, false);
            applyInsets(
                dialog,
                new WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                    .build()
            );
            boolean blank = toolbarType.equals("blank");
            if (!blank) {
                assertEquals(24, dialog.findViewById(R.id.app_bar_layout).getPaddingTop());
            }
            assertEquals("toolbar type '" + toolbarType + "'", blank ? 24 : 0, publishedSafeArea(dialog, "Top"));
            assertEquals(48, publishedSafeArea(dialog, "Bottom"));
        }
    }

    @Test
    @Config(sdk = 35)
    public void sizedWindowPublishesOnlyTheCssInsetsItReceives() throws Exception {
        for (boolean sized : new boolean[] { true, false }) {
            Fixture f = new Fixture(false, false);
            showHostStatusBar(f.activity);
            f.options.setEnabledSafeTopMargin(false);
            f.options.setEnabledSafeMargin(false);
            if (sized) {
                f.options.setWidth(200);
                f.options.setHeight(200);
            }
            ShadowLooper.idleMainLooper();
            applyInsets(f.dialog, new WindowInsetsCompat.Builder().build());
            for (String edge : new String[] { "Top", "Bottom" }) {
                // A full-size window that reports nothing still falls back to the system bar heights.
                assertEquals(edge + " when sized: " + sized, !sized, publishedSafeArea(f.dialog, edge) > 0);
            }
            applyInsets(
                f.dialog,
                new WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                    .build()
            );
            assertEquals(24, publishedSafeArea(f.dialog, "Top"));
            assertEquals(48, publishedSafeArea(f.dialog, "Bottom"));
        }
    }

    @Test
    @Config(sdk = 35)
    public void backLayerLeavesCssInsetsToTheHostWindow() throws Exception {
        Fixture f = new Fixture(false, false);
        f.options.setEnabledSafeTopMargin(false);
        f.options.setEnabledSafeMargin(false);
        ShadowLooper.idleMainLooper();
        WindowInsetsCompat insets = new WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
            .build();
        Method applyInsets = WebViewDialog.class.getDeclaredMethod(
            "applyWindowInsetsToWebView",
            WindowInsetsCompat.class,
            boolean.class,
            View.class
        );
        applyInsets.setAccessible(true);
        Field backLayer = WebViewDialog.class.getDeclaredField("backLayerActive");
        backLayer.setAccessible(true);
        for (boolean active : new boolean[] { false, true, false }) {
            backLayer.setBoolean(f.dialog, active);
            applyInsets.invoke(f.dialog, insets, true, f.toolbar);
            for (String edge : new String[] { "Top", "Bottom" }) {
                Field published = WebViewDialog.class.getDeclaredField("injectedSafeArea" + edge);
                published.setAccessible(true);
                int physicalInset = edge.equals("Top") ? 24 : 48;
                assertEquals(edge + " in back layer: " + active, active ? 0 : physicalInset, published.getInt(f.dialog));
            }
        }
    }

    @Test
    @Config(sdk = { 28, 29, 33, 34 })
    public void windowAboveNavigationBarPublishesNoCssBottomInset() throws Exception {
        assertEquals(0, publishedSafeAreaBottom(false, false));
    }

    @Test
    @Config(sdk = 35)
    public void edgeToEdgeWindowPublishesCssBottomInset() throws Exception {
        assertEquals(48, publishedSafeAreaBottom(false, false));
    }

    @Test
    @Config(sdk = { 29, 34, 35 })
    public void nativeFullscreenPublishesCssBottomInset() throws Exception {
        assertEquals(48, publishedSafeAreaBottom(true, false));
    }

    @Test
    @Config(sdk = { 29, 34, 35 })
    public void safeBottomMarginPublishesCssBottomInset() throws Exception {
        assertEquals(48, publishedSafeAreaBottom(false, true));
    }

    @Test
    @Config(sdk = { 34, 35 })
    public void fullscreenInsetsKeepContentAboveKeyboardAndRestoreBaseline() throws Exception {
        Fixture f = new Fixture(false, false);
        f.dialog.setFullscreen(true);
        Method applyInsets = WebViewDialog.class.getDeclaredMethod(
            "applyWindowInsetsToWebView",
            WindowInsetsCompat.class,
            boolean.class,
            View.class
        );
        applyInsets.setAccessible(true);
        for (boolean keyboardVisible : new boolean[] { true, false }) {
            WindowInsetsCompat insets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(10, 25, 15, 30))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboardVisible ? 300 : 0))
                .setVisible(WindowInsetsCompat.Type.ime(), keyboardVisible)
                .build();
            applyInsets.invoke(f.dialog, insets, android.os.Build.VERSION.SDK_INT >= 35, f.toolbar);
            assertEquals(0, f.container.getPaddingLeft());
            assertEquals(0, f.container.getPaddingTop());
            assertEquals(0, f.container.getPaddingRight());
            assertEquals(keyboardVisible ? 300 : 0, f.container.getPaddingBottom());
            assertEquals(View.GONE, f.toolbar.getVisibility());
            assertTrue(f.dialog.isFullscreen());
            assertEquals(List.of(true), f.events);
        }

        f.dialog.setFullscreen(false);

        assertEquals(1, f.container.getPaddingLeft());
        assertEquals(20, f.container.getPaddingTop());
        assertEquals(3, f.container.getPaddingRight());
        assertEquals(40, f.container.getPaddingBottom());
        assertEquals(View.VISIBLE, f.toolbar.getVisibility());
    }

    @Test
    public void hiddenAndCustomSizedTargetsReject() throws Exception {
        Fixture f = new Fixture(false, true);
        assertThrows(IllegalStateException.class, () -> f.dialog.setFullscreen(true));
        f.options.setHidden(false);
        f.options.setHeight(100);
        assertThrows(IllegalStateException.class, () -> f.dialog.setFullscreen(true));
        assertTrue(f.events.isEmpty());
    }

    @Test
    public void deactivationRestoresOlderDialogAndDoesNotAutoReenter() throws Exception {
        Fixture f = new Fixture(true, false);
        f.dialog.setActiveForBackNavigation(false);
        assertFalse(f.dialog.isFullscreen());
        f.dialog.setActiveForBackNavigation(true);
        assertFalse(f.dialog.isFullscreen());
    }

    @Test
    public void sameOriginNavigationStaysFullscreenAndCrossOriginExits() throws Exception {
        Fixture f = new Fixture(true, false);
        Method setup = WebViewDialog.class.getDeclaredMethod("setWebViewClient");
        setup.setAccessible(true);
        setup.invoke(f.dialog);
        f.webView.getWebViewClient().onPageStarted(f.webView, "https://example.com/next", null);
        assertTrue(f.dialog.isFullscreen());
        f.webView.getWebViewClient().onPageStarted(f.webView, "https://other.example/", null);
        assertFalse(f.dialog.isFullscreen());
        assertTrue(f.dialog.isShowing());
    }

    @Test
    public void rendererTerminationClearsFullscreen() throws Exception {
        Fixture f = new Fixture(true, false);
        RendererTerminalTracker terminalTracker = new RendererTerminalTracker();
        f.options.setCallbacks(terminalTracker);
        Method setup = WebViewDialog.class.getDeclaredMethod("setWebViewClient");
        setup.setAccessible(true);
        setup.invoke(f.dialog);
        Field resolvedField = WebViewDialog.class.getDeclaredField("openWebViewResolved");
        resolvedField.setAccessible(true);
        resolvedField.set(f.dialog, true);
        assertTrue(f.webView.getWebViewClient().onRenderProcessGone(f.webView, null));
        assertFalse(f.dialog.isFullscreen());
        assertEquals(List.of(true, false), f.events);
        assertTrue(terminalTracker.closed);
        assertFalse(terminalTracker.released);
    }

    @Test
    public void rendererTerminationReleasesManagedInstanceBeforeOpenResolves() throws Exception {
        Fixture f = new Fixture(true, false);
        RendererTerminalTracker terminalTracker = new RendererTerminalTracker();
        f.options.setCallbacks(terminalTracker);
        TestCall call = new TestCall(new com.getcapacitor.JSObject());
        f.options.setPluginCall(call);
        Method setup = WebViewDialog.class.getDeclaredMethod("setWebViewClient");
        setup.setAccessible(true);
        setup.invoke(f.dialog);
        assertTrue(f.webView.getWebViewClient().onRenderProcessGone(f.webView, null));
        assertTrue(terminalTracker.released);
        assertEquals(1, terminalTracker.releaseCount);
        assertFalse(terminalTracker.closed);
    }

    @Test
    public void rendererTerminationEmitsCloseEventWhenVisibleWithoutPendingOpenCall() throws Exception {
        Fixture f = new Fixture(true, false);
        RendererTerminalTracker terminalTracker = new RendererTerminalTracker();
        f.options.setCallbacks(terminalTracker);
        Method setup = WebViewDialog.class.getDeclaredMethod("setWebViewClient");
        setup.setAccessible(true);
        setup.invoke(f.dialog);
        Field resolvedField = WebViewDialog.class.getDeclaredField("openWebViewResolved");
        resolvedField.setAccessible(true);
        assertFalse((boolean) resolvedField.get(f.dialog));
        assertTrue(f.webView.getWebViewClient().onRenderProcessGone(f.webView, null));
        assertTrue(terminalTracker.closed);
        assertFalse(terminalTracker.released);
    }

    private static final class RendererTerminalTracker extends NoOpWebViewCallbacks {

        boolean released;
        boolean closed;
        int releaseCount;

        @Override
        public void releaseManagedInstance() {
            released = true;
            releaseCount++;
        }

        @Override
        public void closeEvent(String url) {
            closed = true;
        }
    }

    @Test
    public void rendererTerminationRejectsDeferredOpenBeforeResolve() throws Exception {
        Fixture f = new Fixture(false, false);
        f.options.setPresentAfterPageLoad(true);
        TestCall call = new TestCall(new com.getcapacitor.JSObject());
        f.options.setPluginCall(call);
        f.dialog.setInstanceId("deferred-probe");
        Method setup = WebViewDialog.class.getDeclaredMethod("setWebViewClient");
        setup.setAccessible(true);
        setup.invoke(f.dialog);
        Field resolvedField = WebViewDialog.class.getDeclaredField("openWebViewResolved");
        resolvedField.setAccessible(true);
        assertFalse((boolean) resolvedField.get(f.dialog));
        assertTrue(f.webView.getWebViewClient().onRenderProcessGone(f.webView, null));
        assertNotNull(call.rejected);
        assertFalse(call.resolved);
    }

    @Test
    public void rotationKeepsFullscreenAndExitInsetsFollowCutout() throws Exception {
        Fixture f = new Fixture(true, false);
        Method rotate = WebViewDialog.class.getDeclaredMethod("refreshLayoutForConfigurationChange");
        rotate.setAccessible(true);
        rotate.invoke(f.dialog);
        assertTrue(f.dialog.isFullscreen());
        assertEquals(View.GONE, f.toolbar.getVisibility());
        Method insets = WebViewDialog.class.getDeclaredMethod("updateFullscreenExitInsets", WindowInsetsCompat.class);
        insets.setAccessible(true);
        Field buttonField = WebViewDialog.class.getDeclaredField("fullscreenExitButton");
        buttonField.setAccessible(true);
        View button = (View) buttonField.get(f.dialog);
        int margin = f.activity.getResources().getDimensionPixelSize(R.dimen.fullscreen_exit_margin);
        // Portrait cutout, then landscape with the cutout on either side and a side navigation bar.
        for (Insets cutout : new Insets[] { Insets.of(0, 32, 0, 0), Insets.of(32, 0, 0, 0), Insets.of(0, 0, 32, 0) }) {
            WindowInsetsCompat rotatedInsets = new WindowInsetsCompat.Builder()
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 25, 0, 0))
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 30, 0))
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout(), cutout)
                .setVisible(WindowInsetsCompat.Type.systemBars(), false)
                .build();
            insets.invoke(f.dialog, rotatedInsets);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) button.getLayoutParams();
            assertEquals(cutout.top + margin, params.topMargin);
            assertEquals(Math.max(cutout.right, 30) + margin, params.rightMargin);
            assertTrue(f.dialog.isFullscreen());
        }
        // A transient status bar must not cover the exit target.
        insets.invoke(
            f.dialog,
            new WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 25, 0, 0)).build()
        );
        assertEquals(25 + margin, ((FrameLayout.LayoutParams) button.getLayoutParams()).topMargin);
    }

    @Test
    @Config(sdk = { 34 }, qualifiers = "night")
    public void exitButtonSupportsDarkModeWithoutMaterialHostTheme() throws Exception {
        exitButtonIsAccessibleAndDoesNotClose();
    }

    @Test
    public void hiddenPendingStartupSurvivesAnotherActiveWebView() throws Exception {
        Fixture f = new Fixture(true, true);
        f.dialog.setActiveForBackNavigation(false);
        assertTrue(f.options.isFullscreen());
        f.dialog.setActiveForBackNavigation(true);
        f.dialog.setHidden(false);
        assertTrue(f.dialog.isFullscreen());
    }

    @Test
    public void dimensionChangesExitBeforeUpdatingBaseline() throws Exception {
        Fixture f = new Fixture(true, false);
        f.dialog.updateDimensions(null, 300, 10, 20);
        assertFalse(f.dialog.isFullscreen());
        assertEquals(Integer.valueOf(300), f.options.getHeight());
        assertEquals(Integer.valueOf(10), f.options.getX());
        assertEquals(300, f.dialog.getWindow().getAttributes().height);
        f.dialog.setFullscreen(false);
        assertEquals(300, f.dialog.getWindow().getAttributes().height);
    }

    @Test
    public void explicitHideCancelsPendingStartup() throws Exception {
        Fixture f = new Fixture(true, true);
        f.dialog.clearFullscreen();
        f.dialog.setHidden(true);
        f.dialog.setHidden(false);
        assertFalse(f.dialog.isFullscreen());
        assertTrue(f.events.isEmpty());
    }

    private static class TestCall extends com.getcapacitor.PluginCall {

        boolean resolved;
        String rejected;
        com.getcapacitor.JSObject result;

        TestCall(com.getcapacitor.JSObject data) {
            super(null, "InAppBrowser", "test", "test", data);
        }

        @Override
        public void resolve() {
            resolved = true;
        }

        @Override
        public void resolve(com.getcapacitor.JSObject data) {
            resolved = true;
            result = data;
        }

        @Override
        public void reject(String message) {
            rejected = message;
        }
    }

    private static class TestPlugin extends CapgoInAppBrowserPlugin {

        androidx.appcompat.app.AppCompatActivity host = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity.class).get();

        @Override
        public androidx.appcompat.app.AppCompatActivity getActivity() {
            return host;
        }
    }

    private static TestPlugin pluginFor(Fixture fixture) throws Exception {
        TestPlugin plugin = new TestPlugin();
        fixture.dialog.setInstanceId("one");
        Method register = CapgoInAppBrowserPlugin.class.getDeclaredMethod(
            "registerWebView",
            String.class,
            WebViewDialog.class,
            boolean.class
        );
        register.setAccessible(true);
        register.invoke(plugin, "one", fixture.dialog, true);
        return plugin;
    }

    @Test
    public void pluginHideCancelsPendingAndShowActivatesBeforeEntry() throws Exception {
        Fixture f = new Fixture(true, true);
        TestPlugin plugin = pluginFor(f);
        TestCall hide = new TestCall(new com.getcapacitor.JSObject());
        plugin.hide(hide);
        org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
        assertTrue(hide.resolved);
        assertFalse(f.options.isFullscreen());
        TestCall show = new TestCall(new com.getcapacitor.JSObject());
        plugin.show(show);
        org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
        assertTrue(show.resolved);
        assertFalse(f.dialog.isFullscreen());
    }

    @Test
    public void pluginRejectsMissingTargetsAndNonBooleanEnabled() throws Exception {
        Fixture f = new Fixture(false, false);
        TestPlugin plugin = pluginFor(f);
        TestCall invalid = new TestCall(new com.getcapacitor.JSObject().put("enabled", "true"));
        plugin.setFullscreen(invalid);
        assertNotNull(invalid.rejected);
        TestCall missing = new TestCall(new com.getcapacitor.JSObject().put("id", "missing").put("enabled", true));
        plugin.setFullscreen(missing);
        org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
        assertNotNull(missing.rejected);
        assertFalse(f.dialog.isFullscreen());
        TestCall enable = new TestCall(new com.getcapacitor.JSObject().put("enabled", true));
        plugin.setFullscreen(enable);
        org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
        assertTrue(enable.resolved);
        TestCall get = new TestCall(new com.getcapacitor.JSObject());
        plugin.getFullscreen(get);
        org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
        assertTrue(get.result.getBool("enabled"));
    }

    @Test
    @Config(sdk = 33)
    public void fullscreenIncludesCutoutAndRestoresOriginalExclusion() throws Exception {
        Fixture f = new Fixture(false, false);
        android.view.WindowManager.LayoutParams baseline = f.dialog.getWindow().getAttributes();
        baseline.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;
        f.dialog.getWindow().setAttributes(baseline);
        f.dialog.setFullscreen(true);
        assertEquals(
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
            f.dialog.getWindow().getAttributes().layoutInDisplayCutoutMode
        );
        f.dialog.setFullscreen(false);
        assertEquals(
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER,
            f.dialog.getWindow().getAttributes().layoutInDisplayCutoutMode
        );
    }

    @Test
    @Config(sdk = 28)
    public void androidPieFullscreenUsesSupportedShortEdgesMode() throws Exception {
        Fixture f = new Fixture(true, false);
        assertEquals(
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
            f.dialog.getWindow().getAttributes().layoutInDisplayCutoutMode
        );
        f.dialog.clearFullscreen();
        assertEquals(
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT,
            f.dialog.getWindow().getAttributes().layoutInDisplayCutoutMode
        );
    }
}
