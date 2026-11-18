import Foundation
import Network
import UniformTypeIdentifiers

/// Minimal HTTP/1.1 server (Network.framework) that streams files to the TV with byte-range support,
/// so the TV's own player and hardware decoders handle video and music. Only the paired receiver's address
/// is served, and every cast uses a fresh random URL token. iOS suspends it if MirrorFlow goes to the
/// background for long, so keep the app open during long videos (or use File Share to copy the file to the TV).
final class MediaServer {
    struct Item {
        let url: URL
        let name: String
        let mime: String
        let size: Int64

        init(url: URL) {
            self.url = url
            name = url.lastPathComponent
            mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
            size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize).map { Int64($0) } ?? 0
        }
    }

    private var listener: NWListener?
    private var items: [Item] = []
    private var token = ""
    private var allowedHost = ""
    private let queue = DispatchQueue(label: "mirrorflow.media")

    /// Starts (or reuses) the listener and returns one URL per item.
    func publish(_ files: [Item], allowedHost: String, localHost: String) throws -> [String] {
        let l = try listener ?? makeListener()
        items = files; token = MF.randomToken(16); self.allowedHost = allowedHost
        let deadline = Date().addingTimeInterval(2)
        while l.port == nil && Date() < deadline { Thread.sleep(forTimeInterval: 0.02) }
        guard let port = l.port?.rawValue else { throw URLError(.cannotConnectToHost) }
        let host = localHost.contains(":") ? "[\(localHost)]" : localHost
        return files.enumerated().map { i, f in
            "http://\(host):\(port)/c/\(token)/\(i)/\(f.name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? "file")"
        }
    }

    func stop() { listener?.cancel(); listener = nil; items = []; token = "" }

    private func makeListener() throws -> NWListener {
        let params = NWParameters.tcp
        params.prohibitedInterfaceTypes = [.cellular]
        let l = try NWListener(using: params)
        l.newConnectionHandler = { [weak self] c in self?.accept(c) }
        l.start(queue: queue)
        listener = l
        return l
    }

    private func accept(_ c: NWConnection) {
        c.start(queue: queue)
        c.receive(minimumIncompleteLength: 1, maximumLength: 16 * 1024) { [weak self] data, _, _, _ in
            guard let self, let data, let request = String(data: data, encoding: .utf8) else { c.cancel(); return }
            var remote = ""
            if case .hostPort(let h, _) = c.endpoint { remote = "\(h)".components(separatedBy: "%").first ?? "" }
            self.respond(c, request: request, remote: remote)
        }
    }

    private func respond(_ c: NWConnection, request: String, remote: String) {
        let lines = request.components(separatedBy: "\r\n")
        let parts = lines.first?.split(separator: " ") ?? []
        guard parts.count >= 2, remote == allowedHost else { return send(c, status: "403 Forbidden") }
        let path = parts[1].split(separator: "/").map(String.init)
        guard path.count >= 3, path[0] == "c", path[1] == token, let i = Int(path[2]), i < items.count else { return send(c, status: "404 Not Found") }
        let item = items[i]
        guard let fh = try? FileHandle(forReadingFrom: item.url) else { return send(c, status: "404 Not Found") }
        let total = item.size
        var start: Int64 = 0, end = total - 1, partial = false
        if let range = lines.first(where: { $0.lowercased().hasPrefix("range:") })?.split(separator: "=").last {
            let se = range.split(separator: "-", omittingEmptySubsequences: false)
            start = Int64(se.first ?? "") ?? 0
            if se.count > 1, let e = Int64(se[1]) { end = min(e, total - 1) }
            partial = true
            if start >= total { return send(c, status: "416 Range Not Satisfiable", extra: "Content-Range: bytes */\(total)\r\n") }
        }
        let length = end - start + 1
        var header = "HTTP/1.1 \(partial ? "206 Partial Content" : "200 OK")\r\nContent-Type: \(item.mime)\r\nContent-Length: \(length)\r\nAccept-Ranges: bytes\r\nConnection: close\r\n"
        if partial { header += "Content-Range: bytes \(start)-\(end)/\(total)\r\n" }
        header += "\r\n"
        let isHead = parts[0] == "HEAD"
        c.send(content: Data(header.utf8), completion: .contentProcessed { _ in })
        if isHead { c.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in c.cancel() }); return }
        try? fh.seek(toOffset: UInt64(start))
        pump(c, fh, remaining: length)
    }

    /// Streams the file in 512 KB chunks, waiting for each to be sent (bounded memory).
    private func pump(_ c: NWConnection, _ fh: FileHandle, remaining: Int64) {
        guard remaining > 0, let chunk = try? fh.read(upToCount: Int(min(remaining, 512 * 1024))), !chunk.isEmpty else {
            try? fh.close()
            c.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in c.cancel() })
            return
        }
        c.send(content: chunk, completion: .contentProcessed { [weak self] err in
            if err != nil { try? fh.close(); c.cancel(); return }
            self?.pump(c, fh, remaining: remaining - Int64(chunk.count))
        })
    }

    private func send(_ c: NWConnection, status: String, extra: String = "") {
        let r = "HTTP/1.1 \(status)\r\nContent-Length: 0\r\nConnection: close\r\n\(extra)\r\n"
        c.send(content: Data(r.utf8), contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in c.cancel() })
    }
}
