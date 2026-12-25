package ee.forgr.capacitor_inappbrowser;

/**
 * Maps a custom User-Agent string to the browser brand name used in Sec-CH-UA metadata.
 * Returns null when the UA does not match a known browser, so client hints are left unchanged.
 */
final class UserAgentClientHintsSupport {

    private UserAgentClientHintsSupport() {}

    static boolean retainsAndroidWebViewClientHints(String userAgent) {
        return userAgent != null && userAgent.contains("; wv)");
    }

    static boolean shouldAlignChromiumEngineVersions(String userAgent) {
        if (userAgent == null || retainsAndroidWebViewClientHints(userAgent)) {
            return false;
        }
        return userAgent.contains("Chrome/")
            || userAgent.contains("Chromium/")
            || userAgent.contains("CriOS/");
    }

    static boolean isClientHintBrandVersionTarget(String metadataBrand, String userAgent, String clientHintBrand) {
        if (clientHintBrand == null) {
            return false;
        }
        if ("Android WebView".equals(metadataBrand)) {
            return true;
        }
        return "Chromium".equals(metadataBrand) && shouldAlignChromiumEngineVersions(userAgent);
    }

    static String clientHintBrandForUserAgent(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) {
            return null;
        }
        if (retainsAndroidWebViewClientHints(userAgent)) {
            return null;
        }
        if (userAgent.contains("EdgA/") || userAgent.contains("Edg/")) {
            return "Microsoft Edge";
        }
        if (userAgent.contains("EdgiOS/")) {
            return "Microsoft Edge";
        }
        if (userAgent.contains("FxiOS/")) {
            return "Firefox";
        }
        if (userAgent.contains("Firefox/")) {
            return "Firefox";
        }
        if (userAgent.contains("SamsungBrowser/")) {
            return "Samsung Internet";
        }
        if (userAgent.contains("OPR/") || userAgent.contains("Opera/")) {
            return "Opera";
        }
        if (userAgent.contains("CriOS/")) {
            return "Google Chrome";
        }
        if (userAgent.contains("Chromium/")) {
            return "Google Chrome";
        }
        if (userAgent.contains("Chrome/")) {
            return "Google Chrome";
        }
        if (userAgent.contains("Safari/")) {
            return "Safari";
        }
        return null;
    }

    /**
     * Full version for the aligned browser brand, parsed from the custom UA (not WebView defaults).
     */
    static String clientHintBrandFullVersionForUserAgent(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) {
            return null;
        }
        if (retainsAndroidWebViewClientHints(userAgent)) {
            return null;
        }
        String version = versionAfterToken(userAgent, "EdgA/");
        if (version == null) {
            version = versionAfterToken(userAgent, "Edg/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "EdgiOS/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "FxiOS/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "Firefox/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "SamsungBrowser/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "OPR/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "Opera/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "CriOS/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "Chromium/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "Chrome/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "Version/");
        }
        return version;
    }

    /**
     * Chromium engine full version from Chrome/, else Chromium/, else CriOS/ (may differ from product version).
     */
    static String chromiumEngineFullVersionFromUserAgent(String userAgent) {
        if (userAgent == null || userAgent.isEmpty() || retainsAndroidWebViewClientHints(userAgent)) {
            return null;
        }
        String version = versionAfterToken(userAgent, "Chrome/");
        if (version == null) {
            version = versionAfterToken(userAgent, "Chromium/");
        }
        if (version == null) {
            version = versionAfterToken(userAgent, "CriOS/");
        }
        return version;
    }

    /**
     * Major version for the aligned browser brand, parsed from the custom UA (not WebView defaults).
     */
    static String clientHintBrandMajorVersionForUserAgent(String userAgent) {
        return majorVersionFromFull(clientHintBrandFullVersionForUserAgent(userAgent));
    }

    static String chromiumEngineMajorVersionFromUserAgent(String userAgent) {
        return majorVersionFromFull(chromiumEngineFullVersionFromUserAgent(userAgent));
    }

    private static String majorVersionFromFull(String fullVersion) {
        if (fullVersion == null) {
            return null;
        }
        int dot = fullVersion.indexOf('.');
        if (dot > 0) {
            return fullVersion.substring(0, dot);
        }
        return fullVersion;
    }

    private static String versionAfterToken(String userAgent, String token) {
        int index = userAgent.indexOf(token);
        if (index < 0) {
            return null;
        }
        int start = index + token.length();
        int end = start;
        while (end < userAgent.length()) {
            char c = userAgent.charAt(end);
            if (c == ' ' || c == ')') {
                break;
            }
            if ((c < '0' || c > '9') && c != '.') {
                break;
            }
            end++;
        }
        if (end == start) {
            return null;
        }
        return userAgent.substring(start, end);
    }
}