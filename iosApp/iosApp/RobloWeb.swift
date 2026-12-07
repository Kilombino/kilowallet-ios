import Foundation
import UIKit
import WebKit
import Network
import BackgroundTasks
import UserNotifications
import KilowalletApp

/// The ROBLO tab's page (the Roblosats client bundled in the app as "roblo", pinned in
/// roblo-client/CLIENT), as Android's `roblo/RobloWeb.kt`: a WKWebView with no persistent website
/// data, served only from the app's own files through the kwroblo:// scheme (with the client's
/// Content-Security-Policy: no remote origin at all). It can't load anything from the network
/// itself: the shared code's RobloBridge does every request through Kilowallet's Tor. The page
/// talks to it through one WKScriptMessageHandler ("kwroblo"); the answers come back with
/// evaluateJavaScript.
@available(iOS 17.0, *)
final class RobloPage: NSObject, IosRobloPage, WKNavigationDelegate, WKUIDelegate {
    static let scheme = "kwroblo"
    static let start = URL(string: "kwroblo://app/index.html")!
    /// Console lines and page errors to "Recent logs" (and the CI log).
    private static let logShim = "(function(){var p=window.webkit&&window.webkit.messageHandlers&&window.webkit.messageHandlers.kwlog;if(!p)return;" +
        "['log','info','warn','error'].forEach(function(k){var o=console[k];console[k]=function(){try{p.postMessage(k+': '+Array.prototype.map.call(arguments,function(a){try{return typeof a==='string'?a:JSON.stringify(a);}catch(e){return String(a);}}).join(' ').slice(0,2000));}catch(e){}return o.apply(console,arguments);};});" +
        "window.addEventListener('error',function(e){try{p.postMessage('error: '+e.message+' @'+(e.filename||'')+':'+(e.lineno||0));}catch(x){}});})();"
    private let web: WKWebView
    private let box: IosRobloListenerBox

    init(root: URL, script: String, userAgent: String, csp: String, listener: IosRobloListener) {
        box = IosRobloListenerBox(listener)
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.allowsInlineMediaPlayback = true
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        config.setURLSchemeHandler(RobloScheme(root: root.standardizedFileURL, csp: csp), forURLScheme: RobloPage.scheme)
        let ucc = WKUserContentController()
        ucc.addUserScript(WKUserScript(source: RobloPage.logShim, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        // The bridge (window.AndroidAppRobosats) before the client's own scripts.
        ucc.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        let proxy = RobloMessages(box)
        ucc.add(proxy, name: "kwroblo")
        ucc.add(proxy, name: "kwlog")
        config.userContentController = ucc
        web = WKWebView(frame: .zero, configuration: config)
        super.init()
        web.customUserAgent = userAgent
        web.navigationDelegate = self
        web.uiDelegate = self
        web.isOpaque = false
        web.backgroundColor = .black
        #if DEBUG
        web.isInspectable = true
        #endif
        web.load(URLRequest(url: RobloPage.start))
    }

    // MARK: IosRobloPage

    func view() -> UIView { web }

    func evaluate(js: String) {
        DispatchQueue.main.async { [weak self] in self?.web.evaluateJavaScript(js, completionHandler: nil) }
    }

    func evaluateAsync(body: String, done: @escaping (String) -> Void) {
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { done("ERR:no page"); return }
            self.web.callAsyncJavaScript(body, arguments: [:], in: nil, in: .page) { result in
                switch result {
                case .success(let v):
                    if let s = v as? String { done(s) }
                    else if let v = v, JSONSerialization.isValidJSONObject(v), let d = try? JSONSerialization.data(withJSONObject: v), let s = String(data: d, encoding: .utf8) { done(s) }
                    else { done(v.map { "\($0)" } ?? "") }
                case .failure(let e): done("ERR:" + e.localizedDescription)
                }
            }
        }
    }

    func reload() {
        DispatchQueue.main.async { [weak self] in
            self?.web.load(URLRequest(url: RobloPage.start))
        }
    }

    func close() {
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.web.stopLoading()
            self.web.configuration.userContentController.removeAllScriptMessageHandlers()
            self.web.removeFromSuperview()
            self.box.listener = nil
        }
    }

