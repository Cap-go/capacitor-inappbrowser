package ee.forgr.capacitor_inappbrowser;

final class SafeAreaInsetsSupport {

    private SafeAreaInsetsSupport() {}

    static int resolveSafeBottomInset(
        int systemBarsBottom,
        int navigationBarsBottom,
        int systemGesturesBottom,
        int mandatoryGesturesBottom
    ) {
        return Math.max(systemBarsBottom, Math.max(navigationBarsBottom, Math.max(systemGesturesBottom, mandatoryGesturesBottom)));
    }

    static int resolveSafeBottomInsetWithFallback(
        int systemBarsTop,
        int systemBarsBottom,
        int navigationBarsBottom,
        int systemGesturesBottom,
        int mandatoryGesturesBottom,
        int systemBarsLeft,
        int systemBarsRight,
        int navigationBarsLeft,
        int navigationBarsRight,
        int fallbackBottomInset,
        boolean applyFallbackWhenZero
    ) {
        int navigationBarBottom = Math.max(systemBarsBottom, navigationBarsBottom);
        if (!applyFallbackWhenZero) {
            return resolveSafeBottomInset(systemBarsBottom, navigationBarsBottom, systemGesturesBottom, mandatoryGesturesBottom);
        }

        // Multi-window top pane: status bar insets this window but the navigation bar does not (#772).
        if (systemBarsTop > 0 && navigationBarBottom <= 0) {
            return 0;
        }

        if (fallbackBottomInset <= 0) {
            return resolveSafeBottomInset(systemBarsBottom, navigationBarsBottom, systemGesturesBottom, mandatoryGesturesBottom);
        }

        if (hasSideNavigationBarInsets(systemBarsLeft, systemBarsRight, navigationBarsLeft, navigationBarsRight, fallbackBottomInset)) {
            return Math.max(navigationBarBottom, resolveSafeBottomInset(0, 0, systemGesturesBottom, mandatoryGesturesBottom));
        }

        int inset = Math.max(navigationBarBottom, resolveSafeBottomInset(0, 0, systemGesturesBottom, mandatoryGesturesBottom));
        return Math.max(inset, fallbackBottomInset);
    }

    static boolean hasSideNavigationBarInsets(
        int systemBarsLeft,
        int systemBarsRight,
        int navigationBarsLeft,
        int navigationBarsRight,
        int minSideNavBarInset
    ) {
        if (minSideNavBarInset <= 0) {
            return false;
        }

        return (
            Math.max(systemBarsLeft, navigationBarsLeft) >= minSideNavBarInset ||
            Math.max(systemBarsRight, navigationBarsRight) >= minSideNavBarInset
        );
    }

    /**
     * Absolute IME insets from the window decor must only be inset when the dialog is edge-to-edge.
     * Pre-Android 15 windows still fit system windows and are resized for the soft keyboard;
     * applying decor IME height again leaves a black gap above the keyboard.
     */
    static int resolveImeBottomInset(boolean keyboardVisible, int imeBottom, boolean applyImeInset) {
        if (!keyboardVisible || !applyImeInset || imeBottom <= 0) {
            return 0;
        }

        return imeBottom;
    }

    /**
     * Bottom padding for the WebView container (a SwipeRefreshLayout, which honours its own padding
     * but ignores child margins): the larger of the safe bottom inset and the keyboard (IME) inset.
     */
    static int resolveContainerBottomPadding(boolean applyBottomInset, int safeBottomInset, int imeBottom) {
        int bottomInset = applyBottomInset ? safeBottomInset : 0;
        return Math.max(0, Math.max(bottomInset, imeBottom));
    }

    /**
     * The status-bar height resource stands in for the reported top inset only when the whole inset
     * set looks unpopulated, which happens on devices that hand out zeroed insets. A window that
     * reports other insets but no top one has no status bar to avoid — a secondary multi-window
     * window, or one whose status bar is hidden — and padding it would open a phantom gap.
     */
    static int resolveStatusBarTop(
        int systemBarsTop,
        int systemBarsBottom,
        int systemBarsLeft,
        int systemBarsRight,
        int fallbackStatusBarTop
    ) {
        if (systemBarsTop > 0) {
            return systemBarsTop;
        }

        boolean insetsPopulated = systemBarsBottom > 0 || systemBarsLeft > 0 || systemBarsRight > 0;
        return insetsPopulated ? 0 : Math.max(0, fallbackStatusBarTop);
    }

    /**
     * Top padding for the WebView container. When a visible AppBarLayout handles the top inset it
     * already sits below the status bar, so no additional padding is needed. Otherwise nothing
     * consumes the status bar on edge-to-edge windows (Android 15+, blank or hidden toolbar), so the
     * status-bar height is applied whenever enabledSafeTopMargin is on (#655). Windows that still fit
     * system windows keep the legacy useTopInset opt-in to avoid padding twice.
     */
    static int resolveContainerTopPadding(
        boolean enabledSafeTopMargin,
        boolean useTopInset,
        int statusBarTop,
        boolean appBarHandlesTopInset,
        boolean isEdgeToEdge
    ) {
        if (appBarHandlesTopInset || !enabledSafeTopMargin || (!useTopInset && !isEdgeToEdge)) {
            return 0;
        }

        return Math.max(0, statusBarTop);
    }

