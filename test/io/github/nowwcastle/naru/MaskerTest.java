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
        testOtpContextPreservesUnitsCurrencyAndShortPhones();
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

        // Extended OTP formats (S01 regression)
        Masker.MaskResult paren = Masker.mask("인증번호(유효시간 3분): 482910");
        assert !paren.maskedText().contains("482910") && paren.maskedText().contains("[OTP]") : paren.maskedText();

        Masker.MaskResult newline = Masker.mask("인증번호 안내\n482910");
        assert !newline.maskedText().contains("482910") && newline.maskedText().contains("[OTP]") : newline.maskedText();

        Masker.MaskResult gPrefix = Masker.mask("G-482910 is your Google verification code");
        assert !gPrefix.maskedText().contains("482910") && gPrefix.maskedText().contains("[OTP]") : gPrefix.maskedText();

        Masker.MaskResult split = Masker.mask("Your one-time password is 123-456");
        assert !split.maskedText().contains("123-456") && split.maskedText().contains("[OTP]") : split.maskedText();

        String splitCtx = Masker.maskBodyWithContext("otp", "본인인증", "입력 코드: 998877");
        assert !splitCtx.contains("998877") && splitCtx.contains("[OTP]") : splitCtx;

        Masker.MaskResult twoFa = Masker.mask("2FA code: 654 321");
        assert !twoFa.maskedText().contains("654 321") && twoFa.maskedText().contains("[OTP]") : twoFa.maskedText();

        Masker.MaskResult expEn = Masker.mask("Your login code expires in 10 minutes: 482913");
        assert !expEn.maskedText().contains("482913") && expEn.maskedText().contains("[OTP]") : expEn.maskedText();

        Masker.MaskResult expKr = Masker.mask("인증 번호 유효시간 3분: 482913");
        assert !expKr.maskedText().contains("482913") && expKr.maskedText().contains("[OTP]") : expKr.maskedText();

        String bodyOnlyCtx = Masker.maskBodyWithContext("unclassified", "알림", "Your auth code expires in 5 min\n778899");
        assert !bodyOnlyCtx.contains("778899") && bodyOnlyCtx.contains("[OTP]") : bodyOnlyCtx;

        Masker.MaskResult expKrIn = Masker.mask("인증번호 3분 안에 123456 입력");
        assert !expKrIn.maskedText().contains("123456") && expKrIn.maskedText().contains("[OTP]") : expKrIn.maskedText();

        Masker.MaskResult expEnLeft = Masker.mask("OTP 3 min left: 654321");
        assert !expEnLeft.maskedText().contains("654321") && expEnLeft.maskedText().contains("[OTP]") : expEnLeft.maskedText();

        Masker.MaskResult split44 = Masker.mask("인증코드 1234 5678 입력");
        assert !split44.maskedText().contains("1234") && !split44.maskedText().contains("5678") && split44.maskedText().contains("[OTP]") : split44.maskedText();
    }

    private static void testBankAccountMasking() {
        // Bank context + account number
        Masker.MaskResult ctx1 = Masker.mask("입금 계좌 110-123-456789 으로 송금");
        assert ctx1.changed() && ctx1.maskedText().equals("입금 계좌 [ACCOUNT] 으로 송금") : ctx1.maskedText();

        Masker.MaskResult ctx2 = Masker.mask("신한 110123456789 이체완료");
        assert ctx2.changed() && ctx2.maskedText().equals("신한 [ACCOUNT] 이체완료") : ctx2.maskedText();

        Masker.MaskResult ctx3 = Masker.mask("Transfer to account 123456789012");
        assert ctx3.changed() && ctx3.maskedText().equals("Transfer to account [ACCOUNT]") : ctx3.maskedText();

        Masker.MaskResult afterDate = Masker.mask("신한은행 입금 2026-01-01 110123456789");
        assert !afterDate.maskedText().contains("110123456789") && afterDate.maskedText().contains("[ACCOUNT]") : afterDate.maskedText();

        Masker.MaskResult afterAmt = Masker.mask("국민은행 입금 50,000원 12345601123456");
        assert !afterAmt.maskedText().contains("12345601123456") && afterAmt.maskedText().contains("[ACCOUNT]") : afterAmt.maskedText();

        Masker.MaskResult spacedAcct = Masker.mask("계좌 110 123 456789 송금");
        assert !spacedAcct.maskedText().contains("456789") && spacedAcct.maskedText().contains("[ACCOUNT]") : spacedAcct.maskedText();

        Masker.MaskResult multiLine1 = Masker.mask("신한\n110123456789");
        assert !multiLine1.maskedText().contains("110123456789") && multiLine1.maskedText().contains("[ACCOUNT]") : multiLine1.maskedText();

        Masker.MaskResult multiLine2 = Masker.mask("국민은행 입금계좌\n35101234567890");
        assert !multiLine2.maskedText().contains("35101234567890") && multiLine2.maskedText().contains("[ACCOUNT]") : multiLine2.maskedText();

        Masker.MaskResult twoAccts1 = Masker.mask("계좌 110123456789 및 100212345678");
        assert !twoAccts1.maskedText().contains("110123456789") && !twoAccts1.maskedText().contains("100212345678") : twoAccts1.maskedText();

        Masker.MaskResult twoAccts2 = Masker.mask("송금 110 123 456789 -> 1002 123 456789");
        assert !twoAccts2.maskedText().contains("456789") : twoAccts2.maskedText();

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

    private static void testOtpContextPreservesUnitsCurrencyAndShortPhones() {
        String s1 = Masker.maskBodyWithContext("otp", "본인인증", "하나은행 인증번호 123456 잔액 125000원");
        assert !s1.contains("123456") && s1.contains("[OTP]") : "s1 OTP masked: " + s1;
        assert s1.contains("125000원") : "s1 currency preserved: " + s1;

        String s2 = Masker.maskBodyWithContext("otp", "본인인증 완료", "본인인증 완료 - 2026년 결제 35000원");
        assert s2.contains("2026년") && s2.contains("35000원") : "s2 year & currency preserved: " + s2;
        assert !s2.contains("[OTP]") : "s2 no false OTP: " + s2;

        String s3 = Masker.maskBodyWithContext("otp", "본인인증", "입력 코드: 998877 일회용");
        assert !s3.contains("998877") && s3.contains("[OTP]") : "s3 OTP before 일회용 masked: " + s3;

        String s4 = Masker.maskBodyWithContext("otp", "1588-1234", "인증번호 482910 문의 1588-1234");
        assert !s4.contains("482910") && s4.contains("[OTP]") : "s4 OTP masked: " + s4;
        assert s4.contains("1588-1234") : "s4 short phone preserved: " + s4;

        String s5 = Masker.maskBodyWithContext("otp", "OTP", "Use code 551209 for 2026 USD 1500");
        assert !s5.contains("551209") && s5.contains("[OTP]") : "s5 OTP masked: " + s5;
        assert s5.contains("2026") && s5.contains("USD 1500") : "s5 year & USD preserved: " + s5;

        String units = Masker.maskBodyWithContext(
                "otp", "인증", "2026년 1000건 1200회 2000명 3000개 1500KRW 1600 EUR 1700 JPY 1800 Won 코드 654321");
        assert !units.contains("654321") && units.contains("[OTP]") : "units OTP masked: " + units;
        assert units.contains("2026년") && units.contains("1000건") && units.contains("1200회")
                && units.contains("2000명") && units.contains("3000개")
                && units.contains("1500KRW") && units.contains("1600 EUR")
                && units.contains("1700 JPY") && units.contains("1800 Won") : "units preserved: " + units;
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
