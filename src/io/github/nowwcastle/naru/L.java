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
        if (isKo()) {
            return "내 Google Drive의 Naru_Archive/ 폴더를 Naru 암호화 알림·문자 아카이브로 연결해 줘.\n"
                    + "비밀금고(Secrets)에 NARU_KEY를 등록해 두었어(이 메시지에는 키 값을 포함하지 않음).\n"
                    + "다음 순서로 한 번만 초기화하고 결과를 알려 줘:\n"
                    + "1) Naru_Archive/AGENTS.md와 tools/naru_read.py를 읽고 규칙을 숙지해.\n"
                    + "2) python3 tools/naru_read.py doctor --root ./Naru_Archive --agent 로 키·킷·미분류 상태를 확인해.\n"
                    + "3) 앞으로 주기적으로(또는 내가 요청할 때) pending-feedback과 미분류 묶음(cluster --tag unclassified --agent)을 확인해서 --dry-run 미리보기 후 분류 규칙을 업데이트해 줘.";
        }
        return "Connect my Google Drive Naru_Archive/ folder as my encrypted Naru notification/SMS archive.\n"
                + "I have already stored NARU_KEY in your Secrets vault (this message does not contain the key).\n"
                + "Please initialize once in this order and report the status:\n"
                + "1) Read Naru_Archive/AGENTS.md and tools/naru_read.py to follow the protocol.\n"
                + "2) Run `python3 tools/naru_read.py doctor --root ./Naru_Archive --agent` to check the key, kit, and backlog.\n"
                + "3) Periodically (or when I ask), review pending-feedback and `cluster --tag unclassified --agent`, preview with `--dry-run`, and update classification rules.";
    }
}
