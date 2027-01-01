package ee.forgr.capacitor_inappbrowser;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;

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

    private SecureWindowLaunchSupport() {}

    static Intent buildFallbackIntent(Uri uri) {
        Intent fallback = new Intent(Intent.ACTION_VIEW, uri);
        fallback.addCategory(Intent.CATEGORY_BROWSABLE);
        return fallback;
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
