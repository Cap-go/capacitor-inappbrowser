package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.getcapacitor.Bridge;
import org.junit.Test;

public class BundledAssetSupportTest {

    @Test
    public void resolveRelativePathForLocalhost() {
        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve("/page.html", (Bridge) null);

        assertEquals("https://localhost/page.html", resolution.url);
        assertTrue(resolution.needsAssetLoader);
    }

    @Test
    public void assetLoaderSchemeUsesHttpWhenConfigured() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("http", "localhost");
        assertEquals("http", BundledAssetSupport.assetLoaderScheme(localConfig));
    }

    @Test
    public void resolveRelativePathForHttpLocalConfig() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("http", "localhost");
        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve("/page.html", localConfig);

        assertEquals("http://localhost/page.html", resolution.url);
        assertTrue(resolution.needsAssetLoader);
    }

    @Test
    public void rejectsPathTraversal() {
        assertNull(BundledAssetSupport.normalizeBundledPath("/../secret.txt"));
        assertNull(BundledAssetSupport.resolve("/../secret.txt", (Bridge) null));
        assertTrue(BundledAssetSupport.isProxyBridgeMarkerPath("/_capgo_proxy_"));
    }

    @Test
    public void keepsRemoteUrlsUnchanged() {
        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve("https://example.com/page.html", (Bridge) null);

        assertEquals("https://example.com/page.html", resolution.url);
        assertFalse(resolution.needsAssetLoader);
    }

    @Test
    public void recognizesBundledLocalUrl() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("https", "localhost");

        assertTrue(BundledAssetSupport.isBundledLocalUrl("https://localhost/assets/app.js", localConfig));
        assertFalse(BundledAssetSupport.isBundledLocalUrl("http://localhost:3000/assets/app.js", localConfig));
    }

    @Test
    public void parsesCustomLocalConfig() {
        BundledAssetSupport.LocalConfig localConfig = BundledAssetSupport.parseLocalConfig("https://example.com/");

        assertEquals("https", localConfig.scheme);
        assertEquals("example.com", localConfig.host);
        assertFalse(BundledAssetSupport.isBundledLocalUrl("https://example.com/app/index.html", localConfig));
    }

    @Test
    public void keepsAbsoluteHttpsSameHostRemoteWithQueryString() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("https", "portal.example.com");
        String remoteUrl = "https://portal.example.com/auth/signin?state=example";

        assertFalse(BundledAssetSupport.isBundledLocalUrl(remoteUrl, localConfig));

        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve(remoteUrl, localConfig);

        assertEquals(remoteUrl, resolution.url);
        assertFalse(resolution.needsAssetLoader);
    }

    @Test
    public void resolvesRelativePathForCustomHostnameLocalConfig() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("https", "portal.example.com");
        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve("/index.html", localConfig);

        assertEquals("https://portal.example.com/index.html", resolution.url);
        assertTrue(resolution.needsAssetLoader);
    }

    @Test
    public void treatsLoopbackAbsoluteHttpsAsBundledLocalUrl() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("https", "127.0.0.1");

        assertTrue(BundledAssetSupport.isBundledLocalUrl("https://127.0.0.1/assets/app.js", localConfig));
    }

    @Test
    public void treatsFullIpv4LoopbackRangeAsBundledLocalUrl() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("https", "127.0.0.2");

        assertTrue(BundledAssetSupport.isBundledLocalUrl("https://127.0.0.2/assets/app.js", localConfig));
    }

    @Test
    public void treatsLocalhostSubdomainsAsLoopbackHosts() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("https", "app.localhost");

        assertTrue(BundledAssetSupport.isLoopbackHost("app.localhost"));
        assertTrue(BundledAssetSupport.isLoopbackHost("app.localhost."));
        assertTrue(BundledAssetSupport.isBundledLocalUrl("https://app.localhost/assets/app.js", localConfig));
    }

    @Test
    public void rewritesBundledLocalUrlToConfiguredAuthority() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("myapp", "portal.example.com");
        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve("myapp://portal.example.com./index.html", localConfig);

        assertTrue(resolution != null);
        assertTrue(resolution.needsAssetLoader);
        assertEquals("https://portal.example.com/index.html", resolution.url);
    }

    @Test
    public void canonicalHistoryUrlTreatsDotSegmentsAsEquivalent() {
        assertTrue(
            BundledAssetSupport.historyUrlsEquivalent("https://portal.example.com/./index.html", "https://portal.example.com/index.html")
        );
    }

    @Test
    public void canonicalHistoryUrlDropsOnlyTheDefaultPortOfTheScheme() {
        assertEquals("https://next.example/page", BundledAssetSupport.canonicalHistoryUrl("https://next.example:443/page"));
        assertEquals("http://next.example/page?q=1#top", BundledAssetSupport.canonicalHistoryUrl("HTTP://next.example:80/page?q=1#top"));
        assertEquals("https://next.example:80/page", BundledAssetSupport.canonicalHistoryUrl("https://next.example:80/page"));
        assertEquals("http://next.example:443/page", BundledAssetSupport.canonicalHistoryUrl("http://next.example:443/page"));
        assertEquals("https://next.example:8443/page", BundledAssetSupport.canonicalHistoryUrl("https://next.example:8443/page"));
        assertEquals("http://next.example:8080/page", BundledAssetSupport.canonicalHistoryUrl("http://next.example:8080/page"));
        assertEquals("myapp://next.example:443/page", BundledAssetSupport.canonicalHistoryUrl("myapp://next.example:443/page"));
    }

    @Test
    public void canonicalHistoryUrlTreatsPlainAndEncodedFormsAsEquivalent() {
        String[][] forms = {
            { "https://next.example/page?q=\u00e9", "https://next.example/page?q=%C3%A9" },
            { "https://next.example/page?q=a b&c=\"d\"", "https://next.example/page?q=a%20b&c=%22d%22" },
            { "https://next.example/page?q=it's", "https://next.example/page?q=it%27s" },
            { "https://next.example/page?q=<{|}>", "https://next.example/page?q=%3C{|}%3E" },
            { "https://next.example/page#\u00e9 top", "https://next.example/page#%C3%A9%20top" },
            { "https://next.example/caf\u00e9 bar?q=1", "https://next.example/caf%C3%A9%20bar?q=1" },
            { "https:\\\\next.example\\a\\b?q=1", "https://next.example/a/b?q=1" },
            { "https://user:secret@NEXT.example:443?q=1", "https://next.example/?q=1" }
        };
        for (String[] form : forms) {
            assertEquals(BundledAssetSupport.canonicalHistoryUrl(form[1]), BundledAssetSupport.canonicalHistoryUrl(form[0]));
        }
        assertEquals("https://next.example/page?q=%C3%A9", BundledAssetSupport.canonicalHistoryUrl(forms[0][0]));
    }

    @Test
    public void canonicalHistoryUrlSerializesIpAddressesAndPathsLikeWebView() {
        String[][] forms = {
            { "https://[2001:0db8:0:0:0:0:0:1]/", "https://[2001:db8::1]/" },
            { "https://[2001:DB8:0:0:1:0:0:1]:443/", "https://[2001:db8::1:0:0:1]/" },
            { "https://[1:0:2:3:4:5:6:7]/", "https://[1:0:2:3:4:5:6:7]/" },
            { "https://[1::2:3:4:5:6:7]/", "https://[1:0:2:3:4:5:6:7]/" },
            { "https://[0:0:0:0:0:0:0:0]:8443/", "https://[::]:8443/" },
            { "https://[1:0:0:0:0:0:0:0]/", "https://[1::]/" },
            { "https://[::ffff:127.0.0.1]/", "https://[::ffff:7f00:1]/" },
            { "https://127.1/", "https://127.0.0.1/" },
            { "https://0x7f.0.0.01:8443/", "https://127.0.0.1:8443/" },
            { "https://2130706433/", "https://127.0.0.1/" },
            { "https://192.168.257/", "https://192.168.1.1/" },
            { "https://127.0.0.1./", "https://127.0.0.1/" },
            { "https://next.example/../../page", "https://next.example/page" },
            { "https://next.example/a/%2E%2e/%2e/page", "https://next.example/page" },
            { "https://next.example/a/b/..", "https://next.example/a/" },
            { "https://next.example/a/.", "https://next.example/a/" },
            { "https://next.example/..", "https://next.example/" },
            { "https://next.example/a//../page", "https://next.example/a/page" },
            { "https:/next.example/page", "https://next.example/page" },
            { "https:////next.example/page", "https://next.example/page" }
        };
        for (String[] form : forms) {
            assertEquals(form[1], BundledAssetSupport.canonicalHistoryUrl(form[0]));
            assertEquals(form[1], BundledAssetSupport.canonicalHistoryUrl(form[1]));
        }
    }

    @Test
    public void canonicalHistoryUrlKeepsInvalidIpAddressesAndDifferentPathsApart() {
        String[] unchanged = {
            "https://1.2.3.4.5/",
            "https://256.1.1.1/",
            "https://1..2/",
            "https://4294967296/",
            "https://08.1/",
            "https://127.1.example/",
            "https://[1::2::3]/",
            "https://[1:2:3]/",
            "https://[::12345]/",
            "https://[1:2:3:4:5:6:7:8:9]/",
            "https://[1:2:3:4:5:6:7:8::]/",
            "https://[::1.2.3]/",
            "https://[::1:]/",
            "https://[:1::]/",
            "myapp://127.1/"
        };
        for (String url : unchanged) {
            assertEquals(url, BundledAssetSupport.canonicalHistoryUrl(url));
        }
        assertFalse(BundledAssetSupport.historyUrlsEquivalent("https://next.example/a//b", "https://next.example/a/b"));
        assertFalse(BundledAssetSupport.historyUrlsEquivalent("https://next.example/a%2Fb", "https://next.example/a/b"));
    }

    @Test
    public void canonicalHistoryUrlKeepsDifferentUrlsApart() {
        String[][] urls = {
            { "https://next.example/page?q=\u00e9", "https://next.example/page?q=e" },
            { "https://next.example/page?q=a+b", "https://next.example/page?q=a%20b" },
            { "https://next.example/page?q=1", "https://next.example/page" },
            { "https://next_a.example/page", "https://next_b.example/page" },
            { "data:text/html,first", "data:text/html,second" }
        };
        for (String[] url : urls) {
            assertFalse(url[0], BundledAssetSupport.historyUrlsEquivalent(url[0], url[1]));
        }
        assertEquals("https://next.example/page?q=100%25", BundledAssetSupport.canonicalHistoryUrl("https://next.example/page?q=100%"));
    }

    @Test
    public void keepsSameHostHttpsRemoteWithCustomAndroidScheme() {
        BundledAssetSupport.LocalConfig localConfig = new BundledAssetSupport.LocalConfig("myapp", "portal.example.com");
        String remoteUrl = "https://portal.example.com/auth/signin?state=example";

        assertFalse(BundledAssetSupport.isBundledLocalUrl(remoteUrl, localConfig));

        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve(remoteUrl, localConfig);

        assertEquals(remoteUrl, resolution.url);
        assertFalse(resolution.needsAssetLoader);
    }

    @Test
    public void encodingForMimeTypeReturnsUtf8ForTextLikeTypes() {
        assertEquals("utf-8", BundledAssetSupport.encodingForMimeType("text/html"));
        assertEquals("utf-8", BundledAssetSupport.encodingForMimeType("application/json"));
        assertEquals("utf-8", BundledAssetSupport.encodingForMimeType("application/javascript"));
        assertEquals("utf-8", BundledAssetSupport.encodingForMimeType("application/xml"));
        assertNull(BundledAssetSupport.encodingForMimeType("image/png"));
    }

    @Test
    public void rejectsUntrustedFileUrls() {
        assertNull(BundledAssetSupport.resolve("file:///tmp/index.html", (Bridge) null));
        assertNull(BundledAssetSupport.resolve("file:///data/data/com.example/files/secret.html", (Bridge) null));
        assertNull(BundledAssetSupport.resolve("file:///sdcard/a b.html", (Bridge) null));
        assertFalse(BundledAssetSupport.isTrustedBundledFileUrl("file:///tmp/index.html"));
        assertTrue(BundledAssetSupport.isFileUrl("file:///sdcard/a b.html"));
    }

    @Test
    public void rejectsFileUrlTraversalUnderAndroidAsset() {
        assertFalse(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/../../sdcard/evil.html"));
        assertNull(BundledAssetSupport.resolve("file:///android_asset/../../sdcard/evil.html", (Bridge) null));
        assertFalse(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/%2e%2e/%2e%2e/sdcard/evil.html"));
        assertFalse(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/%2E%2E/sdcard/evil.html"));
        assertFalse(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/./../sdcard/evil.html"));
        assertFalse(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/..\\..\\sdcard/evil.html"));
        assertNull(BundledAssetSupport.resolve("file:///android_asset/..\\..\\sdcard/evil.html", (Bridge) null));
    }

    @Test
    public void allowsTrustedBundledFileUrls() {
        assertTrue(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/public/index.html"));
        assertTrue(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/"));
        assertTrue(BundledAssetSupport.isTrustedBundledFileUrl("file:///android_asset/public/my page.html"));

        BundledAssetSupport.Resolution resolution = BundledAssetSupport.resolve("file:///android_asset/public/index.html", (Bridge) null);

        assertEquals("file:///android_asset/public/index.html", resolution.url);
        assertFalse(resolution.needsAssetLoader);

        BundledAssetSupport.Resolution spacedResolution = BundledAssetSupport.resolve(
            "file:///android_asset/public/my page.html",
            (Bridge) null
        );

        assertEquals("file:///android_asset/public/my page.html", spacedResolution.url);
        assertFalse(spacedResolution.needsAssetLoader);
    }

    @Test
    public void distinguishesBundledPathsFromBareHostnames() {
        assertTrue(BundledAssetSupport.isLikelyBundledRelativePath("/index.html"));
        assertTrue(BundledAssetSupport.isLikelyBundledRelativePath("assets/page.html"));
        assertTrue(BundledAssetSupport.isLikelyBundledRelativePath("index.html"));
        assertTrue(BundledAssetSupport.isLikelyBundledRelativePath("index.html?v=2"));
        assertFalse(BundledAssetSupport.isLikelyBundledRelativePath("www.example.com"));
        assertFalse(BundledAssetSupport.isLikelyBundledRelativePath(".env"));
        assertFalse(BundledAssetSupport.isLikelyBundledRelativePath("assets/.env"));
        assertFalse(BundledAssetSupport.isLikelyBundledRelativePath("file."));
        assertFalse(BundledAssetSupport.isLikelyBundledRelativePath("https://example.com"));
    }
}
