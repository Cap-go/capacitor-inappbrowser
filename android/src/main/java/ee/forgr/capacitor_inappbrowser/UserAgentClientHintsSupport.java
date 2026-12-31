package ee.forgr.capacitor_inappbrowser;

import androidx.webkit.UserAgentMetadata;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Maps a custom User-Agent string to the browser brand name used in Sec-CH-UA metadata.
 * Unmapped user agents use the original WebView metadata.
 */
final class UserAgentClientHintsSupport {

    private final String defaultUserAgent;
    private final UserAgentMetadata baseMetadata;
    private String lastAlignedUserAgent;

    UserAgentClientHintsSupport(String defaultUserAgent, UserAgentMetadata baseMetadata) {
        this.defaultUserAgent = defaultUserAgent;
        this.baseMetadata = baseMetadata;
    }

    // AndroidX cannot read back an empty full version. Always derive overrides from the original metadata.
    void align(String userAgent, Consumer<UserAgentMetadata> writeMetadata) {
        if (Objects.equals(userAgent, lastAlignedUserAgent)) {
            return;
        }
        UserAgentMetadata aligned = buildAlignedUserAgentMetadata(baseMetadata, userAgent, defaultUserAgent);
        if (aligned != baseMetadata) {
            writeMetadata.accept(aligned);
            lastAlignedUserAgent = userAgent;
        } else if (lastAlignedUserAgent != null) {
            writeMetadata.accept(baseMetadata);
            lastAlignedUserAgent = null;
        }
    }

    static UserAgentMetadata buildAlignedUserAgentMetadata(UserAgentMetadata current, String userAgent, String defaultUserAgent) {
        if (Objects.equals(userAgent, defaultUserAgent)) {
            return current;
        }
        boolean extendingDefault = isExtendingDefault(userAgent, defaultUserAgent);
        boolean extendingWebViewDefault = extendingDefault && retainsAndroidWebViewClientHints(defaultUserAgent);
        String effectiveUa = extendingWebViewDefault ? stripDefaultUserAgent(userAgent, defaultUserAgent) : userAgent;
        Product match = matchProduct(effectiveUa);
        if (match == null) {
            return current;
        }

        String product = match.brand;
        String brandFullVersion = match.version;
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
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Leave the full version unset if the private field changes or access is denied.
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
        // Mask the stock tokens without creating a token boundary for a glued suffix.
        return userAgent.replace(
            defaultUserAgent,
            Character.isWhitespace(defaultUserAgent.charAt(defaultUserAgent.length() - 1)) ? " " : "#"
        );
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

    private record Product(String brand, String version) {}

    private static Product matchProduct(String userAgent) {
        if (userAgent == null || userAgent.isEmpty() || retainsAndroidWebViewClientHints(userAgent)) {
            return null;
        }
        if (hasToken(userAgent, "EdgA/")) {
            return new Product("Microsoft Edge", versionAfterToken(userAgent, "EdgA/"));
        }
        if (hasToken(userAgent, "Edg/")) {
            return new Product("Microsoft Edge", versionAfterToken(userAgent, "Edg/"));
        }
        if (hasToken(userAgent, "EdgiOS/")) {
            return new Product("Microsoft Edge", versionAfterToken(userAgent, "EdgiOS/"));
        }
        if (hasToken(userAgent, "FxiOS/")) {
            return new Product("Firefox", versionAfterToken(userAgent, "FxiOS/"));
        }
        if (hasToken(userAgent, "Firefox/")) {
            return new Product("Firefox", versionAfterToken(userAgent, "Firefox/"));
        }
        if (hasToken(userAgent, "SamsungBrowser/")) {
            return new Product("Samsung Internet", versionAfterToken(userAgent, "SamsungBrowser/"));
        }
        if (hasToken(userAgent, "OPR/")) {
            return new Product("Opera", versionAfterToken(userAgent, "OPR/"));
        }
        if (hasToken(userAgent, "Opera/")) {
            return new Product("Opera", versionAfterToken(userAgent, "Opera/"));
        }
        if (hasToken(userAgent, "CriOS/")) {
            return new Product("Google Chrome", versionAfterToken(userAgent, "CriOS/"));
        }
        if (hasToken(userAgent, "Chrome/")) {
            return new Product("Google Chrome", versionAfterToken(userAgent, "Chrome/"));
        }
        if (hasToken(userAgent, "Chromium/")) {
            return new Product("Google Chrome", versionAfterToken(userAgent, "Chromium/"));
        }
        if (hasToken(userAgent, "Safari/")) {
            return new Product("Safari", versionAfterToken(userAgent, "Version/"));
        }
        return null;
    }

    static String clientHintBrandForUserAgent(String userAgent) {
        Product product = matchProduct(userAgent);
        return product == null ? null : product.brand;
    }

    static String clientHintBrandFullVersionForUserAgent(String userAgent) {
        Product product = matchProduct(userAgent);
        return product == null ? null : product.version;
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
