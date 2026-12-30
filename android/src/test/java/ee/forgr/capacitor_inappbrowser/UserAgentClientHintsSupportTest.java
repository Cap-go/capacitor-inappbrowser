package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import androidx.webkit.UserAgentMetadata;
import androidx.webkit.UserAgentMetadata.BrandVersion;
import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Test;

public class UserAgentClientHintsSupportTest {

    @Test
    public void mapsChromeUserAgents() {
        assertEquals(
            "Google Chrome",
            UserAgentClientHintsSupport.clientHintBrandForUserAgent(
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            )
        );
    }

    @Test
    public void mapsCriOsUserAgentsToChrome() {
        String ua =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/131.0.6778.73 Mobile/15E148 Safari/604.1";
        assertEquals("Google Chrome", UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua));
        assertEquals("131.0.6778.73", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals(true, UserAgentClientHintsSupport.shouldAlignChromiumEngineVersions(ua));
        assertEquals("131.0.6778.73", UserAgentClientHintsSupport.chromiumEngineFullVersionFromUserAgent(ua));
        assertEquals("131", UserAgentClientHintsSupport.chromiumEngineMajorVersionFromUserAgent(ua));
    }

    @Test
    public void mapsFirefoxUserAgents() {
        assertEquals(
            "Firefox",
            UserAgentClientHintsSupport.clientHintBrandForUserAgent("Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0")
        );
    }

