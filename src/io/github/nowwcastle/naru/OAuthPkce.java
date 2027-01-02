package io.github.nowwcastle.naru;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java OAuth 2.0 PKCE (RFC 7636, S256) helpers for serverless Google Drive (drive.file) auth.
 * Supports custom scheme, reverse client ID scheme, and RFC 8252 127.0.0.1 loopback redirects.
 * Zero android.*, Config, or hardcoded client_secret dependencies.
 */
public final class OAuthPkce {

    public static final String REDIRECT_URI = "io.github.nowwcastle.naru:/oauth2redirect";
    public static final String EXPECTED_SCHEME = "io.github.nowwcastle.naru";
    public static final String EXPECTED_PATH = "/oauth2redirect";
    public static final String REDIRECT_MODE_LOOPBACK = "loopback";
    public static final String REDIRECT_MODE_CUSTOM = "custom";
    public static final String REDIRECT_MODE_REVERSE = "reverse";

    private static final String GOOGLE_CLIENT_ID_SUFFIX = ".apps.googleusercontent.com";
    private static final String REVERSE_CLIENT_ID_PREFIX = "com.googleusercontent.apps.";
    private static final String LOOPBACK_HOST = "127.0.0.1";
    private static final String LOOPBACK_PATH = "/callback";

    public static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    public static final String AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth";
    public static final String TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";
    public static final String REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke";

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_ERROR_DESC_CHARS = 160;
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

    /**
     * Embedded RFC 8252 ephemeral 127.0.0.1 HTTP loopback receiver for Desktop OAuth clients.
     */
    public static final class LoopbackReceiver implements Closeable {

        private static final byte[] OK_HTML_BYTES = (
                "<!doctype html><html><head><meta charset=\"utf-8\"><title>Naru</title></head>"
                + "<body><h3>Naru</h3><p>Google Drive authentication complete. "
                + "You can close this browser tab and return to Naru.</p></body></html>"
        ).getBytes(StandardCharsets.UTF_8);
        private static final byte[] ERR_HTML_BYTES = (
                "<!doctype html><html><head><meta charset=\"utf-8\"><title>Naru</title></head>"
                + "<body><h3>Naru</h3><p>Google Drive authentication was cancelled or failed. "
                + "Return to Naru for details.</p></body></html>"
        ).getBytes(StandardCharsets.UTF_8);

        private final ServerSocket serverSocket;
        private final int port;
        private final String redirectUri;
        private volatile boolean closed;
        private volatile Socket activeClient;

        public LoopbackReceiver() throws IOException {
            this.serverSocket = new ServerSocket(0, 16, InetAddress.getByName(LOOPBACK_HOST));
            this.port = this.serverSocket.getLocalPort();
            this.redirectUri = loopbackRedirectUri(this.port);
        }

        public int getPort() {
            return port;
        }

        public int port() {
            return port;
        }

        public String getRedirectUri() {
            return redirectUri;
        }

        public String redirectUri() {
            return redirectUri;
        }

        public String awaitCallback(long timeoutMs) throws IOException {
            return awaitRedirectUri(timeoutMs, null);
        }

        public String awaitRedirectUri(long timeoutMs) throws IOException {
            return awaitRedirectUri(timeoutMs, null);
        }

