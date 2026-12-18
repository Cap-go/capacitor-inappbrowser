package ee.forgr.capacitor_inappbrowser;

import android.net.Uri;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class BlockedHostSupport {

    private BlockedHostSupport() {}

    static boolean isAsciiHostname(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        for (int index = 0; index < host.length(); index++) {
            if (host.charAt(index) > 127) {
                return false;
            }
        }
        return true;
    }

    static boolean shouldBlockHost(String url, List<String> blockedHosts) {
        Uri uri = Uri.parse(url);
        String host = uri.getHost();

        if (host == null || host.isEmpty() || !isAsciiHostname(host)) {
            return false;
        }

        if (blockedHosts == null || blockedHosts.isEmpty()) {
            return false;
        }

        String normalizedHost = host.toLowerCase(Locale.ROOT);

        for (String blockPattern : blockedHosts) {
            if (blockPattern != null && matchesBlockPattern(normalizedHost, blockPattern.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }

        return false;
    }

    private static boolean matchesBlockPattern(String host, String pattern) {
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

    private static boolean matchesWildcardDomain(String host, String pattern) {
        String domain = pattern.substring(2);

        if (domain.isEmpty()) {
            return false;
        }

        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static boolean matchesRegexPattern(String host, String pattern) {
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
            return false;
        }
    }
}
