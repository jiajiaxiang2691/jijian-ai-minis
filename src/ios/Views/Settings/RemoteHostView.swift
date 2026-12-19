//
//  RemoteHostView.swift
//  远程主机（dsh 直连）第一版。协议参考 QuayBot（github.com/kdczyz/dsh-quaybot，MIT）：
//  launch token 经 GET /?token= 兑换 dsh-auth-* cookie；RPC 走 POST /api/<endpoint>；
//  流式走 WS /api/remote.mux；虚拟屏 WS /ws/screens/{bot}/stream?bin=1&fmt=webp，DSH1 瓦片。
//

import SwiftUI
import UIKit

@MainActor
final class RemoteHostClient: ObservableObject {
    @Published var status = "未连接"
    @Published var reply = ""
    @Published var logs: [String] = []
    @Published var screen: UIImage?

    private var base = ""
    private var cookie = ""
    private var mux: URLSessionWebSocketTask?
    private var screenTask: URLSessionWebSocketTask?
    private var sessionId = ""
    private var canvas: CGContext?
    private var canvasSize = CGSize.zero

    private func log(_ s: String) {
        logs.insert(String(s.prefix(500)), at: 0)
        if logs.count > 50 { logs.removeLast() }
    }

    func connect(rawUrl: String, token: String, password: String) async {
        var url = rawUrl.trimmingCharacters(in: .whitespaces)
        while url.hasSuffix("/") { url.removeLast() }
        var tok = token.trimmingCharacters(in: .whitespaces)
        if let r = url.range(of: "token=") {
            tok = String(url[r.upperBound...]).components(separatedBy: "&").first?
                .components(separatedBy: "#").first ?? tok
            url = String(url[..<url.range(of: "?")!.lowerBound])
            while url.hasSuffix("/") { url.removeLast() }
        }
        if !url.hasPrefix("http") { url = "http://" + url }
        base = url
        status = "连接中…"
        cookie = ""
        if !password.isEmpty, let u = URL(string: base + "/__dsh/connect") {
            var req = URLRequest(url: u)
            req.httpMethod = "POST"
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try? JSONSerialization.data(withJSONObject: ["password": password])
            await harvest(req)
        }
        if cookie.isEmpty && !tok.isEmpty {
            let enc = tok.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? tok
            if let u = URL(string: base + "/?token=" + enc) {
                await harvest(URLRequest(url: u))
            }
        }
        if cookie.isEmpty {
            status = "凭证兑换失败：没拿到 dsh-auth cookie"
            return
        }
        openMux()
    }

    private func harvest(_ req: URLRequest) async {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        let session = URLSession(configuration: cfg)
        guard let (_, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse else { return }
        for (k, v) in http.allHeaderFields where (k as? String)?.lowercased() == "set-cookie" {
            let s = "\(v)"
            if s.hasPrefix("dsh-auth-") { cookie = String(s.split(separator: ";").first ?? "") }
        }
    }

    private var wsBase: String {
        base.replacingOccurrences(of: "https://", with: "wss://")
            .replacingOccurrences(of: "http://", with: "ws://")
    }

    private func openMux() {
        guard let u = URL(string: wsBase + "/api/remote.mux") else { return }
        var req = URLRequest(url: u)
        req.setValue(cookie, forHTTPHeaderField: "Cookie")
        let task = URLSession.shared.webSocketTask(with: req)
        mux = task
        task.resume()
        let frame: [String: Any] = ["type": "open", "streamId": UUID().uuidString,
                                    "endpoint": "$events", "payload": ["args": [:]]]
        send(frame, on: task)
        status = "已连接（等待 ready）"
        receiveLoop(task)
    }

    private func send(_ obj: [String: Any], on task: URLSessionWebSocketTask?) {
        guard let task, let data = try? JSONSerialization.data(withJSONObject: obj),
              let text = String(data: data, encoding: .utf8) else { return }
        task.send(.string(text)) { _ in }
    }

    private func receiveLoop(_ task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            Task { @MainActor in
                guard let self else { return }
                switch result {
                case .failure(let e):
                    self.status = "连接断开：\(e.localizedDescription)"
                case .success(.string(let text)):
                    self.log(text)
                    if let data = text.data(using: .utf8),
                       let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                       let value = obj["value"] as? [String: Any] {
                        if value["type"] as? String == "ready" { self.status = "已连接" }
                        let t = Self.extractText(value)
                        if !t.isEmpty { self.reply += t }
                    }
                    self.receiveLoop(task)
                case .success:
                    self.receiveLoop(task)
                }
            }
        }
    }

