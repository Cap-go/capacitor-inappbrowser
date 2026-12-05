import UIKit

/// Support for the iOS 27.1 vertical bar (iPhone Duo and other devices with a side status bar).
///
/// When the system uses a vertical bar it moves the status bar to one side and floats the
/// navigation bar items there in glass buttons over the page. Two things the plugin did for the
/// classic horizontal toolbar then go wrong:
/// - the toolbar tint, chosen to contrast with `toolbarColor`, is drawn on glass over the page
///   instead (a white close button on light glass is invisible);
/// - the web view ignored the side safe-area inset, so the page ran under the floating buttons
///   and the camera cutout.
enum VerticalBarSupport {
    /// Whether the system places a vertical bar for these traits.
    static func isActive(in traits: UITraitCollection) -> Bool {
        // `verticalBarEdge` first ships in the iOS 27.1 SDK (UIKit 9127.0.85); older Xcode
        // versions build without it, and their devices never show a vertical bar.
        #if canImport(UIKit, _version: 9127.0.85)
        if #available(iOS 27.1, *) {
            return traits.verticalBarEdge != .unspecified
        }
        #endif
        return false
    }

    /// Tint for a navigation bar item. In the vertical bar the item sits on glass over the page,
    /// so it uses the adaptive label color instead of the toolbar tint.
    static func barItemTint(configured: UIColor?, verticalBarActive: Bool) -> UIColor? {
        verticalBarActive ? .label : configured
    }
}

extension WKWebViewController {
    /// In the vertical bar the items float on glass over the page, where the toolbar tint
    /// (picked to contrast with `toolbarColor`) can be invisible. Use the adaptive label color.
    func applyVerticalBarItemTint() {
        guard VerticalBarSupport.isActive(in: traitCollection) else {
            return
        }
        let items = (navigationItem.leftBarButtonItems ?? []) + (navigationItem.rightBarButtonItems ?? [])
        for item in items {
            item.tintColor = VerticalBarSupport.barItemTint(configured: item.tintColor, verticalBarActive: true)
        }
    }
}
