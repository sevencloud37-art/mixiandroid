import SwiftUI
import WebKit
import UserNotifications

// Michi — o caminho dos hábitos.
// The whole app lives in Web/index.html; this shell shows it full screen,
// keeps the data safe on the iPhone and hands share images to iOS.

@main
struct MichiApp: App {
    var body: some Scene {
        WindowGroup {
            MichiWebView()
                .ignoresSafeArea()
                .background(Color("LaunchBg").ignoresSafeArea())
        }
    }
}

/// Saved data lives in a file in Application Support, so it survives even if
/// iOS clears the web view's own storage.
enum Store {
    static var fileURL: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("michi-state.json")
    }
    static func load() -> String? { try? String(contentsOf: fileURL, encoding: .utf8) }
    static func save(_ text: String) {
        if text.isEmpty { try? FileManager.default.removeItem(at: fileURL) }
        else { try? text.write(to: fileURL, atomically: true, encoding: .utf8) }
    }
}

/// Turns a Swift string into a JavaScript string literal.
func jsLiteral(_ s: String) -> String {
    guard let data = try? JSONSerialization.data(withJSONObject: [s]),
          var json = String(data: data, encoding: .utf8) else { return "\"\"" }
    json.removeFirst(); json.removeLast()
    return json
}

struct MichiWebView: UIViewRepresentable {
    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> WKWebView {
        let contentController = WKUserContentController()

        // Before the page runs: restore the saved data and mirror every save back to the app.
        let saved = jsLiteral(Store.load() ?? "")
        let bridge = """
        (function(){
          window.__michiNative = true;
          try {
            var KEY = 'habitwheel', proto = Storage.prototype;
            var set = proto.setItem, rem = proto.removeItem, clr = proto.clear;
            var saved = \(saved);
            if (saved) set.call(localStorage, KEY, saved);
            function send(v){ try { webkit.messageHandlers.michiSave.postMessage(v == null ? '' : String(v)); } catch(e){} }
            proto.setItem = function(k, v){ set.call(this, k, v); if (this === localStorage && k === KEY) send(v); };
            proto.removeItem = function(k){ rem.call(this, k); if (this === localStorage && k === KEY) send(''); };
            proto.clear = function(){ clr.call(this); if (this === localStorage) send(''); };
          } catch(e) {}
        })();
        """
        contentController.addUserScript(WKUserScript(source: bridge, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        contentController.add(context.coordinator, name: "michiSave")
        contentController.add(context.coordinator, name: "michiShare")
        contentController.add(context.coordinator, name: "michiRem")

        let config = WKWebViewConfiguration()
        config.userContentController = contentController
        config.websiteDataStore = .default()
        config.allowsInlineMediaPlayback = true

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.isOpaque = false
        webView.backgroundColor = UIColor(named: "LaunchBg")
        webView.scrollView.backgroundColor = UIColor(named: "LaunchBg")
        webView.scrollView.contentInsetAdjustmentBehavior = .never
        webView.scrollView.bounces = false
        webView.allowsLinkPreview = false
        context.coordinator.webView = webView

        if let url = Bundle.main.url(forResource: "index", withExtension: "html", subdirectory: "Web") {
            webView.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
        }
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKScriptMessageHandler {
        weak var webView: WKWebView?

        func userContentController(_ userContentController: WKUserContentController,
                                   didReceive message: WKScriptMessage) {
            switch message.name {
            case "michiSave":
                Store.save(message.body as? String ?? "")
            case "michiRem":
                handleReminders(message.body as? String ?? "")
            case "michiShare":
                guard let dataURL = message.body as? String,
                      let range = dataURL.range(of: "base64,"),
                      let data = Data(base64Encoded: String(dataURL[range.upperBound...])),
                      let image = UIImage(data: data) else { return }
                presentShare(image)
            default:
                break
            }
        }

        /// Daily habit reminders: the page sends the next 7 days (already skipping days that are
        /// marked or off); they replace every reminder scheduled before.
        private func handleReminders(_ text: String) {
            guard let data = text.data(using: .utf8),
                  let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return }
            let center = UNUserNotificationCenter.current()
            if obj["ask"] != nil {
                center.requestAuthorization(options: [.alert, .sound]) { _, _ in self.reportPermission() }
                return
            }
            let items = (obj["items"] as? [[String: Any]]) ?? []
            center.getPendingNotificationRequests { requests in
                let old = requests.map { $0.identifier }.filter { $0.hasPrefix("michi-") }
                center.removePendingNotificationRequests(withIdentifiers: old)
                guard !items.isEmpty else { return }
                center.getNotificationSettings { settings in
                    guard settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional else { return }
                    for item in items.prefix(60) {
                        guard let key = item["k"] as? String, let at = (item["at"] as? NSNumber)?.doubleValue else { continue }
                        let content = UNMutableNotificationContent()
                        content.title = item["title"] as? String ?? "Michi"
                        content.body = item["body"] as? String ?? ""
                        content.sound = .default
                        let date = Date(timeIntervalSince1970: at / 1000)
                        let parts = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: date)
                        let trigger = UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
                        center.add(UNNotificationRequest(identifier: "michi-" + key, content: content, trigger: trigger))
                    }
                }
            }
        }

        private func reportPermission() {
            UNUserNotificationCenter.current().getNotificationSettings { settings in
                let ok = settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
                DispatchQueue.main.async {
                    self.webView?.evaluateJavaScript("window.michiRemPerm&&window.michiRemPerm(\(ok))", completionHandler: nil)
                }
            }
        }

        private func presentShare(_ image: UIImage) {
            guard let webView = webView, var top = webView.window?.rootViewController else { return }
            while let presented = top.presentedViewController { top = presented }
            let sheet = UIActivityViewController(activityItems: [image], applicationActivities: nil)
            sheet.popoverPresentationController?.sourceView = webView
            sheet.popoverPresentationController?.sourceRect = CGRect(x: webView.bounds.midX, y: webView.bounds.midY, width: 1, height: 1)
            top.present(sheet, animated: true)
        }
    }
}
