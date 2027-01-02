package io.github.nowwcastle.naru;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.PortUnreachableException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SSLException;

/**
 * Pure-Java WebDAV preset URL builder, smart clipboard paste sanitizer,
 * and granular connection error classifier.
 * Zero android.* or third-party dependencies; Java 8 / Android API 29+ compatible.
 */
public final class WebDavPresets {

    public static final String PRESET_SYNOLOGY = "synology";
    public static final String PRESET_NEXTCLOUD = "nextcloud";
    public static final String PRESET_OWNCLOUD = "owncloud";
    public static final String PRESET_CUSTOM = "custom";

    public static final String[] ALL_PRESETS = new String[]{
            PRESET_SYNOLOGY,
            PRESET_NEXTCLOUD,
            PRESET_OWNCLOUD,
            PRESET_CUSTOM
    };

    public static final String CODE_INVALID_URL = "INVALID_URL";
    public static final String CODE_QUICKCONNECT = "QUICKCONNECT";
    public static final String CODE_DNS = "DNS";
    public static final String CODE_TLS = "TLS";
    public static final String CODE_TIMEOUT = "TIMEOUT";
    public static final String CODE_CONNECT = "CONNECT";
    public static final String CODE_AUTH = "AUTH";
    public static final String CODE_NOT_FOUND = "NOT_FOUND";
    public static final String CODE_METHOD = "METHOD";
    public static final String CODE_RATE = "RATE";
    public static final String CODE_SERVER = "SERVER";
    public static final String CODE_IO = "IO";

    private static final String DAV_FILES_PREFIX = "/remote.php/dav/files/";
    private static final String OWNCLOUD_LEGACY_PREFIX = "/remote.php/webdav";

    public static final class ParsedPaste {
        public final String hostOrBaseUrl;
        public final String user;
        public final String secret;
        public final String detectedPreset;
        public final boolean insecureHttp;

        public ParsedPaste(
                String hostOrBaseUrl,
                String user,
                String secret,
                String detectedPreset,
                boolean insecureHttp) {
            this.hostOrBaseUrl = hostOrBaseUrl == null ? "" : hostOrBaseUrl;
            this.user = user == null ? "" : user;
            this.secret = secret == null ? "" : secret;
            this.detectedPreset = normalizePreset(detectedPreset);
            this.insecureHttp = insecureHttp;
        }
    }

    public static final class ErrorInfo {
        public final String code;
        public final int httpCode;
        public final String message;

        public ErrorInfo(String code, int httpCode, String message) {
            this.code = code == null ? CODE_IO : code;
            this.httpCode = httpCode;
            this.message = message == null ? "" : message;
        }
    }

    private WebDavPresets() {}

    public static String normalizePreset(String raw) {
        if (raw == null) {
            return PRESET_CUSTOM;
        }
        String lower = raw.trim().toLowerCase(Locale.US);
        if (PRESET_SYNOLOGY.equals(lower)) {
            return PRESET_SYNOLOGY;
        }
        if (PRESET_NEXTCLOUD.equals(lower)) {
            return PRESET_NEXTCLOUD;
        }
        if (PRESET_OWNCLOUD.equals(lower)) {
            return PRESET_OWNCLOUD;
        }
        return PRESET_CUSTOM;
    }

    public static int presetIndex(String preset) {
        String norm = normalizePreset(preset);
        for (int i = 0; i < ALL_PRESETS.length; i++) {
            if (ALL_PRESETS[i].equals(norm)) {
                return i;
            }
        }
        return ALL_PRESETS.length - 1;
    }

    public static String presetLabel(String preset) {
        String norm = normalizePreset(preset);
        if (PRESET_SYNOLOGY.equals(norm)) {
            return "Synology DSM";
        }
        if (PRESET_NEXTCLOUD.equals(norm)) {
            return "Nextcloud";
        }
        if (PRESET_OWNCLOUD.equals(norm)) {
            return "ownCloud";
        }
        return L.t("직접 입력 (HTTPS)", "Custom (HTTPS)");
    }

