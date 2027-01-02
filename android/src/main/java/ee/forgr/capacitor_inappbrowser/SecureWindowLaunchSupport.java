package ee.forgr.capacitor_inappbrowser;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import java.util.List;

/**
 * Launches the openSecureWindow auth endpoint without letting a missing browser crash the host app.
 * Tries Custom Tabs first, then (unless an ephemeral session was requested) a plain ACTION_VIEW browser intent,
 * and reports failure to the caller.
 */
final class SecureWindowLaunchSupport {

    interface CustomTabsLauncher {
        void launch();
    }

    interface IntentLauncher {
        void start(Intent intent);
    }

    interface EphemeralSupportCheck {
        boolean supports(String packageName);
    }

    private SecureWindowLaunchSupport() {}

    static Intent buildFallbackIntent(Uri uri) {
        Intent fallback = new Intent(Intent.ACTION_VIEW, uri);
        fallback.addCategory(Intent.CATEGORY_BROWSABLE);
        return fallback;
    }

    /**
     * Picks the Custom Tabs provider that will open an ephemeral session, so the launch cannot silently land in a
     * browser that ignores ephemeral browsing.
     *
     * @param providers packages exposing a Custom Tabs service.
     * @param preferred the provider Custom Tabs would pick by default (usually the default browser), may be null.
     * @return the preferred provider when it supports ephemeral browsing, otherwise the first provider that does, or
     *     null when none does.
     */
    static String selectEphemeralProvider(List<String> providers, String preferred, EphemeralSupportCheck check) {
        if (providers == null || providers.isEmpty()) {
            return null;
        }
        if (preferred != null && providers.contains(preferred) && check.supports(preferred)) {
            return preferred;
        }
        for (String provider : providers) {
            if (provider != null && check.supports(provider)) {
                return provider;
            }
        }
        return null;
    }

    static boolean launch(CustomTabsLauncher customTabs, IntentLauncher fallbackLauncher, Uri uri) {
        return launch(customTabs, fallbackLauncher, uri, true);
    }

    /**
     * @param allowPlainFallback false when the caller requested an ephemeral session: a plain browser intent cannot
     *     honor that isolation, so only Custom Tabs may be used.
     * @return true when either Custom Tabs or the fallback browser intent was started, false when no activity can handle the URL.
     */
    static boolean launch(CustomTabsLauncher customTabs, IntentLauncher fallbackLauncher, Uri uri, boolean allowPlainFallback) {
        try {
            customTabs.launch();
            return true;
        } catch (ActivityNotFoundException ignored) {
            // No Custom Tabs capable browser; try a regular browser window unless that would drop ephemeral isolation.
        }
        if (!allowPlainFallback) {
            return false;
        }
        try {
            fallbackLauncher.start(buildFallbackIntent(uri));
            return true;
        } catch (ActivityNotFoundException ignored) {
            return false;
        }
    }
}
