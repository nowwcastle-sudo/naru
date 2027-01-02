package io.github.nowwcastle.naru;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java Microsoft Graph OneDrive AppFolder client using OAuth 2.0 PKCE (no client_secret).
 * Zero android.* or third-party dependencies; Java 8 / Android API 29+ compatible.
 */
public final class OneDriveClient {

    public static final String AUTH_ENDPOINT = "https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize";
    public static final String TOKEN_ENDPOINT = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token";
    public static final String GRAPH_BASE = "https://graph.microsoft.com/v1.0";
    public static final String REDIRECT_URI_CUSTOM = "io.github.nowwcastle.naru://onedrive/callback";
    public static final String EXPECTED_HOST = "onedrive";
    public static final String EXPECTED_PATH = "/callback";
    public static final String SCOPE = "Files.ReadWrite.AppFolder offline_access User.Read";

    public static final int SIMPLE_UPLOAD_MAX_BYTES = 4 * 1024 * 1024;
    // Microsoft Graph requires Content-Range upload chunks to be multiples of 320 KiB.
    public static final int UPLOAD_CHUNK_BYTES = 320 * 1024 * 10;

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int UPLOAD_TIMEOUT_MS = 120_000;
    private static final int MAX_READ_BYTES = 16 * 1024 * 1024;
    private static final long TOKEN_SKEW_MS = 60_000L;

    public interface TokenListener {
        void onRefreshTokenRotated(String newRefreshToken);
    }

    public static final class ChildItem {
        public final String id;
        public final String name;
        public final boolean folder;

        public ChildItem(String id, String name, boolean folder) {
            this.id = id;
            this.name = name;
            this.folder = folder;
        }
    }

    public interface SessionCallback {
        void onSessionCreated(String uploadUrl);
    }

    private final String clientId;
    private final String tokenEndpoint;
    private final String graphBase;
    private final TokenListener tokenListener;
    private String refreshToken;
    private String accessToken = "";
    private long accessExpiresAtMs = 0L;
    private boolean appRootReady = false;

    public OneDriveClient(String clientId, String refreshToken, TokenListener tokenListener) {
        this(clientId, refreshToken, TOKEN_ENDPOINT, GRAPH_BASE, tokenListener);
    }

    OneDriveClient(
            String clientId,
            String refreshToken,
            String tokenEndpoint,
            String graphBase,
            TokenListener tokenListener) {
        this.clientId = clientId == null ? "" : clientId.trim();
        this.refreshToken = refreshToken == null ? "" : refreshToken.trim();
        this.tokenEndpoint = (tokenEndpoint == null || tokenEndpoint.isEmpty()) ? TOKEN_ENDPOINT : tokenEndpoint;
        this.graphBase = stripTrailingSlash((graphBase == null || graphBase.isEmpty()) ? GRAPH_BASE : graphBase);
        this.tokenListener = tokenListener;
    }

    public static String buildAuthUrl(
            String clientId, String redirectUri, String codeChallenge, String state) {
        if (clientId == null || clientId.trim().isEmpty()) {
            throw new IllegalArgumentException("OneDrive Client ID is required.");
        }
        return AUTH_ENDPOINT
                + "?client_id=" + enc(clientId.trim())
                + "&response_type=code"
                + "&redirect_uri=" + enc(redirectUri)
                + "&response_mode=query"
                + "&scope=" + enc(SCOPE)
                + "&code_challenge=" + enc(codeChallenge)
                + "&code_challenge_method=S256"
                + "&state=" + enc(state);
    }

    public static OAuthPkce.TokenResult exchangeCode(
            String tokenEndpoint, String clientId, String code, String codeVerifier, String redirectUri)
            throws IOException {
        String form = "client_id=" + enc(clientId.trim())
                + "&grant_type=authorization_code"
                + "&code=" + enc(code)
                + "&redirect_uri=" + enc(redirectUri)
                + "&code_verifier=" + enc(codeVerifier)
                + "&scope=" + enc(SCOPE);
        return postTokenForm(tokenEndpoint == null ? TOKEN_ENDPOINT : tokenEndpoint, form);
    }

    public static OAuthPkce.TokenResult refreshAccessToken(
            String tokenEndpoint, String clientId, String refreshToken) throws IOException {
        String form = "client_id=" + enc(clientId.trim())
                + "&grant_type=refresh_token"
                + "&refresh_token=" + enc(refreshToken)
                + "&scope=" + enc(SCOPE);
        return postTokenForm(tokenEndpoint == null ? TOKEN_ENDPOINT : tokenEndpoint, form);
    }

