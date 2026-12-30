package ee.forgr.capacitor_inappbrowser;

import android.content.Context;
import android.content.res.AssetManager;
import android.webkit.MimeTypeMap;
import android.webkit.WebResourceResponse;
import androidx.webkit.WebViewAssetLoader;
import com.getcapacitor.Bridge;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class BundledAssetSupport {

    static final class LocalConfig {

        final String scheme;
        final String host;

        LocalConfig(String scheme, String host) {
            this.scheme = scheme;
            this.host = host;
        }
    }

    static final class Resolution {

        final String url;
        final boolean needsAssetLoader;

        Resolution(String url) {
            this(url, false);
        }

        Resolution(String url, boolean needsAssetLoader) {
            this.url = url;
            this.needsAssetLoader = needsAssetLoader;
        }
    }

    private static final String[] RESERVED_WEB_SCHEMES = { "http", "https" };
    private static final String PROXY_BRIDGE_MARKER_PATH = "/_capgo_proxy_";

    private BundledAssetSupport() {}

    static LocalConfig parseLocalConfig(String localUrl) {
        if (isBlank(localUrl)) {
            return null;
        }

        try {
            URI uri = URI.create(localUrl.endsWith("/") ? localUrl : localUrl + "/");
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return null;
            }
            return new LocalConfig(scheme.toLowerCase(Locale.ROOT), host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    static String assetLoaderScheme(LocalConfig localConfig) {
        if ("http".equals(localConfig.scheme) || "https".equals(localConfig.scheme)) {
            return localConfig.scheme;
        }
        return "https";
    }

    static Resolution resolve(String url, Bridge bridge) {
        LocalConfig localConfig = parseLocalConfig(bridge != null ? bridge.getLocalUrl() : null);
        if (localConfig == null) {
            localConfig = new LocalConfig("https", "localhost");
        }
        return resolve(url, localConfig);
    }

    static boolean isFileUrl(String url) {
        if (isBlank(url)) {
            return false;
        }

        try {
            return "file".equalsIgnoreCase(URI.create(url.trim()).getScheme());
        } catch (IllegalArgumentException error) {
            return url.trim().regionMatches(true, 0, "file:", 0, "file:".length());
        }
    }

    static boolean isTrustedBundledFileUrl(String url) {
        if (!isFileUrl(url)) {
            return false;
        }

        String path = fileUrlPath(url.trim());
        if (path == null || path.isEmpty()) {
            return false;
        }

        String decoded = percentDecodePath(path);
        if (decoded == null) {
            return false;
        }

        String canonical = canonicalizeAbsolutePath(decoded);
        if (canonical == null) {
            return false;
        }

        return "/android_asset".equals(canonical) || canonical.startsWith("/android_asset/");
    }

    private static String percentDecodePath(String path) {
        String decoded = path;
        for (int iteration = 0; iteration < 3; iteration++) {
            try {
                String next = URLDecoder.decode(decoded, StandardCharsets.UTF_8);
                if (next.equals(decoded)) {
                    break;
                }
                decoded = next;
            } catch (IllegalArgumentException error) {
                return null;
            }
        }
        return decoded;
    }

    private static String canonicalizeAbsolutePath(String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }

        String normalized = path.startsWith("/") ? path : "/" + path;
        if (normalized.indexOf('\\') >= 0) {
            return null;
        }
        String[] rawSegments = normalized.split("/", -1);
        ArrayList<String> segments = new ArrayList<>();
        for (String segment : rawSegments) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (segments.isEmpty()) {
                    return null;
                }
                segments.remove(segments.size() - 1);
                continue;
            }
            segments.add(segment);
        }

        if (segments.isEmpty()) {
            return "/";
        }

        StringBuilder builder = new StringBuilder();
        for (String segment : segments) {
            builder.append('/').append(segment);
        }
        return builder.toString();
    }

    private static String fileUrlPath(String url) {
        try {
            return URI.create(url).getPath();
        } catch (IllegalArgumentException error) {
            if (!url.regionMatches(true, 0, "file:", 0, "file:".length())) {
                return null;
            }

            String remainder = url.substring("file:".length());
            if (remainder.startsWith("//")) {
                remainder = remainder.substring(2);
                if (remainder.startsWith("/")) {
                    return remainder;
                }
                int slash = remainder.indexOf('/');
                return slash >= 0 ? remainder.substring(slash) : "/" + remainder;
            }

            return remainder.startsWith("/") ? remainder : "/" + remainder;
        }
    }

    static Resolution resolve(String url, LocalConfig localConfig) {
        String trimmed = url == null ? "" : url.trim();
        String navigationScheme = assetLoaderScheme(localConfig);

        if (isFileUrl(trimmed) && !isTrustedBundledFileUrl(trimmed)) {
            return null;
        }

        if (isRelativeBundledPath(trimmed)) {
            String path = normalizeBundledPath(trimmed);
            if (path == null) {
                return null;
            }
            return new Resolution(navigationScheme + "://" + localConfig.host + path, true);
        }

        if (isBundledLocalUrl(trimmed, localConfig)) {
            String rewritten = rewriteBundledLocalUrl(trimmed, localConfig, navigationScheme);
            return new Resolution(rewritten != null ? rewritten : trimmed, true);
        }

        return new Resolution(trimmed, false);
    }

    static boolean isBundledLocalUrl(String url, LocalConfig localConfig) {
        if (!isAbsoluteUrl(url)) {
            return false;
        }

        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return false;
            }

            if (!normalizeHost(host).equals(normalizeHost(localConfig.host))) {
                return false;
            }

            if (uri.getPort() != -1) {
                return false;
            }

            String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
            boolean urlUsesReservedWebScheme = isReservedWebScheme(normalizedScheme);
            boolean localConfigUsesReservedWebScheme = isReservedWebScheme(localConfig.scheme);
            if (urlUsesReservedWebScheme && !isLoopbackHost(host)) {
                return false;
            }

            if (normalizedScheme.equalsIgnoreCase(localConfig.scheme) || normalizedScheme.equals(assetLoaderScheme(localConfig))) {
                return true;
            }

            return urlUsesReservedWebScheme && localConfigUsesReservedWebScheme;
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    static boolean isRelativeBundledPath(String url) {
        if (isBlank(url)) {
            return false;
        }
        return !isAbsoluteUrl(url);
    }

    private static final Set<String> BUNDLED_ASSET_EXTENSIONS = Collections.unmodifiableSet(
        new HashSet<>(
            Arrays.asList(
                "html",
                "htm",
                "js",
                "css",
                "json",
                "xml",
                "svg",
                "png",
                "jpg",
                "jpeg",
                "gif",
                "webp",
                "woff",
                "woff2",
                "ttf",
                "map"
            )
        )
    );

    static boolean isLikelyBundledRelativePath(String url) {
        if (!isRelativeBundledPath(url)) {
            return false;
        }

        String trimmed = stripPathQueryAndFragment(url.trim());
        if (finalPathComponentStartsWithDot(trimmed)) {
            return false;
        }

        if (trimmed.startsWith("/") || trimmed.contains("/")) {
            return true;
        }

        int dot = trimmed.lastIndexOf('.');
        if (dot < 0) {
            return true;
        }
        if (dot == 0) {
            return false;
        }

        String extension = trimmed.substring(dot + 1).toLowerCase(Locale.ROOT);
        return BUNDLED_ASSET_EXTENSIONS.contains(extension);
    }

    private static boolean isBlank(String value) {
        if (value == null || value.isEmpty()) {
            return true;
        }

        for (int index = 0; index < value.length(); index++) {
            if (!Character.isWhitespace(value.charAt(index))) {
                return false;
            }
        }

        return true;
    }

    private static boolean finalPathComponentStartsWithDot(String path) {
        int lastSlash = path.lastIndexOf('/');
        String finalComponent = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
        return !finalComponent.isEmpty() && finalComponent.charAt(0) == '.';
    }

    private static String stripPathQueryAndFragment(String path) {
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int fragment = path.indexOf('#');
        if (fragment >= 0) {
            path = path.substring(0, fragment);
        }
        return path;
    }

    static String normalizeBundledPath(String path) {
        String trimmed = path == null ? "" : path.trim();
        if (trimmed.isEmpty() || "/".equals(trimmed)) {
            return "/";
        }

        if (containsPathTraversal(trimmed)) {
            return null;
        }

        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    static boolean isProxyBridgeMarkerPath(String path) {
        return PROXY_BRIDGE_MARKER_PATH.equals(path);
    }

    static WebViewAssetLoader createAssetLoader(Context context, String hostname, String scheme) {
        WebViewAssetLoader.Builder builder = new WebViewAssetLoader.Builder()
            .setDomain(hostname)
            .addPathHandler("/", new PublicAssetsPathHandler(context.getAssets()));
        if ("http".equalsIgnoreCase(scheme)) {
            builder.setHttpAllowed(true);
        }
        return builder.build();
    }

    static String mimeTypeForPath(String path) {
        String extension = MimeTypeMap.getFileExtensionFromUrl(path);
        if (extension != null && !extension.isEmpty()) {
            String mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase(Locale.ROOT));
            if (mimeType != null) {
                return mimeType;
            }
        }
        return extension == null || extension.isEmpty() ? "text/html" : "application/octet-stream";
    }

    static String encodingForMimeType(String mimeType) {
        if (mimeType == null || mimeType.isEmpty()) {
            return null;
        }

        String normalized = mimeType.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("text/")) {
            return "utf-8";
        }
        if (
            normalized.contains("javascript") ||
            normalized.contains("json") ||
            normalized.contains("xml") ||
            normalized.endsWith("+json") ||
            normalized.endsWith("+xml")
        ) {
            return "utf-8";
        }
        return null;
    }

    private static WebResourceResponse notFoundResponse(String path) {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, new java.io.ByteArrayInputStream(new byte[0]));
    }

    private static boolean isReservedWebScheme(String scheme) {
        for (String reservedScheme : RESERVED_WEB_SCHEMES) {
            if (reservedScheme.equals(scheme)) {
                return true;
            }
        }
        return false;
    }

    static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }

        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (normalizedHost.endsWith(".")) {
            normalizedHost = normalizedHost.substring(0, normalizedHost.length() - 1);
        }
        if (isLocalhostDomain(normalizedHost) || "[::1]".equals(normalizedHost) || "::1".equals(normalizedHost)) {
            return true;
        }

        return isIpv4LoopbackHost(normalizedHost);
    }

    private static boolean isLocalhostDomain(String normalizedHost) {
        return "localhost".equals(normalizedHost) || normalizedHost.endsWith(".localhost");
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (normalizedHost.endsWith(".")) {
            normalizedHost = normalizedHost.substring(0, normalizedHost.length() - 1);
        }
        return normalizedHost;
    }

    static boolean historyUrlsEquivalent(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return canonicalHistoryUrl(left).equals(canonicalHistoryUrl(right));
    }

    static String canonicalHistoryUrl(String url) {
        if (url == null) {
            return "";
        }

        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return "";
        }

        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null) {
                return trimmed;
            }

            String host = normalizeHost(uri.getHost());
            int port = uri.getPort();
            String authority = port == -1 || port == defaultPort(scheme) ? host : host + ":" + port;
            String path = normalizeHistoryPath(uri.getPath());
            StringBuilder builder = new StringBuilder();
            builder.append(scheme.toLowerCase(Locale.ROOT)).append("://").append(authority).append(path);
            if (uri.getRawQuery() != null) {
                builder.append('?').append(uri.getRawQuery());
            }
            if (uri.getRawFragment() != null) {
                builder.append('#').append(uri.getRawFragment());
            }
            return builder.toString();
        } catch (IllegalArgumentException error) {
            return trimmed;
        }
    }

    /** Port that WebView leaves out of the URLs it reports, or -1 when the scheme has none. */
    private static int defaultPort(String scheme) {
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        return "http".equalsIgnoreCase(scheme) ? 80 : -1;
    }

    private static String normalizeHistoryPath(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }

        try {
            return new URI("https", "canonical", path, null).normalize().getPath();
        } catch (URISyntaxException error) {
            return path;
        }
    }

    private static boolean isIpv4LoopbackHost(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4 || !"127".equals(parts[0])) {
            return false;
        }

        for (int index = 0; index < parts.length; index++) {
            try {
                int value = Integer.parseInt(parts[index]);
                if (value < 0 || value > 255) {
                    return false;
                }
            } catch (NumberFormatException error) {
                return false;
            }
        }

        return true;
    }

    private static boolean isAbsoluteUrl(String url) {
        if (url.startsWith("//")) {
            return true;
        }

        int separatorIndex = url.indexOf(':');
        if (separatorIndex <= 0) {
            return false;
        }

        for (int index = 0; index < separatorIndex; index++) {
            char character = url.charAt(index);
            if (!Character.isLetterOrDigit(character) && character != '+' && character != '-' && character != '.') {
                return false;
            }
        }

        return Character.isLetter(url.charAt(0));
    }

    private static boolean containsPathTraversal(String path) {
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static String rewriteBundledLocalUrl(String url, LocalConfig localConfig, String navigationScheme) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || !normalizeHost(host).equals(normalizeHost(localConfig.host))) {
                return null;
            }
            if (scheme.equalsIgnoreCase(navigationScheme)) {
                return null;
            }
            return new URI(
                navigationScheme,
                uri.getUserInfo(),
                localConfig.host,
                uri.getPort(),
                uri.getPath(),
                uri.getQuery(),
                uri.getFragment()
            ).toString();
        } catch (Exception error) {
            return null;
        }
    }

    private static String mapToAssetPath(String path) {
        if (containsPathTraversal(path)) {
            return null;
        }

        String normalizedPath = path == null || path.isEmpty() ? "/" : path;
        if (!normalizedPath.startsWith("/")) {
            normalizedPath = "/" + normalizedPath;
        }

        int lastSlash = normalizedPath.lastIndexOf('/');
        String fileName = lastSlash >= 0 ? normalizedPath.substring(lastSlash + 1) : normalizedPath;
        if (!fileName.contains(".")) {
            return "public/index.html";
        }

        return "public" + normalizedPath;
    }

    private static final class PublicAssetsPathHandler implements WebViewAssetLoader.PathHandler {

        private final AssetManager assetManager;

        PublicAssetsPathHandler(AssetManager assetManager) {
            this.assetManager = assetManager;
        }

        @Override
        public WebResourceResponse handle(String path) {
            if (isProxyBridgeMarkerPath(path)) {
                return null;
            }

            String assetPath = mapToAssetPath(path);
            if (assetPath == null) {
                return null;
            }

            try {
                InputStream stream = assetManager.open(assetPath);
                String mimeType = mimeTypeForPath(path);
                return new WebResourceResponse(mimeType, encodingForMimeType(mimeType), stream);
            } catch (IOException error) {
                return notFoundResponse(path);
            }
        }
    }
}
