package ee.forgr.capacitor_inappbrowser;

import android.content.Intent;
import java.net.URISyntaxException;

/**
 * Parses and sanitizes page-controlled {@code intent:} URLs for external activity resolution.
 */
final class BrowsableIntentSupport {

    static final String BROWSER_FALLBACK_URL_EXTRA = "browser_fallback_url";

    private BrowsableIntentSupport() {}

    static Intent parseBrowsableIntent(String url) throws URISyntaxException {
        Intent intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
        sanitizeBrowsableIntent(intent);
        return intent;
    }

    static void sanitizeBrowsableIntent(Intent intent) {
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        intent.setComponent(null);
        intent.setSelector(null);
    }

    static String getBrowserFallbackUrl(Intent intent) {
        if (intent == null) {
            return null;
        }
        String fallback = intent.getStringExtra(BROWSER_FALLBACK_URL_EXTRA);
        if (fallback == null || fallback.isEmpty()) {
            return null;
        }
        return fallback;
    }
}