    public static String presetHint(String preset) {
        String norm = normalizePreset(preset);
        if (PRESET_SYNOLOGY.equals(norm)) {
            return L.t("포트 :5006과 WebDAV Server 패키지가 필요합니다. QuickConnect 주소는 WebDAV를 지원하지 않습니다.", "Requires WebDAV Server package on port :5006. QuickConnect URLs are not supported for WebDAV.");
        }
        if (PRESET_NEXTCLOUD.equals(norm)) {
            return L.t("기본 주소만 입력하면 /remote.php/dav/files/<아이디>/ 경로가 자동 생성됩니다. 2단계 인증 사용 시 앱 비밀번호를 입력하세요.", "Path /remote.php/dav/files/<user>/ is built automatically. Use an App Password if 2FA is enabled.");
        }
        if (PRESET_OWNCLOUD.equals(norm)) {
            return L.t("기본 주소만 입력하면 /remote.php/dav/files/<아이디>/ 경로가 자동 생성됩니다. 구버전은 직접 입력에서 /remote.php/webdav/를 사용하세요.", "Path /remote.php/dav/files/<user>/ is built automatically. Legacy servers can use Custom with /remote.php/webdav/.");
        }
        return L.t("유효한 인증서가 있는 https:// WebDAV 엔드포인트 주소를 입력하세요.", "Enter an https:// WebDAV endpoint URL with a valid TLS certificate.");
    }

    public static String presetPlaceholder(String preset) {
        String norm = normalizePreset(preset);
        if (PRESET_SYNOLOGY.equals(norm)) {
            return "https://nas.example.com:5006";
        }
        if (PRESET_NEXTCLOUD.equals(norm)) {
            return "https://cloud.example.com";
        }
        if (PRESET_OWNCLOUD.equals(norm)) {
            return "https://owncloud.example.com";
        }
        return "https://nas.example.com/dav";
    }

