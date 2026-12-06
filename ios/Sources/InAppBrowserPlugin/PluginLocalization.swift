import Foundation

/// Strings the plugin's native UI speaks or shows.
///
/// Translations ship with the plugin in `InAppBrowserLocalizable.strings` (a dedicated table, so the
/// files never collide with the host app's `Localizable.strings` when CocoaPods copies resources
/// into the main bundle). A host app can override any label with a namespaced key in its own
/// `Localizable.strings`, e.g. `"InAppBrowser.Share" = "...";`, so the app's unrelated strings
/// (a generic "Share" or "Close") never leak into the browser's labels.
enum PluginLocalization {
    static let tableName = "InAppBrowserLocalizable"
    static let appOverridePrefix = "InAppBrowser."

    /// Keys an app could already localize under their plain name before the plugin shipped
    /// translations (the fullscreen exit button). They stay honored for compatibility.
    static let legacyAppOverrideKeys: Set<String> = ["Exit fullscreen", "Restores the browser controls"]

    /// Returned for missing entries; it can never be a real translation, so an app value that
    /// happens to equal its key still counts as an override.
    private static let missingSentinel = "\u{0}InAppBrowserMissingLocalization\u{0}"

    static var bundle: Bundle {
        #if SWIFT_PACKAGE
        return Bundle.module
        #else
        return Bundle(for: BundleToken.self)
        #endif
    }

    static func string(_ key: String, bundle: Bundle = PluginLocalization.bundle, appBundle: Bundle = .main) -> String {
        if let appOverride = appValue(for: appOverridePrefix + key, in: appBundle) {
            return appOverride
        }
        if legacyAppOverrideKeys.contains(key), let appOverride = appValue(for: key, in: appBundle) {
            return appOverride
        }
        return bundle.localizedString(forKey: key, value: key, table: tableName)
    }

    private static func appValue(for key: String, in appBundle: Bundle) -> String? {
        let value = appBundle.localizedString(forKey: key, value: missingSentinel, table: nil)
        return value == missingSentinel ? nil : value
    }

    private final class BundleToken {}
}
