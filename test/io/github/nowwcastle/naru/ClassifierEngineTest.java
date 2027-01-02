package io.github.nowwcastle.naru;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java unit and benchmark tests for ClassifierEngine.java.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class ClassifierEngineTest {

    public static void main(String[] args) throws IOException {
        testKakaoTalkDisambiguation();
        testYouTubeAndMedia();
        testFoodDeliveryAndEcommerce();
        testPortalsFinanceAndWork();
        testSocialSystemAndMobility();
        testOsRuntimeSignalsAndIntraAppSplits();
        testNegativeControlsAndOverrides();
        testExpandedCorpusBenchmark();
        System.out.println("ClassifierEngineTest: ALL PASSED");
    }

    private static void eq(String expected, String actual, String msg) {
        assert expected.equals(actual) : msg + " (expected=" + expected + ", got=" + actual + ")";
    }

    private static void testKakaoTalkDisambiguation() {
        // Human chats MUST stay "chat" even with casual words like 택배, 카드, 할인, 인증번호, 배터리
        eq("chat", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "Alice", "msg", "Alice", "Alice", "택배 왔어? 문 앞에 둔 것 같아", true, false, null),
                "casual parcel mention in chat");
        eq("chat", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "Mom", "msg", "Mom", "Mom", "카드 챙겨 나왔지?", true, false, null),
                "casual card mention in chat");
        eq("chat", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "Friend", "msg", "Friend", "Friend", "여기 주말 할인 이벤트 한대", true, false, null),
                "casual promo mention in chat");
        eq("chat", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "Friend", "msg", "Friend", "Friend", "아 인증번호 뭐였지? 기억 안 나네", true, false, null),
                "casual otp question without digits");
        eq("chat", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "Friend", "msg", "Friend", "Friend", "배터리 없어서 곧 꺼질 듯", true, false, null),
                "casual battery mention in chat");

        // AlimTalk & business messages inside KakaoTalk disambiguate cleanly
        eq("otp", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "AuthBot", "msg", "알림톡", "본인인증", "[Web발신] 인증번호 482910", false, false, null),
                "kakao auth otp");
        eq("payment", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "우리은행", "msg", "알림톡", "우리은행", "입금 120,000원 잔액 450,000원", false, false, null),
                "kakao bank alimtalk");
        eq("payment", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "KB", "msg", "KB", "KB", "18,900원 승인", false, false, null),
                "kakao amount + verb");
        eq("delivery", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "CJ대한통운", "msg", "알림톡", "배송 안내", "고객님 택배가 배송 완료되었습니다", false, false, null),
                "kakao delivery alimtalk");
        eq("schedule", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "서울병원", "msg", "알림톡", "서울병원", "내일 오후 2시 진료 예약 확정되었습니다", false, false, null),
                "kakao reservation alimtalk");
        eq("promo", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "뷰티샵", "msg", "채널", "뷰티샵", "(광고) 신규 고객 할인 쿠폰 증정 무료수신거부 080-123-4567", false, false, null),
                "kakao ad marker");
        eq("call", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "Bob", "msg", "Bob", "Bob", "보이스톡 부재중", false, false, null),
                "kakao voice talk missed call");
    }

    private static void testYouTubeAndMedia() {
        eq("media", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "upload_notifications",
                "YouTube", "", "", "테크리뷰", "새 동영상: 2027 비교", false, false, null), "youtube upload");
        eq("media", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "74",
                "YouTube", "", "", "코딩라이브", "실시간 스트리밍을 시작했습니다", false, false, null), "youtube live");
        eq("social", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "generic_notifications",
                "YouTube", "", "", "댓글 알림", "회원님의 댓글에 답글을 남겼습니다", false, false, null), "youtube reply");
        eq("media", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "generic_notifications",
                "YouTube", "", "", "오프라인 저장", "오프라인 저장 완료", false, false, null), "youtube offline");
        eq("payment", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "generic_notifications",
                "YouTube", "", "", "YouTube Premium", "멤버십 갱신 결제 14,900원 안내", false, false, null), "youtube billing");
        eq("promo", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "generic_notifications",
                "YouTube", "", "", "YouTube", "Premium 1개월 무료 체험 프로모션", false, false, null), "youtube promo");
        eq("media", ClassifierEngine.classify("com.netflix.mediaclient", "Netflix", "default",
                "Netflix", "", "", "New Episode", "Season 2 is live", false, false, null), "netflix");
        eq("media", ClassifierEngine.classify("com.spotify.music", "Spotify", "releases",
                "Spotify", "", "", "New release", "Latest podcast episode", false, false, null), "spotify");
        eq("media", ClassifierEngine.classify("com.navercorp.game.android.community", "치지직", "live",
                "치지직", "", "", "라이브 방송 시작", "팔로우한 채널 방송 시작", false, false, null), "chzzk");
        eq("media", ClassifierEngine.classify("com.nhn.android.webtoon", "네이버 웹툰", "update",
                "네이버 웹툰", "", "", "업데이트", "관심 웹툰 신화 등록", false, false, null), "naver webtoon");
        eq("media", ClassifierEngine.classify("com.kakao.page", "카카오페이지", "default",
                "카카오페이지", "", "", "신규 회차", "기다린 작품이 올라왔어요", false, false, null), "kakaopage");
    }

    private static void testFoodDeliveryAndEcommerce() {
        // Baemin opaque package name (com.sampleapp)
        eq("delivery", ClassifierEngine.classify("com.sampleapp", "배달의민족", "default",
                "배달의민족", "", "", "주문이 접수되었어요", "조리가 시작되었습니다. 약 35분 후 도착 예정", false, false, null),
                "baemin order accepted");
        eq("delivery", ClassifierEngine.classify("com.sampleapp", "배달의민족", "order",
                "배달의민족", "", "", "배차가 완료되었어요", "라이더가 음식을 픽업했습니다", false, false, null),
                "baemin rider picked up");
        eq("delivery", ClassifierEngine.classify("com.sampleapp", "배달의민족", "order",
                "배달의민족", "", "", "배달이 완료되었습니다", "문 앞에 놓았습니다", false, false, null),
                "baemin delivered");
        eq("payment", ClassifierEngine.classify("com.sampleapp", "배달의민족", "default",
                "배달의민족", "", "", "주문 취소 및 환불", "18,000원 환불 처리되었습니다", false, false, null),
                "baemin refund");
        eq("promo", ClassifierEngine.classify("com.sampleapp", "배달의민족", "marketing",
                "배달의민족", "", "", "주말 특가 쿠폰", "치킨 5,000원 할인 쿠폰 받기", false, false, null),
                "baemin promo");
        eq("delivery", ClassifierEngine.classify("com.coupang.mobile.eats", "쿠팡이츠", "default",
                "쿠팡이츠", "", "", "곧 도착합니다", "도착지 근처입니다", false, false, null), "coupang eats");
        eq("delivery", ClassifierEngine.classify("com.fineapp.yogiyo", "요기요", "default",
                "요기요", "", "", "주문 완료", "가게에서 조리 중입니다", false, false, null), "yogiyo");
        eq("delivery", ClassifierEngine.classify("com.unknown.regional", "배달의민족", "default",
                "배민", "", "", "안내", "잠시 후 도착", false, false, null), "app label fallback");
        eq("delivery", ClassifierEngine.classify("com.dd.doordash", "DoorDash", "order_updates",
                "DoorDash", "", "", "Dasher nearby", "Your order is out for delivery", false, false, null), "doordash");
        eq("delivery", ClassifierEngine.classify("com.ubercab.eats", "Uber Eats", "default",
                "Uber Eats", "", "", "Order confirmed", "Preparing your food", false, false, null), "uber eats");
        eq("promo", ClassifierEngine.classify("com.coupang.mobile", "쿠팡", "default",
                "쿠팡", "", "", "오늘의 특가", "와우 할인 기획전", false, false, null), "coupang promo");
        eq("delivery", ClassifierEngine.classify("com.coupang.mobile", "쿠팡", "default",
                "쿠팡", "", "", "로켓배송", "상품이 출발했습니다", false, false, null), "coupang rocket");
    }

    private static void testPortalsFinanceAndWork() {
        // Google Weather / Discover
        eq("news", ClassifierEngine.classify("com.google.android.googlequicksearchbox", "Google", "71",
                "Google", "", "", "서울 날씨", "오늘 맑음 12°", false, false, null), "google weather");
        eq("news", ClassifierEngine.classify("com.google.android.googlequicksearchbox", "Google", "74",
                "Google", "", "", "추천 기사", "오늘의 주요 경제 소식", false, false, null), "google discover");
        eq("news", ClassifierEngine.classify("com.sec.android.daemonapp", "날씨", "weather",
                "날씨", "", "", "내일 비 예보", "강수 확률 70%", false, false, null), "samsung weather");
        eq("news", ClassifierEngine.classify("com.android.cellbroadcastreceiver", "안전안내문자", "emergency",
                "안전안내문자", "", "", "호우 주의보", "안전 유의", false, false, null), "emergency broadcast");
        eq("payment", ClassifierEngine.classify("com.nhn.android.search", "네이버", "default",
                "네이버", "", "", "네이버페이 결제", "32,000원 결제 완료", false, false, null), "naver pay");
        eq("schedule", ClassifierEngine.classify("com.nhn.android.search", "네이버", "default",
                "네이버", "", "", "네이버 예약", "토요일 예약 확정", false, false, null), "naver booking");

        // Toss fintech sub-routing
        eq("promo", ClassifierEngine.classify("viva.republica.toss", "토스", "default",
                "토스", "", "", "만보기 혜택", "오늘 미션 포인트 받기", false, false, null), "toss pedometer");
        eq("news", ClassifierEngine.classify("viva.republica.toss", "토스", "default",
                "토스", "", "", "달러 환율 알림", "USD/KRW 1,350원", false, false, null), "toss fx");
        eq("payment", ClassifierEngine.classify("viva.republica.toss", "토스", "default",
                "토스", "", "", "토스뱅크", "30,000원 송금 완료", false, false, null), "toss transfer");

        // Work / Dev / AI tasks
        eq("work", ClassifierEngine.classify("com.github.android", "GitHub", "notifications",
                "GitHub", "", "", "PR #42 merged", "Workflow succeeded", false, false, null), "github");
        eq("work", ClassifierEngine.classify("notion.id", "Notion", "default",
                "Notion", "", "", "Spec", "Alice mentioned you in a page", false, false, null), "notion");
        eq("work", ClassifierEngine.classify("com.linear", "Linear", "default",
                "Linear", "", "", "NAR-104", "Issue assigned", false, false, null), "linear");
        eq("work", ClassifierEngine.classify("com.openai.chatgpt", "ChatGPT", "tasks",
                "ChatGPT", "", "", "Scheduled task", "Briefing ready", false, false, null), "chatgpt tasks");
        eq("chat", ClassifierEngine.classify("com.openai.chatgpt", "ChatGPT", "chatgpt_messaging",
                "ChatGPT", "", "", "ChatGPT", "Task finished", false, false, null), "chatgpt messaging channel kept chat");
        eq("work", ClassifierEngine.classify("io.heckel.ntfy", "ntfy", "alerts",
                "healthcheck", "", "", "Server OK", "Backup job completed", false, false, null), "ntfy alert");
    }

    private static void testSocialSystemAndMobility() {
        eq("social", ClassifierEngine.classify("com.towneers.www", "당근", "default",
                "당근", "", "", "동네소식", "새 게시글", false, false, null), "karrot social");
        eq("chat", ClassifierEngine.classify("com.towneers.www", "당근", "default",
                "당근", "", "", "당근채팅", "직거래 가능할까요?", false, false, null), "karrot chat");
        eq("payment", ClassifierEngine.classify("com.towneers.www", "당근", "default",
                "당근페이", "", "", "당근페이 송금", "15,000원 입금", false, false, null), "karrot pay");
        eq("system", ClassifierEngine.classify("com.samsung.android.app.watchmanager", "Galaxy Wearable", "default",
                "Galaxy Wearable", "", "", "워치7 연결 해제", "연결 끊김", false, false, null), "watch");
        eq("system", ClassifierEngine.classify("com.hyundai.bluelink", "Bluelink", "default",
                "Bluelink", "", "", "원격제어 완료", "공조 켜짐", false, false, null), "bluelink");
        eq("system", ClassifierEngine.classify("com.nhn.android.nmap", "네이버지도", "default",
                "네이버지도", "", "", "운전점수 업데이트", "92점", false, false, null), "naver map score");
        eq("payment", ClassifierEngine.classify("com.kakao.taxi", "카카오 T", "default",
                "카카오 T", "", "", "자동결제 영수증", "12,400원 결제 완료", false, false, null), "kakao taxi receipt");
        eq("system", ClassifierEngine.classify("com.custom.app", "Custom", "default",
                "Custom", "", "", "Active", "Running", false, true, null), "ongoing -> system");
        eq("schedule", ClassifierEngine.classify("com.custom.clock", "Clock", "alarm",
                "Clock", "alarm", "", "Alarm", "07:00", false, true, null), "ongoing alarm stays schedule");
        eq("otp", ClassifierEngine.classify("com.google.android.gms", "Google", "auth",
                "Google", "", "", "Verification", "Your code is G-482910", false, false, null), "G-code otp");
    }

    private static void testOsRuntimeSignalsAndIntraAppSplits() {
        // Opaque numeric/UUID channel IDs rescued by human-readable channelName
        eq("delivery", ClassifierEngine.classifyOs("com.unknown.shop", "Shop", "ch_74", "배송 및 주문 현황",
                "Shop", "", "", "안내", "업데이트", "", -1, false, false, false, false, false, null),
                "channelName KR rescues opaque channelId");
        eq("payment", ClassifierEngine.classifyOs("com.unknown.fin", "Fin", "102", "Payments & Billing",
                "Fin", "", "", "Alert", "Monthly statement", "", -1, false, false, false, false, false, null),
                "channelName EN rescues opaque channelId");
        // Generic channelName MUST stay unclassified on unknown app
        eq("unclassified", ClassifierEngine.classifyOs("com.unknown.plain", "Plain", "0", "일반",
                "Plain", "", "", "안내", "확인", "", -1, false, false, false, false, false, null),
                "generic KR channelName stays unclassified");
        eq("unclassified", ClassifierEngine.classifyOs("com.unknown.plain", "Plain", "0", "General",
                "Plain", "", "", "Note", "Checking in", "", -1, false, false, false, false, false, null),
                "generic EN channelName stays unclassified");
        // Play Store ApplicationInfo.category & isSystemApp fallback priors
        eq("media", ClassifierEngine.classifyOs("com.unknown.rpg", "RPG", "default", "",
                "RPG", "", "", "Event", "Ready", "", ClassifierEngine.APP_CAT_GAME, true, false, false, false, false, null),
                "APP_CAT_GAME -> media");
        eq("work", ClassifierEngine.classifyOs("com.unknown.docs", "Docs", "default", "",
                "Docs", "", "", "Board", "Updated", "", ClassifierEngine.APP_CAT_PRODUCTIVITY, false, false, false, false, false, null),
                "APP_CAT_PRODUCTIVITY -> work");
        // Content signal still overrides soft APP_CAT_PRODUCTIVITY prior!
        eq("payment", ClassifierEngine.classifyOs("com.unknown.localbank", "LocalBank", "default", "",
                "LocalBank", "", "", "결제 안내", "자동이체 예정", "", ClassifierEngine.APP_CAT_PRODUCTIVITY, false, false, false, false, false, null),
                "payment content beats soft productivity prior");
        eq("system", ClassifierEngine.classifyOs("com.oem.svc", "OEM", "default", "",
                "OEM", "", "", "Status", "Ready", "", -1, false, true, false, false, false, null),
                "isSystemApp -> system");
        // Android 11+ OS Conversation shortcut
        eq("chat", ClassifierEngine.classifyOs("com.unknown.chat", "NewChat", "c1", "",
                "Dana", "", "", "Dana", "On my way", "", -1, false, false, false, true, false, null),
                "isConversation -> chat");
        // Action buttons
        eq("otp", ClassifierEngine.classifyOs("com.unknown.auth", "Auth", "default", "",
                "Auth", "", "", "Security", "Code 481920", "Copy code", -1, false, false, false, false, false, null),
                "Copy code action -> otp");
        eq("delivery", ClassifierEngine.classifyOs("com.unknown.store", "Store", "default", "",
                "Store", "", "", "Update", "Moved", "Track package", -1, false, false, false, false, false, null),
                "Track package action -> delivery");
        // Web-push origin in EXTRA_SUB_TEXT survives alongside conversation title
        eq("work", ClassifierEngine.classifyOs("com.android.chrome", "Chrome", "web_push", "",
                "Alice", "", "Team\ngithub.com", "PR merged", "Done", "", -1, false, false, false, false, false, null),
                "web push origin in subText");
        // Intra-app sub-intents
        eq("system", ClassifierEngine.classify("com.google.android.gms", "Google", "security",
                "Google", "", "", "보안 알림", "새 기기에서 로그인되었습니다", false, false, null),
                "account security login -> system");
        eq("promo", ClassifierEngine.classify("com.coupang.mobile", "쿠팡", "default",
                "쿠팡", "", "", "리뷰를 작성해 주세요", "별점을 남겨 주세요", false, false, null),
                "ecommerce review prompt -> promo");
        eq("system", ClassifierEngine.classify("com.samsung.android.messaging", "메시지", "sms",
                "114", "msg", "", "114", "기본 제공 데이터를 80% 사용했습니다", false, false, null),
                "carrier data usage sms -> system");
        eq("system", ClassifierEngine.classify("com.kakao.talk", "카카오톡", "new_message_v17",
                "네이버", "msg", "알림톡", "로그인 알림", "새 기기에서 로그인되었습니다", false, false, null),
                "alimtalk login alert -> system");
    }

    private static void testNegativeControlsAndOverrides() {
        eq("unclassified", ClassifierEngine.classify("", "", "sms", "010-1234-5678", "msg", "",
                "010-1234-5678", "내일 오후 2시에 봅시다", false, false, null), "plain sms");
        eq("unclassified", ClassifierEngine.classify("com.forum.app", "Forum", "thread", "Forum", "", "",
                "Topic", "New comment posted", false, false, null), "forum thread");
        eq("unclassified", ClassifierEngine.classify("com.mail.app", "Mail", "unread", "Inbox", "", "",
                "Summary", "3 items waiting", false, false, null), "mail unread");
        eq("unclassified", ClassifierEngine.classify("com.files.app", "Files", "download", "Files", "", "",
                "File", "Ready to view", false, false, null), "files download");
        eq("unclassified", ClassifierEngine.classify("com.news.daily", "Daily", "headline", "Daily", "", "",
                "Morning", "Top stories today", false, false, null), "news headline negative control");
        eq("unclassified", ClassifierEngine.classify("com.ui.monitor", "Display", "display", "Display", "", "",
                "Brightness", "Set to 50%", false, false, null), "ui display negative control");

        Map<String, String> ovr = new HashMap<String, String>();
        ovr.put("com.google.android.youtube|*|*", "learning");
        ovr.put("com.google.android.youtube|upload_notifications|*", "watch_later");
        ovr.put("com.google.android.youtube|upload_notifications|Tech", "fav_tech");
        eq("fav_tech", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "upload_notifications",
                "Tech", "", "", "t", "b", false, false, ovr), "exact override wins");
        eq("watch_later", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "upload_notifications",
                "Other", "", "", "t", "b", false, false, ovr), "channel override wins");
        eq("learning", ClassifierEngine.classify("com.google.android.youtube", "YouTube", "other_ch",
                "Other", "", "", "t", "b", false, false, ovr), "pkg override wins");
    }

    private static void testExpandedCorpusBenchmark() throws IOException {
        Path corpusPath = Paths.get("tests", "fixtures", "anonymized_corpus.jsonl");
        if (!Files.exists(corpusPath)) {
            corpusPath = Paths.get("D:", "naru", "tests", "fixtures", "anonymized_corpus.jsonl");
        }
        assert Files.exists(corpusPath) : "Missing fixture: " + corpusPath;

        List<String> lines = Files.readAllLines(corpusPath, StandardCharsets.UTF_8);
        int total = 0;
        int exact = 0;
        int uncl = 0;
        int hardTotal = 0;
        int hardExact = 0;
        int hardUncl = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Map<String, Object> row = MiniJson.parseObject(trimmed);
            String id = MiniJson.str(row, "id", "");
            String pkg = MiniJson.str(row, "pkg", "");
            String app = MiniJson.str(row, "app", "");
            String ch = MiniJson.str(row, "channel_id", "");
            String chName = MiniJson.str(row, "channel_name", "");
            String cat = MiniJson.str(row, "category", "");
            String sender = MiniJson.str(row, "sender", "");
            String sub = MiniJson.str(row, "sub_text", "");
            String title = MiniJson.str(row, "title", "");
            String body = MiniJson.str(row, "body", "");
            String actHints = MiniJson.str(row, "action_hints", "");
            int appCat = (int) MiniJson.lng(row, "app_category", ClassifierEngine.APP_CAT_UNDEFINED);
            boolean isGame = Boolean.TRUE.equals(row.get("is_game"));
            boolean isSys = Boolean.TRUE.equals(row.get("is_system_app"));
            boolean isConv = Boolean.TRUE.equals(row.get("is_conversation"));
            String exp = MiniJson.str(row, "expected_tag", "");
            boolean isMsg = "com.kakao.talk".equals(pkg) && sub.isEmpty()
                    && !"인증봇".equals(sender) && !"카드알림".equals(sender)
                    && !"택배알림".equals(sender) && !"브랜드".equals(sender)
                    && !"은행알림톡".equals(sender) && !"택배알림톡".equals(sender)
                    && !"쇼핑몰".equals(sender);

            String got = ClassifierEngine.classifyOs(
                    pkg, app, ch, chName, sender, cat, sub, title, body,
                    actHints, appCat, isGame, isSys, isMsg, isConv, false, null);
            total++;
            if (exp.equals(got)) {
                exact++;
            } else {
                System.out.println("CORPUS_MISS " + id + " exp=" + exp + " got=" + got);
            }
            if ("unclassified".equals(got)) {
                uncl++;
            }
            if (id.compareTo("c101") >= 0) {
                hardTotal++;
                if (exp.equals(got)) {
                    hardExact++;
                }
                if ("unclassified".equals(got)) {
                    hardUncl++;
                }
            }
        }
        System.out.println("KNOWN_DOMAIN_PACKAGES=" + ClassifierEngine.knownDomainPackageCount());
        System.out.println("BENCH_NEW TOTAL=" + total + " EXACT=" + exact + " UNCL=" + uncl
                + " HARD50=" + hardExact + "/" + hardTotal + " HARD50_UNCL=" + hardUncl);
        assert ClassifierEngine.knownDomainPackageCount() >= 1200 : "Expected >=1200 domain packages, got " + ClassifierEngine.knownDomainPackageCount();
        assert total >= 400 : "Expected >=400 corpus items, got " + total;
        assert exact == total : "Expected exact match on full corpus, got " + exact + "/" + total;
        assert hardExact == hardTotal : "Expected 100% on c101-c400 real-world cases, got " + hardExact + "/" + hardTotal;
        assert (((double) uncl) / total) <= 0.04 : "Unclassified rate too high: " + uncl + "/" + total;
        long t0 = System.nanoTime();
        for (int r = 0; r < 1000; r++) {
            ClassifierEngine.evaluate("com.google.android.youtube", "YouTube", "upload_notifications",
                    "TechCh", "", "", "신용카드 결제 혜택 & 할인 특가 비교", "새 동영상을 업로드했습니다", false, false, null);
        }
        double usPerEvent = (System.nanoTime() - t0) / 1000.0 / 1000.0;
        System.out.println("CLASSIFIER_LATENCY_US=" + String.format(java.util.Locale.US, "%.2f", usPerEvent));
        assert usPerEvent < 100.0 : "classifier too slow: " + usPerEvent + " us/event";
    }
}
