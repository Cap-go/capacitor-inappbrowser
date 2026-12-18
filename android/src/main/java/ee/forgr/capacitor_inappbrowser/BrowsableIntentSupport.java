package ee.forgr.capacitor_inappbrowser;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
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

    /**
     * Parses an {@code intent:} URL using legacy behavior when restriction is off, or browsable sanitization when on.
     */
    static Intent parseIntentForLaunch(String url, boolean restrictIntentToBrowsable) throws URISyntaxException {
        if (restrictIntentToBrowsable) {
            return parseBrowsableIntent(url);
        }
        return Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
    }

    static boolean isIntentLaunchAllowed(
        PackageManager packageManager,
        Intent intent,
        String hostPackageName,
        boolean restrictIntentToBrowsable
    ) {
        if (!restrictIntentToBrowsable) {
            return true;
        }
        return shouldLaunchBrowsableIntent(packageManager, intent, hostPackageName);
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
        List<ResolveInfo> hostMatches = queryHostPackageMatches(packageManager, intent, hostPackageName);

        return evaluateBrowsableLaunch(resolved, hostMatches, hostPackageName, intent.getPackage());
    }

    static List<ResolveInfo> queryHostPackageMatches(PackageManager packageManager, Intent intent, String hostPackageName) {
        if (packageManager == null || intent == null || hostPackageName == null || hostPackageName.isEmpty()) {
            return Collections.emptyList();
        }

        List<ResolveInfo> matches = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (matches == null || matches.isEmpty()) {
            return Collections.emptyList();
        }

        List<ResolveInfo> hostMatches = new ArrayList<>();
        for (ResolveInfo match : matches) {
            if (match.activityInfo != null && hostPackageName.equals(match.activityInfo.packageName)) {
                hostMatches.add(match);
            }
        }

        return hostMatches;
    }

    static boolean evaluateBrowsableLaunch(
        ResolveInfo resolved,
        List<ResolveInfo> hostPackageMatches,
        String hostPackageName,
        String intentTargetPackage
    ) {
        if (hostPackageName != null && !hostPackageName.isEmpty() && hostPackageMatches != null) {
            for (ResolveInfo match : hostPackageMatches) {
                if (match.activityInfo != null && hostPackageName.equals(match.activityInfo.packageName) && !match.activityInfo.exported) {
                    return false;
                }
            }
        }

        if (resolved == null || resolved.activityInfo == null) {
            return true;
        }

        if (isResolverActivity(resolved)) {
            return true;
        }

        return resolved.activityInfo.exported;
    }

    static boolean isResolverActivity(ResolveInfo resolveInfo) {
        if (resolveInfo == null || resolveInfo.activityInfo == null) {
            return false;
        }
        ActivityInfo activityInfo = resolveInfo.activityInfo;
        if (!"android".equals(activityInfo.packageName)) {
            return false;
        }
        String name = activityInfo.name;
        return name != null && name.contains("ResolverActivity");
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
        if (host == null || host.isEmpty() || !BlockedHostSupport.isAsciiHostname(host)) {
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
