package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SecureWindowLaunchSupportTest {

    private static final Uri AUTH_URI = Uri.parse("https://example.com/authorize");

    @Test
    public void usesCustomTabsWhenAvailable() {
        List<Intent> fallbacks = new ArrayList<>();
        int[] customTabsCalls = { 0 };

        boolean launched = SecureWindowLaunchSupport.launch(() -> customTabsCalls[0]++, fallbacks::add, AUTH_URI);

        assertTrue(launched);
        assertEquals(1, customTabsCalls[0]);
        assertTrue(fallbacks.isEmpty());
    }

    @Test
    public void fallsBackToRegularBrowserWhenCustomTabsActivityIsMissing() {
        List<Intent> fallbacks = new ArrayList<>();

        boolean launched = SecureWindowLaunchSupport.launch(
            () -> {
                throw new ActivityNotFoundException("no custom tabs");
            },
            fallbacks::add,
            AUTH_URI
        );

        assertTrue(launched);
        assertEquals(1, fallbacks.size());
        Intent fallback = fallbacks.get(0);
        assertEquals(Intent.ACTION_VIEW, fallback.getAction());
        assertEquals(AUTH_URI, fallback.getData());
        assertTrue(fallback.hasCategory(Intent.CATEGORY_BROWSABLE));
        assertNull(fallback.getPackage());
    }

    @Test
    public void reportsFailureInsteadOfThrowingWhenNoBrowserExists() {
        boolean launched = SecureWindowLaunchSupport.launch(
            () -> {
                throw new ActivityNotFoundException("no custom tabs");
            },
            (intent) -> {
                throw new ActivityNotFoundException("no browser");
            },
            AUTH_URI
        );

        assertFalse(launched);
    }

    @Test
    public void skipsPlainFallbackWhenNotAllowed() {
        List<Intent> fallbacks = new ArrayList<>();

        boolean launched = SecureWindowLaunchSupport.launch(
            () -> {
                throw new ActivityNotFoundException("no custom tabs");
            },
            fallbacks::add,
            AUTH_URI,
            false
        );

        assertFalse(launched);
        assertTrue(fallbacks.isEmpty());
    }

    @Test
    public void selectEphemeralProviderPrefersDefaultWhenItSupportsEphemeral() {
        List<String> providers = Arrays.asList("a", "b");
        assertEquals("b", SecureWindowLaunchSupport.selectEphemeralProvider(providers, "b", (pkg) -> true));
    }

    @Test
    public void selectEphemeralProviderSkipsProvidersWithoutEphemeralSupport() {
        List<String> providers = Arrays.asList("a", "b", "c");
        assertEquals("c", SecureWindowLaunchSupport.selectEphemeralProvider(providers, "a", "c"::equals));
    }

    @Test
    public void selectEphemeralProviderReturnsNullWhenNoneSupportsEphemeral() {
        assertNull(SecureWindowLaunchSupport.selectEphemeralProvider(Arrays.asList("a"), "a", (pkg) -> false));
        assertNull(SecureWindowLaunchSupport.selectEphemeralProvider(new ArrayList<>(), null, (pkg) -> true));
    }
}
