package io.github.nowwcastle.naru;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Pure-Java Google Drive REST v3 client (PKCE secret-less refresh, resumable 308 upload,
 * file download, 401->410 session expiry, 403 rateLimitExceeded->429, 409 idempotency).
 * Zero android.* or org.json.* dependencies; Java 8 / Android API 29+ compatible.
 */
public final class DriveClient {

    public static final String DEFAULT_API_BASE = "https://www.googleapis.com";
    public static final String DEFAULT_TOKEN_URL = "https://oauth2.googleapis.com/token";
    public static final String FOLDER_MIME = "application/vnd.google-apps.folder";

    static final int CONNECT_TIMEOUT_MS = 10_000;
    static final int READ_TIMEOUT_MS = 60_000;
    static final int COPY_BUFFER = 65_536;
    static final int ID_POOL = 50;
    static final int MAX_BODY_BYTES = 256 * 1024;
    static final int MAX_DOWNLOAD_BYTES = 16 * 1024 * 1024;
    static final long TOKEN_SKEW_MS = 5L * 60_000L;

    private static final Pattern RATE_LIMIT_REASON =
            Pattern.compile("(?:user)?rateLimitExceeded", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_FILE_ID = Pattern.compile("^[A-Za-z0-9_-]+$");

    private final String apiBase;
    private final String tokenUrl;
    private final String refreshToken;
    private final String clientId;
    private final String clientSecret;
    private final ArrayDeque<String> idPool = new ArrayDeque<String>();

    private String accessToken;
    private long expiresAtMs;

    public static final class TokenResponse {
        public final String accessToken;
        public final String refreshToken;
        public final long expiresInSec;

        public TokenResponse(String accessToken, String refreshToken, long expiresInSec) {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiresInSec = expiresInSec;
        }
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

    public static final class FileMeta {
        public final String id;
        public final String modifiedTime;
        public final String version;
        public final long size;
        public final boolean trashed;

        public FileMeta(String id, String modifiedTime, String version, long size, boolean trashed) {
            this.id = id;
            this.modifiedTime = modifiedTime;
            this.version = version;
            this.size = size;
            this.trashed = trashed;
        }
    }

    public DriveClient(String refreshToken, String clientId) {
        this(DEFAULT_API_BASE, DEFAULT_TOKEN_URL, refreshToken, clientId, "");
    }

    public DriveClient(String refreshToken, String clientId, String clientSecret) {
        this(DEFAULT_API_BASE, DEFAULT_TOKEN_URL, refreshToken, clientId, clientSecret);
    }

    public DriveClient(String apiBase, String tokenUrl, String refreshToken, String clientId) {
        this(apiBase, tokenUrl, refreshToken, clientId, "");
    }

    public DriveClient(
            String apiBase,
            String tokenUrl,
            String refreshToken,
            String clientId,
            String clientSecret) {
        this.apiBase = stripTrailingSlash(apiBase == null || apiBase.trim().isEmpty() ? DEFAULT_API_BASE : apiBase.trim());
        this.tokenUrl = (tokenUrl == null || tokenUrl.trim().isEmpty()) ? DEFAULT_TOKEN_URL : tokenUrl.trim();
        this.refreshToken = refreshToken == null ? "" : refreshToken;
        this.clientId = clientId == null ? "" : clientId;
        this.clientSecret = clientSecret == null ? "" : clientSecret.trim();
    }

    public TokenResponse refreshAccessToken() throws IOException {
        return refreshAccessToken(this.refreshToken, this.clientId, this.clientSecret);
    }

    public TokenResponse refreshAccessToken(String refreshToken, String clientId) throws IOException {
        return refreshAccessToken(refreshToken, clientId, this.clientSecret);
    }

    public TokenResponse refreshAccessToken(
            String refreshToken,
            String clientId,
            String clientSecret) throws IOException {
        if (refreshToken == null || refreshToken.trim().isEmpty()
                || clientId == null || clientId.trim().isEmpty()) {
            throw new DriveException(401, "missing refresh_token or client_id", 0L);
        }
        StringBuilder form = new StringBuilder();
        form.append("grant_type=refresh_token")
                .append("&client_id=").append(urlEnc(clientId.trim()))
                .append("&refresh_token=").append(urlEnc(refreshToken.trim()));
        if (clientSecret != null && !clientSecret.trim().isEmpty()) {
            form.append("&client_secret=").append(urlEnc(clientSecret.trim()));
        }
        Reply r = exchange(open("POST", tokenUrl), "application/x-www-form-urlencoded; charset=UTF-8",
                form.toString().getBytes(StandardCharsets.UTF_8));
        if (r.status == 400 || r.status == 401) {
            throw new DriveException(401, extractErrorReason(r.body, "invalid_grant"), 0L);
        }
        if (r.status != 200) {
            throw r.toException();
        }
        Map<String, Object> obj = parseObjectSafe(r.body);
        if (obj == null) {
            throw new DriveException(500, "invalid token JSON", 0L);
        }
        String token = MiniJson.str(obj, "access_token", "");
        if (token.isEmpty()) {
            throw new DriveException(401, "missing access_token", 0L);
        }
        long expiresIn = MiniJson.lng(obj, "expires_in", 3600L);
        String newRefresh = MiniJson.str(obj, "refresh_token", "");
        synchronized (this) {
            this.accessToken = token;
            this.expiresAtMs = System.currentTimeMillis() + Math.max(0L, expiresIn) * 1000L;
        }
        return new TokenResponse(token, newRefresh, expiresIn);
    }

    public String getAboutEmail() throws IOException {
        Reply r = call("GET", "/drive/v3/about?fields=" + urlEnc("user(emailAddress)"), null);
        Map<String, Object> obj = parseObjectSafe(r.body);
        Map<String, Object> user = MiniJson.map(obj, "user");
        return MiniJson.str(user, "emailAddress", null);
    }

    public static String fetchAboutEmailWithAccessToken(String apiBase, String accessToken) throws IOException {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            return null;
        }
        String base = stripTrailingSlash(
                apiBase == null || apiBase.trim().isEmpty() ? DEFAULT_API_BASE : apiBase.trim());
        String path = "/drive/v3/about?fields=" + urlEnc("user(emailAddress)");
        HttpURLConnection http = open("GET", base + path);
        http.setRequestProperty("Authorization", "Bearer " + accessToken.trim());
        Reply r = exchange(http, null, null);
        if (r.status / 100 != 2) {
            throw r.toException();
        }
        Map<String, Object> obj = parseObjectSafe(r.body);
        Map<String, Object> user = MiniJson.map(obj, "user");
        return MiniJson.str(user, "emailAddress", null);
    }

    public synchronized String newId() throws IOException {
        if (idPool.isEmpty()) {
            Reply r = call("GET", "/drive/v3/files/generateIds?count=" + ID_POOL + "&space=drive&fields=ids", null);
            Map<String, Object> obj = parseObjectSafe(r.body);
            List<Object> ids = MiniJson.list(obj, "ids");
            if (ids != null) {
                for (Object item : ids) {
                    if (item instanceof String && !((String) item).isEmpty()) {
                        idPool.add((String) item);
                    }
                }
            }
            if (idPool.isEmpty()) {
                throw new IOException("Drive generateIds returned no IDs");
            }
        }
        return idPool.remove();
    }

    public String findFolder(String parentId, String name) throws IOException {
        String q = "name = " + DriveRules.queryLiteral(name)
                + " and " + DriveRules.queryLiteral(parentId) + " in parents"
                + " and mimeType = '" + FOLDER_MIME + "'"
                + " and trashed = false";
        return findFirstByQuery(q);
    }

    public String findFile(String parentId, String name) throws IOException {
        String q = "name = " + DriveRules.queryLiteral(name)
                + " and " + DriveRules.queryLiteral(parentId) + " in parents"
                + " and mimeType != '" + FOLDER_MIME + "'"
                + " and trashed = false";
        return findFirstByQuery(q);
    }

    public String createFolder(String parentId, String name) throws IOException {
        String id = newId();
        createFolder(id, parentId, name);
        return id;
    }

    public void createFolder(String id, String parentId, String name) throws IOException {
        try {
            call("POST", "/drive/v3/files?fields=id", metadataJson(id, parentId, name, FOLDER_MIME, 0L));
        } catch (DriveException e) {
            if (!e.isConflict()) {
                throw e;
            }
        }
    }

    public FileMeta getFileMeta(String fileId) throws IOException {
        String safeId = requireSafeFileId(fileId);
        String path = "/drive/v3/files/" + urlEnc(safeId) + "?fields="
                + urlEnc("id,modifiedTime,version,size,trashed");
        Reply r = call("GET", path, null);
        Map<String, Object> obj = parseObjectSafe(r.body);
        if (obj == null) {
            throw new DriveException(500, "invalid file metadata JSON", 0L);
        }
        String id = MiniJson.str(obj, "id", safeId);
        String modifiedTime = MiniJson.str(obj, "modifiedTime", "");
        String version = extractStringOrNumber(obj, "version");
        long size = extractLong(obj, "size");
        boolean trashed = MiniJson.bool(obj, "trashed", false);
        return new FileMeta(id, modifiedTime, version, size, trashed);
    }

    public byte[] downloadFile(String fileId) throws IOException {
        String safeId = requireSafeFileId(fileId);
        String path = "/drive/v3/files/" + urlEnc(safeId) + "?alt=media";
        String used = token(null);
        RawReply r = sendRaw("GET", path, used);
        if (r.status == 401) {
            r = sendRaw("GET", path, token(used));
        }
        if (r.status / 100 != 2) {
            String errBody = new String(r.bytes, StandardCharsets.UTF_8);
            throw new Reply(r.status, errBody, null, r.retryAfterMs).toException();
        }
        if (r.bytes.length > MAX_DOWNLOAD_BYTES) {
            throw new DriveException(
                    DriveException.LOCAL,
                    "Remote file exceeds max download size (" + MAX_DOWNLOAD_BYTES + " bytes)",
                    0L);
        }
        return r.bytes;
    }

    public List<ChildItem> listChildren(String parentId) throws IOException {
        String safeParent = requireSafeFileId(parentId);
        List<ChildItem> out = new java.util.ArrayList<ChildItem>();
        String pageToken = "";
        for (int page = 0; page < 50; page++) {
            String q = DriveRules.queryLiteral(safeParent) + " in parents and trashed = false";
            String path = "/drive/v3/files?pageSize=200&fields="
                    + urlEnc("nextPageToken,files(id,name,mimeType)")
                    + "&q=" + urlEnc(q);
            if (!pageToken.isEmpty()) {
                path = path + "&pageToken=" + urlEnc(pageToken);
            }
            Reply r = call("GET", path, null);
            Map<String, Object> obj = parseObjectSafe(r.body);
            List<Object> files = MiniJson.list(obj, "files");
            if (files != null) {
                for (Object item : files) {
                    if (item instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = (Map<String, Object>) item;
                        String id = MiniJson.str(m, "id", "");
                        String name = MiniJson.str(m, "name", "");
                        String mime = MiniJson.str(m, "mimeType", "");
                        if (!id.isEmpty() && !name.isEmpty()) {
                            out.add(new ChildItem(id, name, FOLDER_MIME.equals(mime)));
                        }
                    }
                }
            }
            String next = obj == null ? "" : MiniJson.str(obj, "nextPageToken", "").trim();
            if (next.isEmpty()) {
                break;
            }
            pageToken = next;
        }
        return out;
    }

    public void downloadToFile(String fileId, java.io.File dst) throws IOException {
        String safeId = requireSafeFileId(fileId);
        String path = "/drive/v3/files/" + urlEnc(safeId) + "?alt=media";
        for (int attempt = 0; attempt < 2; attempt++) {
            String bearer = token(attempt == 0 ? null : accessToken);
            HttpURLConnection http = open("GET", apiBase + path);
            http.setRequestProperty("Authorization", "Bearer " + bearer);
            try {
                int status = http.getResponseCode();
                if (status == 401 && attempt == 0) {
                    continue;
                }
                if (status / 100 != 2) {
                    InputStream errIn = http.getErrorStream();
                    String errBody = "";
                    if (errIn != null) {
                        try (InputStream s = errIn) {
                            errBody = new String(DriveRules.readUpTo(s, MAX_BODY_BYTES), StandardCharsets.UTF_8);
                        }
                    }
                    throw new Reply(status, errBody, null,
                            EventRules.retryAfterMs(http.getHeaderField("Retry-After"))).toException();
                }
                try (InputStream in = http.getInputStream();
                     java.io.FileOutputStream fos = new java.io.FileOutputStream(dst, false)) {
                    byte[] buf = new byte[COPY_BUFFER];
                    int r;
                    while ((r = in.read(buf)) >= 0) {
                        if (r > 0) {
                            fos.write(buf, 0, r);
                        }
                    }
                    fos.getFD().sync();
                }
                return;
            } finally {
                http.disconnect();
            }
        }
        throw new DriveException(401, "Drive download unauthorized", 0L);
    }

    public void uploadFile(String sessionUri, java.io.File src) throws IOException {
        long total = src.length();
        long offset = 0L;
        for (int tries = 0; tries < 8; tries++) {
            long res;
            try (java.io.FileInputStream fis = new java.io.FileInputStream(src)) {
                res = put(sessionUri, fis, total, offset, 0);
            }
            if (res == -1L) {
                return;
            }
            if (res <= offset || res > total) {
                throw new DriveException(DriveException.LOCAL,
                        "Resumable upload stalled at offset " + offset + " -> " + res, 0L);
            }
            offset = res;
        }
        throw new DriveException(DriveException.LOCAL, "Resumable upload exceeded max retries", 0L);
    }

    public void deleteFilePermanently(String fileId) throws IOException {
        String safeId = requireSafeFileId(fileId);
        String path = "/drive/v3/files/" + urlEnc(safeId);
        String used = token(null);
        Reply r = send("DELETE", path, null, used);
        if (r.status == 401) {
            r = send("DELETE", path, null, token(used));
        }
        if (r.status == 404 || r.status == 200 || r.status == 204) {
            return;
        }
        throw r.toException();
    }

    public String startCreate(String id, String parentId, String name, String mimeType, long totalBytes)
            throws IOException {
        return startCreate(id, parentId, name, mimeType, 0L, totalBytes);
    }

    public String startCreate(
            String id,
            String parentId,
            String name,
            String mimeType,
            long modifiedMs,
            long totalBytes) throws IOException {
        Reply r = call(
                "POST",
                "/upload/drive/v3/files?uploadType=resumable&fields=id",
                metadataJson(id, parentId, name, mimeType, modifiedMs),
                "X-Upload-Content-Type", mimeType,
                "X-Upload-Content-Length", String.valueOf(totalBytes)
        );
        if (r.location == null || r.location.isEmpty()) {
            throw new IOException("Missing Location header on resumable create");
        }
        validateSessionUri(r.location);
        return r.location;
    }

    public String startUpdate(String fileId, String mimeType, long totalBytes) throws IOException {
        return startUpdate(fileId, mimeType, 0L, totalBytes);
    }

    public String startUpdate(String fileId, String mimeType, long modifiedMs, long totalBytes)
            throws IOException {
        String safeId = requireSafeFileId(fileId);
        String body = modifiedMs <= 0L
                ? "{}"
                : MiniJson.obj("modifiedTime", DriveRules.isoUtc(modifiedMs));
        Reply r = call(
                "POST",
                "/upload/drive/v3/files/" + urlEnc(safeId) + "?uploadType=resumable&fields=id",
                body,
                "X-HTTP-Method-Override", "PATCH",
                "X-Upload-Content-Type", mimeType,
                "X-Upload-Content-Length", String.valueOf(totalBytes)
        );
        if (r.location == null || r.location.isEmpty()) {
            throw new IOException("Missing Location header on resumable update");
        }
        validateSessionUri(r.location);
        return r.location;
    }

    /**
     * Uploads [offset, totalBytes) to sessionUri in chunks of chunkSize (or all remaining if chunkSize <= 0).
     * When in == null, queries upload status via Content-Range: bytes * / totalBytes.
     *
     * @return -1L if upload completed (200/201), or server-acknowledged byte count (>= 0) on 308 resume.
     */
    public long put(String sessionUri, InputStream in, long totalBytes, long offset, int chunkSize)
            throws IOException {
        validateSessionUri(sessionUri);
        if (in == null) {
            HttpURLConnection http = open("PUT", sessionUri);
            http.setDoOutput(true);
            http.setFixedLengthStreamingMode(0);
            http.setRequestProperty("Content-Range", totalBytes >= 0L ? "bytes */" + totalBytes : "bytes */*");
            Reply r = exchange(http, null, null);
            return handlePutReply(r, 0L, totalBytes);
        }
        if (totalBytes == 0L) {
            HttpURLConnection http = open("PUT", sessionUri);
            http.setDoOutput(true);
            http.setFixedLengthStreamingMode(0);
            http.setRequestProperty("Content-Range", "bytes */0");
            Reply r = exchange(http, null, null);
            return handlePutReply(r, 0L, 0L);
        }
        if (offset < 0L || offset >= totalBytes) {
            throw new IllegalArgumentException("Invalid offset " + offset + " for totalBytes " + totalBytes);
        }
        try {
            DriveRules.skipFully(in, offset);
        } catch (IOException e) {
            throw new DriveException(DriveException.LOCAL, "skip failed: " + e.getMessage(), 0L);
        }

        long cur = offset;
        byte[] copyBuf = new byte[COPY_BUFFER];
        while (cur < totalBytes) {
            long remaining = totalBytes - cur;
            long len = (chunkSize > 0 && chunkSize < remaining) ? chunkSize : remaining;

            HttpURLConnection http = open("PUT", sessionUri);
            http.setDoOutput(true);
            http.setFixedLengthStreamingMode(len);
            http.setRequestProperty("Content-Range", DriveRules.contentRange(cur, len, totalBytes));
            Reply r = streamUpload(http, in, len, copyBuf);
            long res = handlePutReply(r, cur + len, totalBytes);
            if (res == -1L) {
                return -1L;
            }
            if (res != cur + len) {
                return res;
            }
            cur = res;
        }
        return -1L;
    }

    private long handlePutReply(Reply r, long expectedEnd, long totalBytes) throws IOException {
        if (r.status == 200 || r.status == 201) {
            return -1L;
        }
        if (r.status == 308) {
            return DriveRules.receivedBytes(r.range);
        }
        if (r.status == 401) {
            throw new DriveException(410, "upload session expired", 0L);
        }
        if (r.status / 100 != 2) {
            throw r.toException();
        }
        return expectedEnd >= totalBytes ? -1L : expectedEnd;
    }

    private String findFirstByQuery(String q) throws IOException {
        String path = "/drive/v3/files?pageSize=1&orderBy=createdTime&fields="
                + urlEnc("files(id)") + "&q=" + urlEnc(q);
        Reply r = call("GET", path, null);
        Map<String, Object> obj = parseObjectSafe(r.body);
        List<Object> files = MiniJson.list(obj, "files");
        if (files == null || files.isEmpty()) {
            return null;
        }
        Object first = files.get(0);
        if (first instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) first;
            return MiniJson.str(m, "id", null);
        }
        return null;
    }

