import UIKit
import Capacitor

class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        // Low memory Maestro flow, simulator side. The runner posts the Darwin notification below with
        // `xcrun simctl spawn <udid> notifyutil -p app.capgo.inappbrowser.test.memory-warning`. In Debug builds the app then
        // asks UIKit to deliver a memory warning, the same call the Simulator's "Simulate Memory Warning" menu item makes,
        // and logs the line the runner waits for before it tells the test server that the trigger arrived.
        // The plain `notifyutil -p com.apple.system.lowmemory` notification is not enough: UIKit does not turn it into a
        // memory warning for the app.
        NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: .main
        ) { _ in
            NSLog("IABTEST memory warning received")
        }
        #if DEBUG
        CFNotificationCenterAddObserver(
            CFNotificationCenterGetDarwinNotifyCenter(),
            nil,
            { _, _, _, _, _ in
                DispatchQueue.main.async {
                    let selector = NSSelectorFromString("_performMemoryWarning")
                    if UIApplication.shared.responds(to: selector) {
                        UIApplication.shared.perform(selector)
                    } else {
                        NSLog("IABTEST memory warning selector unavailable")
                    }
                }
            },
            "app.capgo.inappbrowser.test.memory-warning" as CFString,
            nil,
            .deliverImmediately
        )
        #endif
        return true
    }

    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        let configuration = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        configuration.delegateClass = SceneDelegate.self
        return configuration
    }

    func application(
        _ application: UIApplication,
        supportedInterfaceOrientationsFor window: UIWindow?
    ) -> UIInterfaceOrientationMask {
        ApplicationDelegateProxy.shared.application(application, supportedInterfaceOrientationsFor: window)
    }
}
