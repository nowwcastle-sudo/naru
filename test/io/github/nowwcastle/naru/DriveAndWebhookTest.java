package io.github.nowwcastle.naru;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
        testDriveConflictMergeAndOptionalSecret();
        testWebhookClientFormattingAndRateLimits();
        testWebhookLoopbackCleartextGuard();
        testWebhookFormatTextLineContextMasking();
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

        // Reverse client ID redirect URI generation (lowercased scheme)
        assert "com.googleusercontent.apps.demo-12345:/oauth2redirect".equals(
                OAuthPkce.reverseClientIdRedirectUri("DEMO-12345.apps.googleusercontent.com"));
        assert "com.googleusercontent.apps.demo-12345:/oauth2redirect".equals(
                OAuthPkce.reverseClientIdRedirectUri("  demo-12345.apps.googleusercontent.com  "));
        assert "".equals(OAuthPkce.reverseClientIdRedirectUri(""));
        assert "".equals(OAuthPkce.reverseClientIdRedirectUri(null));
        assert "".equals(OAuthPkce.reverseClientIdRedirectUri("example.com"));
        assert "".equals(OAuthPkce.reverseClientIdRedirectUri(".apps.googleusercontent.com"));

        // Loopback redirect URI helper
        assert "http://127.0.0.1:43210/callback".equals(OAuthPkce.loopbackRedirectUri(43210));

        // Valid redirect extraction across custom scheme, reverse client ID, and loopback
        String validUri = OAuthPkce.REDIRECT_URI + "?code=auth_code_123&state=" + state;
        assert "auth_code_123".equals(OAuthPkce.extractAuthCode(validUri, state));
        assert "auth_code_123".equals(OAuthPkce.extractAuthCode(validUri, state, OAuthPkce.REDIRECT_URI));

        String reverseRedirect = OAuthPkce.reverseClientIdRedirectUri("demo-12345.apps.googleusercontent.com");
        String reverseUri = reverseRedirect + "?code=rev_code_456&state=" + state;
        assert "rev_code_456".equals(OAuthPkce.extractAuthCode(reverseUri, state, reverseRedirect));

        String loopRedirect = OAuthPkce.loopbackRedirectUri(54321);
        String loopUri = loopRedirect + "?code=loop_code_789&state=" + state;
        assert "loop_code_789".equals(OAuthPkce.extractAuthCode(loopUri, state, loopRedirect));

        // Wrong redirect URI / unexpected scheme rejected
        try {
            OAuthPkce.extractAuthCode(loopUri, state, OAuthPkce.REDIRECT_URI);
            throw new AssertionError("Expected expectedRedirectUri mismatch");
        } catch (IllegalArgumentException expected) {
            // Expected
        }
        try {
            OAuthPkce.extractAuthCode("http://example.com:54321/callback?code=x&state=" + state, state, null);
            throw new AssertionError("Expected non-loopback http rejection");
        } catch (IllegalArgumentException expected) {
            // Expected
        }

        // CSRF state mismatch rejected even when error param is spoofed
        try {
            OAuthPkce.extractAuthCode(
                    OAuthPkce.REDIRECT_URI + "?error=spoofed&error_description=fake&state=wrong_state", state);
            throw new AssertionError("Expected CSRF mismatch before error handling");
        } catch (SecurityException expected) {
            // Expected
        }
        try {
            OAuthPkce.extractAuthCode(OAuthPkce.REDIRECT_URI + "?code=abc&state=wrong_state", state);
            throw new AssertionError("Expected CSRF mismatch");
        } catch (SecurityException expected) {
            // Expected
        }

        // access_denied error rejected when state matches, description clipped
        try {
            OAuthPkce.extractAuthCode(OAuthPkce.REDIRECT_URI + "?error=access_denied&state=" + state, state);
            throw new AssertionError("Expected access_denied error");
        } catch (IllegalStateException expected) {
            assert expected.getMessage().contains("access_denied");
        }

        // Embedded LoopbackReceiver real socket test (404 on /favicon.ico, 200 OK on /callback)
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try (final OAuthPkce.LoopbackReceiver receiver = new OAuthPkce.LoopbackReceiver()) {
            assert receiver.getPort() > 0 && receiver.getPort() == receiver.port();
            assert receiver.getRedirectUri().equals(OAuthPkce.loopbackRedirectUri(receiver.getPort()));
            assert receiver.redirectUri().equals(receiver.getRedirectUri());

            Future<String> callbackFuture = exec.submit(new Callable<String>() {
                @Override
                public String call() throws Exception {
                    return receiver.awaitRedirectUri(5000L, state);
                }
            });

            // 1) Browser noise request -> 404 Not Found
            String favResp = sendRawHttpGet("127.0.0.1", receiver.getPort(), "/favicon.ico");
            assert favResp.startsWith("HTTP/1.1 404") : "Expected 404 for /favicon.ico, got: " + favResp;

            // 1b) Forged callback with wrong CSRF state -> 400 Bad Request, loop stays alive
            String badStateResp = sendRawHttpGet(
                    "127.0.0.1", receiver.getPort(), "/callback?code=evil&state=wrong_csrf");
            assert badStateResp.startsWith("HTTP/1.1 400") : "Expected 400 for wrong state, got: " + badStateResp;

            // 1c) Malformed percent-encoding -> 400 Bad Request, loop stays alive
            String badEncResp = sendRawHttpGet(
                    "127.0.0.1", receiver.getPort(), "/callback?state=%ZZ");
            assert badEncResp.startsWith("HTTP/1.1 400") : "Expected 400 for bad encoding, got: " + badEncResp;

            // 2) Actual OAuth redirect -> 200 OK HTML + callback URI returned
            String cbResp = sendRawHttpGet(
                    "127.0.0.1",
                    receiver.getPort(),
                    "/callback?code=sock_code_999&state=" + state);
            assert cbResp.startsWith("HTTP/1.1 200") : "Expected 200 for /callback, got: " + cbResp;
            assert cbResp.contains("Authentication complete") || cbResp.contains("complete");

            String capturedUri = callbackFuture.get();
            assert (receiver.getRedirectUri() + "?code=sock_code_999&state=" + state).equals(capturedUri)
                    : "Captured URI mismatch: " + capturedUri;
            assert "sock_code_999".equals(
                    OAuthPkce.extractAuthCode(capturedUri, state, receiver.getRedirectUri()));

            // 3) Timeout throws IOException when no /callback arrives
            try {
                receiver.awaitCallback(60L);
                throw new AssertionError("Expected LoopbackReceiver timeout IOException");
            } catch (IOException expected) {
                // Expected
            }

            // 4) Non-canonical Base64URL rejected by Crypto.fromB64urlNoPad
            try {
                Crypto.fromB64urlNoPad("AAEC=");
                throw new AssertionError("Expected padded Base64URL rejection");
            } catch (IllegalArgumentException expected) {
                // Expected
            }
        } finally {
            exec.shutdownNow();
        }

        // Token exchange against fake /token server (without and with optional client_secret)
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

            OAuthPkce.TokenResult resWithSecret = OAuthPkce.exchangeCode(
                    tokenUrl, "test-client-id", "opt-secret-xyz", "auth_code_456", verifier, loopRedirect);
            assert "ya29.pkce_access".equals(resWithSecret.accessToken);
            assert seenForm.get().contains("client_secret=opt-secret-xyz");
            assert seenForm.get().contains("redirect_uri=");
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
                        if (query != null && query.contains("fields=")) {
                            sendJson(ex, 200, MiniJson.obj(
                                    "id", "file_day_1",
                                    "modifiedTime", "2026-12-30T18:45:12.345Z",
                                    "version", "42",
                                    "size", "1234",
                                    "trashed", Boolean.FALSE
                            ));
                            return;
                        }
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

            // findFile, getFileMeta & downloadFile
            assert "file_day_1".equals(client.findFile("ev_folder", "2026-12-30.jsonl"));
            DriveClient.FileMeta meta = client.getFileMeta("file_day_1");
            assert "file_day_1".equals(meta.id);
            assert "2026-12-30T18:45:12.345Z".equals(meta.modifiedTime);
            assert "42".equals(meta.version);
            assert meta.size == 1234L;
            assert !meta.trashed;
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

            // Invalid fileId rejected
            try {
                client.downloadFile("../evil");
                throw new AssertionError("Expected IllegalArgumentException for unsafe fileId");
            } catch (IllegalArgumentException expected) {
                // Expected
            }

            // Deeply nested JSON rejected by MiniJson MAX_DEPTH
            StringBuilder deep = new StringBuilder();
            for (int i = 0; i < 80; i++) deep.append('[');
            for (int i = 0; i < 80; i++) deep.append(']');
            try {
                MiniJson.parseValue(deep.toString());
                throw new AssertionError("Expected nesting depth rejection");
            } catch (IllegalArgumentException expected) {
                // Expected
            }
        } finally {
            server.stop(0);
        }
    }

    private static void testDriveConflictMergeAndOptionalSecret() throws Exception {
        final AtomicReference<String> lastTokenForm = new AtomicReference<String>("");
        final AtomicReference<String> mergedUpload = new AtomicReference<String>("");
        final String remoteJsonl = "{\"v\":1,\"id\":\"remote_1\",\"ts_ms\":100}\n"
                + "{\"v\":1,\"id\":\"shared_2\",\"ts_ms\":200}\n";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            final String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/token", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    lastTokenForm.set(new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8));
                    sendJson(ex, 200, MiniJson.obj("access_token", "tok_cs", "expires_in", Integer.valueOf(3600)));
                }
            });
            server.createContext("/drive/v3/files", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    String method = ex.getRequestMethod();
                    String path = ex.getRequestURI().getPath();
                    if ("GET".equals(method) && path.equals("/drive/v3/files")) {
                        sendJson(ex, 200, MiniJson.obj("files",
                                Collections.singletonList(Collections.singletonMap("id", "existing_day_id"))));
                        return;
                    }
                    if ("GET".equals(method) && path.equals("/drive/v3/files/existing_day_id")) {
                        byte[] data = remoteJsonl.getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(200, data.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(data);
                        }
                        return;
                    }
                    sendJson(ex, 404, MiniJson.obj("error", "not_found"));
                }
            });
            server.createContext("/upload/drive/v3/files", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    readAll(ex.getRequestBody());
                    String path = ex.getRequestURI().getPath();
                    if (path.endsWith("/existing_day_id")) {
                        ex.getResponseHeaders().add("Location", baseUrl + "/resumable/merged_upd");
                        sendJson(ex, 200, "{}");
                    } else {
                        sendJson(ex, 409, MiniJson.obj("error", "conflict"));
                    }
                }
            });
            server.createContext("/resumable/merged_upd", new HttpHandler() {
                @Override
                public void handle(HttpExchange ex) throws IOException {
                    mergedUpload.set(new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8));
                    sendJson(ex, 200, MiniJson.obj("id", "existing_day_id"));
                }
            });
            server.start();

            // 1) Optional clientSecret omitted vs included in DriveClient refresh
            DriveClient noSecretClient = new DriveClient(baseUrl, baseUrl + "/token", "rt_1", "cid_1");
            noSecretClient.refreshAccessToken();
            assert !lastTokenForm.get().contains("client_secret");

            DriveClient secretClient = new DriveClient(baseUrl, baseUrl + "/token", "rt_1", "cid_1", "sec_val_99");
            secretClient.refreshAccessToken();
            assert lastTokenForm.get().contains("client_secret=sec_val_99");

            // 2) 409 Conflict -> findFile -> downloadFile -> mergeJsonlById -> startUpdate -> put
            List<String> localLines = Arrays.asList(
                    "{\"v\":1,\"id\":\"shared_2\",\"ts_ms\":200}",
                    "{\"v\":1,\"id\":\"local_3\",\"ts_ms\":300}"
            );
            byte[] localPayload = DriveRules.jsonl(localLines);
            try {
                secretClient.startCreate("new_id", "ev_folder", "2026-12-30.jsonl",
                        "application/x-ndjson", localPayload.length);
                throw new AssertionError("Expected 409 Conflict on startCreate");
            } catch (DriveException ce) {
                assert ce.isConflict();
                String existingId = secretClient.findFile("ev_folder", "2026-12-30.jsonl");
                assert "existing_day_id".equals(existingId);
                String downloaded = new String(secretClient.downloadFile(existingId), StandardCharsets.UTF_8);
                String merged = DriveRules.mergeJsonlById(downloaded, localLines);
                byte[] mergedBytes = merged.getBytes(StandardCharsets.UTF_8);
                String updUri = secretClient.startUpdate(existingId, "application/x-ndjson", mergedBytes.length);
                long putRes = secretClient.put(
                        updUri, new ByteArrayInputStream(mergedBytes), mergedBytes.length, 0L, 0);
                assert putRes == -1L;
            }
            String expected = "{\"v\":1,\"id\":\"remote_1\",\"ts_ms\":100}\n"
                    + "{\"v\":1,\"id\":\"shared_2\",\"ts_ms\":200}\n"
                    + "{\"v\":1,\"id\":\"local_3\",\"ts_ms\":300}\n";
            assert expected.equals(mergedUpload.get()) : "Merged upload mismatch: " + mergedUpload.get();
        } finally {
            server.stop(0);
        }
    }

    private static void testWebhookLoopbackCleartextGuard() {
        assert "https://hooks.example.org/naru".equals(
                WebhookClient.validateWebhookUrl("  https://hooks.example.org/naru  "));
        assert "http://127.0.0.1:8080/hook".equals(
                WebhookClient.validateWebhookUrl("http://127.0.0.1:8080/hook"));
        assert "http://localhost:8080/hook".equals(
                WebhookClient.validateWebhookUrl("http://localhost:8080/hook"));
        assert "http://[::1]:8080/hook".equals(
                WebhookClient.validateWebhookUrl("http://[::1]:8080/hook"));

        String[] rejected = new String[]{
                "http://example.com/hook",
                "http://203.0.113.10:8080/hook",
                "http://198.51.100.2/hook",
                "ftp://127.0.0.1/hook",
                "https://"
        };
        for (String bad : rejected) {
            try {
                WebhookClient.validateWebhookUrl(bad);
                throw new AssertionError("Expected rejection for webhook URL: " + bad);
            } catch (IllegalArgumentException expected) {
                // Expected
            }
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

    private static void testWebhookFormatTextLineContextMasking() {
        WebhookClient.WebhookEvent otpEv = new WebhookClient.WebhookEvent(
                1798656312345L,
                "2026-12-30T18:45:12.345+09:00",
                "noti",
                "com.auth.app",
                "Auth",
                "2fa",
                "msg",
                "Auth",
                "Auth",
                "본인인증",
                "입력 코드: 998877 일회용 잔액 125000원",
                "otp"
        );
        String line = WebhookClient.formatTextLine(otpEv);
        assert !line.contains("998877") && line.contains("[OTP]") : "OTP masked: " + line;
        assert line.contains("125000원") : "currency preserved: " + line;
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

    private static String sendRawHttpGet(String host, int port, String target) throws IOException {
        try (Socket sock = new Socket(host, port)) {
            sock.setSoTimeout(3000);
            OutputStream out = sock.getOutputStream();
            String req = "GET " + target + " HTTP/1.1\r\nHost: " + host + ":" + port + "\r\nConnection: close\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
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
