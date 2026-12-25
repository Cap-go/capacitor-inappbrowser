package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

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
            UserAgentClientHintsSupport.clientHintBrandForUserAgent(
                "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0"
            )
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
        assertNull(UserAgentClientHintsSupport.clientHintBrandMajorVersionForUserAgent(
            "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
        ));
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
        assertEquals(
            true,
            UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", ua, "Google Chrome")
        );
    }

    @Test
    public void prefersChromeTokenOverChromiumForEngineVersion() {
        String ua =
            "Mozilla/5.0 Chromium/131.0.6778.73 AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36";
        assertEquals("131.0.6778.73", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals("143.0.0.0", UserAgentClientHintsSupport.chromiumEngineFullVersionFromUserAgent(ua));
        assertEquals("143", UserAgentClientHintsSupport.chromiumEngineMajorVersionFromUserAgent(ua));
    }

    @Test
    public void parsesChromeMajorVersionFromUserAgent() {
        String ua =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
        assertEquals("131", UserAgentClientHintsSupport.clientHintBrandMajorVersionForUserAgent(ua));
        assertEquals("131.0.0.0", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
    }

    @Test
    public void parsesEdgeProductAndChromiumEngineVersionsSeparately() {
        String ua =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 EdgA/132.0.2957.100";
        assertEquals("132.0.2957.100", UserAgentClientHintsSupport.clientHintBrandFullVersionForUserAgent(ua));
        assertEquals("131.0.0.0", UserAgentClientHintsSupport.chromiumEngineFullVersionFromUserAgent(ua));
        assertEquals(
            true,
            UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", ua, "Microsoft Edge")
        );
    }

    @Test
    public void alignsChromiumEntryWhenUaContainsChrome() {
        String ua =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
        assertEquals(true, UserAgentClientHintsSupport.shouldAlignChromiumEngineVersions(ua));
        assertEquals(
            true,
            UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", ua, "Google Chrome")
        );
        assertEquals(
            false,
            UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Chromium", "Mozilla/5.0 Firefox/133.0", "Firefox")
        );
        assertEquals(
            true,
            UserAgentClientHintsSupport.isClientHintBrandVersionTarget("Android WebView", ua, "Google Chrome")
        );
    }

    @Test
    public void leavesUnknownUserAgentsUnmapped() {
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent("MyApp/1.0 (Capacitor)"));
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent(null));
        assertNull(UserAgentClientHintsSupport.clientHintBrandForUserAgent(""));
    }
}