    /**
     * Whether the WebView container must be inset for the bottom system bar. Follows the
     * enabledSafeBottomMargin opt-in on all API levels, including Android 15+ edge-to-edge windows,
     * so disabling the flag matches Capacitor full-screen behaviour (#672). Pre-API 30 windows that
     * lay out behind a transparent navigation bar still need the inset regardless of the opt-in.
     */
    static boolean shouldInsetBottomForContainer(boolean enabledSafeBottomMargin, boolean isEdgeToEdge, boolean layoutBehindNavigationBar) {
        return enabledSafeBottomMargin || layoutBehindNavigationBar;
    }

    static boolean shouldInsetBottomForContainer(boolean enabledSafeBottomMargin, boolean isEdgeToEdge) {
        return shouldInsetBottomForContainer(enabledSafeBottomMargin, isEdgeToEdge, false);
    }

    /**
     * CSS custom-property inset for the top safe area. When enabledSafeTopMargin is on this matches
     * the container top padding. When off, publishes the physical inset so pages can pad themselves
     * in edge-to-edge fullscreen (#814). Native fullscreen clears native top padding, so it always
     * publishes the physical inset regardless of the margin option.
     */
    static int cssTopInset(boolean enabledSafeTopMargin, int containerTopPadding, int safeTopInset) {
        return cssTopInset(enabledSafeTopMargin, containerTopPadding, safeTopInset, false, true);
    }

    static int cssTopInset(boolean enabledSafeTopMargin, int containerTopPadding, int safeTopInset, boolean nativeFullscreenCss) {
        return cssTopInset(enabledSafeTopMargin, containerTopPadding, safeTopInset, nativeFullscreenCss, true);
    }

    static int cssTopInset(
        boolean enabledSafeTopMargin,
        int containerTopPadding,
        int safeTopInset,
        boolean nativeFullscreenCss,
        boolean isEdgeToEdge
    ) {
        if (nativeFullscreenCss) {
            return Math.max(0, safeTopInset);
        }

        if (enabledSafeTopMargin) {
            return Math.max(0, containerTopPadding);
        }

        if (!isEdgeToEdge) {
            return 0;
        }

        return Math.max(0, safeTopInset);
    }

    static int systemBarsTopForBottomInsetFallback(int systemBarsTop, int displayCutoutTop) {
        return systemBarsTop;
    }

    /**
     * CSS custom-property inset for the bottom safe area. Container padding still follows
     * enabledSafeBottomMargin; the CSS variables carry the physical inset for env() fallbacks
     * (#814). With the margin off, a window that is not edge-to-edge already keeps the page above the
     * navigation bar (Android 11-14 fits system windows, older versions pad the container), so it
     * publishes no inset. Native fullscreen clears that, so it always publishes the physical inset.
     */
    static int cssBottomInset(boolean enabledSafeBottomMargin, int safeBottomInset, boolean nativeFullscreenCss, boolean isEdgeToEdge) {
        if (!enabledSafeBottomMargin && !nativeFullscreenCss && !isEdgeToEdge) {
            return 0;
        }

        return Math.max(0, safeBottomInset);
    }

    static int cssBottomInset(boolean enabledSafeBottomMargin, int safeBottomInset) {
        return cssBottomInset(enabledSafeBottomMargin, safeBottomInset, false, true);
    }

    /**
     * Native fullscreen may report a bottom display cutout larger than the navigation-bar CSS inset;
     * merge it into the published CSS value without changing container padding or fallback inputs.
     */
    static int cssBottomInsetForPublish(int cssBottomInset, int displayCutoutBottom, boolean nativeFullscreenCss) {
        if (!nativeFullscreenCss) {
            return cssBottomInset;
        }

        return Math.max(cssBottomInset, Math.max(0, displayCutoutBottom));
    }

    /**
     * Bottom inset forwarded to the page as CSS variables. Container padding keeps using the layout
     * inset; when enabledSafeBottomMargin is off, fall back to navigation bar height if the window
     * reports zero (#814).
     */
    static int resolveCssBottomInset(
        boolean enabledSafeBottomMargin,
        int layoutBottomInset,
        int systemBarsTop,
        int systemBarsBottom,
        int navigationBarsBottom,
        int systemGesturesBottom,
        int mandatoryGesturesBottom,
        int systemBarsLeft,
        int systemBarsRight,
        int navigationBarsLeft,
        int navigationBarsRight,
        int navigationBarHeightFallback
    ) {
        if (enabledSafeBottomMargin) {
            return Math.max(0, layoutBottomInset);
        }

        int reportedInset = resolveSafeBottomInsetWithFallback(
            systemBarsTop,
            systemBarsBottom,
            navigationBarsBottom,
            systemGesturesBottom,
            mandatoryGesturesBottom,
            systemBarsLeft,
            systemBarsRight,
            navigationBarsLeft,
            navigationBarsRight,
            0,
            false
        );
        if (reportedInset > 0) {
            int navigationBarBottom = Math.max(systemBarsBottom, navigationBarsBottom);
            if (systemBarsTop > 0 && navigationBarBottom <= 0) {
                return 0;
            }
            return reportedInset;
        }

        return Math.max(
            0,
            resolveSafeBottomInsetWithFallback(
                systemBarsTop,
                systemBarsBottom,
                navigationBarsBottom,
                systemGesturesBottom,
                mandatoryGesturesBottom,
                systemBarsLeft,
                systemBarsRight,
                navigationBarsLeft,
                navigationBarsRight,
                navigationBarHeightFallback,
                true
            )
        );
    }

    /**
     * Window insets are physical pixels, but the safe-area CSS variables are read as CSS pixels, so
     * an unconverted inset would be too large by the display density.
     */
    static int physicalToCssPixels(int physicalPixels, float density) {
        return density > 0 ? Math.round(physicalPixels / density) : physicalPixels;
    }
}
