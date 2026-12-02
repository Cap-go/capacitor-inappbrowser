package ee.forgr.capacitor_inappbrowser;

/**
 * Version holder named and placed so capacitor-plugin-standard-version can bump it.
 * That tool writes android/.../${iosSwiftBasename}.java, and the iOS source is
 * InAppBrowserPlugin.swift.
 *
 * This is not a Capacitor plugin. Keep it package-private. Do not add
 * {@code @CapacitorPlugin} or extend CapgoInAppBrowserPlugin; that public alias
 * was removed in v9.
 */
final class InAppBrowserPlugin {

    // Keep this exact field shape so capacitor-plugin-standard-version can bump it.
    private final String pluginVersion = "9.0.1";

    private InAppBrowserPlugin() {}

    static String currentVersion() {
        return new InAppBrowserPlugin().pluginVersion;
    }
}