    private Reply call(String method, String path, String json, String... headers) throws IOException {
        String used = token(null);
        Reply r = send(method, path, json, used, headers);
        if (r.status == 401) {
            r = send(method, path, json, token(used), headers);
        }
        if (r.status / 100 != 2) {
            throw r.toException();
        }
        return r;
    }

    private Reply send(String method, String path, String json, String bearer, String... headers)
            throws IOException {
        HttpURLConnection http = open(method, apiBase + path);
        http.setRequestProperty("Authorization", "Bearer " + bearer);
        for (int i = 0; i + 1 < headers.length; i += 2) {
            String hk = headers[i];
            String hv = headers[i + 1];
            if (hv != null && (hv.indexOf('\r') >= 0 || hv.indexOf('\n') >= 0)) {
                throw new IllegalArgumentException("Header value contains CRLF for " + hk);
            }
            http.setRequestProperty(hk, hv);
        }
        byte[] payload = json == null ? null : json.getBytes(StandardCharsets.UTF_8);
        return exchange(http, json == null ? null : "application/json; charset=UTF-8", payload);
    }

    private RawReply sendRaw(String method, String path, String bearer) throws IOException {
        HttpURLConnection http = open(method, apiBase + path);
        http.setRequestProperty("Authorization", "Bearer " + bearer);
        try {
            int status = http.getResponseCode();
            InputStream in = status < 400 ? http.getInputStream() : http.getErrorStream();
            byte[] bytes = new byte[0];
            if (in != null) {
                try (InputStream s = in) {
                    int cap = status < 400 ? (MAX_DOWNLOAD_BYTES + 1) : MAX_BODY_BYTES;
                    bytes = DriveRules.readUpTo(s, cap);
                }
            }
            return new RawReply(status, bytes, EventRules.retryAfterMs(http.getHeaderField("Retry-After")));
        } finally {
            http.disconnect();
        }
    }

