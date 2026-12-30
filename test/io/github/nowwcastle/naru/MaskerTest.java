package io.github.nowwcastle.naru;

/**
 * Pure-Java unit tests for Masker.java.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class MaskerTest {

    public static void main(String[] args) {
        testRrnMasking();
        testCardMasking();
        testOtpMasking();
        testBankAccountMasking();
        testAccountAndOtpRegression();
        testPhoneNearBankKeywordPreserved();
        testPreservesOrdinaryDatesCurrencyAndText();
        System.out.println("MaskerTest: ALL PASSED");
    }

    private static void testRrnMasking() {
        Masker.MaskResult r1 = Masker.mask("주민번호 900101-1234567 확인요망");
        assert r1.changed() : "RRN hyphenated changed";
        assert r1.maskedText().equals("주민번호 [RRN] 확인요망") : "got " + r1.maskedText();

        Masker.MaskResult r2 = Masker.mask("No hyphen 9212312345678 end");
        assert r2.changed() : "RRN contiguous changed";
        assert r2.maskedText().equals("No hyphen [RRN] end") : "got " + r2.maskedText();

        // Invalid month 13 or day 32 must NOT be masked as RRN
        Masker.MaskResult invalidMonth = Masker.mask("Code 901301-1234567");
        assert !invalidMonth.changed() : "invalid month preserved: " + invalidMonth.maskedText();

        Masker.MaskResult invalidDay = Masker.mask("Code 900132-1234567");
        assert !invalidDay.changed() : "invalid day preserved: " + invalidDay.maskedText();

        // Invalid gender digit 9
        Masker.MaskResult invalidGender = Masker.mask("Code 900101-9234567");
        assert !invalidGender.changed() : "invalid gender digit preserved";
    }

    private static void testCardMasking() {
        // Hyphenated & spaced 16-digit cards
        Masker.MaskResult sep1 = Masker.mask("카드 4111-1111-1111-1111 결제");
        assert sep1.changed() && sep1.maskedText().equals("카드 [CARD] 결제") : sep1.maskedText();

        Masker.MaskResult sep2 = Masker.mask("Card 4111 2222 3333 4444 approved");
        assert sep2.changed() && sep2.maskedText().equals("Card [CARD] approved") : sep2.maskedText();

        // Amex 15-digit separated
        Masker.MaskResult amex = Masker.mask("Amex 3782-822463-10005 charged");
        assert amex.changed() && amex.maskedText().equals("Amex [CARD] charged") : amex.maskedText();

        // Contiguous 16-digit Luhn valid (4111111111111111 passes Luhn)
        assert Masker.passesLuhn("4111111111111111") : "Luhn sanity";
        Masker.MaskResult luhnOk = Masker.mask("Number 4111111111111111 ok");
        assert luhnOk.changed() && luhnOk.maskedText().equals("Number [CARD] ok") : luhnOk.maskedText();

        // Contiguous 16-digit Luhn invalid (4111111111111112 fails Luhn)
        assert !Masker.passesLuhn("4111111111111112") : "non-Luhn sanity";
        Masker.MaskResult nonLuhn = Masker.mask("Tracking 4111111111111112 end");
        assert !nonLuhn.changed() : "non-Luhn 16-digit preserved: " + nonLuhn.maskedText();
    }

    private static void testOtpMasking() {
        Masker.MaskResult kr1 = Masker.mask("[Web] 인증번호 [482910] 를 입력해주세요");
        assert kr1.changed() && kr1.maskedText().equals("[Web] 인증번호 [[OTP]] 를 입력해주세요") : kr1.maskedText();

        Masker.MaskResult kr2 = Masker.mask("보안코드: 918273 입니다");
        assert kr2.changed() && kr2.maskedText().equals("보안코드: [OTP] 입니다") : kr2.maskedText();

        Masker.MaskResult en1 = Masker.mask("Your verification code is 739104.");
        assert en1.changed() && en1.maskedText().equals("Your verification code is [OTP].") : en1.maskedText();

        Masker.MaskResult en2 = Masker.mask("554321 is your OTP");
        assert en2.changed() && en2.maskedText().equals("[OTP] is your OTP") : en2.maskedText();
    }

    private static void testBankAccountMasking() {
        // Bank context + account number
        Masker.MaskResult ctx1 = Masker.mask("입금 계좌 110-123-456789 으로 송금");
        assert ctx1.changed() && ctx1.maskedText().equals("입금 계좌 [ACCOUNT] 으로 송금") : ctx1.maskedText();

        Masker.MaskResult ctx2 = Masker.mask("신한 110123456789 이체완료");
        assert ctx2.changed() && ctx2.maskedText().equals("신한 [ACCOUNT] 이체완료") : ctx2.maskedText();

        Masker.MaskResult ctx3 = Masker.mask("Transfer to account 123456789012");
        assert ctx3.changed() && ctx3.maskedText().equals("Transfer to account [ACCOUNT]") : ctx3.maskedText();

        // 3-segment hyphenated without bank keyword
        Masker.MaskResult seg3 = Masker.mask("Send to 356-1234-5678-90 please");
        assert seg3.changed() && seg3.maskedText().equals("Send to [ACCOUNT] please") : seg3.maskedText();

        // Korean mobile phone must NOT be masked as bank account
        Masker.MaskResult phone = Masker.mask("연락처 010-1234-5678 입니다");
        assert !phone.changed() : "phone number preserved: " + phone.maskedText();
    }

    private static void testAccountAndOtpRegression() {
        // Hyphenated account followed by OTP keyword must mask account as [ACCOUNT], not [OTP] on tail segment
        Masker.MaskResult combo = Masker.mask("입금 계좌 110-123-456789 인증번호 123456");
        assert combo.changed() && combo.maskedText().equals("입금 계좌 [ACCOUNT] 인증번호 [OTP]") : combo.maskedText();

        Masker.MaskResult hyphenBeforeOtp = Masker.mask("123-456-789012 OTP");
        assert hyphenBeforeOtp.changed() && hyphenBeforeOtp.maskedText().equals("[ACCOUNT] OTP") : hyphenBeforeOtp.maskedText();

        Masker.MaskResult acctThenOtp = Masker.mask("110-123-456789 계좌 인증번호 654321");
        assert acctThenOtp.changed() && acctThenOtp.maskedText().equals("[ACCOUNT] 계좌 인증번호 [OTP]") : acctThenOtp.maskedText();
    }

    private static void testPhoneNearBankKeywordPreserved() {
        String[] phoneNearBank = new String[]{
                "입금 문의 010-1234-5678",
                "국민은행 고객센터 1588-1234",
                "우리은행 상담 02-1234-5678"
        };
        for (String s : phoneNearBank) {
            Masker.MaskResult r = Masker.mask(s);
            assert !r.changed() : "phone near bank keyword falsely masked: " + s + " -> " + r.maskedText();
            assert r.maskedText().equals(s);
        }
    }

    private static void testPreservesOrdinaryDatesCurrencyAndText() {
        String[] safeInputs = new String[]{
                "",
                "2026-12-30 일정 알림",
                "결제 금액 15,000원 승인 (2026-12-30 18:45)",
                "주문번호 ORD-20261230 배송 시작",
                "Meeting moved to Room 302 at 14:30",
                "Balance: $1,250.00 updated on 2026-12-30"
        };
        for (String s : safeInputs) {
            Masker.MaskResult r = Masker.mask(s);
            assert !r.changed() : "unexpected mask on safe input: " + s + " -> " + r.maskedText();
            assert r.maskedText().equals(s);
        }
        assert Masker.mask(null).maskedText().equals("");
    }
}
