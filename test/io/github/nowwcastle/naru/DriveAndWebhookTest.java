package io.github.nowwcastle.naru;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-Java integration tests for OAuthPkce, DriveClient, and WebhookClient
 * against local com.sun.net.httpserver.HttpServer fake servers.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class DriveAndWebhookTest {

    public static void main(String[] args) throws Exception {
        testOAuthPkce();
        testDriveClientFlow();
        testWebhookClientFormattingAndRateLimits();
        testWebhookSplitPreservesSurrogatePairs();
        System.out.println("DriveAndWebhookTest: ALL PASSED");
    }

    private static void testOAuthPkce() throws Exception {
        String verifier = OAuthPkce.generateCodeVerifier();
        assert verifier.length() >= 43 && verifier.length() <= 128 : "verifier length";
        String challenge = OAuthPkce.codeChallengeS256(verifier);
        assert challenge.length() == 43 : "SHA-256 base64url length";
        String state = OAuthPkce.generateState();
        assert state.length() >= 16;

        String authUrl = OAuthPkce.buildAuthUrl("test-client-id", null, challenge, state);
        assert authUrl.contains("client_id=test-client-id");
        assert authUrl.contains("code_challenge=" + challenge);
        assert authUrl.contains("code_challenge_method=S256");
        assert authUrl.contains("drive.file");
        assert authUrl.contains("state=" + state);

        // Valid redirect extraction
        String validUri = OAuthPkce.REDIRECT_URI + "?code=auth_code_123&state=" + state;
        assert "auth_code_123".equals(OAuthPkce.extractAuthCode(validUri, state));

        // CSRF state mismatch rejected
        try {
            OAuthPkce.extractAuthCode(OAuthPkce.REDIRECT_URI + "?code=abc&state=wrong_state", state);
            throw new AssertionError("Expected CSRF mismatch");
        } catch (SecurityException expected) {
            // Expected
        }

        // access_denied error rejected
        try {
            OAuthPkce.extractAuthCode(OAuthPkce.REDIRECT_URI + "?error=access_denied&state=" + state, state);
            throw new AssertionError("Expected access_denied error");
        } catch (IllegalStateException expected) {
            assert expected.getMessage().contains("access_denied");
        }

        // Token exchange against fake /token server
        final AtomicReference<String> seenForm = new AtomicReference<String>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/token", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    seenForm.set(new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8));
                    String body = MiniJson.obj(
                            "access_token", "ya29.pkce_access",
                            "refresh_token", "rt_pkce_refresh",
                            "expires_in", Integer.valueOf(3600),
                            "token_type", "Bearer",
                            "scope", OAuthPkce.SCOPE
                    );
                    sendJson(ex, 200, body);
                }
            });
            server.start();
            String tokenUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            OAuthPkce.TokenResult res = OAuthPkce.exchangeCode(
                    tokenUrl, "test-client-id", "auth_code_123", verifier, null);
            assert "ya29.pkce_access".equals(res.accessToken);
            assert "rt_pkce_refresh".equals(res.refreshToken);
            assert res.expiresInSec == 3600L;
            assert seenForm.get().contains("grant_type=authorization_code");
            assert seenForm.get().contains("code_verifier=" + verifier);
            assert !seenForm.get().contains("client_secret");
        } finally {
            server.stop(0);
        }
    }

    private static void testDriveClientFlow() throws Exception {
        final AtomicInteger tokenCalls = new AtomicInteger(0);
        final AtomicInteger aboutCalls = new AtomicInteger(0);
        final AtomicInteger uploadStep = new AtomicInteger(0);
        final AtomicReference<byte[]> uploadedBlob = new AtomicReference<byte[]>(new byte[0]);
        final int totalSize = 300_000;
        final byte[] expectedBlob = new byte[totalSize];
        for (int i = 0; i < totalSize; i++) {
            expectedBlob[i] = (byte) ((i * 13 + 3) & 0xFF);
        }
        final byte[] partialBuf = new byte[totalSize];

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            final int port = server.getAddress().getPort();
            final String baseUrl = "http://127.0.0.1:" + port;

            server.createContext("/token", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    int n = tokenCalls.incrementAndGet();
                    readAll(ex.getRequestBody());
                    sendJson(ex, 200, MiniJson.obj(
                            "access_token", "tok_" + n,
                            "expires_in", Integer.valueOf(3600)
                    ));
                }
            });

            server.createContext("/drive/v3/about", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    int n = aboutCalls.incrementAndGet();
                    if (n == 1) {
                        // Trigger 401 -> token refresh retry
                        sendJson(ex, 401, MiniJson.obj("error", "invalid_token"));
                        return;
                    }
                    String auth = ex.getRequestHeaders().getFirst("Authorization");
                    if (!"Bearer tok_2".equals(auth)) {
                        sendJson(ex, 401, MiniJson.obj("error", "expected_refreshed_token"));
                        return;
                    }
                    sendJson(ex, 200, MiniJson.obj("user", Collections.singletonMap("emailAddress", "user@example.com")));
                }
            });

            server.createContext("/drive/v3/files/generateIds", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    sendJson(ex, 200, MiniJson.obj("ids", Arrays.asList("id_1", "id_2", "id_3")));
                }
            });

            server.createContext("/drive/v3/files", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    String method = ex.getRequestMethod();
                    String path = ex.getRequestURI().getPath();
                    String query = ex.getRequestURI().getRawQuery();
                    if ("GET".equals(method) && path.equals("/drive/v3/files")) {
                        if (query != null && query.contains("Naru_Archive")) {
                            sendJson(ex, 200, MiniJson.obj("files", Arrays.asList(Collections.singletonMap("id", "folder_root"))));
                        } else if (query != null && query.contains("2026-12-30.jsonl")) {
                            sendJson(ex, 200, MiniJson.obj("files", Arrays.asList(Collections.singletonMap("id", "file_day_1"))));
                        } else {
                            sendJson(ex, 200, MiniJson.obj("files", Collections.emptyList()));
                        }
                        return;
                    }
                    if ("GET".equals(method) && path.equals("/drive/v3/files/file_day_1")) {
                        byte[] data = "{\"v\":1,\"id\":\"a\"}\n".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(200, data.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(data);
                        }
                        return;
                    }
                    if ("GET".equals(method) && path.equals("/drive/v3/files/missing_404")) {
                        sendJson(ex, 404, MiniJson.obj("error", Collections.singletonMap("message", "File not found")));
                        return;
                    }
                    if ("GET".equals(method) && path.equals("/drive/v3/files/rate_403")) {
                        Map<String, Object> errItem = Collections.singletonMap("reason", "userRateLimitExceeded");
                        Map<String, Object> errObj = Collections.singletonMap("errors", Collections.singletonList(errItem));
                        ex.getResponseHeaders().add("Retry-After", "7");
                        sendJson(ex, 403, MiniJson.obj("error", errObj));
                        return;
                    }
                    if ("POST".equals(method) && path.equals("/drive/v3/files")) {
                        String body = new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8);
                        if (body.contains("conflict_folder")) {
                            sendJson(ex, 409, MiniJson.obj("error", "duplicate_id"));
                            return;
                        }
                        sendJson(ex, 200, MiniJson.obj("id", "id_1"));
                        return;
                    }
                    sendJson(ex, 404, MiniJson.obj("error", "unhandled"));
                }
            });

            server.createContext("/upload/drive/v3/files", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    readAll(ex.getRequestBody());
                    String path = ex.getRequestURI().getPath();
                    if (path.endsWith("/file_day_1")) {
                        ex.getResponseHeaders().add("Location", baseUrl + "/resumable/upd_1");
                    } else {
                        ex.getResponseHeaders().add("Location", baseUrl + "/resumable/cre_1");
                    }
                    sendJson(ex, 200, "{}");
                }
            });

            server.createContext("/resumable/cre_1", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    byte[] chunk = readAll(ex.getRequestBody());
                    String contentRange = ex.getRequestHeaders().getFirst("Content-Range");
                    int step = uploadStep.incrementAndGet();
                    if (step == 1) {
                        assert ("bytes 0-262143/" + totalSize).equals(contentRange) : contentRange;
                        System.arraycopy(chunk, 0, partialBuf, 0, chunk.length);
                        ex.getResponseHeaders().add("Range", "bytes=0-262143");
                        ex.sendResponseHeaders(308, -1);
                        ex.close();
                        return;
                    }
                    if (step == 2 && "bytes */300000".equals(contentRange)) {
                        // Status probe
                        ex.getResponseHeaders().add("Range", "bytes=0-262143");
                        ex.sendResponseHeaders(308, -1);
                        ex.close();
                        return;
                    }
                    assert ("bytes 262144-299999/" + totalSize).equals(contentRange) : contentRange;
                    System.arraycopy(chunk, 0, partialBuf, 262144, chunk.length);
                    uploadedBlob.set(partialBuf.clone());
                    sendJson(ex, 200, MiniJson.obj("id", "id_2"));
                }
            });

            server.createContext("/resumable/upd_1", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    readAll(ex.getRequestBody());
                    sendJson(ex, 200, MiniJson.obj("id", "file_day_1"));
                }
            });

            server.start();

            DriveClient client = new DriveClient(baseUrl, baseUrl + "/token", "rt_123", "cid_123");
            DriveClient.TokenResponse tok = client.refreshAccessToken();
            assert "tok_1".equals(tok.accessToken);

            // 401 token refresh retry inside getAboutEmail
            String email = client.getAboutEmail();
            assert "user@example.com".equals(email);
            assert tokenCalls.get() == 2 : "expected token refresh on 401";

            assert "id_1".equals(client.newId());
            assert "folder_root".equals(client.findFolder("root", "Naru_Archive"));
            assert "id_2".equals(client.createFolder("folder_root", "2026-12"));

            // 409 idempotency on createFolder(id, ...)
            client.createFolder("dup_id", "folder_root", "conflict_folder");

            // findFile & downloadFile
            assert "file_day_1".equals(client.findFile("ev_folder", "2026-12-30.jsonl"));
            String dl = new String(client.downloadFile("file_day_1"), StandardCharsets.UTF_8);
            assert dl.contains("\"id\":\"a\"");

            // 404 handling
            try {
                client.downloadFile("missing_404");
                throw new AssertionError("Expected 404 DriveException");
            } catch (DriveException e) {
                assert e.isNotFound() && e.status == 404;
            }

            // 403 rateLimitExceeded -> 429 + Retry-After
            try {
                client.downloadFile("rate_403");
                throw new AssertionError("Expected 429 DriveException");
            } catch (DriveException e) {
                assert e.isRateLimited() && e.status == 429 && e.retryAfterMs == 7000L;
            }

            // startCreate + 308 partial resume + status probe + remaining upload
            String sessionUri = client.startCreate("id_2", "rec_folder", "call.m4a.naru", "application/octet-stream", totalSize);
            long firstRes = client.put(sessionUri, new ByteArrayInputStream(expectedBlob), totalSize, 0L, 262_144);
            // put() loops automatically through chunk 1 and chunk 2; step 1 returned 308 -> 262144, then put() sent chunk 2 -> -1L!
            // Let's also verify status probe & manual resume from offset 262144
            assert firstRes == -1L : "put completed full upload across 308 boundary";
            assert Arrays.equals(expectedBlob, uploadedBlob.get()) : "reassembled blob matches";

            // Reset step to test explicit status query (in == null) & manual offset resume
            uploadStep.set(1);
            long probed = client.put(sessionUri, null, totalSize, 0L, 0);
            assert probed == 262_144L : "status probe returned 262144";
            long resumed = client.put(sessionUri, new ByteArrayInputStream(expectedBlob), totalSize, probed, 262_144);
            assert resumed == -1L : "manual resume completed";
            assert Arrays.equals(expectedBlob, uploadedBlob.get());

            // startUpdate
            byte[] updBytes = "{\"v\":1,\"id\":\"a\"}\n".getBytes(StandardCharsets.UTF_8);
            String updUri = client.startUpdate("file_day_1", "application/x-ndjson", updBytes.length);
            assert updUri.endsWith("/resumable/upd_1");
            assert client.put(updUri, new ByteArrayInputStream(updBytes), updBytes.length, 0L, 0) == -1L;
        } finally {
            server.stop(0);
        }
    }

    private static void testWebhookClientFormattingAndRateLimits() throws Exception {
        String longBody = repeatChar('x', 2450) + " RRN 900101-1234567 OTP 482910";
        WebhookClient.WebhookEvent ev1 = new WebhookClient.WebhookEvent(
                1798656312345L,
                "2026-12-30T18:45:12.345+09:00",
                "noti",
                "com.example.bank",
                "Bank",
                "alerts",
                "msg",
                "Room",
                "Alice",
                "Card 4111-1111-1111-1111",
                "입금 계좌 110-123-456789 인증번호 123456",
                "payment"
        );
        WebhookClient.WebhookEvent evLong = new WebhookClient.WebhookEvent(
                1798656313000L,
                "2026-12-30T18:45:13.000+09:00",
                "noti",
                "com.example.chat",
                "Chat",
                "ch",
                "msg",
                "Room2",
                "Bob",
                "LongMsg",
                longBody,
                "chat"
        );
        List<WebhookClient.WebhookEvent> events = Arrays.asList(ev1, evLong);

        // STANDARD preset
        List<String> stdBatches = WebhookClient.formatBatches(WebhookClient.WebhookPreset.STANDARD, events, 1798656320000L);
        assert stdBatches.size() == 1;
        Map<String, Object> stdObj = MiniJson.parseObject(stdBatches.get(0));
        assert Integer.valueOf(2).equals(Integer.valueOf(MiniJson.integer(stdObj, "v", 0)));
        assert "naru".equals(MiniJson.str(stdObj, "source"));
        assert !stdBatches.get(0).contains("4111-1111-1111-1111");
        assert !stdBatches.get(0).contains("110-123-456789");
        assert !stdBatches.get(0).contains("123456");
        assert !stdBatches.get(0).contains("900101-1234567");
        assert stdBatches.get(0).contains("[CARD]");
        assert stdBatches.get(0).contains("[ACCOUNT]");
        assert stdBatches.get(0).contains("[OTP]");
        assert stdBatches.get(0).contains("[RRN]");

        // DISCORD & SLACK >2000 char split + forced Masker
        for (WebhookClient.WebhookPreset preset : Arrays.asList(
                WebhookClient.WebhookPreset.DISCORD, WebhookClient.WebhookPreset.SLACK)) {
            String field = preset == WebhookClient.WebhookPreset.DISCORD ? "content" : "text";
            List<String> batches = WebhookClient.formatBatches(preset, events, 1798656320000L);
            assert batches.size() >= 2 : "expected split for >2000 chars";
            StringBuilder joined = new StringBuilder();
            for (String b : batches) {
                Map<String, Object> obj = MiniJson.parseObject(b);
                String msg = MiniJson.str(obj, field);
                assert msg != null && msg.length() <= 2000 : preset + " length=" + (msg == null ? -1 : msg.length());
                joined.append(msg);
            }
            String full = joined.toString();
            assert !full.contains("900101-1234567") && full.contains("[RRN]");
            assert !full.contains("482910") && full.contains("[OTP]");
        }

        // HTTP server verification: live POST checks + 429 Retry-After header + JSON retry_after
        final List<String> receivedPayloads = new ArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/discord_ok", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    receivedPayloads.add(new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8));
                    sendJson(ex, 204, "");
                }
            });
            server.createContext("/rate_header", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    readAll(ex.getRequestBody());
                    ex.getResponseHeaders().add("Retry-After", "4");
                    sendJson(ex, 429, "{}");
                }
            });
            server.createContext("/rate_json", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    readAll(ex.getRequestBody());
                    sendJson(ex, 429, MiniJson.obj("message", "You are being rate limited.", "retry_after", Double.valueOf(1.5)));
                }
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();

            WebhookClient.sendBatch(base + "/discord_ok", WebhookClient.WebhookPreset.DISCORD, events, 1798656320000L);
            assert receivedPayloads.size() >= 2;
            for (String p : receivedPayloads) {
                String content = MiniJson.str(MiniJson.parseObject(p), "content");
                assert content != null && content.length() <= 2000;
            }

            try {
                WebhookClient.sendBatch(base + "/rate_header", WebhookClient.WebhookPreset.SLACK, Collections.singletonList(ev1), 1798656320000L);
                throw new AssertionError("Expected WebhookRateLimitException from header");
            } catch (WebhookClient.WebhookRateLimitException e) {
                assert e.retryAfterMs() == 4000L : "got " + e.retryAfterMs();
            }

            try {
                WebhookClient.sendBatch(base + "/rate_json", WebhookClient.WebhookPreset.DISCORD, Collections.singletonList(ev1), 1798656320000L);
                throw new AssertionError("Expected WebhookRateLimitException from JSON");
            } catch (WebhookClient.WebhookRateLimitException e) {
                assert e.retryAfterMs() == 1500L : "got " + e.retryAfterMs();
            }
        } finally {
            server.stop(0);
        }
    }

    private static void testWebhookSplitPreservesSurrogatePairs() {
        // "[chat] App: " is 12 chars; 1987 Korean chars reach index 1999,
        // placing the emoji surrogate pair across index 1999..2000.
        String body = repeatChar('가', 1987) + "\uD83D\uDE00" + "끝부분메시지";
        WebhookClient.WebhookEvent ev = new WebhookClient.WebhookEvent(
                1798656312345L,
                "2026-12-30T18:45:12.345+09:00",
                "noti",
                "com.example.chat",
                "App",
                "ch",
                "msg",
                "",
                "",
                "",
                body,
                "chat"
        );
        List<String> batches = WebhookClient.formatBatches(
                WebhookClient.WebhookPreset.DISCORD, Collections.singletonList(ev), 1798656320000L);
        assert batches.size() >= 2 : "expected split across 2000-char boundary";
        StringBuilder reassembled = new StringBuilder();
        for (String batch : batches) {
            String content = MiniJson.str(MiniJson.parseObject(batch), "content");
            assert content != null && !content.isEmpty() && content.length() <= 2000;
            assert !Character.isHighSurrogate(content.charAt(content.length() - 1))
                    : "unpaired trailing high surrogate in split chunk";
            assert !Character.isLowSurrogate(content.charAt(0))
                    : "unpaired leading low surrogate in split chunk";
            reassembled.append(content);
        }
        assert reassembled.toString().contains("\uD83D\uDE00");
    }

    private static String repeatChar(char c, int count) {
        char[] arr = new char[count];
        Arrays.fill(arr, c);
        return new String(arr);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = in.read(buf)) >= 0) {
            if (r > 0) {
                out.write(buf, 0, r);
            }
        }
        return out.toByteArray();
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "application/json; charset=UTF-8");
        if (status == 204 || bytes.length == 0) {
            ex.sendResponseHeaders(status, -1);
        } else {
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
        ex.close();
    }
}
