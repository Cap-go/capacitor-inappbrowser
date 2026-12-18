package ee.forgr.capacitor_inappbrowser;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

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

    /**
     * Returns false when {@link PackageManager} resolves a concrete non-exported activity target.
     * A null resolve result is treated as allowed so external handlers outside manifest queries still
     * reach {@link android.content.Context#startActivity(Intent)}.
     */
    static boolean shouldLaunchBrowsableIntent(PackageManager packageManager, Intent intent, String hostPackageName) {
        if (packageManager == null || intent == null) {
            return true;
        }

        ResolveInfo resolved = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        List<ResolveInfo> hostMatches = null;
        String targetPackage = intent.getPackage();
        if (hostPackageName != null && hostPackageName.equals(targetPackage) && (resolved == null || resolved.activityInfo == null)) {
            hostMatches = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
        }

        return evaluateBrowsableLaunch(resolved, hostMatches, hostPackageName, targetPackage);
    }

    static boolean evaluateBrowsableLaunch(
        ResolveInfo resolved,
        List<ResolveInfo> hostPackageMatches,
        String hostPackageName,
        String intentTargetPackage
    ) {
        if (resolved != null && resolved.activityInfo != null) {
            return resolved.activityInfo.exported;
        }

        if (hostPackageName == null || hostPackageName.isEmpty()) {
            return true;
        }

        if (!hostPackageName.equals(intentTargetPackage)) {
            return true;
        }

        if (hostPackageMatches == null || hostPackageMatches.isEmpty()) {
            return true;
        }

        for (ResolveInfo match : hostPackageMatches) {
            if (match.activityInfo != null && hostPackageName.equals(match.activityInfo.packageName) && !match.activityInfo.exported) {
                return false;
            }
        }

        return true;
    }

    static String getBrowserFallbackUrl(Intent intent) {
        if (intent == null) {
            return null;
        }
        return normalizeHttpFallbackUrl(intent.getStringExtra(BROWSER_FALLBACK_URL_EXTRA));
    }

    static String normalizeHttpFallbackUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty()) {
            return null;
        }
        if (containsDisallowedControlCharacter(rawUrl)) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        Uri uri = Uri.parse(trimmed);
        String scheme = uri.getScheme();
        if (scheme == null) {
            return null;
        }
        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(normalizedScheme) && !"https".equals(normalizedScheme)) {
            return null;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            return null;
        }
        return trimmed;
    }

    private static boolean containsDisallowedControlCharacter(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) <= 0x1F) {
                return true;
            }
        }
        return false;
    }
}
