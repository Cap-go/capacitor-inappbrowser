package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BlockedHostSupportTest {

    @Test
    public void shouldTrackUrlChangeEventSkipsIntentUrls() {
        assertFalse(BlockedHostSupport.shouldTrackUrlChangeEvent("intent://pay#Intent;scheme=https;end"));
        assertFalse(BlockedHostSupport.shouldTrackUrlChangeEvent("INTENT:foo"));
        assertTrue(BlockedHostSupport.shouldTrackUrlChangeEvent("https://example.com/"));
    }

    @Test
    public void shouldBlockHostUsesRootLocaleUnderTurkishDefault() {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            assertTrue(BlockedHostSupport.shouldBlockHost("https://EXAMPLE.com/page", Collections.singletonList("example.com")));
            assertTrue(BlockedHostSupport.matchesBlockPattern("file", "FILE".toLowerCase(Locale.ROOT)));
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    public void wildcardBlockedHostMatchesSubdomains() {
        assertTrue(BlockedHostSupport.shouldBlockHost("https://cdn.blocked.example/path", Collections.singletonList("*.blocked.example")));
        assertFalse(BlockedHostSupport.shouldBlockHost("https://allowed.example/", Collections.singletonList("*.blocked.example")));
    }
}
