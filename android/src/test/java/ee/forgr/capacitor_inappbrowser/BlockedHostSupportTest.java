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
    public void matchesBlockedHostCaseIndependentlyOfDefaultLocale() {
        Locale turkish = Locale.forLanguageTag("tr-TR");
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(turkish);
            assertTrue(
                BlockedHostSupport.shouldBlockHost("https://INTERNAL.example.com/page", Collections.singletonList("internal.example.com"))
            );
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void skipsWhenHostNotListed() {
        assertFalse(BlockedHostSupport.shouldBlockHost("https://allowed.example.com/", Collections.singletonList("blocked.example.com")));
    }

    @Test
    public void blocksUnicodeSubdomainUnderAsciiWildcardRule() {
        assertTrue(
            BlockedHostSupport.shouldBlockHost("https://sub\u00FC.blocked.com/download", Collections.singletonList("*.blocked.com"))
        );
    }

    @Test
    public void doesNotBlockUnrelatedUnicodeHost() {
        assertFalse(
            BlockedHostSupport.shouldBlockHost(
                "https://\uFF45\uFF58\uFF41\uFF4D\uFF50\uFF4C\uFF45.com/",
                Collections.singletonList("example.com")
            )
        );
        assertFalse(BlockedHostSupport.isAsciiHostname("\uFF45\uFF58\uFF41\uFF4D\uFF50\uFF4C\uFF45.com"));
    }
}