    public static boolean isQuickConnectUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return false;
        }
        String norm = lowercaseSchemeAndTrim(rawUrl);
        if (norm.indexOf("://") < 0) {
            norm = "https://" + norm;
        }
        try {
            URI uri = URI.create(norm);
            String host = uri.getHost();
            if (host == null) {
                return false;
            }
            String lower = host.toLowerCase(Locale.US);
            return lower.equals("quickconnect.to") || lower.endsWith(".quickconnect.to");
        } catch (IllegalArgumentException ignored) {
            return norm.toLowerCase(Locale.US).contains(".quickconnect.to");
        }
    }

    public static ParsedPaste sanitizePastedUrl(String rawClipboard) {
        if (rawClipboard == null) {
            return new ParsedPaste("", "", "", PRESET_CUSTOM, false);
        }
        String trimmed = stripInvisibleWhitespace(rawClipboard);
        if (trimmed.isEmpty()) {
            return new ParsedPaste("", "", "", PRESET_CUSTOM, false);
        }

        String jsonUrl = "";
        String jsonUser = "";
        String jsonSecret = "";
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                Map<String, Object> obj = MiniJson.parseObject(trimmed);
                jsonUrl = firstNonEmpty(obj, "url", "baseUrl", "base_url", "server", "endpoint");
                jsonUser = firstNonEmpty(obj, "user", "username", "login");
                jsonSecret = firstNonEmpty(obj, "password", "pass", "secret", "token");
                if (!jsonUrl.isEmpty()) {
                    trimmed = stripInvisibleWhitespace(jsonUrl);
                }
            } catch (IllegalArgumentException ignored) {
                // Fall through and treat as plain text.
            }
        }

        String normalized = lowercaseSchemeAndTrim(trimmed);
        boolean hasScheme = normalized.indexOf("://") > 0;
        if (!hasScheme && !normalized.isEmpty()) {
            normalized = "https://" + normalized;
        }

        boolean insecureHttp = normalized.startsWith("http://");
        String user = jsonUser;
        String secret = jsonSecret;
        String hostOrBase = stripQueryAndFragment(normalized);
        String detectedPreset = PRESET_CUSTOM;

        try {
            URI uri = URI.create(hostOrBase);
            String scheme = uri.getScheme() == null ? "https" : uri.getScheme().toLowerCase(Locale.US);
            insecureHttp = "http".equals(scheme);

            String rawUserInfo = uri.getRawUserInfo();
            if (rawUserInfo != null && !rawUserInfo.isEmpty()) {
                int colon = rawUserInfo.indexOf(':');
                if (colon >= 0) {
                    String parsedUser = urlDecodeSafe(rawUserInfo.substring(0, colon));
                    String parsedPass = urlDecodeSafe(rawUserInfo.substring(colon + 1));
                    if (user.isEmpty()) {
                        user = parsedUser;
                    }
                    if (secret.isEmpty()) {
                        secret = parsedPass;
                    }
                } else if (user.isEmpty()) {
                    user = urlDecodeSafe(rawUserInfo);
                }
            }

            String host = uri.getHost();
            int port = uri.getPort();
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (host != null && !host.isEmpty()) {
                String hostPort = host + (port > 0 ? ":" + port : "");
                String lowerPath = path.toLowerCase(Locale.US);
                int davIdx = lowerPath.indexOf(DAV_FILES_PREFIX);
                int legacyIdx = lowerPath.indexOf(OWNCLOUD_LEGACY_PREFIX);
                if (davIdx >= 0) {
                    detectedPreset = PRESET_NEXTCLOUD;
                    String prefix = path.substring(0, davIdx);
                    String remainder = path.substring(davIdx + DAV_FILES_PREFIX.length());
                    int slash = remainder.indexOf('/');
                    String pathUser = slash >= 0 ? remainder.substring(0, slash) : remainder;
                    if (user.isEmpty() && !pathUser.isEmpty()) {
                        user = urlDecodeSafe(pathUser);
                    }
                    hostOrBase = scheme + "://" + hostPort + stripTrailingSlashes(prefix);
                } else if (legacyIdx >= 0) {
                    detectedPreset = PRESET_OWNCLOUD;
                    String prefix = path.substring(0, legacyIdx);
                    hostOrBase = scheme + "://" + hostPort + stripTrailingSlashes(prefix);
                } else {
                    String cleanPath = stripTrailingSlashes(path);
                    hostOrBase = scheme + "://" + hostPort + cleanPath;
                    if (port == 5006) {
                        detectedPreset = PRESET_SYNOLOGY;
                    }
                }
            } else {
                hostOrBase = stripTrailingSlashes(hostOrBase);
            }
        } catch (IllegalArgumentException ignored) {
            hostOrBase = stripTrailingSlashes(hostOrBase);
        }

        return new ParsedPaste(hostOrBase, user, secret, detectedPreset, insecureHttp);
    }

    public static String buildUrl(String preset, String rawHostOrBase, String rawUser) {
        String normPreset = normalizePreset(preset);
        String trimmed = stripInvisibleWhitespace(rawHostOrBase == null ? "" : rawHostOrBase);
        if (trimmed.isEmpty()) {
            return "";
        }
        String normalized = stripTrailingSlashes(stripQueryAndFragment(lowercaseSchemeAndTrim(trimmed)));
        if (normalized.indexOf("://") < 0) {
            normalized = "https://" + normalized;
        }
        if (normalized.startsWith("http://")) {
            return normalized;
        }
        String user = rawUser == null ? "" : rawUser.trim();
        try {
            URI uri = URI.create(normalized);
            String host = uri.getHost();
            if (host == null || host.trim().isEmpty()) {
                return normalized;
            }
            String scheme = uri.getScheme().toLowerCase(Locale.US);
            int port = uri.getPort();
            String path = uri.getRawPath() == null ? "" : stripTrailingSlashes(uri.getRawPath());

            if (PRESET_SYNOLOGY.equals(normPreset)) {
                if (port <= 0 && !path.isEmpty()) {
                    return scheme + "://" + host + path;
                }
                int effPort = port > 0 ? port : 5006;
                String base = scheme + "://" + host + ":" + effPort;
                return path.isEmpty() ? base : base + path;
            }
            if (PRESET_NEXTCLOUD.equals(normPreset) || PRESET_OWNCLOUD.equals(normPreset)) {
                String origin = scheme + "://" + host + (port > 0 ? ":" + port : "");
                String basePrefix = stripDavSuffix(path);
                if (user.isEmpty()) {
                    return origin + basePrefix;
                }
                return origin + basePrefix + DAV_FILES_PREFIX + encodePathSegment(user);
            }
            return scheme + "://" + host + (port > 0 ? ":" + port : "") + path;
        } catch (IllegalArgumentException ignored) {
            return normalized;
        }
    }

    public static String previewUrl(String preset, String rawHostOrBase, String rawUser) {
        String normPreset = normalizePreset(preset);
        String built = buildUrl(normPreset, rawHostOrBase, rawUser);
        if (built.isEmpty()) {
            return presetPlaceholder(normPreset)
                    + ((PRESET_NEXTCLOUD.equals(normPreset) || PRESET_OWNCLOUD.equals(normPreset))
                    ? DAV_FILES_PREFIX + "<user>/" : "/");
        }
        if ((PRESET_NEXTCLOUD.equals(normPreset) || PRESET_OWNCLOUD.equals(normPreset))
                && (rawUser == null || rawUser.trim().isEmpty())
                && !built.contains(DAV_FILES_PREFIX)) {
            return built + DAV_FILES_PREFIX + "<user>/";
        }
        return built.endsWith("/") ? built : built + "/";
    }

    public static ErrorInfo classifyError(Throwable e, int httpCode) {
        int code = httpCode;
        if (code <= 0 && e instanceof DriveException) {
            code = ((DriveException) e).status;
        }

        if (e != null && hasCause(e, IllegalArgumentException.class)) {
            String msg = safeMsg(e);
            if (msg.toLowerCase(Locale.US).contains("https://")
                    || msg.toLowerCase(Locale.US).contains("cleartext")) {
                return new ErrorInfo(CODE_INVALID_URL, 0,
                        L.t("보안상 https:// 주소만 허용됩니다. http:// 대신 https://를 사용하세요.", "Only https:// URLs are allowed. Replace http:// with https://."));
            }
            if (msg.toLowerCase(Locale.US).contains("credentials")) {
                return new ErrorInfo(CODE_INVALID_URL, 0,
                        L.t("주소 안에 아이디·비밀번호를 넣지 말고 아래 입력란에 따로 입력하세요.", "Do not put credentials inside the URL. Enter them in the fields below."));
            }
            return new ErrorInfo(CODE_INVALID_URL, 0,
                    L.t("WebDAV 서버 주소 형식이 올바르지 않습니다.", "WebDAV server URL format is invalid."));
        }

        if (code == 401 || code == 403) {
            return new ErrorInfo(CODE_AUTH, code,
                    L.t("인증 실패 (HTTP " + code + "). 아이디·비밀번호를 확인하세요. 2단계 인증 사용 시 앱 비밀번호가 필요합니다.", "Authentication failed (HTTP " + code + "). Check credentials or use an App Password if 2FA is enabled."));
        }
        if (code == 404) {
            return new ErrorInfo(CODE_NOT_FOUND, code,
                    L.t("WebDAV 경로를 찾을 수 없습니다 (HTTP 404). 프리셋과 경로를 확인하세요.", "WebDAV path not found (HTTP 404). Check the preset and path."));
        }
        if (code == 405 || code == 501) {
            return new ErrorInfo(CODE_METHOD, code,
                    L.t("이 경로에서 WebDAV가 꺼져 있습니다 (HTTP " + code + "). 서버의 WebDAV 설정을 켜세요.", "WebDAV is disabled at this endpoint (HTTP " + code + "). Enable WebDAV on your server."));
        }
        if (code == 429) {
            return new ErrorInfo(CODE_RATE, code,
                    L.t("서버 요청 한도를 초과했습니다 (HTTP 429). 잠시 후 다시 시도하세요.", "Server rate limited this request (HTTP 429). Try again shortly."));
        }
        if (code >= 500) {
            return new ErrorInfo(CODE_SERVER, code,
                    L.t("서버 내부 오류입니다 (HTTP " + code + "). NAS/WebDAV 상태를 확인하세요.", "Server error (HTTP " + code + "). Check your NAS or WebDAV service."));
        }

        if (e != null) {
            if (hasCause(e, UnknownHostException.class)) {
                return new ErrorInfo(CODE_DNS, code,
                        L.t("호스트를 찾을 수 없습니다. 도메인 주소, DNS 또는 인터넷 연결을 확인하세요.", "Host unreachable. Check the domain name, DNS, or network connection."));
            }
            if (hasCause(e, SSLException.class)
                    || hasCause(e, CertPathValidatorException.class)
                    || hasCause(e, CertificateException.class)) {
                return new ErrorInfo(CODE_TLS, code,
                        L.t("TLS 인증서 검증에 실패했습니다. 자체 서명 인증서는 차단됩니다. 신뢰된 인증서(Let's Encrypt 등)를 사용하세요.", "TLS certificate rejected. Self-signed certificates are blocked; use a trusted certificate."));
            }
            if (hasCause(e, SocketTimeoutException.class)) {
                return new ErrorInfo(CODE_TIMEOUT, code,
                        L.t("연결 시간이 초과되었습니다. 방화벽, 포트 포워딩 또는 VPN 상태를 확인하세요.", "Connection timed out. Check firewall, port forwarding, or VPN settings."));
            }
            if (hasCause(e, ConnectException.class)
                    || hasCause(e, NoRouteToHostException.class)
                    || hasCause(e, PortUnreachableException.class)) {
                return new ErrorInfo(CODE_CONNECT, code,
                        L.t("서버 포트에 연결할 수 없습니다. 포트 번호와 WebDAV 서비스 실행 여부를 확인하세요.", "Could not connect to server port. Check the port number and WebDAV service."));
            }
            if (hasCause(e, IOException.class) && code > 0) {
                return new ErrorInfo(CODE_IO, code,
                        L.t("WebDAV 응답 오류입니다 (HTTP " + code + ").", "Unexpected WebDAV response (HTTP " + code + ")."));
            }
        }
        return new ErrorInfo(CODE_IO, code,
                L.t("네트워크 오류로 서버에 연결할 수 없습니다. 주소와 연결 상태를 확인하세요.", "Network error while contacting server. Check the URL and connection."));
    }

    public static ErrorInfo quickConnectError() {
        return new ErrorInfo(CODE_QUICKCONNECT, 0,
                L.t("QuickConnect 주소는 WebDAV를 지원하지 않습니다. DDNS 또는 도메인 주소(:5006)를 입력하세요.", "QuickConnect URLs are not supported for WebDAV. Use a DDNS or domain address on port :5006."));
    }

    private static String stripDavSuffix(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        String lower = path.toLowerCase(Locale.US);
        int davIdx = lower.indexOf(DAV_FILES_PREFIX);
        if (davIdx >= 0) {
            return stripTrailingSlashes(path.substring(0, davIdx));
        }
        int legacyIdx = lower.indexOf(OWNCLOUD_LEGACY_PREFIX);
        if (legacyIdx >= 0) {
            return stripTrailingSlashes(path.substring(0, legacyIdx));
        }
        return stripTrailingSlashes(path);
    }

    private static String firstNonEmpty(Map<String, Object> obj, String... keys) {
        for (int i = 0; i < keys.length; i++) {
            String val = MiniJson.str(obj, keys[i], "");
            if (val != null && !val.trim().isEmpty()) {
                return val.trim();
            }
        }
        return "";
    }

    private static String stripInvisibleWhitespace(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF') {
                continue;
            }
            sb.append(ch);
        }
        return sb.toString().trim();
    }

    private static String lowercaseSchemeAndTrim(String s) {
        String trimmed = stripInvisibleWhitespace(s);
        int idx = trimmed.indexOf("://");
        if (idx > 0) {
            String scheme = trimmed.substring(0, idx).toLowerCase(Locale.US);
            return scheme + trimmed.substring(idx);
        }
        return trimmed;
    }

    private static String stripQueryAndFragment(String s) {
        int q = s.indexOf('?');
        int h = s.indexOf('#');
        int cut = -1;
        if (q >= 0 && h >= 0) {
            cut = Math.min(q, h);
        } else if (q >= 0) {
            cut = q;
        } else if (h >= 0) {
            cut = h;
        }
        return cut >= 0 ? s.substring(0, cut) : s;
    }

    private static String stripTrailingSlashes(String s) {
        String out = s == null ? "" : s.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static String encodePathSegment(String seg) {
        try {
            return URLEncoder.encode(seg, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return seg;
        }
    }

    private static String urlDecodeSafe(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception ignored) {
            return s;
        }
    }

    private static boolean hasCause(Throwable e, Class<?> type) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 12) {
            if (type.isInstance(cur)) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private static String safeMsg(Throwable e) {
        return (e == null || e.getMessage() == null) ? "" : e.getMessage();
    }
}