    private static func extractText(_ v: Any) -> String {
        if let d = v as? [String: Any] {
            if d["type"] as? String == "text", let t = d["text"] as? String { return t }
            if let delta = d["delta"] as? String { return delta }
            return d.filter { $0.key != "type" }.values.map { extractText($0) }.joined()
        }
        if let a = v as? [Any] { return a.map { extractText($0) }.joined() }
        return ""
    }

    private func rpc(_ endpoint: String, args: [String: Any]) async -> [String: Any]? {
        guard let u = URL(string: base + "/api/" + endpoint) else { return nil }
        var req = URLRequest(url: u)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(cookie, forHTTPHeaderField: "Cookie")
        let payload: [String: Any] = ["type": "client-request", "rpcId": UUID().uuidString,
                                      "method": endpoint, "payload": ["args": args]]
        req.httpBody = try? JSONSerialization.data(withJSONObject: payload)
        guard let (data, _) = try? await URLSession.shared.data(for: req) else { return nil }
        log(String(data: data, encoding: .utf8) ?? "")
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let result = obj["result"] as? [String: Any] else { return nil }
        return result["value"] as? [String: Any]
    }

    func sendMessage(_ text: String) async {
        if sessionId.isEmpty {
            let v = await rpc("session/create", args: ["request": [:]])
            sessionId = v?["sessionId"] as? String ?? ""
            if sessionId.isEmpty {
                status = "创建会话失败，看原始帧日志"
                return
            }
            let args: [String: Any] = ["request": [
                "address": ["kind": "session", "sessionId": sessionId],
                "assistantStream": true, "maxMessages": 120]]
            send(["type": "open", "streamId": UUID().uuidString, "endpoint": "session/follow",
                  "payload": ["args": args]], on: mux)
        }
        let args: [String: Any] = ["request": [
            "requestId": UUID().uuidString, "sessionId": sessionId, "mode": "queue",
            "content": [["type": "text", "text": text]]]]
        _ = await rpc("session/prompt", args: args)
    }

    func openScreen(bot: String) {
        let name = bot.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? bot
        guard let u = URL(string: wsBase + "/ws/screens/" + name + "/stream?bin=1&fmt=webp") else { return }
        var req = URLRequest(url: u)
        req.setValue(cookie, forHTTPHeaderField: "Cookie")
        let task = URLSession.shared.webSocketTask(with: req)
        screenTask?.cancel(with: .normalClosure, reason: nil)
        screenTask = task
        task.resume()
        screenLoop(task)
    }