    // MARK: navigation: only the client itself; links out go to the shared code (it asks first)

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = navigationAction.request.url else { decisionHandler(.cancel); return }
        if url.scheme == RobloPage.scheme || url.absoluteString == "about:blank" || url.scheme == "blob" || url.scheme == "data" {
            decisionHandler(.allow); return
        }
        decisionHandler(.cancel)
        if navigationAction.navigationType == .linkActivated || navigationAction.targetFrame == nil {
            box.listener?.onExternal(url: url.absoluteString)
        }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        box.listener?.onLoaded()
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        box.listener?.onLog(line: "page ended by iOS (web content process)")
        box.listener?.onEnded()
    }

    /// window.open (the client's external links): never a new web view.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = navigationAction.request.url { box.listener?.onExternal(url: url.absoluteString) }
        return nil
    }

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.deny)
    }
}

/// The listener, held weakly by the message proxy (WKUserContentController keeps its handlers).
final class IosRobloListenerBox {
    var listener: IosRobloListener?
    init(_ l: IosRobloListener) { listener = l }
}

/// The page's messages: "kwroblo" to the bridge, "kwlog" to the logs.
final class RobloMessages: NSObject, WKScriptMessageHandler {
    private let strong: IosRobloListenerBox
    init(_ b: IosRobloListenerBox) { strong = b }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        // Only the client's own frame and origin.
        guard message.frameInfo.isMainFrame, message.frameInfo.securityOrigin.protocol == "kwroblo" else { return }
        guard let body = message.body as? String, body.utf8.count <= 4_000_000 else { return }
        if message.name == "kwlog" { strong.listener?.onLog(line: String(body.prefix(2000))); return }
        let l = strong.listener
        DispatchQueue.global(qos: .userInitiated).async { l?.onMessage(body: body) }
    }
}

/// kwroblo://app/<path>: the bundled client's files, nothing outside its folder.
final class RobloScheme: NSObject, WKURLSchemeHandler {
    private let root: URL
    private let csp: String
    init(root: URL, csp: String) { self.root = root; self.csp = csp }

    static func mime(_ ext: String) -> String {
        switch ext.lowercased() {
        case "html": return "text/html"
        case "js", "mjs": return "text/javascript"
        case "css": return "text/css"
        case "json", "map": return "application/json"
        case "wasm": return "application/wasm"
        case "svg": return "image/svg+xml"
        case "png": return "image/png"
        case "jpg", "jpeg": return "image/jpeg"
        case "webp": return "image/webp"
        case "gif": return "image/gif"
        case "ico": return "image/x-icon"
        case "woff": return "font/woff"
        case "woff2": return "font/woff2"
        case "ttf": return "font/ttf"
        case "mp3": return "audio/mpeg"
        case "wav": return "audio/wav"
        case "txt": return "text/plain"
        default: return "application/octet-stream"
        }
    }

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        guard let url = task.request.url, url.host == "app" else { fail(task, 404); return }
        var path = url.path
        if path.isEmpty || path == "/" { path = "/index.html" }
        let file = root.appendingPathComponent(String(path.dropFirst())).standardizedFileURL
        guard file.path.hasPrefix(root.path + "/"), let data = try? Data(contentsOf: file) else { fail(task, 404); return }
        let mime = RobloScheme.mime(file.pathExtension)
        var headers = ["Content-Type": mime.hasPrefix("text/") || mime == "application/json" ? "\(mime); charset=utf-8" : mime,
                       "Content-Length": String(data.count), "Cache-Control": "no-store",
                       "X-Content-Type-Options": "nosniff"]
        if mime == "text/html" { headers["Content-Security-Policy"] = csp }
        guard let resp = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: headers) else { fail(task, 500); return }
        task.didReceive(resp)
        task.didReceive(data)
        task.didFinish()
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {}

    private func fail(_ task: WKURLSchemeTask, _ code: Int) {
        if let url = task.request.url, let r = HTTPURLResponse(url: url, statusCode: code, httpVersion: "HTTP/1.1", headerFields: ["Content-Length": "0"]) {
            task.didReceive(r); task.didReceive(Data()); task.didFinish()
        } else {
            task.didFailWithError(URLError(.fileDoesNotExist))
        }
    }
}

