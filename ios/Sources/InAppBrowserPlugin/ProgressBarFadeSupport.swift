import UIKit

/// Timing for the page-load progress bar.
enum ProgressBarFadeSupport {
    /// Short hold at 100% so the completed bar registers before it fades.
    static let fadeOutDelay: TimeInterval = 0.2
    /// Exit fade; ease-out keeps it quick to start and soft at the end.
    static let fadeOutDuration: TimeInterval = 0.25

    /// Full-width frame for the progress bar, directly under the navigation bar.
    static func frame(below navigationBarBounds: CGRect, height: CGFloat) -> CGRect {
        CGRect(x: 0, y: navigationBarBounds.height, width: navigationBarBounds.width, height: height)
    }

    /// True when a new load starts while the bar is hidden or fading out.
    static func shouldRestart(estimatedProgress: Float, currentAlpha: CGFloat) -> Bool {
        estimatedProgress < 1 && currentAlpha < 1
    }
}
