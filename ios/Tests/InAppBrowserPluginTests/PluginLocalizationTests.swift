import XCTest
@testable import InappbrowserPlugin

final class PluginLocalizationTests: XCTestCase {
    private let keys = ["Back", "Forward", "Reload", "Stop", "Share", "Close", "Exit fullscreen", "Restores the browser controls"]
    private let languages = ["fr", "de", "es", "it", "pt-BR", "nl", "ja", "ko", "zh-Hans", "zh-Hant"]

    private func localizedBundle(_ language: String) throws -> Bundle {
        let path = try XCTUnwrap(PluginLocalization.bundle.path(forResource: language, ofType: "lproj"), "missing \(language).lproj")
        return try XCTUnwrap(Bundle(path: path))
    }

    func testShippedLanguagesTranslateEveryKey() throws {
        for language in languages {
            let bundle = try localizedBundle(language)
            for key in keys {
                let value = PluginLocalization.string(key, bundle: bundle, appBundle: bundle)
                XCTAssertFalse(value.isEmpty, "\(language): \(key)")
                if key != "Stop" || language != "nl" {
                    XCTAssertNotEqual(value, key, "\(language) is missing a translation for \(key)")
                }
            }
        }
        XCTAssertEqual(PluginLocalization.string("Close", bundle: try localizedBundle("fr"), appBundle: try localizedBundle("fr")), "Fermer")
    }

    func testEnglishIsTheFallback() throws {
        let english = try localizedBundle("en")
        for key in keys {
            XCTAssertEqual(PluginLocalization.string(key, bundle: english, appBundle: english), key)
        }
        XCTAssertEqual(PluginLocalization.string("Not a key", bundle: english, appBundle: english), "Not a key")
    }

    private func appBundle(_ strings: String) throws -> Bundle {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("iab-l10n-\(UUID().uuidString).bundle")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        try strings.write(to: directory.appendingPathComponent("Localizable.strings"), atomically: true, encoding: .utf8)
        return try XCTUnwrap(Bundle(path: directory.path))
    }

    func testNamespacedHostKeyOverridesThePluginTable() throws {
        let app = try appBundle("\"InAppBrowser.Close\" = \"Dismiss\";\n")
        let french = try localizedBundle("fr")
        XCTAssertEqual(PluginLocalization.string("Close", bundle: french, appBundle: app), "Dismiss")
        XCTAssertEqual(PluginLocalization.string("Back", bundle: french, appBundle: app), "Retour")
    }

    func testUnrelatedHostStringsDoNotLeakIntoLabels() throws {
        let app = try appBundle("\"Share\" = \"Action\";\n\"Close\" = \"Clôture\";\n")
        let french = try localizedBundle("fr")
        XCTAssertEqual(PluginLocalization.string("Share", bundle: french, appBundle: app), "Partager")
        XCTAssertEqual(PluginLocalization.string("Close", bundle: french, appBundle: app), "Fermer")
    }

    func testHostOverrideEqualToTheKeyIsPreserved() throws {
        let app = try appBundle("\"InAppBrowser.Close\" = \"InAppBrowser.Close\";\n\"Exit fullscreen\" = \"Exit fullscreen\";\n")
        let french = try localizedBundle("fr")
        XCTAssertEqual(PluginLocalization.string("Close", bundle: french, appBundle: app), "InAppBrowser.Close")
        XCTAssertEqual(PluginLocalization.string("Exit fullscreen", bundle: french, appBundle: app), "Exit fullscreen")
    }

    func testLegacyPlainFullscreenKeysStillOverride() throws {
        let app = try appBundle("\"Exit fullscreen\" = \"Sortir\";\n")
        XCTAssertEqual(PluginLocalization.string("Exit fullscreen", bundle: try localizedBundle("fr"), appBundle: app), "Sortir")
    }
}
