package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import java.net.URISyntaxException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BrowsableIntentSupportTest {

    @Test
    public void stripsExplicitComponent() throws Exception {
        String url = "intent:#Intent;component=com.example.host/com.example.host.NonExportedActivity;action=android.intent.action.VIEW;end";
        Intent intent = BrowsableIntentSupport.parseBrowsableIntent(url);

        assertNull(intent.getComponent());
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
    }

    @Test
    public void stripsSelector() throws Exception {
        String url =
            "intent:#Intent;action=android.intent.action.VIEW;SEL;component=com.example.other/com.example.other.TargetActivity;end;end";
        Intent intent = BrowsableIntentSupport.parseBrowsableIntent(url);

        assertNull(intent.getSelector());
        assertNull(intent.getComponent());
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
    }

    @Test
    public void preservesActionDataPackageAndExtras() throws Exception {
        String url =
            "intent://scan/#Intent;scheme=zxing;package=com.google.zxing.client.android;S.browser_fallback_url=https%3A%2F%2Fplay.google.com%2Fstore;end";
        Intent intent = BrowsableIntentSupport.parseBrowsableIntent(url);

        assertEquals(Intent.ACTION_VIEW, intent.getAction());
        assertEquals(Uri.parse("zxing://scan/"), intent.getData());
        assertEquals("com.google.zxing.client.android", intent.getPackage());
        assertEquals("https://play.google.com/store", BrowsableIntentSupport.getBrowserFallbackUrl(intent));
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
    }

    @Test
    public void sanitizeAddsBrowsableCategoryWithoutRemovingExistingFields() throws Exception {
        Intent intent = Intent.parseUri("intent:#Intent;action=android.intent.action.SEND;type=text/plain;end", Intent.URI_INTENT_SCHEME);
        intent.setComponent(new ComponentName("com.example.app", "com.example.app.PrivateReceiver"));

        BrowsableIntentSupport.sanitizeBrowsableIntent(intent);

        assertNull(intent.getComponent());
        assertNull(intent.getSelector());
        assertEquals(Intent.ACTION_SEND, intent.getAction());
        assertEquals("text/plain", intent.getType());
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
    }

    @Test
    public void propagatesUriSyntaxExceptionFromParseUri() throws Exception {
        String malformed = "intent:%";
        try {
            Intent.parseUri(malformed, Intent.URI_INTENT_SCHEME);
        } catch (URISyntaxException expected) {
            try {
                BrowsableIntentSupport.parseBrowsableIntent(malformed);
                throw new AssertionError("Expected URISyntaxException from parseBrowsableIntent");
            } catch (URISyntaxException wrapper) {
                return;
            }
        }
        Intent intent = BrowsableIntentSupport.parseBrowsableIntent(malformed);
        assertNotNull(intent);
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
    }

    @Test
    public void getBrowserFallbackUrlReturnsNullWhenMissing() throws Exception {
        Intent intent = BrowsableIntentSupport.parseBrowsableIntent("intent:#Intent;action=android.intent.action.VIEW;scheme=https;end");
        assertNotNull(intent);
        assertNull(BrowsableIntentSupport.getBrowserFallbackUrl(intent));
    }
}
