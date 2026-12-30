package io.github.nowwcastle.naru;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java sensitive-information masker for notifications, SMS, and webhooks.
 * Masks Korean RRNs ([RRN]), card numbers ([CARD]), OTP/verification codes ([OTP]),
 * and bank account numbers ([ACCOUNT]) while preserving ordinary text, ISO dates,
 * and currency amounts.
 */
public final class Masker {

    public static final String TOKEN_RRN = "[RRN]";
    public static final String TOKEN_CARD = "[CARD]";
    public static final String TOKEN_OTP = "[OTP]";
    public static final String TOKEN_ACCOUNT = "[ACCOUNT]";

    private static final Pattern RRN_PATTERN = Pattern.compile(
            "(?<!\\d)(\\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])[-\\s]?([1-8]\\d{6})(?!\\d)"
    );

    private static final Pattern CARD_SEP_16 = Pattern.compile(
            "(?<!\\d)(\\d{4}[-\\s]\\d{4}[-\\s]\\d{4}[-\\s]\\d{3,4})(?!\\d)"
    );
    private static final Pattern CARD_SEP_AMEX = Pattern.compile(
            "(?<!\\d)(\\d{4}[-\\s]\\d{6}[-\\s]\\d{5})(?!\\d)"
    );
    private static final Pattern CARD_CONTIGUOUS = Pattern.compile(
            "(?<!\\d)(\\d{15,16})(?!\\d)"
    );

    private static final Pattern OTP_AFTER_KEYWORD = Pattern.compile(
            "(?i)((?:인증\\s*번호|인증\\s*코드|보안\\s*코드|확인\\s*코드|일회용\\s*비밀번호"
                    + "|otp|verification\\s*code|passcode|security\\s*code|pin\\s*code|auth\\s*code)"
                    + "[^0-9\\r\\n]{0,20}?)(?<!\\d)(?<!\\d-)(\\d{4,8})(?!-?\\d)"
    );
    private static final Pattern OTP_BEFORE_KEYWORD = Pattern.compile(
            "(?i)(?<!\\d)(?<!\\d-)(\\d{4,8})(?!-?\\d)(?=[\\s\\]\\)\"']{0,10}(?:은|는|이|가)?[\\s\\]\\)\"':-]{0,8}"
                    + "(?:인증\\s*번호|인증\\s*코드|보안\\s*코드|확인\\s*코드|otp|verification\\s*code"
                    + "|passcode|security\\s*code|pin\\s*code|is\\s+your\\s+(?:otp|code|verification|passcode)))"
    );

    private static final String BANK_KW =
            "(?:계좌\\s*번호|계좌|입금|출금|송금|이체|농협|국민|신한|우리|하나|기업|카카오뱅크|토스|케이뱅크"
                    + "|새마을|우체국|수협|부산|대구|광주|전북|경남|제주|sc제일|씨티|account|acct)";

    private static final Pattern ACCOUNT_AFTER_KEYWORD = Pattern.compile(
            "(?i)(" + BANK_KW + "[^0-9\\r\\n]{0,20}?)([0-9][0-9-]{7,20}[0-9])(?!\\d)"
    );
    private static final Pattern ACCOUNT_BEFORE_KEYWORD = Pattern.compile(
            "(?i)(?<!\\d)([0-9][0-9-]{7,20}[0-9])([^0-9\\r\\n]{0,16}?" + BANK_KW + ")"
    );
    private static final Pattern ACCOUNT_HYPHENATED = Pattern.compile(
            "(?<!\\d)(\\d{2,6}-\\d{2,6}-\\d{4,7}(?:-\\d{1,3})?)(?!\\d)"
    );

    private static final Pattern ISO_DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern RRN_HYPHENATED = Pattern.compile(
            "^\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])-[1-8]\\d{6}$"
    );
    private static final Pattern PHONE_KR = Pattern.compile(
            "^(?:01[016789]|02|0[3-6][1-5]|050\\d?|070|080|1[568]\\d{2})-\\d{3,4}-\\d{4}$"
    );
    private static final Pattern SHORT_PHONE_KR = Pattern.compile(
            "^1[568]\\d{2}-\\d{4}$"
    );

