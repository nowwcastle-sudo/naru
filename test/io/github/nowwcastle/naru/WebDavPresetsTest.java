package io.github.nowwcastle.naru;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;
import javax.net.ssl.SSLHandshakeException;

/**
 * Pure-Java unit tests for WebDavPresets.java.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class WebDavPresetsTest {

    public static void main(String[] args) {
        testNormalizeAndBuildUrl();
        testSanitizePastedUrl();
        testQuickConnectDetection();
        testClassifyErrorsAndCopyHygiene();
        System.out.println("WebDavPresetsTest: ALL PASSED");
    }

    private static void testNormalizeAndBuildUrl() {
        assert WebDavPresets.PRESET_SYNOLOGY.equals(WebDavPresets.normalizePreset("SYNOLOGY"));
        assert WebDavPresets.PRESET_NEXTCLOUD.equals(WebDavPresets.normalizePreset("nextcloud"));
        assert WebDavPresets.PRESET_OWNCLOUD.equals(WebDavPresets.normalizePreset("ownCloud"));
        assert WebDavPresets.PRESET_CUSTOM.equals(WebDavPresets.normalizePreset("unknown"));

        // Synology adds :5006 if no port given, respects explicit port
        assert "https://nas.example.com:5006".equals(
                WebDavPresets.buildUrl(WebDavPresets.PRESET_SYNOLOGY, "nas.example.com", "alice"));
        assert "https://nas.example.com:8443/dav".equals(
                WebDavPresets.buildUrl(WebDavPresets.PRESET_SYNOLOGY, "Https://nas.example.com:8443/dav/?x=1#top", "alice"));

        // Nextcloud & ownCloud auto-build /remote.php/dav/files/<user>/
        assert "https://cloud.example.com/remote.php/dav/files/alice%20kim".equals(
                WebDavPresets.buildUrl(WebDavPresets.PRESET_NEXTCLOUD, "https://cloud.example.com/", "alice kim"));
        assert "https://cloud.example.com/nc/remote.php/dav/files/bob".equals(
                WebDavPresets.buildUrl(WebDavPresets.PRESET_NEXTCLOUD, "https://cloud.example.com/nc/remote.php/dav/files/old/", "bob"));
        assert "https://own.example.com/remote.php/dav/files/carol".equals(
                WebDavPresets.buildUrl(WebDavPresets.PRESET_OWNCLOUD, "https://own.example.com/remote.php/webdav/", "carol"));

        // Preview placeholder when user empty
        assert "https://cloud.example.com/remote.php/dav/files/<user>/".equals(
                WebDavPresets.previewUrl(WebDavPresets.PRESET_NEXTCLOUD, "https://cloud.example.com", ""));

        // Plain http:// preserved so WebDavClient rejects cleartext instead of silently upgrading
        assert "http://nas.example.com:5005".equals(
                WebDavPresets.buildUrl(WebDavPresets.PRESET_CUSTOM, "Http://nas.example.com:5005/", ""));
    }

    private static void testSanitizePastedUrl() {
        WebDavPresets.ParsedPaste p1 = WebDavPresets.sanitizePastedUrl(
                "  \u200BHttps://alice:s3cr%40t@cloud.example.com/remote.php/dav/files/alice/?foo=bar#frag  ");
        assert "https://cloud.example.com".equals(p1.hostOrBaseUrl) : p1.hostOrBaseUrl;
        assert "alice".equals(p1.user) : p1.user;
        assert "s3cr@t".equals(p1.secret) : p1.secret;
        assert WebDavPresets.PRESET_NEXTCLOUD.equals(p1.detectedPreset) : p1.detectedPreset;
        assert !p1.insecureHttp;

        WebDavPresets.ParsedPaste p2 = WebDavPresets.sanitizePastedUrl(
                "{\"url\":\"Https://nas.example.com:5006/?token=1\",\"username\":\"naru\",\"password\":\"app-pw\"}");
        assert "https://nas.example.com:5006".equals(p2.hostOrBaseUrl) : p2.hostOrBaseUrl;
        assert "naru".equals(p2.user) : p2.user;
        assert "app-pw".equals(p2.secret) : p2.secret;
        assert WebDavPresets.PRESET_SYNOLOGY.equals(p2.detectedPreset) : p2.detectedPreset;

        WebDavPresets.ParsedPaste p3 = WebDavPresets.sanitizePastedUrl(
                "Http://nas.example.com:5005/dav/");
        assert "http://nas.example.com:5005/dav".equals(p3.hostOrBaseUrl) : p3.hostOrBaseUrl;
        assert p3.insecureHttp;

        WebDavPresets.ParsedPaste p4 = WebDavPresets.sanitizePastedUrl(
                "https://own.example.com/remote.php/webdav/");
        assert "https://own.example.com".equals(p4.hostOrBaseUrl) : p4.hostOrBaseUrl;
        assert WebDavPresets.PRESET_OWNCLOUD.equals(p4.detectedPreset) : p4.detectedPreset;
    }

    private static void testQuickConnectDetection() {
        assert WebDavPresets.isQuickConnectUrl("https://mybox.quickconnect.to");
        assert WebDavPresets.isQuickConnectUrl("mybox.quickconnect.to/dav");
        assert !WebDavPresets.isQuickConnectUrl("https://nas.example.com:5006");
        assert !WebDavPresets.isQuickConnectUrl("https://quickconnect.to.example.com");
    }

    private static void testClassifyErrorsAndCopyHygiene() {
        Locale prev = Locale.getDefault();
        try {
            for (Locale loc : new Locale[]{Locale.US, Locale.KOREAN}) {
                Locale.setDefault(loc);
                WebDavPresets.ErrorInfo[] infos = new WebDavPresets.ErrorInfo[]{
                        WebDavPresets.classifyError(new UnknownHostException("nas.example.com"), 0),
                        WebDavPresets.classifyError(new SSLHandshakeException("untrusted"), 0),
                        WebDavPresets.classifyError(new SocketTimeoutException("timeout"), 0),
                        WebDavPresets.classifyError(new ConnectException("refused"), 0),
                        WebDavPresets.classifyError(new DriveException(401, "Unauthorized", 0L), 0),
                        WebDavPresets.classifyError(new DriveException(403, "Forbidden", 0L), 0),
                        WebDavPresets.classifyError(new DriveException(404, "Not Found", 0L), 0),
                        WebDavPresets.classifyError(new DriveException(405, "Method Not Allowed", 0L), 0),
                        WebDavPresets.classifyError(new DriveException(501, "Not Implemented", 0L), 0),
                        WebDavPresets.classifyError(new DriveException(429, "Rate limit", 0L), 0),
                        WebDavPresets.classifyError(new DriveException(502, "Bad gateway", 0L), 0),
                        WebDavPresets.classifyError(new IllegalArgumentException("WebDAV URL must use https://"), 0),
                        WebDavPresets.quickConnectError()
                };
                String[] expected = new String[]{
                        WebDavPresets.CODE_DNS,
                        WebDavPresets.CODE_TLS,
                        WebDavPresets.CODE_TIMEOUT,
                        WebDavPresets.CODE_CONNECT,
                        WebDavPresets.CODE_AUTH,
                        WebDavPresets.CODE_AUTH,
                        WebDavPresets.CODE_NOT_FOUND,
                        WebDavPresets.CODE_METHOD,
                        WebDavPresets.CODE_METHOD,
                        WebDavPresets.CODE_RATE,
                        WebDavPresets.CODE_SERVER,
                        WebDavPresets.CODE_INVALID_URL,
                        WebDavPresets.CODE_QUICKCONNECT
                };
                for (int i = 0; i < infos.length; i++) {
                    assert expected[i].equals(infos[i].code) : "mismatch " + i + ": " + infos[i].code;
                    assert !infos[i].message.isEmpty();
                    assert !infos[i].message.contains("!") : "no exclamation: " + infos[i].message;
                    assert !infos[i].message.contains("\u2014") : "no em dash: " + infos[i].message;
                    if (Locale.US.equals(loc)) {
                        assert !containsHangul(infos[i].message) : "Korean leak in EN: " + infos[i].message;
                    }
                }
                for (String preset : WebDavPresets.ALL_PRESETS) {
                    String hint = WebDavPresets.presetHint(preset);
                    String label = WebDavPresets.presetLabel(preset);
                    assert !hint.contains("!") && !hint.contains("\u2014");
                    assert !label.contains("!") && !label.contains("\u2014");
                    if (Locale.US.equals(loc)) {
                        assert !containsHangul(hint) : "Korean leak in hint: " + hint;
                        assert !containsHangul(label) : "Korean leak in label: " + label;
                    }
                }
            }
        } finally {
            Locale.setDefault(prev);
        }
    }

    private static boolean containsHangul(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '\uAC00' && ch <= '\uD7A3') {
                return true;
            }
        }
        return false;
    }
}