    @Test
    public void mapsFxIosUserAgentsBeforeSafari() {
        String ua =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) FxiOS/133.0 Mobile/15E148 Safari/605.1.15";
        assertEquals("Firefox", UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua));
        assertEquals("133.0", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals("133", UserAgentClientHintsSupport.clientHintBrandMajorVersionForUserAgent(ua));
    }

    @Test
    public void mapsEdgIosUserAgentsBeforeSafari() {
        String ua =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 EdgiOS/131.0.2903.86 Mobile/15E148 Safari/605.1.15";
        assertEquals("Microsoft Edge", UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua));
        assertEquals("131.0.2903.86", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
    }

    @Test
    public void mapsOperaUserAgents() {
        String ua =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 OPR/116.0.0.0";
        assertEquals("Opera", UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua));
        assertEquals("116.0.0.0", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
    }

    @Test
    public void mapsSafariUserAgentsWithoutChromeToken() {
        assertEquals(
            "Safari",
            UserAgentClientHintsSupport.clientHintBrandForUserAgent(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
            )
        );
    }

    @Test
    public void mapsSamsungBrowserUserAgentsBeforeChrome() {
        assertEquals(
            "Samsung Internet",
            UserAgentClientHintsSupport.clientHintBrandForUserAgent(
                "Mozilla/5.0 (Linux; Android 14; SAMSUNG SM-S921B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/25.0 Chrome/143.0.0.0 Mobile Safari/537.36"
            )
        );
    }

    @Test
    public void mapsEdgeUserAgents() {
        assertEquals(
            "Microsoft Edge",
            UserAgentClientHintsSupport.clientHintBrandForUserAgent(
                "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 Edg/131.0.0.0"
            )
        );
        assertEquals(
            "Microsoft Edge",
            UserAgentClientHintsSupport.clientHintBrandForUserAgent(
                "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 EdgA/131.0.0.0"
            )
        );
    }

    @Test
    public void leavesWebViewMarkedUserAgentsUnmapped() {
        assertNull(
            UserAgentClientHintsSupport.clientHintBrandForUserAgent(
                "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36 MyApp/1.0"
            )
        );
        assertNull(
            UserAgentClientHintsSupport.clientHintBrandMajorVersionForUserAgent(
                "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
            )
        );
    }

    @Test
    public void parsesSamsungBrowserMajorVersionFromUserAgent() {
        String ua =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/25.0 Chrome/143.0.0.0 Mobile Safari/537.36";
        assertEquals("25", UserAgentClientHintsSupport.clientHintBrandMajorVersionForUserAgent(ua));
        assertEquals("25.0", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals("143", UserAgentClientHintsSupport.chromiumEngineMajorVersionFromUserAgent(ua));
        assertEquals("143.0.0.0", UserAgentClientHintsSupport.chromiumEngineFullVersionFromUserAgent(ua));
    }

    @Test
    public void alignsChromiumEngineFromChromiumTokenOnly() {
        String ua = "Mozilla/5.0 Chromium/131.0.6778.73";
        assertEquals("Google Chrome", UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua));
        assertEquals("131.0.6778.73", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals(true, UserAgentClientHintsSupport.shouldAlignChromiumEngineVersions(ua));
        assertEquals("131.0.6778.73", UserAgentClientHintsSupport.chromiumEngineFullVersionFromUserAgent(ua));
        assertEquals("131", UserAgentClientHintsSupport.chromiumEngineMajorVersionFromUserAgent(ua));
        assertEquals(true, UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", ua, "Google Chrome"));
    }

    @Test
    public void prefersChromeTokenOverChromiumForEngineVersion() {
        String ua = "Mozilla/5.0 Chromium/131.0.6778.73 AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36";
        assertEquals("143.0.0.0", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals("143.0.0.0", UserAgentClientHintsSupport.chromiumEngineFullVersionFromUserAgent(ua));
        assertEquals("143", UserAgentClientHintsSupport.chromiumEngineMajorVersionFromUserAgent(ua));
    }

    @Test
    public void parsesChromeMajorVersionFromUserAgent() {
        String ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
        assertEquals("131", UserAgentClientHintsSupport.clientHintBrandMajorVersionForUserAgent(ua));
        assertEquals("131.0.0.0", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
    }

    @Test
    public void parsesEdgeProductAndChromiumEngineVersionsSeparately() {
        String ua =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 EdgA/132.0.2957.100";
        assertEquals("132.0.2957.100", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals("131.0.0.0", UserAgentClientHintsSupport.chromiumEngineFullVersionFromUserAgent(ua));
        assertEquals(true, UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", ua, "Microsoft Edge"));
    }

    @Test
    public void alignsChromiumEntryWhenUaContainsChrome() {
        String ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
        assertEquals(true, UserAgentClientHintsSupport.shouldAlignChromiumEngineVersions(ua));
        assertEquals(true, UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", ua, "Google Chrome"));
        assertEquals(false, UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", "Mozilla/5.0 Firefox/133.0", "Firefox"));
        assertEquals(true, UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Android WebView", ua, "Google Chrome"));
    }

    @Test
    public void leavesUnknownUserAgentsUnmapped() {
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent("MyApp/1.0 (Capacitor)"));
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent(null));
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent(""));
    }

    private static BrandVersion brand(String name, String major, String full) {
        return new BrandVersion.Builder().setBrand(name).setMajorVersion(major).setFullVersion(full).build();
    }

    private static UserAgentMetadata metadata() {
        return new UserAgentMetadata.Builder()
            .setBrandVersionList(
                Arrays.asList(
                    brand("Chromium", "121", "121.0.1"),
                    brand("Not A Brand", "99", "99.0"),
                    brand("Android WebView", "121", "121.0.1")
                )
            )
            .setFullVersion("121.0.1")
            .setModel("Example")
            .setPlatform("Android")
            .setPlatformVersion("14")
            .setArchitecture("arm")
            .setBitness(64)
            .setWow64(true)
            .setMobile(false)
            .build();
    }

    @Test
    public void alignsProductAndEngineIndependently() {
        UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(
            metadata(),
            "Chrome/131.0 EdgA/132.1",
            "Default"
        );
        assertEquals(
            Arrays.asList(brand("Chromium", "131", "131.0"), brand("Not A Brand", "99", "99.0"), brand("Microsoft Edge", "132", "132.1")),
            result.getBrandVersionList()
        );
    }

    @Test
    public void dropsChromiumForOtherEngines() {
        for (String ua : new String[] { "Firefox/133.0", "Version/17.0 Safari/604.1", "FxiOS/133.0", "EdgiOS/131.0", "Opera/12.0" }) {
            UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(metadata(), ua, "Default");
            assertEquals(2, result.getBrandVersionList().size());
            assertEquals("Not A Brand", result.getBrandVersionList().get(0).getBrand());
            assertEquals(UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua), result.getBrandVersionList().get(1).getBrand());
        }
    }

    @Test
    public void ignoresEmbeddedTokensAndUsesChromeForBothVersions() {
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent("MyAppChrome/1.0"));
        assertEquals(false, UserAgentClientHintsSupport.shouldAlignChromiumEngineVersions("MyAppChrome/1.0"));
        String ua = "MyAppChrome/1.0 MyFirefox/2 Chromium/130.0\tChrome/143.0";
        UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(metadata(), ua, "Default");
        assertEquals(brand("Chromium", "143", "143.0"), result.getBrandVersionList().get(0));
        assertEquals(brand("Google Chrome", "143", "143.0"), result.getBrandVersionList().get(2));
    }

    @Test
    public void replacementClearsDeviceDetailsButKeepsLowEntropyHints() {
        for (String original : new String[] { "Default", null, "" }) {
            UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(metadata(), "Chrome/132.1", original);
            assertEquals("", result.getModel());
            assertEquals("", result.getPlatformVersion());
            assertEquals("", result.getArchitecture());
            assertEquals(UserAgentMetadata.BITNESS_DEFAULT, result.getBitness());
            assertEquals(false, result.isWow64());
            assertEquals(true, result.getFormFactors().isEmpty());
            assertEquals("132.1", result.getFullVersion());
            assertEquals("Android", result.getPlatform());
            assertEquals(false, result.isMobile());
        }
    }

    @Test
    public void replacementWithoutProductVersionClearsFullVersionAndOmitsUnversionedBrand() {
        for (String ua : new String[] { "Safari/604.1", "Chrome/", "Firefox/" }) {
            UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(metadata(), ua, "Default");
            assertEquals(ua, "", result.getFullVersion());
            assertEquals(ua, Arrays.asList(brand("Not A Brand", "99", "99.0")), result.getBrandVersionList());
        }
    }

    private static final String WEBVIEW_UA =
        "Mozilla/5.0 (Linux; Android 14; Example Build/ABC; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/121.0.1 Mobile Safari/537.36";

    @Test
    public void extendingWebViewWithEdgeKeepsEngineAndDeviceDetails() {
        String ua = WEBVIEW_UA + " EdgA/132.0.2957.100";
        assertEquals("Microsoft Edge", UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua, WEBVIEW_UA));
        UserAgentMetadata current = metadata();
        UserAgentMetadata expected = new UserAgentMetadata.Builder(current)
            .setFullVersion("132.0.2957.100")
            .setBrandVersionList(
                Arrays.asList(
                    brand("Chromium", "121", "121.0.1"),
                    brand("Not A Brand", "99", "99.0"),
                    brand("Microsoft Edge", "132", "132.0.2957.100")
                )
            )
            .build();
        assertEquals(expected, UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(current, ua, WEBVIEW_UA));
    }

    @Test
    public void extendingWebViewWithFirefoxDropsChromiumAndKeepsDeviceDetails() {
        String ua = WEBVIEW_UA + " Firefox/133.0";
        UserAgentMetadata current = metadata();
        UserAgentMetadata expected = new UserAgentMetadata.Builder(current)
            .setFullVersion("133.0")
            .setBrandVersionList(Arrays.asList(brand("Not A Brand", "99", "99.0"), brand("Firefox", "133", "133.0")))
            .build();
        assertEquals(expected, UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(current, ua, WEBVIEW_UA));
    }

    @Test
    public void appTokensAndAdditionalWebViewMarkersLeaveHintsUnchanged() {
        UserAgentMetadata current = metadata();
        for (String ua : new String[] { WEBVIEW_UA + " MyApp/1.0", WEBVIEW_UA + " EdgA/132.0; wv)" }) {
            assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent(ua, WEBVIEW_UA));
            assertSame(current, UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(current, ua, WEBVIEW_UA));
        }
    }

    @Test
    public void unversionedWebViewExtensionLeavesHintsUnchanged() {
        UserAgentMetadata current = metadata();
        assertSame(current, UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(current, WEBVIEW_UA + " EdgA/", WEBVIEW_UA));
    }

    @Test
    public void repeatedSetUrlAlignmentUsesOriginalMetadataAfterEmptyFullVersion() {
        UserAgentClientHintsSupport hints = new UserAgentClientHintsSupport(WEBVIEW_UA, metadata());
        ArrayList<UserAgentMetadata> writes = new ArrayList<>();
        hints.align("Firefox/", writes::add);
        hints.align("Firefox/", writes::add);
        assertEquals(1, writes.size());
        assertEquals("", writes.get(0).getFullVersion());
        hints.align(WEBVIEW_UA + " EdgA/132.0", writes::add);
        assertEquals(brand("Chromium", "121", "121.0.1"), writes.get(1).getBrandVersionList().get(0));
        hints.align("Firefox/", writes::add);
        assertEquals(writes.get(0), writes.get(2));
    }

    @Test
    public void skipsWritesForUnchangedMetadata() {
        UserAgentClientHintsSupport hints = new UserAgentClientHintsSupport(WEBVIEW_UA, metadata());
        ArrayList<UserAgentMetadata> writes = new ArrayList<>();
        hints.align("MyApp/1", writes::add);
        hints.align("Mozilla/5.0 (Android; wv) Chrome/131", writes::add);
        hints.align(WEBVIEW_UA, writes::add);
        hints.align(null, writes::add);
        hints.align("", writes::add);
        hints.align(WEBVIEW_UA + " Chrome/134.0 EdgA/", writes::add);
        assertEquals(0, writes.size());
    }

    @Test
    public void restoresBaseOnceAndAllowsTheSameOverrideAgain() {
        UserAgentMetadata base = metadata();
        String chrome = "Chrome/131.0.6778.73";
        for (String ua : new String[] {
            "MyApp/1.0",
            "Mozilla/5.0 (Android; wv) Chrome/131",
            WEBVIEW_UA,
            WEBVIEW_UA + " MyApp/1.0",
            WEBVIEW_UA + " EdgA/",
            null,
            "",
            "   "
        }) {
            UserAgentClientHintsSupport hints = new UserAgentClientHintsSupport(WEBVIEW_UA, base);
            ArrayList<UserAgentMetadata> writes = new ArrayList<>();
            hints.align(chrome, writes::add);
            hints.align(ua, writes::add);
            assertEquals(ua, 2, writes.size());
            assertSame(ua, base, writes.get(1));
            hints.align("MyApp/1.0", writes::add);
            hints.align(WEBVIEW_UA, writes::add);
            assertEquals(ua, 2, writes.size());
            hints.align(chrome, writes::add);
            assertEquals(ua, 3, writes.size());
            assertEquals(ua, "131.0.6778.73", writes.get(0).getFullVersion());
            assertEquals(ua, writes.get(0), writes.get(2));
        }
    }

    @Test
    public void restoresDefaultEvenWhenItContainsAnUnmarkedBrowserToken() {
        UserAgentMetadata base = metadata();
        UserAgentClientHintsSupport hints = new UserAgentClientHintsSupport("Chrome/121", base);
        ArrayList<UserAgentMetadata> writes = new ArrayList<>();
        hints.align("Chrome/121", writes::add);
        hints.align("Chrome/131", writes::add);
        hints.align("Chrome/121", writes::add);
        assertEquals(2, writes.size());
        assertSame(base, writes.get(1));
    }

    @Test
    public void switchesBetweenOverridesWithoutDuplicateWrites() {
        UserAgentClientHintsSupport hints = new UserAgentClientHintsSupport(WEBVIEW_UA, metadata());
        ArrayList<UserAgentMetadata> writes = new ArrayList<>();
        hints.align("Chrome/131", writes::add);
        hints.align("Chrome/131", writes::add);
        hints.align("Firefox/133", writes::add);
        hints.align("Chrome/131", writes::add);
        hints.align("Chrome/131", writes::add);
        assertEquals(3, writes.size());
        assertEquals(brand("Google Chrome", "131", "131"), writes.get(0).getBrandVersionList().get(2));
        assertEquals(brand("Firefox", "133", "133"), writes.get(1).getBrandVersionList().get(1));
        assertEquals(writes.get(0), writes.get(2));
    }

    @Test
    public void unversionedProductsNeverBorrowAnotherTokensVersion() {
        for (String ua : new String[] {
            "Chrome/131.0.0.0 EdgA/",
            "Version/17.0 EdgiOS/ Safari/605.1.15",
            "Version/4.0 Chrome/ Safari/537.36",
            "Chrome/131.0.0.0 Firefox/"
        }) {
            assertNull(ua, UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
            assertEquals(ua, "", UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(metadata(), ua, WEBVIEW_UA).getFullVersion());
        }
    }

    @Test
    public void gluedExtensionDoesNotCreateATokenBoundary() {
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent(WEBVIEW_UA + "Chrome/134.0", WEBVIEW_UA));
        String ua = WEBVIEW_UA + "Chrome/134.0 EdgA/132.0";
        UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(metadata(), ua, WEBVIEW_UA);
        assertEquals(brand("Chromium", "121", "121.0.1"), result.getBrandVersionList().get(0));
    }

    @Test
    public void explicitEngineInExtensionOverridesStockEngine() {
        String ua = WEBVIEW_UA + " Chrome/134.0 EdgA/132.0";
        UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(metadata(), ua, WEBVIEW_UA);
        assertEquals(brand("Chromium", "134", "134.0"), result.getBrandVersionList().get(0));
        assertEquals(brand("Microsoft Edge", "132", "132.0"), result.getBrandVersionList().get(2));
    }

    @Test
    public void extendingDefaultWithEdgeOverridesFullVersionAndPreservesDeviceDetails() {
        UserAgentMetadata current = metadata();
        String defaultUserAgent = "Chrome/121.0.1";
        UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(
            current,
            defaultUserAgent + " EdgA/132.1",
            defaultUserAgent
        );
        assertEquals("132.1", result.getFullVersion());
        assertEquals(
            new UserAgentMetadata.Builder(current).setBrandVersionList(result.getBrandVersionList()).setFullVersion("132.1").build(),
            result
        );
    }

    @Test
    public void extendingDefaultPreservesDeviceDetails() {
        UserAgentMetadata current = metadata();
        UserAgentMetadata result = UserAgentClientHintsSupport.buildAlignedUserAgentMetadata(
            current,
            "App/1 Chrome/121.0.1 More/2",
            "Chrome/121.0.1"
        );
        assertEquals(new UserAgentMetadata.Builder(current).setBrandVersionList(result.getBrandVersionList()).build(), result);
        assertEquals("Google Chrome", result.getBrandVersionList().get(2).getBrand());
    }
}