        public String awaitRedirectUri(long timeoutMs, String expectedState) throws IOException {
            if (closed || serverSocket.isClosed()) {
                throw new IOException("LoopbackReceiver is closed");
            }
            long deadline = System.currentTimeMillis() + Math.max(1L, timeoutMs);
            while (!closed && !serverSocket.isClosed()) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) {
                    throw new SocketTimeoutException("Timed out waiting for OAuth loopback callback");
                }
                int soTimeout = remaining > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) remaining;
                serverSocket.setSoTimeout(soTimeout);
                Socket socket = serverSocket.accept();
                activeClient = socket;
                try (Socket client = socket) {
                    long connDeadline = Math.min(deadline, System.currentTimeMillis() + 2000L);
                    String target = readCallbackTarget(client, connDeadline);
                    if (target == null) {
                        writeHttpResponse(client.getOutputStream(),
                                "404 Not Found", "text/plain; charset=UTF-8",
                                "Not Found".getBytes(StandardCharsets.UTF_8));
                        continue;
                    }
                    int qIdx = target.indexOf('?');
                    String rawQuery = qIdx >= 0 ? target.substring(qIdx + 1) : "";
                    Map<String, String> qParams;
                    try {
                        qParams = parseQuery(rawQuery);
                    } catch (IllegalArgumentException badEnc) {
                        writeHttpResponse(client.getOutputStream(),
                                "400 Bad Request", "text/plain; charset=UTF-8",
                                "Malformed query encoding".getBytes(StandardCharsets.UTF_8));
                        continue;
                    }
                    if (expectedState != null && !expectedState.isEmpty()) {
                        String gotState = qParams.get("state");
                        if (!constantTimeEquals(expectedState, gotState)) {
                            writeHttpResponse(client.getOutputStream(),
                                    "400 Bad Request", "text/plain; charset=UTF-8",
                                    "Invalid OAuth state".getBytes(StandardCharsets.UTF_8));
                            continue;
                        }
                    }
                    String oauthErr = qParams.get("error");
                    boolean hasErr = oauthErr != null && !oauthErr.isEmpty();
                    writeHttpResponse(client.getOutputStream(),
                            "200 OK", "text/html; charset=UTF-8",
                            hasErr ? ERR_HTML_BYTES : OK_HTML_BYTES);
                    return "http://" + LOOPBACK_HOST + ":" + port + target;
                } catch (SocketTimeoutException ignored) {
                    // Ignore stalled pre-connect socket and keep waiting until deadline.
                } catch (IOException ignored) {
                    // Ignore transient browser pre-connect EOF/reset and keep waiting.
                } finally {
                    activeClient = null;
                }
            }
            throw new IOException("LoopbackReceiver closed before callback");
        }

        private static String readCallbackTarget(Socket client, long connDeadlineMs) throws IOException {
            InputStream in = client.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
            int total = 0;
            int prev3 = 0, prev2 = 0, prev1 = 0;
            boolean headerDone = false;
            while (total < MAX_HEADER_BYTES) {
                long rem = connDeadlineMs - System.currentTimeMillis();
                if (rem <= 0L) {
                    throw new SocketTimeoutException("Loopback header read deadline exceeded");
                }
                client.setSoTimeout((int) Math.min(rem, 2000L));
                int b = in.read();
                if (b < 0) {
                    break;
                }
                buf.write(b);
                total++;
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') {
                    headerDone = true;
                    break;
                }
                if (prev1 == '\n' && b == '\n') {
                    headerDone = true;
                    break;
                }
                prev3 = prev2;
                prev2 = prev1;
                prev1 = b;
            }
            if (total == 0) {
                return null;
            }
            if (!headerDone && total >= MAX_HEADER_BYTES) {
                return null;
            }
            String headers = new String(buf.toByteArray(), StandardCharsets.US_ASCII);
            int nl = headers.indexOf('\n');
            String requestLine = nl >= 0 ? headers.substring(0, nl) : headers;
            if (requestLine.endsWith("\r")) {
                requestLine = requestLine.substring(0, requestLine.length() - 1);
            }
            int sp1 = requestLine.indexOf(' ');
            if (sp1 <= 0) {
                return null;
            }
            String method = requestLine.substring(0, sp1);
            int sp2 = requestLine.indexOf(' ', sp1 + 1);
            String target = sp2 > sp1 ? requestLine.substring(sp1 + 1, sp2) : requestLine.substring(sp1 + 1);
            if (!"GET".equalsIgnoreCase(method)) {
                return null;
            }
            if (LOOPBACK_PATH.equals(target) || target.startsWith(LOOPBACK_PATH + "?")) {
                return target;
            }
            return null;
        }

        private static void writeHttpResponse(
                OutputStream out,
                String status,
                String contentType,
                byte[] body) throws IOException {
            String headers = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n"
                    + "\r\n";
            out.write(headers.getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        }

        @Override
        public void close() throws IOException {
            closed = true;
            Socket c = activeClient;
            activeClient = null;
            if (c != null) {
                try {
                    c.close();
                } catch (IOException ignored) {
                    // Best-effort close.
                }
            }
            serverSocket.close();
        }
    }

    public static String reverseClientIdRedirectUri(String clientId) {
        if (clientId == null) {
            return "";
        }
        String trimmed = clientId.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String lower = trimmed.toLowerCase(Locale.US);
        if (!lower.endsWith(GOOGLE_CLIENT_ID_SUFFIX) || trimmed.length() <= GOOGLE_CLIENT_ID_SUFFIX.length()) {
            return "";
        }
        String prefix = trimmed.substring(0, trimmed.length() - GOOGLE_CLIENT_ID_SUFFIX.length()).trim().toLowerCase(Locale.US);
        if (prefix.isEmpty() || !isSchemeSafeSuffix(prefix)) {
            return "";
        }
        return REVERSE_CLIENT_ID_PREFIX + prefix + ":" + EXPECTED_PATH;
    }

    public static String loopbackRedirectUri(int port) {
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid loopback port: " + port);
        }
        return "http://" + LOOPBACK_HOST + ":" + port + LOOPBACK_PATH;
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
        return extractAuthCode(uriString, expectedState, null);
    }

    public static String extractAuthCode(
            String uriString,
            String expectedState,
            String expectedRedirectUri) {
        if (uriString == null || uriString.trim().isEmpty()) {
            throw new IllegalArgumentException("Redirect URI is empty");
        }
        URI uri;
        try {
            uri = URI.create(uriString.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Malformed redirect URI", e);
        }
        validateRedirectUri(uri, expectedRedirectUri);

        Map<String, String> params = parseQuery(uri.getRawQuery());
        String state = params.get("state");
        if (!constantTimeEquals(expectedState, state)) {
            throw new SecurityException("OAuth CSRF state mismatch");
        }
        String error = params.get("error");
        if (error != null && !error.isEmpty()) {
            String safeErr = sanitizeErrorText(error);
            String desc = sanitizeErrorText(params.get("error_description"));
            throw new IllegalStateException("OAuth authorization failed: " + safeErr
                    + (!desc.isEmpty() ? " (" + desc + ")" : ""));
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
        return exchangeCode(tokenUrl, clientId, null, code, codeVerifier, redirectUri);
    }

    public static TokenResult exchangeCode(
            String tokenUrl,
            String clientId,
            String clientSecret,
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

        StringBuilder form = new StringBuilder();
        form.append("grant_type=authorization_code")
                .append("&client_id=").append(urlEnc(clientId.trim()))
                .append("&code=").append(urlEnc(code.trim()))
                .append("&code_verifier=").append(urlEnc(codeVerifier.trim()))
                .append("&redirect_uri=").append(urlEnc(effectiveRedirect));
        if (clientSecret != null && !clientSecret.trim().isEmpty()) {
            form.append("&client_secret=").append(urlEnc(clientSecret.trim()));
        }
        byte[] bodyBytes = form.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection http = (HttpURLConnection) URI.create(effectiveTokenUrl).toURL().openConnection();
        http.setRequestMethod("POST");
        http.setConnectTimeout(CONNECT_TIMEOUT_MS);
        http.setReadTimeout(READ_TIMEOUT_MS);
        http.setInstanceFollowRedirects(false);
        http.setDoOutput(true);
        http.setFixedLengthStreamingMode(bodyBytes.length);
        http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");

        try {
            try (OutputStream out = http.getOutputStream()) {
                out.write(bodyBytes);
            }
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
        } finally {
            http.disconnect();
        }
    }

    public static void revokeToken(String revokeUrl, String token) throws IOException {
        if (token == null || token.trim().isEmpty()) {
            return;
        }
        String effectiveUrl = (revokeUrl == null || revokeUrl.trim().isEmpty())
                ? REVOKE_ENDPOINT : revokeUrl.trim();
        byte[] bodyBytes = ("token=" + urlEnc(token.trim())).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection http = (HttpURLConnection) URI.create(effectiveUrl).toURL().openConnection();
        http.setRequestMethod("POST");
        http.setConnectTimeout(CONNECT_TIMEOUT_MS);
        http.setReadTimeout(READ_TIMEOUT_MS);
        http.setInstanceFollowRedirects(false);
        http.setDoOutput(true);
        http.setFixedLengthStreamingMode(bodyBytes.length);
        http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        try {
            try (OutputStream out = http.getOutputStream()) {
                out.write(bodyBytes);
            }
            http.getResponseCode();
        } finally {
            http.disconnect();
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || expected.isEmpty() || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String sanitizeErrorText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_ERROR_DESC_CHARS));
        for (int i = 0; i < raw.length() && sb.length() < MAX_ERROR_DESC_CHARS; i++) {
            char ch = raw.charAt(i);
            if (ch >= 0x20 && ch != 0x7F) {
                sb.append(ch);
            } else {
                sb.append(' ');
            }
        }
        return sb.toString().trim();
    }

    private static void validateRedirectUri(URI uri, String expectedRedirectUri) {
        String scheme = uri.getScheme();
        String host = uri.getHost();
        int port = uri.getPort();
        String path = uri.getPath();

        boolean isCustom = EXPECTED_SCHEME.equals(scheme)
                && EXPECTED_PATH.equals(path)
                && (host == null || host.isEmpty())
                && port == -1;
        boolean isOneDrive = EXPECTED_SCHEME.equals(scheme)
                && OneDriveClient.EXPECTED_HOST.equals(host)
                && OneDriveClient.EXPECTED_PATH.equals(path)
                && port == -1;
        boolean isReverse = scheme != null
                && scheme.startsWith(REVERSE_CLIENT_ID_PREFIX)
                && scheme.length() > REVERSE_CLIENT_ID_PREFIX.length()
                && EXPECTED_PATH.equals(path)
                && (host == null || host.isEmpty())
                && port == -1;
        boolean isLoopback = "http".equalsIgnoreCase(scheme)
                && LOOPBACK_HOST.equals(host)
                && port > 0
                && LOOPBACK_PATH.equals(path);

        if (!isCustom && !isOneDrive && !isReverse && !isLoopback) {
            throw new IllegalArgumentException(
                    "Unexpected redirect URI: scheme=" + scheme + " path=" + path);
        }

        if (expectedRedirectUri != null && !expectedRedirectUri.trim().isEmpty()) {
            URI expected;
            try {
                expected = URI.create(expectedRedirectUri.trim());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Malformed expected redirect URI", e);
            }
            boolean schemeOk = expected.getScheme() != null
                    && expected.getScheme().equalsIgnoreCase(scheme);
            boolean hostOk = sameNullableIgnoreCase(expected.getHost(), host);
            boolean portOk = expected.getPort() == port;
            boolean pathOk = sameNullableExact(expected.getPath(), path);
            if (!schemeOk || !hostOk || !portOk || !pathOk) {
                throw new IllegalArgumentException(
                        "Redirect URI mismatch: expected " + expectedRedirectUri.trim());
            }
        }
    }

    private static boolean isSchemeSafeSuffix(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z')
                    || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '.' || ch == '-' || ch == '+';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameNullableIgnoreCase(String a, String b) {
        if (a == null || a.isEmpty()) {
            return b == null || b.isEmpty();
        }
        return b != null && a.equalsIgnoreCase(b);
    }

    private static boolean sameNullableExact(String a, String b) {
        return a == null ? b == null : a.equals(b);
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