/// One HTTP exchange for the bridge (RobloBridge.Transport.exchange): Network.framework, TLS when
/// asked, through Arti's SOCKS port on the robot's own circuit (username = isolation), the request
/// written and everything read until the server closes. Blocking; never on the main thread.
@available(iOS 17.0, *)
enum RobloExchange {
    static let maxBytes = 17_000_000

    static func run(host: String, port: Int32, tls: Bool, socksPort: Int32, isolation: String?, request: Data, timeoutMs: Int32) -> RobloRawResult {
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = 60
        let params: NWParameters
        if tls {
            let t = NWProtocolTLS.Options()
            sec_protocol_options_set_tls_server_name(t.securityProtocolOptions, host)
            sec_protocol_options_add_tls_application_protocol(t.securityProtocolOptions, "http/1.1")
            params = NWParameters(tls: t, tcp: tcp)
        } else {
            params = NWParameters(tls: nil, tcp: tcp)
        }
        if socksPort > 0 {
            let ctx = NWParameters.PrivacyContext(description: "Kilowallet ROBLO")
            ctx.proxyConfigurations = [TorProxy.configuration(port: socksPort, isolation: isolation)]
            params.setPrivacyContext(ctx)
        }
        guard let p = NWEndpoint.Port(rawValue: UInt16(truncatingIfNeeded: port)) else { return RobloRawResult(nil, "bad port") }
        let conn = NWConnection(host: NWEndpoint.Host(host), port: p, using: params)
        let queue = DispatchQueue(label: "com.kilombino.kilowallet.roblo-http")
        let done = DispatchSemaphore(value: 0)
        let lock = NSLock()
        var buffer = Data()
        var failure: String?
        var finished = false
        func finish(_ err: String?) {
            lock.lock(); defer { lock.unlock() }
            if finished { return }
            finished = true
            if let e = err, failure == nil { failure = e }
            done.signal()
        }
        func receive() {
            conn.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, complete, error in
                if let d = data, !d.isEmpty {
                    lock.lock(); buffer.append(d); let big = buffer.count > maxBytes; lock.unlock()
                    if big { finish("answer too large"); return }
                }
                if let e = error {
                    // A TLS server that closes without close_notify still sent the whole answer.
                    lock.lock(); let have = !buffer.isEmpty; lock.unlock()
                    finish(have ? nil : e.localizedDescription); return
                }
                if complete { finish(nil); return }
                receive()
            }
        }
        conn.stateUpdateHandler = { state in
            switch state {
            case .ready:
                conn.send(content: request, completion: .contentProcessed { e in
                    if let e = e { finish(e.localizedDescription) } else { receive() }
                })
            case .failed(let e): finish(e.localizedDescription)
            case .waiting(let e): finish(e.localizedDescription)
            case .cancelled: finish("cancelled")
            default: break
            }
        }
        conn.start(queue: queue)
        let limit = timeoutMs > 0 ? Int(timeoutMs) : 120_000
        if done.wait(timeout: .now() + .milliseconds(limit)) == .timedOut { finish("timed out") }
        conn.cancel()
        lock.lock(); defer { lock.unlock() }
        if let f = failure { return RobloRawResult(nil, f) }
        return RobloRawResult(buffer, nil)
    }
}

final class RobloRawResult: NSObject, IosRawResult {
    private let d: Data?
    private let e: String?
    init(_ d: Data?, _ e: String?) { self.d = d; self.e = e }
    func data() -> Data? { d }
    func error() -> String? { e }
}

/// Roblosats' notices and held payments with the app closed, as far as iOS allows (Android's
/// RobloWatch inside its watcher service): a BGAppRefreshTask (when iOS decides, about 30 s) looks
/// at the coordinators' relays for the robots' notices; while a payment is held in a Lightning
/// channel, a BGProcessingTask starts the node to follow it and a reminder asks to open the app.
/// Tapping a notice opens ROBLO on its order.
enum RobloNotices {
    static let noticesTask = "com.kilombino.kilowallet.roblo-notices"
    static let holdTask = "com.kilombino.kilowallet.roblo-hold"
    private static let remindId = "roblo-held"
    private static let tappedKey = "kw.roblo.tapped"
    private static let onKey = "kw.roblo.notices_on"
    private static let delegate = Delegate()