    private func screenLoop(_ task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            Task { @MainActor in
                guard let self else { return }
                switch result {
                case .failure(let e):
                    self.log("虚拟屏连接失败：\(e.localizedDescription)")
                case .success(.data(let data)):
                    self.decodeDsh1(data)
                    self.screenLoop(task)
                case .success:
                    self.screenLoop(task)
                }
            }
        }
    }

    private func decodeDsh1(_ data: Data) {
        guard data.count >= 8 else { return }
        let magic = String(data: data.prefix(4), encoding: .ascii) ?? ""
        if magic == "DSHK" { return }
        guard magic == "DSH1" else { return }
        let headerLen = Int(data[4]) | (Int(data[5]) << 8) | (Int(data[6]) << 16) | (Int(data[7]) << 24)
        guard headerLen > 0, 8 + headerLen <= data.count,
              let header = try? JSONSerialization.jsonObject(
                with: data.subdata(in: 8..<(8 + headerLen))) as? [String: Any] else { return }
        let w = header["w"] as? Int ?? 0
        let h = header["h"] as? Int ?? 0
        guard w > 0, h > 0 else { return }
        if canvas == nil || canvasSize != CGSize(width: w, height: h) || (header["full"] as? Bool == true) {
            canvas = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8,
                               bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                               bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
            canvasSize = CGSize(width: w, height: h)
        }
        guard let ctx = canvas else { return }
        let payloadStart = 8 + headerLen
        for t in (header["tiles"] as? [[String: Any]] ?? []) {
            let o = t["o"] as? Int ?? 0
            let l = t["l"] as? Int ?? 0
            guard l > 0, payloadStart + o + l <= data.count,
                  let img = UIImage(data: data.subdata(in: (payloadStart + o)..<(payloadStart + o + l))),
                  let cg = img.cgImage else { continue }
            let x = t["x"] as? Int ?? 0
            let y = t["y"] as? Int ?? 0
            let tw = t["w"] as? Int ?? img.size.width.roundedInt
            let th = t["h"] as? Int ?? img.size.height.roundedInt
            // CGContext 原点在左下，瓦片坐标原点在左上，需翻转 y。
            ctx.draw(cg, in: CGRect(x: x, y: h - y - th, width: tw, height: th))
        }
        if let cg = ctx.makeImage() { screen = UIImage(cgImage: cg) }
    }

    func disconnect() {
        mux?.cancel(with: .normalClosure, reason: nil)
        screenTask?.cancel(with: .normalClosure, reason: nil)
        mux = nil
        screenTask = nil
        sessionId = ""
        status = "已断开"
    }
}

private extension CGFloat {
    var roundedInt: Int { Int(rounded()) }
}

struct RemoteHostView: View {
    @StateObject private var client = RemoteHostClient()
    @AppStorage("remoteHost.url") private var url = ""
    @AppStorage("remoteHost.token") private var token = ""
    @AppStorage("remoteHost.password") private var password = ""
    @AppStorage("remoteHost.bot") private var bot = "a"
    @State private var input = ""

    var body: some View {
        Form {
            Section {
                Text("连接电脑上的 dsh（直连模式）。填主机地址和 launch token，或连接密码。")
                    .font(.footnote)
                TextField("主机地址，如 http://192.168.1.10:3080", text: $url)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                SecureField("launch token", text: $token)
                SecureField("连接密码（与 token 二选一）", text: $password)
                HStack {
                    Button("连接") {
                        Task { await client.connect(rawUrl: url, token: token, password: password) }
                    }
                    Spacer()
                    Button("断开") { client.disconnect() }
                }
                Text("状态：\(client.status)")
            }
            Section("虚拟屏") {
                HStack {
                    TextField("BOT 名", text: $bot)
                    Button("看虚拟屏") { client.openScreen(bot: bot.isEmpty ? "a" : bot) }
                }
                if let img = client.screen {
                    Image(uiImage: img).resizable().scaledToFit()
                }
            }
            Section("远程会话") {
                HStack {
                    TextField("发给远程 dsh 的消息", text: $input)
                    Button("发送") {
                        let t = input
                        input = ""
                        client.reply = ""
                        Task { await client.sendMessage(t) }
                    }
                }
                if !client.reply.isEmpty {
                    Text(client.reply).textSelection(.enabled)
                }
            }
            Section("原始帧日志") {
                ForEach(Array(client.logs.enumerated()), id: \.offset) { _, line in
                    Text(line).font(.caption2).textSelection(.enabled)
                }
            }
        }
        .navigationTitle("远程主机")
    }
}
