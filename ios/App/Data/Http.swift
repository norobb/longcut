// The twin of data/Http.kt: one small client, no cookies, no cache.
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Names only the app: nothing about the device or the user.
let AGENT = "Longcut/\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0")"

/// How the network is asked, so that tests can answer: nil for 404, throws when nothing came.
typealias Fetch = @Sendable (String) async throws -> Data?

struct HttpError: Error {}

private let session: URLSession = {
    let c = URLSessionConfiguration.ephemeral
    c.urlCache = nil
    c.httpCookieStorage = nil
    c.httpShouldSetCookies = false
    c.requestCachePolicy = .reloadIgnoringLocalCacheData
    c.timeoutIntervalForRequest = 12
    return URLSession(configuration: c)
}()

/// An answer with its headers (names in lower case); the body only of a 2xx.
struct HttpReply: Sendable {
    var status: Int
    var headers: [String: String] = [:]
    var body = Data()
}

/// More came than the cap allows.
struct HttpTooLarge: Error {}

/// Over https only, with a time limit and a size cap.
func request(_ url: String, headers: [String: String] = [:], max: Int, redirects: Bool = true, method: String = "GET", body: Data? = nil) async throws -> HttpReply {
    guard url.hasPrefix("https://"), let address = URL(string: url) else { throw HttpError() }
    var request = URLRequest(url: address)
    request.httpMethod = method
    request.httpBody = body
    request.setValue(AGENT, forHTTPHeaderField: "User-Agent")
    // The system would send the languages of the device.
    request.setValue("*", forHTTPHeaderField: "Accept-Language")
    for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
    #if canImport(FoundationNetworking)
    let (data, response) = try await session.data(for: request)
    #else
    let (bytes, response) = try await session.bytes(for: request, delegate: redirects ? nil : NoRedirect())
    #endif
    let answer = response as? HTTPURLResponse
    var reply = HttpReply(status: answer?.statusCode ?? 0)
    for (name, value) in answer?.allHeaderFields ?? [:] { reply.headers["\(name)".lowercased()] = "\(value)" }
    if !(200...299).contains(reply.status) { return reply }
    // Never consume an entire road file if an intermediary ignores the byte range.
    if headers["Range"] != nil && reply.status != 206 { throw HttpError() }
    #if canImport(FoundationNetworking)
    guard data.count <= max else { throw HttpTooLarge() }
    reply.body = data
    #else
    // A slow trickle never runs into the idle timeout.
    let deadline = Date().addingTimeInterval(45)
    var data = Data()
    var block = [UInt8]()
    block.reserveCapacity(1 << 16)
    for try await byte in bytes {
        block.append(byte)
        if block.count < 1 << 16 { continue }
        data.append(contentsOf: block)
        block.removeAll(keepingCapacity: true)
        // Leaving the loop early ends the transfer.
        if data.count > max { throw HttpTooLarge() }
        if Date() > deadline { throw URLError(.timedOut) }
    }
    data.append(contentsOf: block)
    if data.count > max { throw HttpTooLarge() }
    reply.body = data
    #endif
    return reply
}

/// An answer from the network; nil for 404.
func get(_ url: String, max: Int = 512 * 1024) async throws -> Data? {
    let reply = try await request(url, max: max)
    switch reply.status {
    case 200: return reply.body
    case 404: return nil
    default: throw HttpError()
    }
}

/// Where an address sends one on to, nil if nowhere. Only the header is asked for, and nothing is followed.
func location(_ url: String) async throws -> String? {
    let reply = try await request(url, max: 0, redirects: false, method: "HEAD")
    switch reply.status {
    case 300...399: return reply.headers["location"]
    case 200, 404, 410: return nil
    default: throw HttpError()
    }
}

/// A request that posts: the status of the answer. Redirects are not followed.
typealias Send = @Sendable (URLRequest) async throws -> Int

#if !canImport(FoundationNetworking)
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? { nil }
}
#endif

@Sendable func send(_ request: URLRequest) async throws -> Int {
    #if canImport(FoundationNetworking)
    let (_, response) = try await session.data(for: request)
    #else
    let (_, response) = try await session.data(for: request, delegate: NoRedirect())
    #endif
    return (response as? HTTPURLResponse)?.statusCode ?? 0
}

/// Foreign text: without control and direction characters, and cut.
func clean(_ s: String?, max: Int = 120) -> String {
    var out = String.UnicodeScalarView()
    for c in (s ?? "").unicodeScalars {
        let bad = c.properties.generalCategory == .control || (0x202A...0x202E).contains(c.value) || (0x2066...0x2069).contains(c.value)
        out.append(bad ? " " : c)
    }
    let trimmed = String(out).trimmingCharacters(in: .whitespaces)
    return String(String.UnicodeScalarView(trimmed.unicodeScalars.prefix(max)))
}

/// A query value, as Java's URLEncoder writes it.
func enc(_ s: String) -> String {
    var safe = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-*_")
    safe.insert(" ")
    return (s.addingPercentEncoding(withAllowedCharacters: safe) ?? "").replacingOccurrences(of: " ", with: "+")
}
