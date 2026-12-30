package ee.forgr.capacitor_inappbrowser;

import androidx.webkit.UserAgentMetadata;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Maps a custom User-Agent string to the browser brand name used in Sec-CH-UA metadata.
 * Returns null when the UA does not match a known browser, so client hints are left unchanged.
 */
final class UserAgentClientHintsSupport {

    private UserAgentClientHintsSupport() {}

    static UserAgentMetadata buildAlignedUserAgentMetadata(UserAgentMetadata current, String userAgent, String defaultUserAgent) {
        boolean extendingDefault = isExtendingDefault(userAgent, defaultUserAgent);
        boolean extendingWebViewDefault = extendingDefault && retainsAndroidWebViewClientHints(defaultUserAgent);
        String effectiveUa = extendingWebViewDefault ? stripDefaultUserAgent(userAgent, defaultUserAgent) : userAgent;
        String product = clientHintBrandForUserAgent(effectiveUa);
        if (product == null) {
            return current;
        }

        String brandFullVersion = clientHintBrandFullVersionForUserAgent(effectiveUa);
        if (extendingDefault && brandFullVersion == null) {
            return current;
        }
        boolean chromiumAlignedFromEffective = shouldAlignChromiumEngineVersions(effectiveUa);
        boolean keepChromium = chromiumAlignedFromEffective || (extendingWebViewDefault && isChromiumFamilyExtension(effectiveUa));
        List<UserAgentMetadata.BrandVersion> brands = new ArrayList<>();
        for (UserAgentMetadata.BrandVersion brand : current.getBrandVersionList()) {
            boolean engine = "Chromium".equals(brand.getBrand());
            if (engine && !keepChromium) {
                continue;
            }
            if (isClientHintBrandVersionTarget(brand.getBrand(), effectiveUa, product)) {
                String version = engine ? chromiumEngineFullVersionFromUserAgent(effectiveUa) : brandFullVersion;
                if (version == null) {
                    if (!extendingDefault) {
                        continue;
                    }
                } else {
                    brand = new UserAgentMetadata.BrandVersion.Builder(brand)
                        .setBrand(engine ? brand.getBrand() : product)
                        .setMajorVersion(majorVersionFromFull(version))
                        .setFullVersion(version)
                        .build();
                }
            }
            brands.add(brand);
        }

        UserAgentMetadata.Builder metadata;
        if (extendingDefault) {
            metadata = new UserAgentMetadata.Builder(current).setFullVersion(brandFullVersion);
        } else {
            // A fresh builder avoids the feature-gated setFormFactors call. With AndroidX WebKit 1.15.0,
            // unspecified form factors inherit WebView defaults.
            metadata = new UserAgentMetadata.Builder()
                .setPlatform(current.getPlatform())
                .setMobile(current.isMobile())
                .setModel("")
                .setPlatformVersion("")
                .setArchitecture("")
                .setBitness(UserAgentMetadata.BITNESS_DEFAULT)
                .setWow64(false);
            setReplacementFullVersion(metadata, brandFullVersion);
        }
        return metadata.setBrandVersionList(brands).build();
    }

    private static void setReplacementFullVersion(UserAgentMetadata.Builder metadata, String brandFullVersion) {
        try {
            metadata.setFullVersion(brandFullVersion != null ? brandFullVersion : "");
        } catch (IllegalArgumentException ex) {
            if (brandFullVersion != null) {
                throw ex;
            }
            // WebKit 1.15 rejects the empty string that Chromium needs to clear its default.
            // Keep this builder field in consumer-rules.pro until the setter accepts it.
            try {
                Field field = UserAgentMetadata.Builder.class.getDeclaredField("mFullVersion");
                field.setAccessible(true);
                field.set(metadata, "");
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot clear WebView full version", failure);
            }
        }
    }

    private static boolean isExtendingDefault(String userAgent, String defaultUserAgent) {
        return defaultUserAgent != null && !defaultUserAgent.isEmpty() && userAgent != null && userAgent.contains(defaultUserAgent);
    }

    private static boolean isExtendingWebViewDefault(String userAgent, String defaultUserAgent) {
        return isExtendingDefault(userAgent, defaultUserAgent) && retainsAndroidWebViewClientHints(defaultUserAgent);
    }

    private static String stripDefaultUserAgent(String userAgent, String defaultUserAgent) {
        return userAgent.replace(defaultUserAgent, " ");
    }

    static String clientHintBrandForUserAgent(String userAgent, String defaultUserAgent) {
        return clientHintBrandForUserAgent(
            isExtendingWebViewDefault(userAgent, defaultUserAgent) ? stripDefaultUserAgent(userAgent, defaultUserAgent) : userAgent
        );
    }

    private static boolean isChromiumFamilyExtension(String ua) {
        return (
            shouldAlignChromiumEngineVersions(ua) ||
            hasToken(ua, "EdgA/") ||
            hasToken(ua, "Edg/") ||
            hasToken(ua, "SamsungBrowser/") ||
            hasToken(ua, "OPR/")
        );
    }

    static boolean retainsAndroidWebViewClientHints(String userAgent) {
        return userAgent != null && userAgent.contains("; wv)");
    }

    static boolean shouldAlignChromiumEngineVersions(String userAgent) {
        if (userAgent == null || retainsAndroidWebViewClientHints(userAgent)) {
            return false;
        }
        return hasToken(userAgent, "Chrome/") || hasToken(userAgent, "Chromium/") || hasToken(userAgent, "CriOS/");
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
        if (hasToken(userAgent, "EdgA/") || hasToken(userAgent, "Edg/")) {
            return "Microsoft Edge";
        }
        if (hasToken(userAgent, "EdgiOS/")) {
            return "Microsoft Edge";
        }
        if (hasToken(userAgent, "FxiOS/")) {
            return "Firefox";
        }
        if (hasToken(userAgent, "Firefox/")) {
            return "Firefox";
        }
        if (hasToken(userAgent, "SamsungBrowser/")) {
            return "Samsung Internet";
        }
        if (hasToken(userAgent, "OPR/") || hasToken(userAgent, "Opera/")) {
            return "Opera";
        }
        if (hasToken(userAgent, "CriOS/")) {
            return "Google Chrome";
        }
        if (hasToken(userAgent, "Chromium/")) {
            return "Google Chrome";
        }
        if (hasToken(userAgent, "Chrome/")) {
            return "Google Chrome";
        }
        if (hasToken(userAgent, "Safari/")) {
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
            version = chromiumEngineFullVersionFromUserAgent(userAgent);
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

    private static boolean hasToken(String userAgent, String token) {
        return tokenIndex(userAgent, token) >= 0;
    }

    private static int tokenIndex(String userAgent, String token) {
        int index = userAgent.indexOf(token);
        while (index > 0 && !Character.isWhitespace(userAgent.charAt(index - 1))) {
            index = userAgent.indexOf(token, index + token.length());
        }
        return index;
    }

    private static String versionAfterToken(String userAgent, String token) {
        int index = tokenIndex(userAgent, token);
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
