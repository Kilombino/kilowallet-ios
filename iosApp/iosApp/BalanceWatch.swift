import Foundation
import BackgroundTasks
import UserNotifications
import KilowalletApp

/// Balance alerts and Settings → Notifications with the app closed (Android's WatchService, as far
/// as iOS allows): a BGAppRefreshTask that iOS runs when it decides (no fixed interval, often every
/// 15–30 minutes or more, about 30 s each) asks the shared Kotlin code (BalanceWatch.kt,
/// ChainAlerts.kt) what changed and shows each change as a local notification.
enum BalanceWatch {
    static let taskId = "com.kilombino.kilowallet.watch"

    /// Registered once at launch (iOSApp.init).
    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: taskId, using: nil) { task in
            guard let task = task as? BGAppRefreshTask else { return }
            schedule()
            var finished = false
            task.expirationHandler = { if !finished { finished = true; task.setTaskCompleted(success: false) } }
            WatchBackgroundKt.balanceWatchInBackground(bridge: Bridge.shared) { ok in
                DispatchQueue.main.async {
                    if !finished { finished = true; task.setTaskCompleted(success: ok.boolValue) }
                }
            }
        }
    }

    /// "Tell me when the balance changes", or any alert of Settings → Notifications (ChainAlerts.KEY_ON).
    static var enabled: Bool {
        let d = UserDefaults.standard
        return d.string(forKey: "kw.watch.notify") == "1" || d.string(forKey: "kw.alerts.on") == "1"
    }

    /// The next run, at the earliest in 15 minutes (iOS picks the time).
    static func schedule() {
        guard enabled else { return }
        let req = BGAppRefreshTaskRequest(identifier: taskId)
        req.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(req)
    }

    static func setOn(_ on: Bool) {
        if on {
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
            schedule()
        } else if !enabled {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: taskId)
        }
    }

    /// The first alert turned on asks permission to notify; the background refresh stays asked for
    /// while the balance alerts or any of them are on.
    static func setAlertsOn(_ on: Bool) { setOn(on) }

    /// One alert of Settings → Notifications. The same [id] replaces the notification shown before
    /// (one for every block); quiet ones make no sound. Permission is asked first if it wasn't yet.
    static func alert(id: String, title: String, body: String, sound: Bool) {
        let center = UNUserNotificationCenter.current()
        center.requestAuthorization(options: [.alert, .sound]) { granted, _ in
            guard granted else { return }
            let content = UNMutableNotificationContent()
            content.title = title
            content.body = body
            content.sound = sound ? UNNotificationSound.default : nil
            content.threadIdentifier = "kw-alerts"
            center.removeDeliveredNotifications(withIdentifiers: [id])
            center.add(UNNotificationRequest(identifier: id, content: content, trigger: nil))
        }
    }

    static func notify(title: String, body: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
    }
}
