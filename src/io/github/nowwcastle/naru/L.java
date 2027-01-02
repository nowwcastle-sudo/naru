package io.github.nowwcastle.naru;

import java.util.Locale;

/**
 * Lightweight zero-dependency bilingual UI string helper (Korean / English).
 * Follows the device's system language ("ko" -> Korean, otherwise English).
 */
final class L {

    private L() {}

    static boolean isKo() {
        String lang = Locale.getDefault().getLanguage();
        return "ko".equalsIgnoreCase(lang);
    }

    static String t(String ko, String en) {
        return isKo() ? ko : en;
    }

    static String aiOnboardingPrompt() {
        return aiOnboardingPrompt(false, false, false);
    }

    static String aiOnboardingPrompt(boolean gdrive, boolean onedrive, boolean webdav) {
        return aiOnboardingPrompt(gdrive, onedrive, webdav, false);
    }

    static String aiOnboardingPrompt(boolean gdrive, boolean onedrive, boolean webdav, boolean hasKeyring) {
        int count = (gdrive ? 1 : 0) + (onedrive ? 1 : 0) + (webdav ? 1 : 0);
        String rootHint = (count == 1 && onedrive) ? "<OneDrive_AppFolder>"
                : (count == 1) ? "./Naru_Archive"
                : "<archive_root>";
        if (isKo()) {
            String target;
            if (count == 1 && gdrive) {
                target = "내 Google Drive의 Naru_Archive/ 폴더를";
            } else if (count == 1 && onedrive) {
                target = "내 Microsoft OneDrive 앱 전용 폴더(Apps/Naru Mobile Bridge/)를";
            } else if (count == 1 && webdav) {
                target = "내 HTTPS NAS/WebDAV 서버의 Naru_Archive/ 폴더를";
            } else if (count > 1) {
                StringBuilder sb = new StringBuilder();
                if (gdrive) {
                    sb.append("Google Drive(Naru_Archive/)");
                }
                if (onedrive) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append("OneDrive(Apps/Naru Mobile Bridge/)");
                }
                if (webdav) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append("HTTPS NAS/WebDAV(Naru_Archive/)");
                }
                target = "내 클라우드 저장소[" + sb.toString() + "]의 Naru 아카이브를";
            } else {
                target = "내가 연결한 클라우드 저장소(Google Drive의 Naru_Archive/, OneDrive 앱 전용 폴더 Apps/Naru Mobile Bridge/, 또는 HTTPS NAS/WebDAV의 Naru_Archive/)를";
            }
            return target + " Naru 암호화 알림·문자 아카이브로 연결해 줘.\n"
                    + "비밀금고(Secrets)에 NARU_KEY를 등록해 두었어(이 메시지에는 키 값을 포함하지 않음).\n"
                    + (hasKeyring ? "이전 키가 임시로 NARU_KEYRING에 있어. 키 노출 때문에 바꾼 경우라면 `python3 tools/naru_read.py rekey --root " + rootHint + " --replace-files --agent`로 과거 기록·녹음·규칙을 새 키로 재암호화한 뒤 NARU_KEYRING을 삭제해 줘.\n" : "")
                    + "다음 순서로 한 번만 초기화하고 결과를 알려 줘:\n"
                    + "1) 현재 폴더에 없으면 이 컴퓨터의 클라우드 동기화 폴더에서 " + rootHint + " 위치를 먼저 찾아 AGENTS.md, _meta.json, tools/naru_read.py(--schema)를 읽고 규칙과 태그 15종을 숙지해.\n"
                    + "2) python3 tools/naru_read.py doctor --root " + rootHint + " --agent 로 상태를 확인해(cryptography 패키지가 없으면 uv run --with cryptography python tools/naru_read.py ... 사용).\n"
                    + "3) 조회할 때는 필요에 따라 --tz <내 타임존> 옵션을 쓰고, 주기적으로(또는 요청 시) pending-feedback과 cluster --tag unclassified --agent 를 확인해 --dry-run 미리보기 후 apply-rules로 분류 규칙을 업데이트해 줘.";
        }
        String target;
        if (count == 1 && gdrive) {
            target = "my Google Drive Naru_Archive/ folder";
        } else if (count == 1 && onedrive) {
            target = "my Microsoft OneDrive App Folder (Apps/Naru Mobile Bridge/)";
        } else if (count == 1 && webdav) {
            target = "the Naru_Archive/ folder on my HTTPS NAS/WebDAV server";
        } else if (count > 1) {
            StringBuilder sb = new StringBuilder();
            if (gdrive) {
                sb.append("Google Drive (Naru_Archive/)");
            }
            if (onedrive) {
                if (sb.length() > 0) sb.append(", ");
                sb.append("OneDrive (Apps/Naru Mobile Bridge/)");
            }
            if (webdav) {
                if (sb.length() > 0) sb.append(", ");
                sb.append("HTTPS NAS/WebDAV (Naru_Archive/)");
            }
            target = "my connected Naru archives [" + sb.toString() + "]";
        } else {
            target = "my connected Naru cloud archive (Google Drive Naru_Archive/, OneDrive App Folder Apps/Naru Mobile Bridge/, or HTTPS NAS/WebDAV Naru_Archive/)";
        }
        return "Connect " + target + " as my encrypted Naru notification/SMS archive.\n"
                + "I have already stored NARU_KEY in your Secrets vault (this message does not contain the key).\n"
                + (hasKeyring ? "My previous key is temporarily in NARU_KEYRING. If rotated due to exposure, run `python3 tools/naru_read.py rekey --root " + rootHint + " --replace-files --agent` to re-encrypt past logs, recordings, and rules under the new key, then delete NARU_KEYRING.\n" : "")
                + "Please initialize once in this order and report the status:\n"
                + "1) Locate " + rootHint + " in my synced cloud folder if not in the current directory, then read AGENTS.md, _meta.json, and `tools/naru_read.py --schema` to follow the protocol and 15 default tags.\n"
                + "2) Run `python3 tools/naru_read.py doctor --root " + rootHint + " --agent` (if `cryptography` is missing, use `uv run --with cryptography python tools/naru_read.py ...`).\n"
                + "3) Pass `--tz <local TZ>` when querying dates; periodically (or when I ask), review `pending-feedback` and `cluster --tag unclassified --agent`, preview with `--dry-run`, and update rules with `apply-rules`.";
    }
}
