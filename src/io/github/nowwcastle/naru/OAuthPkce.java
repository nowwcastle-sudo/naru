package io.github.nowwcastle.naru;

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-Java OAuth 2.0 PKCE (RFC 7636, S256) helpers for serverless Google Drive (drive.file) auth.
 * Zero android.*, Config, or client_secret dependencies.
 */
public final class OAuthPkce {

    public static final String REDIRECT_URI = "io.github.nowwcastle.naru:/oauth2redirect";
    public static final String EXPECTED_SCHEME = "io.github.nowwcastle.naru";
    public static final String EXPECTED_PATH = "/oauth2redirect";
    public static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    public static final String AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth";
    public static final String TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final SecureRandom RNG = new SecureRandom();

    private OAuthPkce() {}

    public static final class TokenResult {
        public final String accessToken;
        public final String refreshToken;
        public final long expiresInSec;
        public final String tokenType;
        public final String scope;

        public TokenResult(
                String accessToken,
                String refreshToken,
                long expiresInSec,
                String tokenType,
                String scope) {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiresInSec = expiresInSec;
            this.tokenType = tokenType;
            this.scope = scope;
        }
    }

    public static String generateCodeVerifier() {
        byte[] bytes = new byte[64];
        RNG.nextBytes(bytes);
        return Crypto.b64urlNoPad(bytes);
    }

    public static String codeChallengeS256(String verifier) {
        if (verifier == null || verifier.length() < 43 || verifier.length() > 128) {
            throw new IllegalArgumentException("Invalid PKCE code_verifier length");
        }
        byte[] digest = Crypto.sha256(verifier.getBytes(StandardCharsets.US_ASCII));
        return Crypto.b64urlNoPad(digest);
    }

    public static String generateState() {
        byte[] bytes = new byte[16];
        RNG.nextBytes(bytes);
        return Crypto.b64urlNoPad(bytes);
    }

    public static String buildAuthUrl(
            String clientId,
            String redirectUri,
            String codeChallenge,
            String state) {
        requireNonEmpty(clientId, "clientId");
        String effectiveRedirect = (redirectUri == null || redirectUri.trim().isEmpty())
                ? REDIRECT_URI : redirectUri.trim();
        requireNonEmpty(codeChallenge, "codeChallenge");
        requireNonEmpty(state, "state");

        return AUTH_ENDPOINT
                + "?client_id=" + urlEnc(clientId.trim())
                + "&redirect_uri=" + urlEnc(effectiveRedirect)
                + "&response_type=code"
                + "&scope=" + urlEnc(SCOPE)
                + "&code_challenge=" + urlEnc(codeChallenge)
                + "&code_challenge_method=S256"
                + "&state=" + urlEnc(state)
                + "&access_type=offline"
                + "&prompt=consent";
    }

    public static String extractAuthCode(String uriString, String expectedState) {
        if (uriString == null || uriString.trim().isEmpty()) {
            throw new IllegalArgumentException("Redirect URI is empty");
        }
        URI uri;
        try {
            uri = URI.create(uriString.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Malformed redirect URI", e);
        }
        if (!EXPECTED_SCHEME.equals(uri.getScheme())) {
            throw new IllegalArgumentException("Unexpected URI scheme: " + uri.getScheme());
        }
        if (!EXPECTED_PATH.equals(uri.getPath())) {
            throw new IllegalArgumentException("Unexpected URI path: " + uri.getPath());
        }
        Map<String, String> params = parseQuery(uri.getRawQuery());
        String error = params.get("error");
        if (error != null && !error.isEmpty()) {
            String desc = params.get("error_description");
            throw new IllegalStateException("OAuth authorization failed: " + error
                    + (desc != null && !desc.isEmpty() ? " (" + desc + ")" : ""));
        }
        String state = params.get("state");
        if (expectedState == null || expectedState.isEmpty() || state == null
                || !MessageDigest.isEqual(
                        expectedState.getBytes(StandardCharsets.UTF_8),
                        state.getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException("OAuth CSRF state mismatch");
        }
        String code = params.get("code");
        if (code == null || code.isEmpty()) {
            throw new IllegalArgumentException("Missing authorization code in redirect URI");
        }
        return code;
    }

    public static TokenResult exchangeCode(
            String tokenUrl,
            String clientId,
            String code,
            String codeVerifier,
            String redirectUri) throws IOException {
        requireNonEmpty(clientId, "clientId");
        requireNonEmpty(code, "code");
        requireNonEmpty(codeVerifier, "codeVerifier");
        String effectiveTokenUrl = (tokenUrl == null || tokenUrl.trim().isEmpty())
                ? TOKEN_ENDPOINT : tokenUrl.trim();
        String effectiveRedirect = (redirectUri == null || redirectUri.trim().isEmpty())
                ? REDIRECT_URI : redirectUri.trim();

        String form = "grant_type=authorization_code"
                + "&client_id=" + urlEnc(clientId.trim())
                + "&code=" + urlEnc(code.trim())
                + "&code_verifier=" + urlEnc(codeVerifier.trim())
                + "&redirect_uri=" + urlEnc(effectiveRedirect);
        byte[] bodyBytes = form.getBytes(StandardCharsets.UTF_8);

        HttpURLConnection http = (HttpURLConnection) URI.create(effectiveTokenUrl).toURL().openConnection();
        http.setRequestMethod("POST");
        http.setConnectTimeout(CONNECT_TIMEOUT_MS);
        http.setReadTimeout(READ_TIMEOUT_MS);
        http.setInstanceFollowRedirects(false);
        http.setDoOutput(true);
        http.setFixedLengthStreamingMode(bodyBytes.length);
        http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");

        try {
            http.getOutputStream().write(bodyBytes);
            int status = http.getResponseCode();
            InputStream in = status < 400 ? http.getInputStream() : http.getErrorStream();
            String respBody = "";
            if (in != null) {
                try (InputStream s = in) {
                    respBody = new String(DriveRules.readUpTo(s, MAX_BODY_BYTES), StandardCharsets.UTF_8);
                }
            }
            Map<String, Object> parsed = parseJsonSafe(respBody);
            if (status != 200) {
                String err = parsed != null ? MiniJson.str(parsed, "error", respBody) : respBody;
                String desc = parsed != null ? MiniJson.str(parsed, "error_description", "") : "";
                String reason = (err == null ? "" : err) + (desc != null && !desc.isEmpty() ? ": " + desc : "");
                throw new DriveException(status == 400 || status == 401 ? 401 : status, reason, 0L);
            }
            if (parsed == null) {
                throw new IOException("Invalid JSON token response");
            }
            String accessToken = MiniJson.str(parsed, "access_token", "");
            if (accessToken.isEmpty()) {
                throw new IOException("Missing access_token in OAuth response");
            }
            String refreshToken = MiniJson.str(parsed, "refresh_token", "");
            long expiresIn = MiniJson.lng(parsed, "expires_in", 3600L);
            String tokenType = MiniJson.str(parsed, "token_type", "Bearer");
            String scope = MiniJson.str(parsed, "scope", SCOPE);
            return new TokenResult(accessToken, refreshToken, expiresIn, tokenType, scope);
        } catch (IOException e) {
            http.disconnect();
            throw e;
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return map;
        }
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            map.put(urlDec(k), urlDec(v));
        }
        return map;
    }

    private static Map<String, Object> parseJsonSafe(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return MiniJson.parseObject(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void requireNonEmpty(String s, String name) {
        if (s == null || s.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
    }

    private static String urlEnc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 unsupported", e);
        }
    }

    private static String urlDec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 unsupported", e);
        }
    }
}
