import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// iOS parent 1.5.0: "Belépés Google-lel" without the Google SDK. The app opens Google's sign-in page
/// in an `ASWebAuthenticationSession` (OAuth 2.0 for native apps, RFC 8252) with PKCE (RFC 7636) and
/// the `openid` scope only, exchanges the code for an ID token, and hands that token to the relay
/// (`POST /accounts/google`), which checks it like Android's (`aud` in `GOOGLE_CLIENT_IDS`) and keeps
/// only a hash of the Google subject. No access token is kept; the ID token is used once.
///
/// The client is an "iOS" OAuth client (no secret); its redirect is the reversed client id,
/// `com.googleusercontent.apps.<id>:/oauth2redirect`. This type is pure (URLs, bodies, parsing),
/// so it is unit-tested on Linux; the app does the web session.
public struct GoogleOAuth: Sendable, Equatable {
    public static let authorizeURL = "https://accounts.google.com/o/oauth2/v2/auth"
    public static let tokenURL = "https://oauth2.googleapis.com/token"
    static let suffix = ".apps.googleusercontent.com"

    public let clientId: String

    /// Nil unless `clientId` looks like a Google OAuth client id (the build left it empty: no button).
    public init?(clientId: String?) {
        let id = (clientId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard id.hasSuffix(Self.suffix), id.count > Self.suffix.count,
              id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == ".") }) else { return nil }
        self.clientId = id
    }

    /// `com.googleusercontent.apps.<id>`: the URL scheme Google redirects to.
    public var callbackScheme: String { "com.googleusercontent.apps." + String(clientId.dropLast(Self.suffix.count)) }
    public var redirectURI: String { callbackScheme + ":/oauth2redirect" }

    /// One sign-in attempt: the PKCE verifier and the state stay on the phone.
    public struct Attempt: Sendable, Equatable {
        public let verifier: String
        public let state: String
        public let url: URL
    }

    public func attempt(verifier: String = GoogleOAuth.newVerifier(), state: String = Base64URL.encode(WireCrypto.randomBytes(16))) -> Attempt {
        var c = URLComponents(string: Self.authorizeURL)!
        c.queryItems = [
            URLQueryItem(name: "client_id", value: clientId),
            URLQueryItem(name: "redirect_uri", value: redirectURI),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "scope", value: "openid"),
            URLQueryItem(name: "code_challenge", value: Self.challenge(verifier)),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "state", value: state),
            URLQueryItem(name: "prompt", value: "select_account")
        ]
        return Attempt(verifier: verifier, state: state, url: c.url!)
    }

    /// 32 random bytes, base64url: 43 characters, inside RFC 7636's 43…128.
    public static func newVerifier() -> String { Base64URL.encode(WireCrypto.randomBytes(32)) }

    public static func challenge(_ verifier: String) -> String { Base64URL.encode(WireCrypto.sha256(Data(verifier.utf8))) }

    public enum SignInError: Error, Equatable {
        /// The person closed the page or chose "Cancel" on Google's page.
        case cancelled
        case stateMismatch
        case google(String)
        case noIdToken
    }

    /// The authorization code from Google's redirect; checks the state.
    public func code(from callback: URL, attempt: Attempt) throws -> String {
        guard let items = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems else { throw SignInError.google("no_query") }
        func item(_ n: String) -> String? { items.first { $0.name == n }?.value }
        if let e = item("error") { throw e == "access_denied" ? SignInError.cancelled : SignInError.google(e) }
        guard item("state") == attempt.state else { throw SignInError.stateMismatch }
        guard let code = item("code"), !code.isEmpty else { throw SignInError.google("no_code") }
        return code
    }

    /// `application/x-www-form-urlencoded` body of the code exchange (no client secret: iOS client).
    public func tokenRequestBody(code: String, attempt: Attempt) -> Data {
        let fields = [("grant_type", "authorization_code"), ("code", code), ("client_id", clientId),
                      ("redirect_uri", redirectURI), ("code_verifier", attempt.verifier)]
        return Data(fields.map { "\($0.0)=\(Self.formEscape($0.1))" }.joined(separator: "&").utf8)
    }

    /// The ID token from the token endpoint's answer.
    public static func idToken(from response: HTTPResponse) throws -> String {
        let j = JSONBody(data: response.body)
        guard response.ok else { throw SignInError.google(j.string("error") ?? "http_\(response.status)") }
        guard let t = j.string("id_token"), t.split(separator: ".").count == 3 else { throw SignInError.noIdToken }
        return t
    }

    /// Code → ID token, over `transport` (URLSession in the app, a fake in tests).
    public func exchange(code: String, attempt: Attempt, transport: HTTPTransport = FormTransport()) async throws -> String {
        let res = try await transport.send(method: "POST", url: URL(string: Self.tokenURL)!,
                                           headers: ["content-type": "application/x-www-form-urlencoded"],
                                           body: tokenRequestBody(code: code, attempt: attempt))
        return try Self.idToken(from: res)
    }

    static func formEscape(_ s: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
    }
}

/// A plain POST with the caller's content type (the relay transport always sends JSON).
public struct FormTransport: HTTPTransport {
    let session: URLSession
    public init(session: URLSession = .shared) { self.session = session }

    public func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
        var request = URLRequest(url: url, timeoutInterval: 15)
        request.httpMethod = method
        request.httpBody = body
        headers.forEach { request.setValue($1, forHTTPHeaderField: $0) }
        let (data, response) = try await session.data(for: request)
        return HTTPResponse(status: (response as? HTTPURLResponse)?.statusCode ?? 0, body: data)
    }
}