    public static String fetchUserEmail(String graphBase, String accessToken) throws IOException {
        String base = stripTrailingSlash((graphBase == null || graphBase.isEmpty()) ? GRAPH_BASE : graphBase);
        HttpURLConnection conn = openConn(base + "/me?$select=mail,userPrincipalName", "GET", accessToken, READ_TIMEOUT_MS);
        try {
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                String body = readUtf8(conn.getInputStream());
                Map<String, Object> m = MiniJson.parseObject(body);
                String mail = MiniJson.str(m, "mail", "").trim();
                if (!mail.isEmpty()) {
                    return mail;
                }
                return MiniJson.str(m, "userPrincipalName", "").trim();
            }
            drainQuietly(conn.getErrorStream());
            throw new DriveException(code, "OneDrive /me lookup failed (HTTP " + code + ")", 0L);
        } finally {
            conn.disconnect();
        }
    }

    public static String encodeAppRootPath(String relPath) {
        String[] parts = (relPath == null ? "" : relPath).replace('\\', '/').split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String seg = parts[i].trim();
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                throw new IllegalArgumentException("Path traversal not allowed: " + relPath);
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(encPathSegment(seg));
        }
        return sb.toString();
    }

    public synchronized byte[] downloadBytes(String relPath) throws IOException {
        String url = graphBase + "/me/drive/special/approot:/" + encodeAppRootPath(relPath) + ":/content";
        for (int attempt = 0; attempt < 2; attempt++) {
            String tok = ensureAccessToken(attempt > 0);
            HttpURLConnection conn = openConn(url, "GET", tok, READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            try {
                int code = conn.getResponseCode();
                if (code == 404) {
                    drainQuietly(conn.getErrorStream());
                    return null;
                }
                if (code == 401 && attempt == 0) {
                    drainQuietly(conn.getErrorStream());
                    continue;
                }
                if (code >= 200 && code < 300) {
                    try (InputStream in = conn.getInputStream()) {
                        return readAllBytesCapped(in, MAX_READ_BYTES);
                    }
                }
                long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
                drainQuietly(conn.getErrorStream());
                throw new DriveException(code, "OneDrive download failed (HTTP " + code + ")", retryAfter);
            } finally {
                conn.disconnect();
            }
        }
        throw new DriveException(401, "OneDrive unauthorized", 0L);
    }

    public synchronized java.util.List<ChildItem> listChildren(String relFolder) throws IOException {
        java.util.List<ChildItem> out = new java.util.ArrayList<ChildItem>();
        String enc = encodeAppRootPath(relFolder);
        String nextUrl = enc.isEmpty()
                ? graphBase + "/me/drive/special/approot/children?$top=200&$select=id,name,folder"
                : graphBase + "/me/drive/special/approot:/" + enc + ":/children?$top=200&$select=id,name,folder";
        for (int page = 0; page < 50 && nextUrl != null && !nextUrl.isEmpty(); page++) {
            String fetchedNext = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                String tok = ensureAccessToken(attempt > 0);
                HttpURLConnection conn = openConn(nextUrl, "GET", tok, READ_TIMEOUT_MS);
                try {
                    int code = conn.getResponseCode();
                    if (code == 404) {
                        drainQuietly(conn.getErrorStream());
                        return out;
                    }
                    if (code == 401 && attempt == 0) {
                        drainQuietly(conn.getErrorStream());
                        continue;
                    }
                    if (code >= 200 && code < 300) {
                        Map<String, Object> m = MiniJson.parseObject(readUtf8(conn.getInputStream()));
                        List<Object> vals = MiniJson.list(m, "value");
                        if (vals != null) {
                            for (Object o : vals) {
                                if (o instanceof Map) {
                                    @SuppressWarnings("unchecked")
                                    Map<String, Object> im = (Map<String, Object>) o;
                                    String id = MiniJson.str(im, "id", "");
                                    String name = MiniJson.str(im, "name", "");
                                    boolean isDir = im.containsKey("folder") && im.get("folder") != null;
                                    if (!id.isEmpty() && !name.isEmpty()) {
                                        out.add(new ChildItem(id, name, isDir));
                                    }
                                }
                            }
                        }
                        fetchedNext = MiniJson.str(m, "@odata.nextLink", "").trim();
                        break;
                    }
                    long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
                    drainQuietly(conn.getErrorStream());
                    throw new DriveException(code, "OneDrive listChildren failed (HTTP " + code + ")", retryAfter);
                } finally {
                    conn.disconnect();
                }
            }
            nextUrl = fetchedNext;
        }
        return out;
    }

    public synchronized boolean downloadToFile(String relPath, File dst) throws IOException {
        String url = graphBase + "/me/drive/special/approot:/" + encodeAppRootPath(relPath) + ":/content";
        for (int attempt = 0; attempt < 2; attempt++) {
            String tok = ensureAccessToken(attempt > 0);
            HttpURLConnection conn = openConn(url, "GET", tok, UPLOAD_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            try {
                int code = conn.getResponseCode();
                if (code == 404) {
                    drainQuietly(conn.getErrorStream());
                    return false;
                }
                if (code == 401 && attempt == 0) {
                    drainQuietly(conn.getErrorStream());
                    continue;
                }
                if (code >= 200 && code < 300) {
                    try (InputStream in = conn.getInputStream();
                         java.io.FileOutputStream fos = new java.io.FileOutputStream(dst, false)) {
                        byte[] buf = new byte[64 * 1024];
                        int r;
                        while ((r = in.read(buf)) >= 0) {
                            if (r > 0) {
                                fos.write(buf, 0, r);
                            }
                        }
                        fos.getFD().sync();
                    }
                    return true;
                }
                long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
                drainQuietly(conn.getErrorStream());
                throw new DriveException(code, "OneDrive download failed (HTTP " + code + ")", retryAfter);
            } finally {
                conn.disconnect();
            }
        }
        throw new DriveException(401, "OneDrive unauthorized", 0L);
    }

    public synchronized void deleteItemById(String itemId) throws IOException {
        if (itemId == null || itemId.trim().isEmpty()) {
            return;
        }
        String url = graphBase + "/me/drive/items/" + encPathSegment(itemId.trim());
        for (int attempt = 0; attempt < 2; attempt++) {
            String tok = ensureAccessToken(attempt > 0);
            HttpURLConnection conn = openConn(url, "DELETE", tok, READ_TIMEOUT_MS);
            try {
                int code = conn.getResponseCode();
                if (code == 401 && attempt == 0) {
                    drainQuietly(conn.getErrorStream());
                    continue;
                }
                if (code == 404 || code == 200 || code == 204) {
                    drainQuietly(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                    return;
                }
                drainQuietly(conn.getErrorStream());
                throw new DriveException(code, "OneDrive delete failed (HTTP " + code + ")", 0L);
            } finally {
                conn.disconnect();
            }
        }
    }

    private void ensureAppRoot(boolean force) throws IOException {
        if (appRootReady && !force) {
            return;
        }
        String url = graphBase + "/me/drive/special/approot";
        for (int attempt = 0; attempt < 2; attempt++) {
            String tok = ensureAccessToken(attempt > 0);
            HttpURLConnection conn = openConn(url, "GET", tok, READ_TIMEOUT_MS);
            try {
                int code = conn.getResponseCode();
                if (code == 401 && attempt == 0) {
                    drainQuietly(conn.getErrorStream());
                    continue;
                }
                if (code >= 200 && code < 300) {
                    drainQuietly(conn.getInputStream());
                    appRootReady = true;
                    return;
                }
                long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
                drainQuietly(conn.getErrorStream());
                throw new DriveException(code, "OneDrive approot init failed (HTTP " + code + ")", retryAfter);
            } finally {
                conn.disconnect();
            }
        }
        throw new DriveException(401, "OneDrive unauthorized", 0L);
    }

    public synchronized void putSmallBytes(String relPath, String contentType, byte[] data) throws IOException {
        byte[] body = data == null ? new byte[0] : data;
        ensureAppRoot(false);
        String url = graphBase + "/me/drive/special/approot:/" + encodeAppRootPath(relPath) + ":/content";
        boolean retriedAppRoot = false;
        for (int attempt = 0; attempt < 3; attempt++) {
            String tok = ensureAccessToken(attempt > 0 && !retriedAppRoot);
            HttpURLConnection conn = openConn(url, "PUT", tok, UPLOAD_TIMEOUT_MS);
            try {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                conn.setRequestProperty("Content-Type",
                        contentType == null ? "application/octet-stream" : contentType);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
                int code = conn.getResponseCode();
                if (code == 401 && attempt == 0) {
                    drainQuietly(conn.getErrorStream());
                    continue;
                }
                if (code == 404 && !retriedAppRoot) {
                    drainQuietly(conn.getErrorStream());
                    retriedAppRoot = true;
                    ensureAppRoot(true);
                    continue;
                }
                if (code >= 200 && code < 300) {
                    drainQuietly(conn.getInputStream());
                    return;
                }
                long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
                drainQuietly(conn.getErrorStream());
                throw new DriveException(code, "OneDrive PUT failed (HTTP " + code + ")", retryAfter);
            } finally {
                conn.disconnect();
            }
        }
        throw new DriveException(401, "OneDrive unauthorized", 0L);
    }

    public synchronized void uploadFileResumable(
            String relPath, File file, String existingSessionUri, SessionCallback callback) throws IOException {
        if (file == null || !file.isFile()) {
            throw new DriveException(DriveException.LOCAL, "OneDrive upload file missing", 0L);
        }
        long total = file.length();
        if (total == 0L) {
            putSmallBytes(relPath, "application/octet-stream", new byte[0]);
            return;
        }
        String uploadUrl = existingSessionUri;
        long offset = 0L;
        if (uploadUrl != null && !uploadUrl.isEmpty()) {
            offset = querySessionNextOffset(uploadUrl);
            if (offset < 0L) {
                uploadUrl = null;
                offset = 0L;
            } else if (offset >= total) {
                return;
            }
        }
        if (uploadUrl == null || uploadUrl.isEmpty()) {
            uploadUrl = createUploadSession(relPath);
            if (callback != null) {
                callback.onSessionCreated(uploadUrl);
            }
            offset = 0L;
        }
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            long skipped = 0L;
            while (skipped < offset) {
                long s = in.skip(offset - skipped);
                if (s <= 0L) {
                    if (in.read() < 0) {
                        throw new DriveException(DriveException.LOCAL, "Unexpected EOF seeking upload offset", 0L);
                    }
                    skipped++;
                } else {
                    skipped += s;
                }
            }
            byte[] buf = new byte[UPLOAD_CHUNK_BYTES];
            long pos = offset;
            while (pos < total) {
                int want = (int) Math.min(buf.length, total - pos);
                int got = 0;
                while (got < want) {
                    int r = in.read(buf, got, want - got);
                    if (r < 0) {
                        break;
                    }
                    got += r;
                }
                if (got <= 0) {
                    break;
                }
                putChunk(uploadUrl, buf, got, pos, total);
                pos += got;
            }
        }
    }

    private String createUploadSession(String relPath) throws IOException {
        ensureAppRoot(false);
        String url = graphBase + "/me/drive/special/approot:/" + encodeAppRootPath(relPath) + ":/createUploadSession";
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("@microsoft.graph.conflictBehavior", "replace");
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("item", item);
        byte[] body = MiniJson.stringify(payload).getBytes(StandardCharsets.UTF_8);

        for (int attempt = 0; attempt < 2; attempt++) {
            String tok = ensureAccessToken(attempt > 0);
            HttpURLConnection conn = openConn(url, "POST", tok, READ_TIMEOUT_MS);
            try {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
                int code = conn.getResponseCode();
                if (code == 401 && attempt == 0) {
                    drainQuietly(conn.getErrorStream());
                    continue;
                }
                if (code >= 200 && code < 300) {
                    Map<String, Object> resp = MiniJson.parseObject(readUtf8(conn.getInputStream()));
                    String uploadUrl = MiniJson.str(resp, "uploadUrl", "").trim();
                    if (uploadUrl.isEmpty()) {
                        throw new DriveException(502, "OneDrive createUploadSession missing uploadUrl", 0L);
                    }
                    return uploadUrl;
                }
                long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
                drainQuietly(conn.getErrorStream());
                throw new DriveException(code, "OneDrive createUploadSession failed (HTTP " + code + ")", retryAfter);
            } finally {
                conn.disconnect();
            }
        }
        throw new DriveException(401, "OneDrive unauthorized", 0L);
    }

    private long querySessionNextOffset(String uploadUrl) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("GET");
        try {
            int code = conn.getResponseCode();
            if (code == 404 || code == 410) {
                drainQuietly(conn.getErrorStream());
                return -1L;
            }
            if (code >= 200 && code < 300) {
                Map<String, Object> m = MiniJson.parseObject(readUtf8(conn.getInputStream()));
                Object ranges = m.get("nextExpectedRanges");
                if (ranges instanceof List && !((List<?>) ranges).isEmpty()) {
                    String first = String.valueOf(((List<?>) ranges).get(0)).trim();
                    int dash = first.indexOf('-');
                    String startStr = dash >= 0 ? first.substring(0, dash) : first;
                    return Long.parseLong(startStr.trim());
                }
                return 0L;
            }
            drainQuietly(conn.getErrorStream());
            return -1L;
        } catch (NumberFormatException ignored) {
            return -1L;
        } finally {
            conn.disconnect();
        }
    }

    private void putChunk(String uploadUrl, byte[] buf, int len, long start, long total) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(UPLOAD_TIMEOUT_MS);
        conn.setRequestMethod("PUT");
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(len);
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        long end = start + len - 1L;
        conn.setRequestProperty("Content-Range", "bytes " + start + "-" + end + "/" + total);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(buf, 0, len);
            }
            int code = conn.getResponseCode();
            if (code == 200 || code == 201 || code == 202 || code == 204) {
                drainQuietly(conn.getInputStream());
                return;
            }
            long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
            drainQuietly(conn.getErrorStream());
            throw new DriveException(code, "OneDrive chunk PUT failed (HTTP " + code + ")", retryAfter);
        } finally {
            conn.disconnect();
        }
    }

    private String ensureAccessToken(boolean forceRefresh) throws IOException {
        long now = System.currentTimeMillis();
        if (!forceRefresh && !accessToken.isEmpty() && now < accessExpiresAtMs - TOKEN_SKEW_MS) {
            return accessToken;
        }
        OAuthPkce.TokenResult tr = refreshAccessToken(tokenEndpoint, clientId, refreshToken);
        this.accessToken = tr.accessToken;
        this.accessExpiresAtMs = now + Math.max(60L, tr.expiresInSec) * 1000L;
        if (tr.refreshToken != null && !tr.refreshToken.isEmpty() && !tr.refreshToken.equals(this.refreshToken)) {
            this.refreshToken = tr.refreshToken;
            if (tokenListener != null) {
                tokenListener.onRefreshTokenRotated(tr.refreshToken);
            }
        }
        return this.accessToken;
    }

    private static OAuthPkce.TokenResult postTokenForm(String tokenEndpoint, String formBody) throws IOException {
        byte[] bytes = formBody.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(tokenEndpoint).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(bytes.length);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                Map<String, Object> m = MiniJson.parseObject(readUtf8(conn.getInputStream()));
                String access = MiniJson.str(m, "access_token", "");
                if (access.isEmpty()) {
                    throw new DriveException(502, "OneDrive token response missing access_token", 0L);
                }
                return new OAuthPkce.TokenResult(
                        access,
                        MiniJson.str(m, "refresh_token", ""),
                        MiniJson.lng(m, "expires_in", 3600L),
                        MiniJson.str(m, "token_type", "Bearer"),
                        MiniJson.str(m, "scope", SCOPE));
            }
            String errBody = readUtf8Quietly(conn.getErrorStream());
            String errMsg = "OneDrive token error (HTTP " + code + ")";
            try {
                Map<String, Object> em = MiniJson.parseObject(errBody);
                String d = MiniJson.str(em, "error_description", MiniJson.str(em, "error", ""));
                if (!d.isEmpty()) {
                    errMsg = errMsg + ": " + EventRules.clip(d, 160);
                }
            } catch (IllegalArgumentException ignored) {
                // Keep generic message.
            }
            throw new DriveException(code, errMsg, 0L);
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openConn(String url, String method, String accessToken, int readTimeoutMs)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("User-Agent", "Naru/2.1");
        return conn;
    }

    private static String stripTrailingSlash(String s) {
        String out = s;
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (IOException e) {
            return s == null ? "" : s;
        }
    }

    private static String encPathSegment(String s) {
        return enc(s).replace("+", "%20");
    }

    private static String readUtf8(InputStream in) throws IOException {
        return new String(readAllBytesCapped(in, MAX_READ_BYTES), StandardCharsets.UTF_8);
    }

    private static String readUtf8Quietly(InputStream in) {
        if (in == null) {
            return "";
        }
        try {
            return readUtf8(in);
        } catch (IOException ignored) {
            return "";
        }
    }

    private static byte[] readAllBytesCapped(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        int r;
        while ((r = in.read(buf)) >= 0) {
            if (r == 0) {
                continue;
            }
            total += r;
            if (total > maxBytes) {
                throw new IOException("OneDrive response exceeded max size limit");
            }
            bos.write(buf, 0, r);
        }
        return bos.toByteArray();
    }

    private static void drainQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            byte[] buf = new byte[4096];
            while (in.read(buf) >= 0) {
                // discard
            }
        } catch (IOException ignored) {
            // ignore
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }
}
