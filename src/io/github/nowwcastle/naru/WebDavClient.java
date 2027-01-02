package io.github.nowwcastle.naru;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Pure-Java RFC 4918 WebDAV client (HTTPS-only in production) for NAS/Nextcloud/network drives.
 * Zero android.* or third-party dependencies; Java 8 / Android API 29+ compatible.
 */
public final class WebDavClient {

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int UPLOAD_TIMEOUT_MS = 120_000;
    private static final int MAX_READ_BYTES = 16 * 1024 * 1024;
    private static final int STREAM_BUF_BYTES = 64 * 1024;

    private final boolean allowInsecureHttp;

    public WebDavClient() {
        this(false);
    }

    WebDavClient(boolean allowInsecureHttp) {
        this.allowInsecureHttp = allowInsecureHttp;
    }

    public static String validateBaseUrl(String rawUrl) {
        return validateBaseUrl(rawUrl, false);
    }

    static String validateBaseUrl(String rawUrl, boolean allowHttpForTest) {
        if (rawUrl == null) {
            throw new IllegalArgumentException("WebDAV server URL is required.");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("WebDAV server URL is required.");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x20 || ch == 0x7F) {
                throw new IllegalArgumentException("WebDAV URL must not contain whitespace or control characters.");
            }
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid WebDAV URL format.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        boolean schemeOk = "https".equals(scheme) || (allowHttpForTest && "http".equals(scheme));
        if (!schemeOk) {
            throw new IllegalArgumentException("WebDAV URL must use https:// (cleartext HTTP is blocked).");
        }
        String host = uri.getHost();
        if (host == null || host.trim().isEmpty()) {
            throw new IllegalArgumentException("WebDAV URL is missing a valid host.");
        }
        if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isEmpty()) {
            throw new IllegalArgumentException("Do not embed credentials inside the WebDAV URL.");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("WebDAV base URL must not include query or fragment parameters.");
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public static String buildAuthHeader(String user, String secret) {
        String u = user == null ? "" : user.trim();
        String s = secret == null ? "" : secret;
        if (u.indexOf('\r') >= 0 || u.indexOf('\n') >= 0 || s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Credentials must not contain line breaks");
        }
        if (!u.isEmpty()) {
            String raw = u + ":" + s;
            return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }
        if (!s.trim().isEmpty()) {
            return "Bearer " + s.trim();
        }
        return null;
    }

    public static String resolveUrl(String baseUrl, String relPath) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (relPath == null || relPath.trim().isEmpty()) {
            return base + "/";
        }
        String[] parts = relPath.replace('\\', '/').split("/");
        StringBuilder sb = new StringBuilder(base);
        for (int i = 0; i < parts.length; i++) {
            String seg = parts[i].trim();
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                throw new IllegalArgumentException("Relative path traversal is not allowed: " + relPath);
            }
            sb.append('/').append(encodeSegment(seg));
        }
        return sb.toString();
    }

    public int testConnection(String rawBaseUrl, String authHeader) throws IOException {
        String base = validateBaseUrl(rawBaseUrl, allowInsecureHttp) + "/";
        int status = sendDavMethod(base, "PROPFIND", authHeader, "0");
        if (status == 405 || status == 501) {
            status = sendSimpleMethod(base, "OPTIONS", authHeader);
        }
        if (status == 200 || status == 204 || status == 207) {
            return status;
        }
        throw new DriveException(status, "WebDAV connection failed (HTTP " + status + ")", 0L);
    }

    public void ensureDirectoryPath(String rawBaseUrl, String relDir, String authHeader) throws IOException {
        String base = validateBaseUrl(rawBaseUrl, allowInsecureHttp);
        if (relDir == null || relDir.trim().isEmpty()) {
            return;
        }
        String[] parts = relDir.replace('\\', '/').split("/");
        StringBuilder cur = new StringBuilder(base);
        for (int i = 0; i < parts.length; i++) {
            String seg = parts[i].trim();
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                throw new IllegalArgumentException("Path traversal not allowed");
            }
            cur.append('/').append(encodeSegment(seg));
            String dirUrl = cur.toString() + "/";
            int status = sendDavMethod(dirUrl, "MKCOL", authHeader, null);
            if (status == 201 || status == 200 || status == 204 || status == 405) {
                continue;
            }
            throw new DriveException(status, "WebDAV MKCOL failed (HTTP " + status + ")", 0L);
        }
    }

    public byte[] getBytes(String url, String authHeader) throws IOException {
        HttpURLConnection conn = openConn(url, "GET", authHeader, READ_TIMEOUT_MS);
        try {
            int code = conn.getResponseCode();
            if (code == 404) {
                drainQuietly(conn.getErrorStream());
                return null;
            }
            if (code >= 200 && code < 300) {
                try (InputStream in = conn.getInputStream()) {
                    return readAllBytesCapped(in, MAX_READ_BYTES);
                }
            }
            long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
            drainQuietly(conn.getErrorStream());
            throw new DriveException(code, "WebDAV GET failed (HTTP " + code + ")", retryAfter);
        } finally {
            conn.disconnect();
        }
    }

    public boolean headExists(String url, String authHeader) throws IOException {
        HttpURLConnection conn = openConn(url, "HEAD", authHeader, READ_TIMEOUT_MS);
        try {
            int code = conn.getResponseCode();
            if (code == 200 || code == 204) {
                return true;
            }
            if (code == 404) {
                return false;
            }
            throw new DriveException(code, "WebDAV HEAD failed (HTTP " + code + ")", 0L);
        } finally {
            conn.disconnect();
        }
    }

    public void putBytes(String url, String contentType, byte[] data, String authHeader) throws IOException {
        byte[] body = data == null ? new byte[0] : data;
        HttpURLConnection conn = openConn(url, "PUT", authHeader, UPLOAD_TIMEOUT_MS);
        try {
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            conn.setRequestProperty("Content-Type",
                    contentType == null ? "application/octet-stream" : contentType);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                drainQuietly(conn.getInputStream());
                return;
            }
            long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
            drainQuietly(conn.getErrorStream());
            throw new DriveException(code, "WebDAV PUT failed (HTTP " + code + ")", retryAfter);
        } finally {
            conn.disconnect();
        }
    }

    public void putFile(String url, String contentType, File file, String authHeader) throws IOException {
        if (file == null || !file.isFile()) {
            throw new DriveException(DriveException.LOCAL, "WebDAV upload file missing", 0L);
        }
        long length = file.length();
        HttpURLConnection conn = openConn(url, "PUT", authHeader, UPLOAD_TIMEOUT_MS);
        try {
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(length);
            conn.setRequestProperty("Content-Type",
                    contentType == null ? "application/octet-stream" : contentType);
            try (InputStream in = new BufferedInputStream(new FileInputStream(file));
                 OutputStream out = conn.getOutputStream()) {
                byte[] buf = new byte[STREAM_BUF_BYTES];
                int r;
                while ((r = in.read(buf)) >= 0) {
                    if (r > 0) {
                        out.write(buf, 0, r);
                    }
                }
            }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                drainQuietly(conn.getInputStream());
                return;
            }
            long retryAfter = EventRules.retryAfterMs(conn.getHeaderField("Retry-After"));
            drainQuietly(conn.getErrorStream());
            throw new DriveException(code, "WebDAV file PUT failed (HTTP " + code + ")", retryAfter);
        } finally {
            conn.disconnect();
        }
    }

    public void putBytesAtomic(String url, String contentType, byte[] data, String authHeader) throws IOException {
        String tmpUrl = url + ".naru.tmp." + System.currentTimeMillis();
        try {
            putBytes(tmpUrl, contentType, data, authHeader);
            int mv = moveUrl(tmpUrl, url, authHeader);
            if (mv >= 200 && mv < 300) {
                return;
            }
            if (mv == 405 || mv == 501) {
                deleteQuietly(tmpUrl, authHeader);
                putBytes(url, contentType, data, authHeader);
                return;
            }
            deleteQuietly(tmpUrl, authHeader);
            throw new DriveException(mv, "WebDAV MOVE failed (HTTP " + mv + ")", 0L);
        } catch (IOException e) {
            deleteQuietly(tmpUrl, authHeader);
            throw e;
        }
    }

    public void putFileAtomic(String url, String contentType, File file, String authHeader) throws IOException {
        String tmpUrl = url + ".naru.tmp." + System.currentTimeMillis();
        try {
            putFile(tmpUrl, contentType, file, authHeader);
            int mv = moveUrl(tmpUrl, url, authHeader);
            if (mv >= 200 && mv < 300) {
                return;
            }
            if (mv == 405 || mv == 501) {
                deleteQuietly(tmpUrl, authHeader);
                putFile(url, contentType, file, authHeader);
                return;
            }
            deleteQuietly(tmpUrl, authHeader);
            throw new DriveException(mv, "WebDAV MOVE failed (HTTP " + mv + ")", 0L);
        } catch (IOException e) {
            deleteQuietly(tmpUrl, authHeader);
            throw e;
        }
    }

    public int moveUrl(String srcUrl, String dstUrl, String authHeader) throws IOException {
        return sendDavMethod(srcUrl, "MOVE", authHeader, null, dstUrl, "T");
    }

    public void deleteUrl(String url, String authHeader) throws IOException {
        int code = sendSimpleMethod(url, "DELETE", authHeader);
        if (code == 404 || (code >= 200 && code < 300)) {
            return;
        }
        throw new DriveException(code, "WebDAV DELETE failed (HTTP " + code + ")", 0L);
    }

    public boolean downloadToFile(String url, File dst, String authHeader) throws IOException {
        HttpURLConnection conn = openConn(url, "GET", authHeader, UPLOAD_TIMEOUT_MS);
        try {
            int code = conn.getResponseCode();
            if (code == 404) {
                drainQuietly(conn.getErrorStream());
                return false;
            }
            if (code >= 200 && code < 300) {
                try (InputStream in = conn.getInputStream();
                     java.io.FileOutputStream fos = new java.io.FileOutputStream(dst, false)) {
                    byte[] buf = new byte[STREAM_BUF_BYTES];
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
            throw new DriveException(code, "WebDAV download failed (HTTP " + code + ")", retryAfter);
        } finally {
            conn.disconnect();
        }
    }

    public java.util.List<String> listChildNames(String rawDirUrl, String authHeader) throws IOException {
        String dirUrl = rawDirUrl.endsWith("/") ? rawDirUrl : rawDirUrl + "/";
        URI uri = URI.create(dirUrl);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        boolean tls = "https".equals(scheme);
        if (!tls && !(allowInsecureHttp && "http".equals(scheme))) {
            throw new IllegalArgumentException("HTTPS required for WebDAV");
        }
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/" : uri.getRawPath();
        String hostHeader = (uri.getPort() > 0 && port != (tls ? 443 : 80)) ? host + ":" + port : host;

        Socket rawSocket = new Socket();
        rawSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        rawSocket.setSoTimeout(READ_TIMEOUT_MS);
        Socket sock = rawSocket;
        try {
            if (tls) {
                SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) sf.createSocket(rawSocket, host, port, true);
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(params);
                ssl.setSoTimeout(READ_TIMEOUT_MS);
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                    ssl.close();
                    throw new SSLException("TLS hostname verification failed for " + host);
                }
                sock = ssl;
            }
            StringBuilder req = new StringBuilder(256);
            req.append("PROPFIND ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("User-Agent: Naru/2.3\r\n");
            req.append("Depth: 1\r\n");
            if (authHeader != null && !authHeader.isEmpty()) {
                req.append("Authorization: ").append(authHeader).append("\r\n");
            }
            req.append("Content-Length: 0\r\nConnection: close\r\n\r\n");
            OutputStream out = sock.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            InputStream in = sock.getInputStream();
            String statusLine = readAsciiLine(in, 4096);
            if (statusLine == null || !statusLine.startsWith("HTTP/")) {
                throw new IOException("Invalid HTTP response for WebDAV PROPFIND");
            }
            String[] tokens = statusLine.split(" ");
            int status = tokens.length >= 2 ? Integer.parseInt(tokens[1].trim()) : 500;
            int contentLen = -1;
            boolean chunked = false;
            String hdr;
            while ((hdr = readAsciiLine(in, 4096)) != null && !hdr.isEmpty()) {
                String low = hdr.toLowerCase(Locale.US);
                if (low.startsWith("content-length:")) {
                    try { contentLen = Integer.parseInt(hdr.substring(15).trim()); } catch (NumberFormatException ignored) {}
                } else if (low.startsWith("transfer-encoding:") && low.contains("chunked")) {
                    chunked = true;
                }
            }
            if (status == 404) {
                return java.util.Collections.emptyList();
            }
            if (status < 200 || status >= 300) {
                throw new DriveException(status, "WebDAV PROPFIND failed (HTTP " + status + ")", 0L);
            }
            byte[] bodyBytes = chunked ? readChunkedBody(in, 2 * 1024 * 1024)
                    : (contentLen >= 0 ? readExactBody(in, Math.min(contentLen, 2 * 1024 * 1024))
                    : readAllBytesCapped(in, 2 * 1024 * 1024));
            String xml = new String(bodyBytes, StandardCharsets.UTF_8);
            return parsePropfindChildNames(xml, path);
        } finally {
            try { sock.close(); } catch (IOException ignored) {}
        }
    }

    static java.util.List<String> parsePropfindChildNames(String xml, String dirRawPath) {
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<String>();
        String normDir = normalizeDecodedPath(dirRawPath);
        int idx = 0;
        String lowXml = xml.toLowerCase(Locale.US);
        while (idx < lowXml.length()) {
            int open = lowXml.indexOf("href>", idx);
            if (open < 0) {
                break;
            }
            int tagStart = lowXml.lastIndexOf('<', open);
            if (tagStart < 0 || lowXml.charAt(tagStart + 1) == '/') {
                idx = open + 5;
                continue;
            }
            int start = open + 5;
            int close = lowXml.indexOf("</", start);
            if (close < 0) {
                break;
            }
            String rawHref = xml.substring(start, close).trim();
            idx = close + 2;
            String hrefPath = rawHref;
            if (hrefPath.startsWith("http://") || hrefPath.startsWith("https://")) {
                try {
                    hrefPath = URI.create(hrefPath).getRawPath();
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
            }
            String normHref = normalizeDecodedPath(hrefPath);
            if (normHref.equals(normDir) || !normHref.startsWith(normDir + "/")) {
                continue;
            }
            String rest = normHref.substring(normDir.length() + 1);
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                rest = rest.substring(0, slash);
            }
            if (!rest.isEmpty() && !".".equals(rest) && !"..".equals(rest)) {
                names.add(rest);
            }
        }
        return new java.util.ArrayList<String>(names);
    }

    private static String normalizeDecodedPath(String rawPath) {
        String p = rawPath == null ? "" : rawPath.trim();
        try {
            p = java.net.URLDecoder.decode(p.replace("+", "%2B"), "UTF-8");
        } catch (Exception ignored) {}
        while (p.endsWith("/") && p.length() > 1) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static byte[] readExactBody(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int got = 0;
        while (got < len) {
            int r = in.read(buf, got, len - got);
            if (r < 0) break;
            got += r;
        }
        return got == len ? buf : java.util.Arrays.copyOf(buf, got);
    }

    private static byte[] readChunkedBody(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readAsciiLine(in, 256);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            if (hex.isEmpty()) continue;
            int sz;
            try { sz = Integer.parseInt(hex, 16); } catch (NumberFormatException e) { break; }
            if (sz <= 0) break;
            if (bos.size() + sz > maxBytes) throw new IOException("WebDAV PROPFIND response exceeded limit");
            bos.write(readExactBody(in, sz));
            readAsciiLine(in, 64);
        }
        return bos.toByteArray();
    }

    private void deleteQuietly(String url, String authHeader) {
        try {
            sendSimpleMethod(url, "DELETE", authHeader);
        } catch (Exception ignored) {
            // Best-effort temp cleanup.
        }
    }

    private int sendSimpleMethod(String url, String method, String authHeader) throws IOException {
        HttpURLConnection conn = openConn(url, method, authHeader, READ_TIMEOUT_MS);
        try {
            int code = conn.getResponseCode();
            drainQuietly(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return code;
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Uses a minimal HTTP/1.1 socket request for WebDAV verbs (PROPFIND/MKCOL) that
     * JDK HttpURLConnection rejects with ProtocolException.
     */
    private int sendDavMethod(String rawUrl, String method, String authHeader, String depth) throws IOException {
        return sendDavMethod(rawUrl, method, authHeader, depth, null, null);
    }

    private int sendDavMethod(
            String rawUrl, String method, String authHeader, String depth,
            String destination, String overwrite) throws IOException {
        URI uri = URI.create(rawUrl);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        boolean tls = "https".equals(scheme);
        if (!tls && !(allowInsecureHttp && "http".equals(scheme))) {
            throw new IllegalArgumentException("HTTPS required for WebDAV");
        }
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        String hostHeader = (uri.getPort() > 0 && port != (tls ? 443 : 80)) ? host + ":" + port : host;

        Socket rawSocket = new Socket();
        rawSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        rawSocket.setSoTimeout(READ_TIMEOUT_MS);
        Socket sock = rawSocket;
        try {
            if (tls) {
                SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) sf.createSocket(rawSocket, host, port, true);
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(params);
                ssl.setSoTimeout(READ_TIMEOUT_MS);
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                    ssl.close();
                    throw new SSLException("TLS hostname verification failed for " + host);
                }
                sock = ssl;
            }
            StringBuilder req = new StringBuilder(256);
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("User-Agent: Naru/2.2\r\n");
            if (depth != null) {
                req.append("Depth: ").append(depth).append("\r\n");
            }
            if (destination != null && !destination.isEmpty()) {
                req.append("Destination: ").append(destination).append("\r\n");
            }
            if (overwrite != null && !overwrite.isEmpty()) {
                req.append("Overwrite: ").append(overwrite).append("\r\n");
            }
            if (authHeader != null && !authHeader.isEmpty()) {
                req.append("Authorization: ").append(authHeader).append("\r\n");
            }
            req.append("Content-Length: 0\r\n");
            req.append("Connection: close\r\n\r\n");

            OutputStream out = sock.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            InputStream in = sock.getInputStream();
            String statusLine = readAsciiLine(in, 4096);
            if (statusLine == null || !statusLine.startsWith("HTTP/")) {
                throw new IOException("Invalid HTTP response for WebDAV " + method);
            }
            String[] tokens = statusLine.split(" ");
            if (tokens.length < 2) {
                throw new IOException("Malformed HTTP status line: " + statusLine);
            }
            return Integer.parseInt(tokens[1].trim());
        } catch (NumberFormatException e) {
            throw new IOException("Malformed HTTP status code for WebDAV " + method, e);
        } finally {
            try {
                sock.close();
            } catch (IOException ignored) {
                // Best-effort close.
            }
        }
    }

    private HttpURLConnection openConn(String url, String method, String authHeader, int readTimeoutMs)
            throws IOException {
        URI uri = URI.create(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        if (!"https".equals(scheme) && !(allowInsecureHttp && "http".equals(scheme))) {
            throw new IllegalArgumentException("HTTPS required for WebDAV");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", "Naru/2.1");
        if (authHeader != null && !authHeader.isEmpty()) {
            conn.setRequestProperty("Authorization", authHeader);
        }
        return conn;
    }

    private static String encodeSegment(String segment) {
        try {
            return URLEncoder.encode(segment, "UTF-8").replace("+", "%20");
        } catch (IOException e) {
            return segment;
        }
    }

    private static String readAsciiLine(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                if (bos.size() >= maxLen) {
                    throw new IOException("HTTP status line too long");
                }
                bos.write(b);
            }
        }
        if (bos.size() == 0 && b == -1) {
            return null;
        }
        return bos.toString("US-ASCII");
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
                throw new IOException("WebDAV response exceeded max size limit");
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
