import Foundation
import AuthenticationServices
import CryptoKit
import Security
import UIKit
import Combine

enum SpotifyConfig {
    static let clientID = "9b9e2e04d85c487296f6d8a469866c4d"      // aus dem Spotify Developer Dashboard
    static let redirectURI = "lyricsdrive://callback"    // exakt so im Dashboard eintragen
    static let callbackScheme = "lyricsdrive"
    static let scopes = "user-read-currently-playing user-read-playback-state"
}

/// Kurze Zeitlimits: Mit iOS' Vorgabe (60 s) hielte eine Anfrage im Funkloch die ganze Anzeige an.
enum Net {
    static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 8
        c.timeoutIntervalForResource = 15
        return URLSession(configuration: c)
    }()
}

/// OAuth (Authorization Code + PKCE), Tokens liegen im Keychain, damit CarPlay auch bei gesperrtem iPhone funktioniert.
@MainActor
final class SpotifyAuth: NSObject, ObservableObject, ASWebAuthenticationPresentationContextProviding {
    static let shared = SpotifyAuth()

    @Published private(set) var isLoggedIn: Bool
    private var accessToken: String?
    private var expiry = Date.distantPast
    private var session: ASWebAuthenticationSession?

    private override init() {
        isLoggedIn = Keychain.get("refresh_token") != nil
        super.init()
    }

    // MARK: Login
    func login() async throws {
        let verifier = Self.randomString(64)
        let challenge = Data(SHA256.hash(data: Data(verifier.utf8))).base64URL

        var c = URLComponents(string: "https://accounts.spotify.com/authorize")!
        c.queryItems = [
            .init(name: "client_id", value: SpotifyConfig.clientID),
            .init(name: "response_type", value: "code"),
            .init(name: "redirect_uri", value: SpotifyConfig.redirectURI),
            .init(name: "scope", value: SpotifyConfig.scopes),
            .init(name: "code_challenge_method", value: "S256"),
            .init(name: "code_challenge", value: challenge)
        ]

        let callback: URL = try await withCheckedThrowingContinuation { cont in
            let s = ASWebAuthenticationSession(url: c.url!, callbackURLScheme: SpotifyConfig.callbackScheme) { url, error in
                if let url { cont.resume(returning: url) }
                else { cont.resume(throwing: error ?? URLError(.cancelled)) }
            }
            s.presentationContextProvider = self
            self.session = s
            s.start()
        }

        guard let code = URLComponents(url: callback, resolvingAgainstBaseURL: false)?
            .queryItems?.first(where: { $0.name == "code" })?.value
        else { throw URLError(.badServerResponse) }

        try await tokenRequest([
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": SpotifyConfig.redirectURI,
            "code_verifier": verifier
        ])
    }

    func logout() {
        Keychain.delete("refresh_token")
        accessToken = nil
        isLoggedIn = false
    }

    // MARK: Token
    func validAccessToken() async throws -> String {
        if let t = accessToken, expiry > Date().addingTimeInterval(30) { return t }
        guard let refresh = Keychain.get("refresh_token") else { throw URLError(.userAuthenticationRequired) }
        try await tokenRequest(["grant_type": "refresh_token", "refresh_token": refresh])
        return accessToken!
    }

    func invalidateAccessToken() { accessToken = nil; expiry = .distantPast }

    private func tokenRequest(_ params: [String: String]) async throws {
        var body = params
        body["client_id"] = SpotifyConfig.clientID

        var comps = URLComponents()
        comps.queryItems = body.map { URLQueryItem(name: $0.key, value: $0.value) }

        var req = URLRequest(url: URL(string: "https://accounts.spotify.com/api/token")!)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = comps.percentEncodedQuery?.data(using: .utf8)

        let (data, resp) = try await Net.session.data(for: req)
        guard (resp as? HTTPURLResponse)?.statusCode == 200 else {
            if (resp as? HTTPURLResponse)?.statusCode == 400 { logout() }   // Refresh-Token ungültig
            throw URLError(.userAuthenticationRequired)
        }

        struct TokenResponse: Decodable {
            let access_token: String
            let expires_in: Int
            let refresh_token: String?
        }
        let t = try JSONDecoder().decode(TokenResponse.self, from: data)
        accessToken = t.access_token
        expiry = Date().addingTimeInterval(TimeInterval(t.expires_in))
        if let r = t.refresh_token { Keychain.set(r, for: "refresh_token") }
        isLoggedIn = true
    }

    // MARK: Helpers
    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        UIApplication.shared.connectedScenes
            .compactMap { ($0 as? UIWindowScene)?.keyWindow }.first ?? ASPresentationAnchor()
    }

    private static func randomString(_ n: Int) -> String {
        let chars = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        return String((0..<n).map { _ in chars.randomElement()! })
    }
}

extension Data {
    var base64URL: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
}

enum Keychain {
    private static func base(_ k: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: k]
    }
    static func set(_ v: String, for k: String) {
        SecItemDelete(base(k) as CFDictionary)
        var a = base(k)
        a[kSecValueData as String] = Data(v.utf8)
        a[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock   // wichtig für CarPlay bei gesperrtem Handy
        SecItemAdd(a as CFDictionary, nil)
    }
    static func get(_ k: String) -> String? {
        var q = base(k)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return nil }
        return String(data: d, encoding: .utf8)
    }
    static func delete(_ k: String) { SecItemDelete(base(k) as CFDictionary) }
}
