package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BrowsableIntentSupportTest {

    @Test
    public void legacyIntentParseKeepsComponentWhenNotUsingBrowsableParser() throws Exception {
        String url = "intent:#Intent;component=com.example.host/com.example.host.Activity;action=android.intent.action.VIEW;end";
        Intent legacy = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
        Intent restricted = BrowsableIntentSupport.parseBrowsableIntent(url);

        assertNotNull(legacy.getComponent());
        assertFalse(legacy.hasCategory(Intent.CATEGORY_BROWSABLE));
        assertNull(restricted.getComponent());
        assertTrue(restricted.hasCategory(Intent.CATEGORY_BROWSABLE));
    }

    @Test
    public void refusesResolverWhenHostPackageHasNonExportedMatch() {
        String hostPackage = "com.example.host";
        ResolveInfo resolver = new ResolveInfo();
        resolver.activityInfo = new ActivityInfo();
        resolver.activityInfo.packageName = "android";
        resolver.activityInfo.name = "com.android.internal.app.ResolverActivity";

        ResolveInfo nonExportedHost = new ResolveInfo();
        nonExportedHost.activityInfo = new ActivityInfo();
        nonExportedHost.activityInfo.packageName = hostPackage;
        nonExportedHost.activityInfo.exported = false;

        assertFalse(BrowsableIntentSupport.evaluateBrowsableLaunch(resolver, Arrays.asList(nonExportedHost), hostPackage, null));
    }

    @Test
    public void allowsResolverWhenOnlyExportedHostMatchesExist() {
        String hostPackage = "com.example.host";
        ResolveInfo resolver = new ResolveInfo();
        resolver.activityInfo = new ActivityInfo();
        resolver.activityInfo.packageName = "android";
        resolver.activityInfo.name = "com.android.internal.app.ResolverActivity";

        ResolveInfo exportedHost = new ResolveInfo();
        exportedHost.activityInfo = new ActivityInfo();
        exportedHost.activityInfo.packageName = hostPackage;
        exportedHost.activityInfo.exported = true;

        assertTrue(BrowsableIntentSupport.evaluateBrowsableLaunch(resolver, Collections.singletonList(exportedHost), hostPackage, null));
    }

    @Test
    public void acceptsHttpsBrowserFallbackOnly() {
        assertNotNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("https://play.google.com/store"));
        assertNull(BrowsableIntentSupport.normalizeHttpFallbackUrl("javascript:alert(1)"));
    }
}