    private synchronized String token(String stale) throws IOException {
        if (accessToken == null
                || accessToken.equals(stale)
                || System.currentTimeMillis() >= expiresAtMs - TOKEN_SKEW_MS) {
            refreshAccessToken(this.refreshToken, this.clientId, this.clientSecret);
        }
        return accessToken;
    }

    private static HttpURLConnection open(String method, String url) throws IOException {
        HttpURLConnection http = (HttpURLConnection) URI.create(url).toURL().openConnection();
        http.setRequestMethod(method);
        http.setConnectTimeout(CONNECT_TIMEOUT_MS);
        http.setReadTimeout(READ_TIMEOUT_MS);
        http.setInstanceFollowRedirects(false);
        return http;
    }

    private static Reply exchange(HttpURLConnection http, String contentType, byte[] body)
            throws IOException {
        try {
            if (body != null) {
                http.setDoOutput(true);
                http.setFixedLengthStreamingMode(body.length);
                if (contentType != null) {
                    http.setRequestProperty("Content-Type", contentType);
                }
                try (OutputStream out = http.getOutputStream()) {
                    out.write(body);
                }
            }
            return readReply(http);
        } finally {
            http.disconnect();
        }
    }

    private static Reply streamUpload(HttpURLConnection http, InputStream in, long len, byte[] buf)
            throws IOException {
        try {
            try (OutputStream out = http.getOutputStream()) {
                long left = len;
                while (left > 0L) {
                    int r;
                    try {
                        r = in.read(buf, 0, (int) Math.min(buf.length, left));
                    } catch (IOException e) {
                        throw new DriveException(DriveException.LOCAL, "local read failed: " + e.getMessage(), 0L);
                    }
                    if (r < 0) {
                        throw new DriveException(DriveException.LOCAL, "input stream shrank unexpectedly", 0L);
                    }
                    out.write(buf, 0, r);
                    left -= r;
                }
                out.flush();
            }
            return readReply(http);
        } finally {
            http.disconnect();
        }
    }

