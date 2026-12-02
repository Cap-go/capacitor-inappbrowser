package ee.forgr.capacitor_inappbrowser;

/**
 * Maps a custom User-Agent string to the browser brand name used in Sec-CH-UA metadata.
 * Returns null when the UA does not match a known browser, so client hints are left unchanged.
 */
final class UserAgentClientHintsSupport {

    private UserAgentClientHintsSupport() {}

    static String clientHintBrandForUserAgent(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) {
            return null;
        }
        if (userAgent.contains("EdgA/") || userAgent.contains("Edg/")) {
            return "Microsoft Edge";
        }
        if (userAgent.contains("Firefox/")) {
            return "Firefox";
        }
        if (userAgent.contains("SamsungBrowser/")) {
            return "Samsung Internet";
        }
        if (userAgent.contains("Chrome/") || userAgent.contains("CriOS/") || userAgent.contains("Chromium/")) {
            return "Google Chrome";
        }
        if (userAgent.contains("Safari/")) {
            return "Safari";
        }
        return null;
    }
}