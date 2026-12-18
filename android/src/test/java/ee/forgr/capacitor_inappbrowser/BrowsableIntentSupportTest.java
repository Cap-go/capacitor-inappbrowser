package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BrowsableIntentSupportTest {

    @Test
    public void parseIntentForLaunch_whenRestricted_stripsExplicitComponent() throws Exception {
        String url = "intent:#Intent;component=com.example.host/com.example.host.NonExportedActivity;action=android.intent.action.VIEW;end";
        Intent intent = BrowsableIntentSupport.parseIntentForLaunch(url, true);

        assertNull(intent.getComponent());
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
    }

    @Test
    public void parseIntentForLaunch_whenNotRestricted_preservesLegacyIntentShape() throws Exception {
        String url = "intent:#Intent;component=com.example.host/com.example.host.NonExportedActivity;action=android.intent.action.VIEW;end";
        Intent restricted = BrowsableIntentSupport.parseIntentForLaunch(url, true);
        Intent legacy = BrowsableIntentSupport.parseIntentForLaunch(url, false);

        assertNotNull(legacy.getComponent());
        assertFalse(legacy.hasCategory(Intent.CATEGORY_BROWSABLE));
        assertEquals(restricted.getAction(), legacy.getAction());
    }

    @Test
    public void isIntentLaunchAllowed_whenNotRestricted_skipsBrowsableExportChecks() {
        String hostPackage = RuntimeEnvironment.getApplication().getPackageName();
        ResolveInfo nonExported = new ResolveInfo();
        nonExported.activityInfo = new ActivityInfo();
        nonExported.activityInfo.packageName = hostPackage;
        nonExported.activityInfo.exported = false;

        assertFalse(BrowsableIntentSupport.evaluateBrowsableLaunch(null, Collections.singletonList(nonExported), hostPackage, null));
        assertTrue(BrowsableIntentSupport.isIntentLaunchAllowed(null, new Intent(), hostPackage, false));
    }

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

    @Test
    public void rejectsNonHttpBrowserFallbackSchemes() {
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("javascript:alert(1)"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("file:///etc/passwd"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("data:text/html,hello"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("intent://scan/#Intent;end"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("content://com.example/files/doc"));
    }

    @Test
    public void rejectsHttpFallbackWithoutHost() {
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("https://"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("http:///path"));
    }

    @Test
    public void rejectsBrowserFallbackWithControlCharacters() {
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("https://blo\tcked.example/"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("https://blocked.example/\rpath"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("https://blocked.example/\npath"));
    }

    @Test
    public void acceptsHttpAndHttpsBrowserFallbackUrls() {
        assertEquals("https://play.google.com/store", BrowsableIntentSupport.normalizeHttpFallbackUrl("https://play.google.com/store"));
        assertEquals("http://example.com/path", BrowsableIntentSupport.normalizeHttpFallbackUrl("http://example.com/path"));

        Intent intent = new Intent();
        intent.putExtra(BrowsableIntentSupport.BROWSER_FALLBACK_URL_EXTRA, "HTTPS://Example.COM/page");
        assertEquals("HTTPS://Example.COM/page", BrowsableIntentSupport.getBrowserFallbackUrl(intent));
    }

    @Test
    public void refusesNonExportedHostBrowsableTarget() {
        String hostPackage = RuntimeEnvironment.getApplication().getPackageName();
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = hostPackage;
        resolveInfo.activityInfo.name = hostPackage + ".InternalBrowsableActivity";
        resolveInfo.activityInfo.exported = false;

        assertFalse(BrowsableIntentSupport.evaluateBrowsableLaunch(resolveInfo, Collections.emptyList(), hostPackage, hostPackage));
    }

    @Test
    public void allowsExportedResolvableTarget() {
        String hostPackage = RuntimeEnvironment.getApplication().getPackageName();
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = "com.partner.app";
        resolveInfo.activityInfo.name = "com.partner.app.ExportedActivity";
        resolveInfo.activityInfo.exported = true;

        assertTrue(BrowsableIntentSupport.evaluateBrowsableLaunch(resolveInfo, Collections.emptyList(), hostPackage, "com.partner.app"));
    }

    @Test
    public void allowsWhenResolveActivityReturnsNull() {
        String hostPackage = RuntimeEnvironment.getApplication().getPackageName();

        assertTrue(
            BrowsableIntentSupport.evaluateBrowsableLaunch(null, Collections.emptyList(), hostPackage, "com.external.unqueried.app")
        );
    }

    @Test
    public void refusesHostPackageQueryMatchWhenResolveIsNull() {
        String hostPackage = "com.example.host";
        ResolveInfo nonExported = new ResolveInfo();
        nonExported.activityInfo = new ActivityInfo();
        nonExported.activityInfo.packageName = hostPackage;
        nonExported.activityInfo.name = hostPackage + ".PrivateActivity";
        nonExported.activityInfo.exported = false;

        assertFalse(BrowsableIntentSupport.evaluateBrowsableLaunch(null, Arrays.asList(nonExported), hostPackage, hostPackage));
    }

    @Test
    public void refusesWhenResolverShownAndHostHasNonExportedMatch() {
        String hostPackage = "com.example.host";
        ResolveInfo resolver = new ResolveInfo();
        resolver.activityInfo = new ActivityInfo();
        resolver.activityInfo.packageName = "android";
        resolver.activityInfo.name = "com.android.internal.app.ResolverActivity";
        resolver.activityInfo.exported = true;

        ResolveInfo exportedHost = new ResolveInfo();
        exportedHost.activityInfo = new ActivityInfo();
        exportedHost.activityInfo.packageName = hostPackage;
        exportedHost.activityInfo.name = hostPackage + ".ExportedActivity";
        exportedHost.activityInfo.exported = true;

        ResolveInfo nonExportedHost = new ResolveInfo();
        nonExportedHost.activityInfo = new ActivityInfo();
        nonExportedHost.activityInfo.packageName = hostPackage;
        nonExportedHost.activityInfo.name = hostPackage + ".PrivateActivity";
        nonExportedHost.activityInfo.exported = false;

        assertFalse(
            BrowsableIntentSupport.evaluateBrowsableLaunch(resolver, Arrays.asList(exportedHost, nonExportedHost), hostPackage, null)
        );
        assertTrue(BrowsableIntentSupport.isResolverActivity(resolver));
    }

    @Test
    public void allowsWhenResolverShownAndOnlyExportedHostMatchesExist() {
        String hostPackage = "com.example.host";
        ResolveInfo resolver = new ResolveInfo();
        resolver.activityInfo = new ActivityInfo();
        resolver.activityInfo.packageName = "android";
        resolver.activityInfo.name = "com.android.internal.app.ResolverActivity";
        resolver.activityInfo.exported = true;

        ResolveInfo exportedHost = new ResolveInfo();
        exportedHost.activityInfo = new ActivityInfo();
        exportedHost.activityInfo.packageName = hostPackage;
        exportedHost.activityInfo.name = hostPackage + ".ExportedActivity";
        exportedHost.activityInfo.exported = true;

        assertTrue(BrowsableIntentSupport.evaluateBrowsableLaunch(resolver, Collections.singletonList(exportedHost), hostPackage, null));
        assertTrue(BrowsableIntentSupport.evaluateBrowsableLaunch(resolver, Collections.emptyList(), hostPackage, "com.external.app"));
    }

    @Test
    public void rejectsFullwidthHostInBrowserFallbackUrl() {
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("https://\uFF45\uFF58\uFF41\uFF4D\uFF50\uFF4C\uFF45.com/path"));
    }

    @Test
    public void rejectsUnicodeSubdomainFallbackEvenWhenAsciiSuffixWouldMatchBlockList() {
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("https://sub\u00FC.blocked.com/path"));
    }
}