    /// Registered once at launch (iOSApp.init).
    static func register() {
        UNUserNotificationCenter.current().delegate = delegate
        BGTaskScheduler.shared.register(forTaskWithIdentifier: noticesTask, using: nil) { task in
            guard let task = task as? BGAppRefreshTask else { return }
            scheduleNotices()
            var finished = false
            task.expirationHandler = { if !finished { finished = true; task.setTaskCompleted(success: false) } }
            RobloBackgroundKt.robloNoticesInBackground(bridge: Bridge.shared) { ok in
                DispatchQueue.main.async { if !finished { finished = true; task.setTaskCompleted(success: ok.boolValue) } }
            }
        }
        BGTaskScheduler.shared.register(forTaskWithIdentifier: holdTask, using: nil) { task in
            guard let task = task as? BGProcessingTask else { return }
            var finished = false
            task.expirationHandler = { if !finished { finished = true; task.setTaskCompleted(success: false) } }
            RobloBackgroundKt.robloHoldInBackground(bridge: Bridge.shared, waitS: 240) { ok in
                DispatchQueue.main.async {
                    if !ok.boolValue { scheduleHold() }
                    if !finished { finished = true; task.setTaskCompleted(success: ok.boolValue) }
                }
            }
        }
    }

    static func setNotices(_ on: Bool) {
        UserDefaults.standard.set(on ? "1" : "0", forKey: onKey)
        if on {
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
            scheduleNotices()
        } else {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: noticesTask)
        }
    }

    static func scheduleNotices() {
        guard UserDefaults.standard.string(forKey: onKey) == "1" else { return }
        let req = BGAppRefreshTaskRequest(identifier: noticesTask)
        req.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(req)
    }

    static func scheduleHold() {
        let req = BGProcessingTaskRequest(identifier: holdTask)
        req.requiresNetworkConnectivity = true
        req.requiresExternalPower = false
        req.earliestBeginDate = Date(timeIntervalSinceNow: 30 * 60)
        try? BGTaskScheduler.shared.submit(req)
    }

    /// A held payment: the reminder at [at] and the node's background run; 0 removes both.
    static func remind(at: Int64, title: String, body: String) {
        let center = UNUserNotificationCenter.current()
        center.removePendingNotificationRequests(withIdentifiers: [remindId])
        guard at > 0 else { BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: holdTask); return }
        scheduleHold()
        center.requestAuthorization(options: [.alert, .sound]) { granted, _ in
            guard granted else { return }
            let content = UNMutableNotificationContent()
            content.title = title
            content.body = body
            content.sound = .default
            let wait = max(60, TimeInterval(at) - Date().timeIntervalSince1970)
            center.add(UNNotificationRequest(identifier: remindId, content: content,
                                             trigger: UNTimeIntervalNotificationTrigger(timeInterval: wait, repeats: false)))
        }
    }

    static func notify(title: String, body: String, navigation: String, urgent: Bool) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        content.threadIdentifier = "roblosats"
        if urgent { content.interruptionLevel = .timeSensitive }
        if !navigation.isEmpty { content.userInfo = ["roblo": navigation] }
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
    }

    static func takeTapped() -> String? {
        let d = UserDefaults.standard
        guard let v = d.string(forKey: tappedKey) else { return nil }
        d.removeObject(forKey: tappedKey)
        return v
    }

    final class Delegate: NSObject, UNUserNotificationCenterDelegate {
        /// The app on screen: shown as a banner too (a step of a trade must not be missed).
        func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                    withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
            completionHandler([.banner, .list, .sound])
        }

        func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                    withCompletionHandler completionHandler: @escaping () -> Void) {
            if let nav = response.notification.request.content.userInfo["roblo"] as? String {
                UserDefaults.standard.set(nav, forKey: tappedKey)
                // Already open: the shared code looks for it when the app comes to the foreground.
                NotificationCenter.default.post(name: UIApplication.willEnterForegroundNotification, object: nil)
            }
            completionHandler()
        }
    }
}
