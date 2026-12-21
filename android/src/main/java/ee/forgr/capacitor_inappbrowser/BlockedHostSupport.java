package ee.forgr.capacitor_inappbrowser;

import android.net.Uri;
import android.util.Log;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Host blocking patterns for WebView navigation and managed downloads. */
final class BlockedHostSupport {

    private BlockedHostSupport() {}

    static boolean shouldBlockHost(String url, List<String> blockedHosts) {
        Uri uri = Uri.parse(url);
        String host = uri.getHost();

        if (host == null || host.isEmpty()) {
            return false;
        }

        if (blockedHosts == null || blockedHosts.isEmpty()) {
            return false;
        }

        String normalizedHost = host.toLowerCase(Locale.ROOT);
        for (String blockPattern : blockedHosts) {
            if (blockPattern != null && matchesBlockPattern(normalizedHost, blockPattern.toLowerCase(Locale.ROOT))) {
                Log.d("InAppBrowser", "Blocked host detected: " + host);
                return true;
            }
        }

        return false;
    }

    static boolean matchesBlockPattern(String host, String pattern) {
        if (pattern == null || pattern.isEmpty()) {
            return false;
        }

        if (host.equals(pattern)) {
            return true;
        }

        if (!pattern.contains("*")) {
            return false;
        }

        if (pattern.startsWith("*.")) {
            return matchesWildcardDomain(host, pattern);
        } else if (pattern.contains("*")) {
            return matchesRegexPattern(host, pattern);
        }

        return false;
    }

    static boolean matchesWildcardDomain(String host, String pattern) {
        String domain = pattern.substring(2);
        if (domain.isEmpty()) {
            return false;
        }

        return host.equals(domain) || host.endsWith("." + domain);
    }

    static boolean matchesRegexPattern(String host, String pattern) {
        try {
            String escapedPattern = pattern
                .replace("\\", "\\\\")
                .replace(".", "\\.")
                .replace("+", "\\+")
                .replace("?", "\\?")
                .replace("^", "\\^")
                .replace("$", "\\$")
                .replace("(", "\\(")
                .replace(")", "\\)")
                .replace("[", "\\[")
                .replace("]", "\\]")
                .replace("{", "\\{")
                .replace("}", "\\}")
                .replace("|", "\\|");
            String regexPattern = "^" + escapedPattern.replace("*", ".*") + "$";
            return Pattern.matches(regexPattern, host);
        } catch (Exception exception) {
            Log.e("InAppBrowser", "Invalid blocked host pattern '" + pattern + "': " + exception.getMessage());
            return false;
        }
    }

    /** Refused {@code intent:} navigations must not update plugin URL tracking. */
    static boolean shouldTrackUrlChangeEvent(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        return !url.regionMatches(true, 0, "intent:", 0, 7);
    }
}