    private static Reply readReply(HttpURLConnection http) throws IOException {
        int status = http.getResponseCode();
        InputStream in = status < 400 ? http.getInputStream() : http.getErrorStream();
        String body = "";
        if (in != null) {
            try (InputStream s = in) {
                body = new String(DriveRules.readUpTo(s, MAX_BODY_BYTES), StandardCharsets.UTF_8);
            }
        }
        return new Reply(
                status,
                body,
                http.getHeaderField("Location"),
                http.getHeaderField("Range"),
                EventRules.retryAfterMs(http.getHeaderField("Retry-After"))
        );
    }

    private static final class RawReply {
        final int status;
        final byte[] bytes;
        final long retryAfterMs;

        RawReply(int status, byte[] bytes, long retryAfterMs) {
            this.status = status;
            this.bytes = bytes;
            this.retryAfterMs = retryAfterMs;
        }
    }

    private static final class Reply {
        final int status;
        final String body;
        final String location;
        final String range;
        final long retryAfterMs;

        Reply(int status, String body, String location, long retryAfterMs) {
            this(status, body, location, null, retryAfterMs);
        }

        Reply(int status, String body, String location, String range, long retryAfterMs) {
            this.status = status;
            this.body = body;
            this.location = location;
            this.range = range;
            this.retryAfterMs = retryAfterMs;
        }

