import Foundation
import UIKit

/// Blocking HTTPS for the worker queue, as HttpsURLConnection on Android: no redirects,
/// no caches, size limits on responses.
enum Http {
    struct Response {
        let status: Int
        let headers: [AnyHashable: Any]
        let body: Data
        func header(_ name: String) -> String? {
            for (key, value) in headers where (key as? String)?.caseInsensitiveCompare(name) == .orderedSame { return value as? String }
            return nil
        }
    }
    struct Failure: Error {}

    private final class NoRedirects: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.timeoutIntervalForRequest = 12
        config.timeoutIntervalForResource = 30
        return URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }()

    static func request(_ source: String) throws -> URLRequest {
        guard let url = URL(string: source), url.scheme == "https", url.user == nil, let host = url.host, !host.isEmpty else { throw Failure() }
        var request = URLRequest(url: url, timeoutInterval: 12)
        request.setValue(DeviceInfo.userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        return request
    }

    static func send(_ request: URLRequest, limit: Int) throws -> Response {
        let done = DispatchSemaphore(value: 0)
        let started = Date()
        var result: Response?
        var failure: Error?
        let task = session.dataTask(with: request) { data, response, error in
            if let http = response as? HTTPURLResponse {
                result = Response(status: http.statusCode, headers: http.allHeaderFields, body: data ?? Data())
            } else {
                failure = error ?? Failure()
            }
            done.signal()
        }
        task.resume()
        done.wait()
        HttpLog.shared.record(request, status: result?.status ?? 0, started: started, failure: failure)
        if let failure { throw failure }
        guard let result, result.body.count <= limit else { throw Failure() }
        return result
    }
}

extension Http {
    /// A subscription download that the server answered with this status.
    struct StatusError: Error { let status: Int }
    /// The subscription server answered with a web page (a firewall's browser check), not profiles.
    struct Challenge: Error {}
}