    private Masker() {}

    public static final class MaskResult {
        public final String maskedText;
        public final boolean changed;

        public MaskResult(String maskedText, boolean changed) {
            this.maskedText = maskedText;
            this.changed = changed;
        }

        public String maskedText() {
            return maskedText;
        }

        public boolean changed() {
            return changed;
        }
    }

    public static String maskText(String text) {
        return mask(text).maskedText;
    }

    public static MaskResult mask(String text) {
        if (text == null || text.isEmpty()) {
            return new MaskResult(text == null ? "" : text, false);
        }
        String cur = text;
        cur = CARD_SEP_16.matcher(cur).replaceAll(TOKEN_CARD);
        cur = CARD_SEP_AMEX.matcher(cur).replaceAll(TOKEN_CARD);
        cur = replaceContiguousCards(cur);
        cur = replaceOtpAfterKeyword(cur);
        cur = replaceAccountAfterKeyword(cur);
        cur = replaceAccountBeforeKeyword(cur);
        cur = RRN_PATTERN.matcher(cur).replaceAll(TOKEN_RRN);
        cur = replaceHyphenatedAccounts(cur);
        cur = OTP_BEFORE_KEYWORD.matcher(cur).replaceAll(TOKEN_OTP);
        return new MaskResult(cur, !cur.equals(text));
    }

    private static String replaceContiguousCards(String input) {
        Matcher m = CARD_CONTIGUOUS.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean found = false;
        while (m.find()) {
            found = true;
            String digits = m.group(1);
            String repl = passesLuhn(digits) ? TOKEN_CARD : digits;
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        if (!found) {
            return input;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceOtpAfterKeyword(String input) {
        Matcher m = OTP_AFTER_KEYWORD.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean found = false;
        while (m.find()) {
            found = true;
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + TOKEN_OTP));
        }
        if (!found) {
            return input;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceAccountAfterKeyword(String input) {
        Matcher m = ACCOUNT_AFTER_KEYWORD.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean found = false;
        while (m.find()) {
            found = true;
            String prefix = m.group(1);
            String candidate = m.group(2);
            String repl = isAccountCandidate(candidate, true) ? TOKEN_ACCOUNT : candidate;
            m.appendReplacement(sb, Matcher.quoteReplacement(prefix + repl));
        }
        if (!found) {
            return input;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceAccountBeforeKeyword(String input) {
        Matcher m = ACCOUNT_BEFORE_KEYWORD.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean found = false;
        while (m.find()) {
            found = true;
            String candidate = m.group(1);
            String suffix = m.group(2);
            String repl = isAccountCandidate(candidate, true) ? TOKEN_ACCOUNT : candidate;
            m.appendReplacement(sb, Matcher.quoteReplacement(repl + suffix));
        }
        if (!found) {
            return input;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceHyphenatedAccounts(String input) {
        Matcher m = ACCOUNT_HYPHENATED.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean found = false;
        while (m.find()) {
            found = true;
            String candidate = m.group(1);
            String repl = isAccountCandidate(candidate, false) ? TOKEN_ACCOUNT : candidate;
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        if (!found) {
            return input;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean isAccountCandidate(String token, boolean hasBankContext) {
        if (token == null
                || ISO_DATE.matcher(token).matches()
                || RRN_HYPHENATED.matcher(token).matches()
                || PHONE_KR.matcher(token).matches()
                || SHORT_PHONE_KR.matcher(token).matches()) {
            return false;
        }
        int digitCount = 0;
        int dashCount = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= '0' && c <= '9') {
                digitCount++;
            } else if (c == '-') {
                dashCount++;
            }
        }
        if (hasBankContext) {
            return digitCount >= 8;
        }
        return (dashCount >= 3 && digitCount >= 9) || (dashCount >= 2 && digitCount >= 10);
    }

    static boolean passesLuhn(String digits) {
        if (digits == null || digits.length() < 13) {
            return false;
        }
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            int d = c - '0';
            if (alt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            alt = !alt;
        }
        return (sum % 10) == 0;
    }
}
