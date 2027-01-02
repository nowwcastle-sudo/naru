package io.github.nowwcastle.naru;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class WebDavAndOneDriveTest {

    private WebDavAndOneDriveTest() {}

    public static void main(String[] args) throws Exception {
        testWebDavValidationAndAuth();
        testWebDavProtocolMock();
        testOneDriveAuthAndEncoding();
        testOneDriveMockFlow();
        System.out.println("WebDavAndOneDriveTest: ALL PASSED");
    }

    private static void testWebDavValidationAndAuth() {
        assert WebDavClient.validateBaseUrl("https://nas.example.com/dav/").equals("https://nas.example.com/dav");
        expectInvalid(() -> WebDavClient.validateBaseUrl("http://nas.example.com/dav"));
        expectInvalid(() -> WebDavClient.validateBaseUrl("https://user:pass@nas.example.com/dav"));
        expectInvalid(() -> WebDavClient.validateBaseUrl("https://nas.example.com/dav?x=1"));
        expectInvalid(() -> WebDavClient.validateBaseUrl("https://nas.example.com/dav with space"));

        String basic = WebDavClient.buildAuthHeader("alice", "s3cr3t");
        assert basic != null && basic.startsWith("Basic ");
        String bearer = WebDavClient.buildAuthHeader("", "tok123");
        assert "Bearer tok123".equals(bearer);
        assert WebDavClient.buildAuthHeader("", "") == null;

        String joined = WebDavClient.resolveUrl("https://nas.example.com/dav/", "2027-01/events/my file.jsonl");
        assert "https://nas.example.com/dav/2027-01/events/my%20file.jsonl".equals(joined);
        expectInvalid(() -> WebDavClient.resolveUrl("https://nas.example.com/dav", "../escape"));
    }

    private static void testWebDavProtocolMock() throws Exception {
        Map<String, byte[]> store = new ConcurrentHashMap<String, byte[]>();
        List<String> seenMethods = Collections.synchronizedList(new ArrayList<String>());

        try (ServerSocket ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            String base = "http://127.0.0.1:" + ss.getLocalPort() + "/dav";
            Thread server = startMockServer(ss, (method, target, headers, body) -> {
                seenMethods.add(method + " " + target);
                if ("PROPFIND".equals(method)) {
                    return new MockResp(207, "application/xml", "<multistatus/>".getBytes(StandardCharsets.UTF_8));
                }
                if ("MKCOL".equals(method)) {
                    return new MockResp(201, "text/plain", new byte[0]);
                }
                if ("PUT".equals(method)) {
                    store.put(target, body);
                    return new MockResp(201, "text/plain", new byte[0]);
                }
                if ("GET".equals(method)) {
                    byte[] data = store.get(target);
                    if (data == null) {
                        return new MockResp(404, "text/plain", new byte[0]);
                    }
                    return new MockResp(200, "application/octet-stream", data);
                }
                if ("HEAD".equals(method)) {
                    return new MockResp(store.containsKey(target) ? 200 : 404, "text/plain", new byte[0]);
                }
                if ("MOVE".equals(method)) {
                    String dest = headers.get("destination");
                    byte[] data = store.remove(target);
                    if (dest != null && data != null) {
                        int pathStart = dest.indexOf("/dav/");
                        String destPath = pathStart >= 0 ? dest.substring(pathStart) : dest;
                        store.put(destPath, data);
                        return new MockResp(204, "text/plain", new byte[0]);
                    }
                    return new MockResp(404, "text/plain", new byte[0]);
                }
                if ("DELETE".equals(method)) {
                    store.remove(target);
                    return new MockResp(204, "text/plain", new byte[0]);
                }
                if ("OPTIONS".equals(method)) {
                    return new MockResp(200, "text/plain", new byte[0]);
                }
                return new MockResp(405, "text/plain", new byte[0]);
            });

            WebDavClient client = new WebDavClient(true);
            String auth = WebDavClient.buildAuthHeader("u", "p");
            assert client.testConnection(base, auth) == 207;
            client.ensureDirectoryPath(base, "Naru_Archive/2027-01/events", auth);

            String fileUrl = WebDavClient.resolveUrl(base, "Naru_Archive/2027-01/events/2027-01-01.jsonl");
            assert !client.headExists(fileUrl, auth);
            assert client.getBytes(fileUrl, auth) == null;

            byte[] payload = "{\"v\":1}\n".getBytes(StandardCharsets.UTF_8);
            client.putBytes(fileUrl, "application/x-ndjson", payload, auth);
            assert client.headExists(fileUrl, auth);
            assert new String(client.getBytes(fileUrl, auth), StandardCharsets.UTF_8).equals("{\"v\":1}\n");

            // Atomic MOVE replace test
            byte[] v2Payload = "{\"v\":2}\n".getBytes(StandardCharsets.UTF_8);
            client.putBytesAtomic(fileUrl, "application/x-ndjson", v2Payload, auth);
            assert new String(client.getBytes(fileUrl, auth), StandardCharsets.UTF_8).equals("{\"v\":2}\n");

            File tmp = File.createTempFile("naru-webdav-test", ".bin");
            try {
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(new byte[]{1, 2, 3, 4, 5});
                }
                String binUrl = WebDavClient.resolveUrl(base, "Naru_Archive/2027-01/recordings/a.m4a.naru");
                client.putFile(binUrl, "application/octet-stream", tmp, auth);
                byte[] got = client.getBytes(binUrl, auth);
                assert got != null && got.length == 5 && got[4] == 5;
            } finally {
                tmp.delete();
            }

            assert seenMethods.contains("PROPFIND /dav/");
            assert seenMethods.contains("MKCOL /dav/Naru_Archive/");
            assert seenMethods.contains("MKCOL /dav/Naru_Archive/2027-01/");
            assert seenMethods.contains("MKCOL /dav/Naru_Archive/2027-01/events/");
            server.interrupt();
        }
    }

    private static void testOneDriveAuthAndEncoding() {
        String url = OneDriveClient.buildAuthUrl(
                "00000000-0000-0000-0000-000000000001",
                OneDriveClient.REDIRECT_URI_CUSTOM,
                "chal123",
                "state123");
        assert url.startsWith(OneDriveClient.AUTH_ENDPOINT);
        assert OneDriveClient.AUTH_ENDPOINT.contains("/consumers/");
        assert OneDriveClient.TOKEN_ENDPOINT.contains("/consumers/");
        assert url.contains("code_challenge_method=S256");
        assert url.contains("Files.ReadWrite.AppFolder");
        assert OneDriveClient.UPLOAD_CHUNK_BYTES % (320 * 1024) == 0;
        assert "2027-01/events/my%20log.jsonl".equals(
                OneDriveClient.encodeAppRootPath("2027-01/events/my log.jsonl"));
        expectInvalid(() -> OneDriveClient.encodeAppRootPath("../evil"));
    }

    private static void testOneDriveMockFlow() throws Exception {
        AtomicReference<String> rotated = new AtomicReference<String>("");
        AtomicInteger chunkCount = new AtomicInteger(0);
        ByteArrayOutputStream uploadedAudio = new ByteArrayOutputStream();
        Map<String, byte[]> files = new ConcurrentHashMap<String, byte[]>();

        try (ServerSocket ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            String base = "http://127.0.0.1:" + ss.getLocalPort();
            String tokenEp = base + "/token";
            String graph = base + "/v1.0";
            Thread server = startMockServer(ss, (method, target, headers, body) -> {
                if ("POST".equals(method) && "/token".equals(target)) {
                    byte[] j = ("{\"access_token\":\"acc1\",\"refresh_token\":\"ref2\",\"expires_in\":3600}")
                            .getBytes(StandardCharsets.UTF_8);
                    return new MockResp(200, "application/json", j);
                }
                if ("GET".equals(method) && "/v1.0/me/drive/special/approot".equals(target)) {
                    return new MockResp(200, "application/json",
                            "{\"id\":\"approot1\",\"name\":\"Naru Mobile Bridge\"}".getBytes(StandardCharsets.UTF_8));
                }
                if ("GET".equals(method) && target.startsWith("/v1.0/me?")) {
                    return new MockResp(200, "application/json",
                            "{\"mail\":\"user@example.com\"}".getBytes(StandardCharsets.UTF_8));
                }
                if ("POST".equals(method) && target.endsWith(":/createUploadSession")) {
                    byte[] j = ("{\"uploadUrl\":\"" + base + "/upload/s1\"}").getBytes(StandardCharsets.UTF_8);
                    return new MockResp(200, "application/json", j);
                }
                if ("PUT".equals(method) && "/upload/s1".equals(target)) {
                    String cr = headers.get("content-range");
                    assert cr != null && cr.startsWith("bytes ");
                    chunkCount.incrementAndGet();
                    synchronized (uploadedAudio) {
                        uploadedAudio.write(body, 0, body.length);
                    }
                    return new MockResp(202, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                }
                if ("PUT".equals(method) && target.endsWith(":/content")) {
                    files.put(target, body);
                    return new MockResp(200, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                }
                if ("GET".equals(method) && target.endsWith(":/content")) {
                    byte[] d = files.get(target);
                    if (d == null) {
                        return new MockResp(404, "text/plain", new byte[0]);
                    }
                    return new MockResp(200, "application/octet-stream", d);
                }
                return new MockResp(404, "text/plain", new byte[0]);
            });

            OAuthPkce.TokenResult tr = OneDriveClient.exchangeCode(
                    tokenEp, "cid", "code1", "ver1", OneDriveClient.REDIRECT_URI_CUSTOM);
            assert "acc1".equals(tr.accessToken) && "ref2".equals(tr.refreshToken);
            assert "user@example.com".equals(OneDriveClient.fetchUserEmail(graph, tr.accessToken));

            // Real deep-link redirect validation & cross-flow replay protection
            String odCb = OneDriveClient.REDIRECT_URI_CUSTOM + "?code=od_code_123&state=st_od";
            assert "od_code_123".equals(OAuthPkce.extractAuthCode(odCb, "st_od", OneDriveClient.REDIRECT_URI_CUSTOM));
            expectInvalid(() -> OAuthPkce.extractAuthCode(odCb, "st_od", OAuthPkce.REDIRECT_URI));

            OneDriveClient od = new OneDriveClient("cid", "ref1", tokenEp, graph, rotated::set);
            assert od.downloadBytes("2027-01/events/2027-01-01.jsonl") == null;
            od.putSmallBytes("2027-01/events/2027-01-01.jsonl", "application/x-ndjson",
                    "hello\n".getBytes(StandardCharsets.UTF_8));
            assert "ref2".equals(rotated.get());
            assert "hello\n".equals(new String(
                    od.downloadBytes("2027-01/events/2027-01-01.jsonl"), StandardCharsets.UTF_8));

            File tmp = File.createTempFile("naru-od-test", ".bin");
            try {
                byte[] sample = new byte[OneDriveClient.UPLOAD_CHUNK_BYTES + 123];
                sample[0] = 42;
                sample[sample.length - 1] = 99;
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(sample);
                }
                AtomicReference<String> sessionRef = new AtomicReference<String>("");
                od.uploadFileResumable("2027-01/recordings/call.m4a.naru", tmp, null, sessionRef::set);
                assert sessionRef.get().endsWith("/upload/s1");
                assert chunkCount.get() == 2;
                byte[] got = uploadedAudio.toByteArray();
                assert got.length == sample.length && got[0] == 42 && got[got.length - 1] == 99;
            } finally {
                tmp.delete();
            }
            server.interrupt();
        }
    }

    private static void expectInvalid(Runnable r) {
        try {
            r.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    private interface MockHandler {
        MockResp handle(String method, String target, Map<String, String> headers, byte[] body);
    }

    private static final class MockResp {
        final int code;
        final String contentType;
        final byte[] body;
        MockResp(int code, String contentType, byte[] body) {
            this.code = code; this.contentType = contentType; this.body = body;
        }
    }

    private static Thread startMockServer(ServerSocket ss, MockHandler handler) {
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted() && !ss.isClosed()) {
                try (Socket s = ss.accept()) {
                    s.setSoTimeout(3000);
                    InputStream in = s.getInputStream();
                    String reqLine = readLine(in);
                    if (reqLine == null || reqLine.isEmpty()) {
                        continue;
                    }
                    String[] parts = reqLine.split(" ");
                    String method = parts[0];
                    String target = parts.length > 1 ? parts[1] : "/";
                    Map<String, String> headers = new java.util.LinkedHashMap<String, String>();
                    int contentLength = 0;
                    String line;
                    while ((line = readLine(in)) != null && !line.isEmpty()) {
                        int idx = line.indexOf(':');
                        if (idx > 0) {
                            String k = line.substring(0, idx).trim().toLowerCase(Locale.US);
                            String v = line.substring(idx + 1).trim();
                            headers.put(k, v);
                            if ("content-length".equals(k)) {
                                contentLength = Integer.parseInt(v);
                            }
                        }
                    }
                    byte[] body = new byte[contentLength];
                    int got = 0;
                    while (got < contentLength) {
                        int r = in.read(body, got, contentLength - got);
                        if (r < 0) break;
                        got += r;
                    }
                    MockResp resp = handler.handle(method, target, headers, body);
                    OutputStream out = s.getOutputStream();
                    String hdr = "HTTP/1.1 " + resp.code + " OK\r\n"
                            + "Content-Type: " + resp.contentType + "\r\n"
                            + "Content-Length: " + resp.body.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                    if (!"HEAD".equals(method) && resp.body.length > 0) {
                        out.write(resp.body);
                    }
                    out.flush();
                } catch (IOException ignored) {
                    if (ss.isClosed()) break;
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
        }
        return (b == -1 && bos.size() == 0) ? null : bos.toString("US-ASCII");
    }
}