        DriveException toException() {
            String reason = extractErrorReason(body, "");
            int mapped = (status == 403 && RATE_LIMIT_REASON.matcher(reason).matches()) ? 429 : status;
            return new DriveException(mapped, reason.isEmpty() ? body : reason, retryAfterMs);
        }
    }

    private static String metadataJson(
            String id,
            String parentId,
            String name,
            String mimeType,
            long modifiedMs) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        if (id != null && !id.isEmpty()) {
            m.put("id", id);
        }
        m.put("name", name);
        m.put("parents", Collections.singletonList(parentId));
        m.put("mimeType", mimeType);
        if (modifiedMs > 0L) {
            m.put("modifiedTime", DriveRules.isoUtc(modifiedMs));
        }
        return MiniJson.stringify(m);
    }

    private static Map<String, Object> parseObjectSafe(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            return MiniJson.parseObject(json);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String extractStringOrNumber(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (v instanceof String) {
            return (String) v;
        }
        if (v instanceof Number) {
            return v.toString();
        }
        return "";
    }

    private static long extractLong(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        if (v instanceof String) {
            try {
                return Long.parseLong(((String) v).trim());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static String extractErrorReason(String body, String fallback) {
        Map<String, Object> obj = parseObjectSafe(body);
        if (obj == null) {
            return fallback;
        }
        Object errObj = obj.get("error");
        if (errObj instanceof String) {
            return (String) errObj;
        }
        if (errObj instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> errMap = (Map<String, Object>) errObj;
            List<Object> errors = MiniJson.list(errMap, "errors");
            if (errors != null && !errors.isEmpty() && errors.get(0) instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> first = (Map<String, Object>) errors.get(0);
                String r = MiniJson.str(first, "reason", "");
                if (!r.isEmpty()) {
                    return r;
                }
            }
            String msg = MiniJson.str(errMap, "message", "");
            if (!msg.isEmpty()) {
                return msg;
            }
        }
        String directReason = MiniJson.str(obj, "reason", "");
        return directReason.isEmpty() ? fallback : directReason;
    }

    private static String requireSafeFileId(String fileId) {
        if (fileId == null) {
            throw new IllegalArgumentException("fileId is empty");
        }
        String trimmed = fileId.trim();
        if (trimmed.isEmpty() || !SAFE_FILE_ID.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid Drive fileId");
        }
        return trimmed;
    }

    private void validateSessionUri(String sessionUri) {
        if (sessionUri == null || sessionUri.trim().isEmpty()) {
            throw new IllegalArgumentException("sessionUri is empty");
        }
        URI target;
        URI base;
        try {
            target = URI.create(sessionUri.trim());
            base = URI.create(apiBase);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Malformed sessionUri", e);
        }
        String tScheme = target.getScheme() == null ? "" : target.getScheme().toLowerCase(java.util.Locale.US);
        String tHost = target.getHost() == null ? "" : target.getHost().toLowerCase(java.util.Locale.US);
        String bScheme = base.getScheme() == null ? "" : base.getScheme().toLowerCase(java.util.Locale.US);
        String bHost = base.getHost() == null ? "" : base.getHost().toLowerCase(java.util.Locale.US);
        boolean sameOrigin = tScheme.equals(bScheme)
                && tHost.equals(bHost)
                && target.getPort() == base.getPort();
        boolean googleHttps = "https".equals(tScheme)
                && ("www.googleapis.com".equals(tHost) || tHost.endsWith(".googleapis.com"))
                && target.getPort() == -1;
        if (!sameOrigin && !googleHttps) {
            throw new SecurityException("Untrusted resumable upload sessionUri origin: " + tHost);
        }
    }

    private static String stripTrailingSlash(String url) {
        String s = url;
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String urlEnc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 unsupported", e);
        }
    }
}
