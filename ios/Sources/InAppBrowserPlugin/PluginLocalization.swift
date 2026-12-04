import Foundation

/// Strings the plugin's native UI speaks or shows.
///
/// Translations ship with the plugin in `InAppBrowserLocalizable.strings` (a dedicated table, so the
/// files never collide with the host app's `Localizable.strings` when CocoaPods copies resources
/// into the main bundle). A host app can still override any key in its own `Localizable.strings`.
enum PluginLocalization {
    static let tableName = "InAppBrowserLocalizable"

    static var bundle: Bundle {
        #if SWIFT_PACKAGE
        return Bundle.module
        #else
        return Bundle(for: BundleToken.self)
        #endif
    }

    static func string(_ key: String, bundle: Bundle = PluginLocalization.bundle, appBundle: Bundle = .main) -> String {
        let appOverride = appBundle.localizedString(forKey: key, value: nil, table: nil)
        if appOverride != key {
            return appOverride
        }
        return bundle.localizedString(forKey: key, value: key, table: tableName)
    }

    private final class BundleToken {}
}
