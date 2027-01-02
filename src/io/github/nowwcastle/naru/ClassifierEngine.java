package io.github.nowwcastle.naru;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java Multi-Field Calibrated Log-Odds notification and SMS classifier (v2).
 *
 * Replaces brittle first-match if/else chains with 5 orthogonal feature families:
 *   1. Multi-modal app & Browser Web-Push origin prior profiles (820+ EN/KR apps)
 *   2. Android OS structural signals (Notification.category, MessagingStyle, ongoing)
 *   3. Channel semantic log-odds with negative cross-domain dampening
 *   4. O(n) structural entity & grammar conjunctions (money+tx, PR/CI, upload, DM, vitals)
 *   5. Calibrated confidence & margin abstention gate (Chow's reject rule)
 *
 * Zero android.* or external dependencies; Java 8 / Android API 29+ compatible.
 * Strictly O(L) linear passes (zero regex / ReDoS).
 */
public final class ClassifierEngine {

    static final int T_OTP = 0;
    static final int T_PAYMENT = 1;
    static final int T_DELIVERY = 2;
    static final int T_CHAT = 3;
    static final int T_CALL = 4;
    static final int T_EMAIL = 5;
    static final int T_SCHEDULE = 6;
    static final int T_WORK = 7;
    static final int T_SOCIAL = 8;
    static final int T_MEDIA = 9;
    static final int T_NEWS = 10;
    static final int T_HEALTH = 11;
    static final int T_PROMO = 12;
    static final int T_SYSTEM = 13;
    static final int NUM_CLASSES = 14;

    // Pure-Java mirrors of android.content.pm.ApplicationInfo.CATEGORY_* (API 26+)
    public static final int APP_CAT_UNDEFINED = -1;
    public static final int APP_CAT_GAME = 0;
    public static final int APP_CAT_AUDIO = 1;
    public static final int APP_CAT_VIDEO = 2;
    public static final int APP_CAT_IMAGE = 3;
    public static final int APP_CAT_SOCIAL = 4;
    public static final int APP_CAT_NEWS = 5;
    public static final int APP_CAT_MAPS = 6;
    public static final int APP_CAT_PRODUCTIVITY = 7;
    public static final int APP_CAT_ACCESSIBILITY = 8;

    private static final String[] CLASS_NAMES = {
            "otp", "payment", "delivery", "chat", "call", "email", "schedule",
            "work", "social", "media", "news", "health", "promo", "system"
    };

    private static final float MIN_ACCEPT_SCORE = 2.0f;
    private static final float STRONG_ACCEPT_SCORE = 3.4f;
    private static final float MIN_MARGIN = 0.40f;

    public static final class ScoreResult {
        public final String tag;
        public final String bestTag;
        public final float bestScore;
        public final String secondTag;
        public final float secondScore;
        public final float margin;
        public final float confidence;

        ScoreResult(String tag, String bestTag, float bestScore, String secondTag, float secondScore, float confidence) {
            this.tag = tag;
            this.bestTag = bestTag;
            this.bestScore = bestScore;
            this.secondTag = secondTag;
            this.secondScore = secondScore;
            this.margin = bestScore - secondScore;
            this.confidence = confidence;
        }
    }

    // =========================================================================
    // 1. Mainstream Global/EN + KR Package Registries (820+ distinct packages)
    // =========================================================================

    private static final Set<String> KNOWN_BROWSER_PACKAGES = setOf(
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
            "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta",
            "com.nhn.android.whale", "com.microsoft.emmx",
            "org.mozilla.firefox", "org.mozilla.fenix", "org.mozilla.focus", "org.mozilla.klar",
            "com.brave.browser", "com.brave.browser_beta",
            "com.opera.browser", "com.opera.gx", "com.opera.mini.native",
            "com.vivaldi.browser", "com.duckduckgo.mobile.android",
            "com.kiwibrowser.browser", "mark.via.gp", "org.torproject.torbrowser", "com.ecosia.android"
    );

    private static final Set<String> KNOWN_AUTH_PACKAGES = setOf(
            "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
            "com.duosecurity.duomobile", "com.okta.android.auth", "io.ente.auth",
            "com.beemdevelopment.aegis", "com.twofasapp", "com.yubico.yubioath", "com.salesforce.authenticator",
            "com.sktelecom.tauth", "com.kt.ktauth", "com.lguplus.smartotp", "kr.go.mobileid",
            "com.ncsoft.authenticator", "com.nexon.nexonplay", "com.blizzard.bma",
            "com.kakao.cert", "com.dreamsecurity.magicline", "com.raonsecure.touchen"
    );

    private static final Set<String> KNOWN_HEALTH_PACKAGES = setOf(
            // Global / EN health, fitness, running, sleep, meditation, medical, cycling
            "com.sec.android.app.shealth", "com.google.android.apps.fitness", "com.google.android.apps.healthdata",
            "com.fitbit.FitbitMobile", "com.garmin.android.apps.connectmobile", "com.strava",
            "com.nike.plusgps", "com.nike.ntc", "com.fitnesskeeper.runkeeper.pro", "com.mapmyrun.android2",
            "com.onepeloton.callisto", "com.myfitnesspal.android", "com.wsl.noom", "com.yazio.android",
            "com.fitnow.loseit", "com.cronometer.android.gold", "com.northcube.sleepcycle",
            "com.calm.android", "com.getsomeheadspace.android", "com.spotlightsix.zentimerlite2",
            "org.iggymedia.periodtracker", "com.clue.android", "com.ouraring.oura", "com.whoop.android",
            "com.withings.wiscale2", "com.xiaomi.hm.health", "com.xiaomi.wearable",
            "fi.polar.polarflow", "com.stt.android.suunto", "com.zwift.zwiftgame",
            "com.alltrails.alltrails", "de.komoot.android", "com.medisafe.android.client",
            "eu.smartpatient.mytherapy", "com.dexcom.g6", "com.dexcom.g7", "com.freestylelibre.app.us",
            "com.omronhealthcare.omronconnect", "com.weightwatchers.mobile", "in.sweatco.app",
            "com.hevy", "io.strongapp.strong", "com.myzone.mz3", "com.adidas.app.running",
            "com.underarmour.record", "com.mapmywalk.android2", "com.peloton.guide",
            "com.teladoc.members", "com.cvs.launchers.cvs", "com.walgreens.android.main",
            "com.goodrx", "com.healow.patient", "com.babylonhealth.babylon",
            // KR health, fitness, pedometer, hospital, medical, beauty-care
            "com.cashwalk.cashwalk", "com.inbody2014.inbody", "kr.or.nhis.hmp", "kr.go.kdca.coov",
            "kr.or.hira.hiraapp", "com.humankinds.runday", "com.burnfit.app", "com.planfit.app",
            "com.geniet.android", "com.pillyze.app", "com.medimatch.doctornow", "com.soldoc.app",
            "com.asan.amc.mobile", "com.samsunghospital.mobile", "com.snuh.mobile", "com.severence.app",
            "com.birdview.hwahae", "com.healingpaper.gangnamunni", "com.babitalk.android",
            "com.yodong.goodsleep", "com.mindcafe.app", "com.nudge.cashdoc", "com.kakao.healthcare.pasta"
    );

    private static final Set<String> KNOWN_HOME_UTILITY_PACKAGES = setOf(
            // KR apartments, real estate, utilities, laundry, local home services
            "com.apti.apti", "kr.co.apartner", "kr.co.aptner.app", "com.zigbang.zigbang",
            "com.chbreeze.jikbang4a", "kr.co.station3.dabang", "com.hogangnono.hogangnono",
            "kr.co.asil.asil", "com.kblive.kbhouse", "com.kepco.smartkepco", "kr.co.kepco.on",
            "com.seoulgas.gasapp", "com.gasapp.android", "kr.go.mois.safetyreport",
            "com.soomgo.soomgo", "com.kmong.kmong", "com.miso.miso", "com.lifegoeson.laundrygo",
            "com.washswat.app", "com.cleantopia.app", "com.gatda.bbegi", "com.zipdoc.app",
            "com.daangn.home", "com.peterpan.home", "com.r114.app",
            // Global / EN real estate, home services, utilities
            "com.zillow.android.zillowmap", "com.redfin.android", "com.move.realtor", "com.trulia.android",
            "com.apartments.mobile", "com.streeteasy.android", "com.rightmove.android", "com.zoopla.activity",
            "com.thumbtack.consumer", "com.angieslist.home", "com.taskrabbit.droid.consumer",
            "com.rover.android", "com.wagwalking.wag", "com.ring.answer", "com.nextdoor.house",
            "com.opendoor.consumer", "com.compass.app", "com.spareroom.app", "com.domain.app"
    );

    private static final Set<String> KNOWN_REWARD_PROMO_PACKAGES = setOf(
            // KR carrier/retail memberships, points, gifticons
            "com.skt.tmembership", "com.kt.olleh.membership", "com.uplus.membership",
            "com.cj.cjone", "com.spc.happypoint", "com.lotte.members.lpoint", "com.shinsegae.point",
            "com.skmc.okcashbag.home_google", "com.hpoint.app", "com.syrup.wallet",
            "com.giftistar.app", "com.palrago.app", "com.ncnc.app", "com.teamfresh.cash",
            "com.tmon.app", "com.wemakeprice", "com.coupang.goldbox",
            // Global / EN cashback, deals, loyalty
            "com.ebates", "com.fetchrewards.fetchrewards.hop", "com.ibotta.android", "com.joinhoney.android",
            "com.retailmenot.android", "com.groupon", "net.slickdeals.android", "com.shopkick.app",
            "com.getupside.android.consumer", "gbis.gbandroid", "com.checkout51", "com.rakuten.rewards",
            "com.flipp.android", "com.honey.extension", "com.capitalone.shopping", "com.stocard.stocard"
    );

    private static final Set<String> KNOWN_EDU_PACKAGES = setOf(
            // KR school/parenting, language, online courses
            "com.iamservice.iamschool", "com.sigong.hiclass", "com.classting.android", "kr.co.ealimi.app",
            "com.epopsoft.word", "com.usespeak.speak", "com.pedaling.class101", "com.inflab.inflearn",
            "com.day1company.fastcampus", "com.mathpresso.qanda", "com.yanadoo.app", "com.hackers.app",
            "com.megastudy.app", "com.siwon.school", "com.ringle.app", "com.todomath.app", "com.ebs.ebsi",
            // Global / EN education, LMS, flashcards
            "com.duolingo", "com.babbel.mobile.android.en", "com.busuu.android.enc",
            "com.quizlet.quizletandroid", "com.ichi2.anki", "com.udemy.android", "org.coursera.android",
            "org.khanacademy.android", "org.edx.mobile", "com.linkedin.android.learning",
            "com.skillshare.Skillshare", "org.brilliant.android", "com.microblink.photomath",
            "com.classdojo.android", "com.remind101", "com.parentsquare.ps", "com.powerschool.portal",
            "com.blackboard.android.bbstudent", "com.moodle.moodlemobile", "no.mobitroll.kahoot.android",
            "com.sololearn", "com.mimo.android", "com.memrise.android.memrisecompanion", "com.elsaspeak.app"
    );

    private static final Set<String> KNOWN_BOOKING_SCHEDULE_PACKAGES = setOf(
            // Global / EN travel, airlines, rail, dining, cinema, tickets, medical booking
            "com.airbnb.android", "com.booking", "com.expedia.bookings", "com.hcom.android",
            "com.tripadvisor.tripadvisor", "com.hopper.mountainview.play", "net.skyscanner.android.main",
            "com.kayak.android", "com.delta.mobile.android", "com.united.mobile.android", "com.aa.android",
            "com.southwestairlines.mobile", "com.jetblue.jetblueandroid", "com.alaskaairlines.android",
            "com.ba.mobile", "com.ryanair.cheapflights", "com.aircanada", "com.qantas.qantas",
            "com.lufthansa.android.lufthansa", "com.airfrance.android.dinamique", "com.klm.mobile.android",
            "com.emirates.ek.android", "com.singaporeair.sqandroid", "jp.co.ana.android.tabidachi",
            "jp.co.jal.dom", "com.amtrak.rider", "com.thetrainline", "com.omio.android",
            "com.ticketmaster.mobile.android.na", "com.stubhub", "com.seatgeek.android",
            "com.eventbrite.attendee", "com.opentable", "com.resy.android", "com.fandango", "com.amc",
            "com.regal.android", "com.cinemark.mobile", "com.dice.fm", "com.axs.mobile",
            "epic.mychart.android", "com.zocdoc.android", "com.nhs.online.nhsapp", "com.marriott.mrt",
            "com.hilton.android.hhonors", "com.ihg.apps.android", "com.hyatt.hyt", "com.priceline.android.negotiator",
            "com.vrbo.android", "com.enterprise.rentacar", "com.hertz.android", "com.avis.androidapp",
            // KR travel, rail, bus, dining, cinema, airlines, hospital booking
            "com.korail.talk", "kr.co.srail.newapp", "com.tmoney.bus", "kr.co.tmoney.tia",
            "com.tmoney.go", "com.bustago.android", "com.txbus.android", "com.kobus.android",
            "com.cultsotry.yanolja.nativeapp", "kr.goodchoice.abouthere", "com.mrt.ducati",
            "com.titicaca.triple", "com.agoda.mobile.consumer", "ctrip.english", "com.interpark.app",
            "com.interpark.tour", "com.interpark.ticket", "com.yes24.ticket", "com.melon.ticket",
            "co.kr.wad.catchtable", "com.mealant.tabling", "com.cgv.android.movieapp",
            "kr.co.lottecinema.lcm", "com.megabox.mop", "com.koreanair.passenger", "com.flyasiana",
            "com.jejuair.android", "com.jinair.jinair", "com.twayair.android", "com.airbusan.app",
            "com.eastarjet.app", "com.bbros.sayup", "com.goodoc.goodoc", "com.merrylabs.myhome",
            "com.hanatour.app", "com.modetour.app", "com.myrealtrip.app"
    );

    private static final Set<String> KNOWN_FOOD_ECOMMERCE_PACKAGES = setOf(
            // Global / EN retail, grocery, fashion, food delivery, QSR, resale, couriers
            "com.amazon.mShop.android.shopping", "com.walmart.android", "com.target.ui", "com.costco.app.android",
            "com.rfi.sams.android", "com.bestbuy.android", "com.thehomedepot", "com.lowes.android",
            "com.ingka.ikea.app", "com.nike.omega", "com.sephora", "com.ulta", "com.wayfair.wayfair",
            "com.chewy.android", "com.petsmart.android", "com.petco.android", "com.etsy.android",
            "com.ebay.mobile", "com.poshmark.app", "com.mercariapp.mercari", "com.depop", "fr.vinted",
            "com.stockx.stockx", "com.zzkko", "com.einnovation.temu", "com.alibaba.aliexpresshd",
            "com.shopee.sg", "com.shopee.tw", "com.shopee.ph", "com.lazada.android", "com.shopify.arrive",
            "com.aftership.aftership", "com.route.app", "com.tesco.grocery.view", "com.sainsburys.groceries",
            "com.asos.app", "com.zara.android", "com.hm.goe", "com.uniqlo.us", "com.lululemon.shop",
            "com.kroger.mobile", "com.publix.mobile", "com.safeway.client.android", "com.heb.myheb",
            "com.wholefoods.wholefoodsmarket", "com.traderjoes.app", "com.aldi.android",
            "com.dd.doordash", "com.ubercab.eats", "com.grubhub.android", "com.postmates.android",
            "com.deliveroo.orderapp", "com.justeat.app.uk", "com.instacart.client", "com.gopuff.client",
            "com.grabtaxi.passenger", "com.starbucks.mobilecard", "com.mcdonalds.app", "com.chipotle.ordering",
            "com.chickfila.cfaflagship", "com.dominospizza", "com.dunkinbrands.otgo", "com.tacobell.ordering",
            "com.panera.bread", "com.wendys.nutritiontool", "com.yum.pizzahut", "com.papajohns.android",
            "com.bk.mobile", "com.subway.mobile.subwayapp03", "com.kfc.us", "com.popeyes.android",
            "com.fedex.ida.android", "com.ups.mobile.android", "com.dhl.exp.dhlmobile", "com.usps",
            "com.royalmail.app.droid", "au.com.auspost.android", "com.canadapost.app", "de.dpd.myDPD",
            "com.hermes.myhermes", "jp.co.kuronekoyamato.android",
            // KR food delivery, ecommerce, coffee/QSR, quick-order, resale, couriers
            "com.sampleapp", "com.coupang.mobile", "com.coupang.mobile.eats", "com.fineapp.yogiyo",
            "com.shinhan.o2o", "com.dbs.kurly.m2", "com.kurly.android", "kr.co.ssg",
            "kr.co.emart.emartmall", "kr.co.homeplus.direct", "com.lotte.lotteon", "com.elevenst",
            "com.ebay.kr.gmarket", "com.ebay.kr.auction", "com.navercorp.naverstore", "com.musinsa.store",
            "com.cm.twentyninecm", "com.croquis.zigzag", "com.banhal.ably", "com.oliveyoung",
            "net.bucketplace", "com.daisomall.app", "com.fstudio.kream", "kr.co.quicket",
            "com.joonggonara.app", "com.iherb", "com.kyobo.ebook", "com.aladin.shop", "com.yes24.book",
            "com.wconcept.app", "com.ably.app", "com.brandi.app", "com.ssf.shop", "com.lfmall.app",
            "com.oasis.market", "com.emart24.app", "com.seveneleven.app", "com.gs25.order",
            "com.starbucks.co", "com.mega.megacoffee", "com.cj.twosome", "com.spc.happyorder",
            "com.bgfretail.pocketcu", "com.gsr.woodonggs", "com.passorder.app", "com.composecoffee.app",
            "com.paikdabang.app", "com.ediya.app", "com.hollys.app", "com.lotte.eats", "com.burgerking.kr",
            "com.bbq.chicken", "com.bhc.chicken", "com.kyochon.app", "com.dominos.kr", "com.momstouch.app",
            "com.cjlogistics.mobile", "com.cjgls.smartphone", "kr.co.hanjin.hanjintrack",
            "com.lotte.lotteglobal", "kr.go.epost.ems", "com.logen.mobile", "com.cvsnet.postbox",
            "com.cu.post", "com.kdexp.courier", "com.ilogen.app"
    );

    private static final Set<String> KNOWN_MEDIA_PACKAGES = setOf(
            // Global / EN video, streaming, music, podcasts, books, game launchers
            "com.google.android.youtube", "com.google.android.apps.youtube.music", "com.google.android.apps.youtube.kids",
            "com.netflix.mediaclient", "tv.twitch.android.app", "com.spotify.music", "com.apple.android.music",
            "com.apple.atve.androidtv.appletv", "com.disney.disneyplus", "com.amazon.avod.thirdpartyclient",
            "com.wbd.stream", "com.hulu.plus", "com.peacocktv.peacockandroid", "com.cbs.app",
            "com.crunchyroll.crunchyroid", "com.soundcloud.android", "com.pandora.android",
            "com.audible.application", "au.com.shiftyjelly.pocketcasts", "com.bambuna.podcastaddict",
            "com.amazon.kindle", "com.overdrive.mobile.android.libby", "com.goodreads",
            "com.valvesoftware.android.steam.community", "com.scee.psxandroid", "com.microsoft.xboxone.smartglass",
            "com.blizzard.messenger", "com.riotgames.mobile.leagueconnect", "com.mihoyo.hoyolab",
            "com.nintendo.znca", "com.epicgames.portal", "com.roblox.client", "com.ea.game.origin",
            "com.ubisoft.uplay", "com.plexapp.android", "org.jellyfin.mobile", "com.tidal.music",
            "com.deezer.android.app", "com.vimeo.android.videoapp", "com.dailymotion.dailymotion",
            // KR video, live, webtoon, ebooks, music, game portals
            "kr.co.captv.pooqV2", "net.cj.cjhv.gs.tving", "com.coupang.mobile.play", "com.watcha",
            "com.laftel.app", "com.navercorp.game.android.community", "kr.co.nowcom.mobile.afreeca",
            "com.nhn.android.webtoon", "com.naver.linewebtoon", "com.kakao.page", "com.kakao.webtoon",
            "com.ridi.books", "com.initialcoms.ridi", "kr.co.millie.millieshelf", "com.yes24.ebook",
            "com.iloen.melon", "com.ktmusic.geniemusic", "skplanet.musicmate", "com.neowiz.android.bugs",
            "com.nhn.android.music", "com.smilegate.stove.app", "com.onestore.app"
    );

    private static final Set<String> KNOWN_FINANCE_PACKAGES = setOf(
            // Global / EN banks, cards, wallets, BNPL, investing, tax, telecom
            "com.chase.sig.android", "com.infonow.bofa", "com.wf.wellsfargomobile", "com.citi.citimobile",
            "com.konylabs.capitalone", "com.discoverfinancial.mobile", "com.americanexpress.android.acctsvcs.us",
            "com.usbank.mobilebanking", "com.pnc.ecommerce.mobile", "com.td", "com.onedebit.chime",
            "com.sofi.mobile", "com.ally.MobileBanking", "com.usaa.mobile.android.usaa", "com.huntington.m",
            "com.key.android", "com.truist.mobile", "com.regions.mobbanking", "com.navyfederal.android",
            "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash", "com.zellepay.zelle",
            "com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user",
            "com.transferwise.android", "com.revolut.revolut", "co.uk.getmondo", "com.starlingbank.android",
            "de.number26.android", "com.barclays.android.barclaysmobilebanking", "com.hsbc.hsbcukmobilebanking",
            "com.lloydsbank.mobile", "com.natwest.mobilebanking", "com.commbank.netbank", "au.com.anz.android.gomoney",
            "org.westpac.bank", "com.myklarnamobile", "com.affirm.central", "com.afterpaymobile.us",
            "com.stripe.android.dashboard", "com.robinhood.android", "com.coinbase.android",
            "com.binance.dev", "com.kraken.invest.app", "com.schwab.mobile", "com.fidelity.android",
            "com.vanguard", "org.dayup.stocks", "com.wealthsimple.trade", "com.webull.app",
            "com.etoro.openbook", "com.interactivebrokers.mobile", "com.metamask", "com.wallet.crypto.trustapp",
            "com.youneedabudget.evergreen.app", "com.monarchmoney.mobile", "com.truebill",
            "com.creditkarma.mobile", "com.experian.android", "com.intuit.turbotax.mobile",
            "com.intuit.mint", "com.vzw.hss.myverizon", "com.att.myWireless", "com.tmobile.pr.mytmobile",
            // KR banks, cards, wallets, insurance, tax, gov, telecom, brokerage, crypto
            "viva.republica.toss", "com.kakaobank.channel", "com.kbankwith.smartbank",
            "com.kbstar.kbbank", "com.kbcard.cxh.appcard", "com.shinhan.sbanking", "com.shcard.smartpay",
            "com.wooribank.smart.npib", "com.wooricard.smartapp", "com.hanabank.ebk.channel.android.hananbank",
            "com.hanaskcard.paycla", "nh.smart.banking", "nh.smart.nhallonepay", "com.ibk.android.ionebank",
            "com.mg.smgbanking", "kr.or.fsb.sbi", "com.kbsb.banking", "com.suhyup.psmb",
            "com.busanbank.mbp", "com.dgb.dgbbank", "com.kjbank.kjb", "com.jbbank.jb",
            "com.sc.standardchartered", "com.citibank.kr", "com.hyundaicard.appcard",
            "kr.co.samsungcard.mpocket", "com.lcacapp", "kvp.jjy.MispAndroid320", "com.bccard.paybook",
            "com.samsungpop.monimo", "com.kakaopay.app", "com.samsung.android.spay", "com.nhnent.payapp",
            "com.chai.app", "com.tmoney.mobile", "com.cashbee.mobile", "gov.gyeonggi.ggcard",
            "kr.go.seoul.seoulpay", "com.rainist.banksalad2", "com.jobis.sam33", "com.finda.app",
            "kr.go.nts.android", "kr.go.minwon.m", "kr.or.nhiq", "kr.go.wetax", "kr.or.kcredit.pass",
            "com.skt.tworld", "com.ktshow.cs", "com.lguplus.mobile.cs", "com.kt.ktmmobile",
            "com.samsungfire.mobile", "com.hyundaemarine.direct", "com.dbins.direct", "com.meritz.fire",
            "com.hanwhalife.app", "com.kbinsure.app", "com.shinhanlife.app",
            "com.kiwoom.heromts", "com.miraeasset.trade", "com.samsungpop.android.mpop",
            "com.truefriend.newhankook", "com.nhsec.namuh", "com.kbsec.kbmable", "com.shinhaninvest.alpha",
            "com.hanaw.onestock", "com.kakaopaysec.app", "com.daishin.creon", "com.meritz.sec",
            "com.dunamu.exchange", "com.btckorea.bithumb", "com.coinone.android", "com.korbit.exchange",
            "com.gopax.exchange", "com.alphasquare.app", "com.domino.stock"
    );

    private static final Set<String> KNOWN_WORK_PACKAGES = setOf(
            "com.github.android", "com.gitlab.android", "com.atlassian.android.jira.core",
            "com.atlassian.android.confluence.core", "com.trello", "com.asana.app", "com.clickup.app",
            "com.monday.monday", "com.airtable.app", "notion.id", "com.linear", "app.linear",
            "com.realtimeboard", "com.figma.mirror", "com.canva.editor", "md.obsidian", "com.evernote",
            "com.microsoft.office.onenote", "com.basecamp.bc3", "com.docusign.ink", "com.adobe.reader",
            "com.adobe.scan.android", "com.intsig.camscanner", "com.google.android.apps.docs",
            "com.google.android.apps.docs.editors.docs", "com.google.android.apps.docs.editors.sheets",
            "com.google.android.apps.docs.editors.slides", "com.google.android.keep",
            "com.google.android.apps.classroom", "com.microsoft.office.word", "com.microsoft.office.excel",
            "com.microsoft.office.powerpoint", "com.microsoft.skydrive", "com.dropbox.android",
            "com.box.android", "com.nhn.android.ndrive", "com.synology.dsdrive", "com.nextcloud.client",
            "com.owncloud.android", "me.proton.android.drive", "mega.privacy.android.app",
            "us.zoom.videomeetings", "com.google.android.apps.tachyon", "com.cisco.webex.meetings",
            "com.pagerduty.android", "com.datadog.app", "io.sentry.mobile", "com.newrelic.rpm",
            "com.grafana.oncall", "com.vercel.app", "com.netlify.app",
            "com.amazon.aws.console.mobile", "com.google.android.apps.cloudconsole", "com.microsoft.azure",
            "com.server.auditor.ssh.client", "com.openai.chatgpt", "com.anthropic.claude",
            "com.google.android.apps.bard", "ai.perplexity.app.android", "com.microsoft.copilot",
            "com.quora.poe", "ai.x.grok", "com.wrtn.app", "com.skt.nugu.apollo",
            "com.naver.clovanote", "com.aisense.otter", "com.flexcil.flexcilnote", "com.goodnotes.android",
            "io.heckel.ntfy", "net.superblock.pushover", "com.ifttt.ifttt", "com.zapier.android",
            "com.jobkorea.app", "kr.co.saramin.brandapp", "com.wanted.android.wanted", "kr.co.rememberapp",
            "com.indeed.android.jobsearch", "com.glassdoor.app", "com.ziprecruiter.android.release",
            "com.instructure.candroid", "com.slack.enterprise", "com.salesforce.chatter",
            "com.hubspot.android", "com.zendesk.android", "com.intercom.mobile"
    );

    private static final Set<String> KNOWN_NEWS_WEATHER_PACKAGES = setOf(
            "com.sec.android.daemonapp", "com.accuweather.android", "com.weather.Weather", "com.windyty.android",
            "com.android.cellbroadcastreceiver", "kr.go.safekorea", "com.misemise.app",
            "com.weatherbug.androidclient", "com.darksky.android", "com.tomorrow.weather",
            "com.google.android.apps.magazines", "com.samsung.android.app.spage", "bbc.mobile.news.ww",
            "com.nytimes.android", "com.thomsonreuters.reuters", "mnn.android", "com.cnn.mobile.android.phone",
            "com.washingtonpost.android", "wsj.reader_sp", "com.guardian", "com.bloomberg.android.plus",
            "com.cnbc.client", "com.ft.news", "com.economist.lamarr", "com.politico.android",
            "com.axios.app", "org.npr.android.news", "com.yahoo.mobile.client.android.finance",
            "jp.gocro.smartnews.android", "com.devhd.feedly", "flipboard.app", "com.medium.reader",
            "com.substack.app", "com.espn.score_center", "com.theathletic", "com.bleacherreport.android.teamstream",
            "kr.co.yna.news", "com.mk.news", "com.hankyung.news", "com.chosun.news", "com.joongang.news",
            "com.donga.news", "kr.co.hani.news", "com.kbs.news", "com.sbs.news", "com.mbc.news",
            "com.jtbc.news", "com.ytn.news", "com.sedaily.news", "com.edaily.news",
            "com.nhn.android.blog", "net.daum.android.tistoryapp", "com.daumkakao.android.brunchapp",
            "com.velog.app", "com.newsstand.naver"
    );

    private static final Set<String> KNOWN_COMMUNITY_EXT = setOf(
            "com.fmkorea.app", "net.clien.app", "com.ruliweb.app", "com.inven.app",
            "com.nate.pann", "com.bobaedream.app", "com.theqoo.app", "com.slrclub.app",
            "com.pgr21.app", "com.instiz.app", "com.mlbpark.app", "com.coolenjoy.app",
            "com.quasarzone.app", "com.meeco.app", "com.blind.app", "com.damoang.app",
            "com.truthsocial.android.app", "com.threads.android", "com.lemon8.app", "com.rednote.app"
    );

    private static final Set<String> PORTAL_PACKAGES = setOf(
            "com.google.android.googlequicksearchbox", "com.nhn.android.search",
            "net.daum.android.daum", "com.microsoft.bing", "com.zum.app"
    );

    private static final Set<String> KNOWN_SYSTEM_EXT = setOf(
            "com.android.vending", "com.sec.android.app.samsungapps", "com.samsung.android.app.watchmanager",
            "com.google.android.wearable.app", "com.samsung.android.oneconnect",
            "com.google.android.apps.chromecast.app", "com.amazon.dee.app", "io.homeassistant.companion.android",
            "com.ringapp", "com.arlo.app", "com.hualai", "com.oceanwing.battery.cam", "com.tplink.iot",
            "com.lgeha.nuts", "com.roborock.smart", "com.xiaomi.smarthome", "com.philips.lighting.hue2",
            "com.nest.android", "com.ecobee.athenamobile", "com.samsung.android.smartthings",
            "com.teslamotors.tesla", "de.bmw.connected.mobile20.row", "com.ford.fordpass",
            "com.samsung.android.mdx", "com.microsoft.appmanager", "com.google.android.apps.adm",
            "com.tailscale.ipn", "com.wireguard.android", "ch.protonvpn.android", "com.nordvpn.android",
            "com.expressvpn.vpn", "com.surfshark.vpnclient.android", "com.cloudflare.onedotonedotonedotone",
            "com.onepassword.android", "com.x8bit.bitwarden", "com.lastpass.lpandroid", "com.dashlane",
            "com.samsung.android.app.notes", "com.samsung.android.app.reminders", "com.samsung.android.fmm",
            "com.samsung.android.bixby.agent", "com.samsung.android.app.routines",
            "com.samsung.accessory.budsunitemgr", "com.samsung.accessory.neobeanmgr",
            "com.samsung.android.app.smartcapture", "com.samsung.android.lool",
            "com.google.android.apps.photos", "com.google.android.apps.nbu.files", "com.google.android.gms",
            "com.synology.DSfile", "com.synology.DSfinder", "com.ui.unifi", "com.synology.photos"
    );

    private static final Set<String> KNOWN_MAPS_MOBILITY_PACKAGES = setOf(
            "com.google.android.apps.maps", "com.waze", "com.ubercab", "me.lyft.android",
            "ee.mtakso.client", "com.citymapper.app.release", "com.gojek.app", "com.didiglobal.passenger",
            "com.mytaxi.android", "com.limebike", "co.bird.android", "com.transitapp.droid",
            "com.nhn.android.nmap", "com.skt.tmap.ku", "com.locnall.KimGiSa", "com.kakao.taxi",
            "net.daum.android.map", "com.kakao.bus", "com.kakao.subway", "socar.Socar",
            "com.greencar.app", "com.parkingpark.modu", "com.iparking.app", "com.gcooter.app",
            "com.kickgoing.app", "com.swing.app", "com.tada.rider", "com.kakao.t.bike"
    );

    private static final Set<String> TEAM_MESSENGER_PACKAGES = setOf(
            "com.slack", "com.discord", "com.microsoft.teams", "com.mattermost.rn",
            "com.google.android.apps.dynamite", "com.kakaoenterprise.kakaowork",
            "com.worksmobile.android", "com.tosslab.jandi.app", "com.nhnent.dooray",
            "com.zulipmobile", "im.vector.app", "org.telegram.messenger", "org.telegram.messenger.web",
            "org.thunderdog.challegram"
    );

    private static final String[] SYSTEM_PKG_PREFIXES = {
            "com.samsung.wearable.", "com.samsung.accessory.", "com.velox.",
            "com.hyundai.", "com.kia.", "com.genesis."
    };

    // Expanded long-tail global/EN + KR domain registries (v3)
    private static final Set<String> EXTRA_WORK_PACKAGES = setOf(
            "com.termux", "com.termux.api", "com.termux.boot", "com.termux.widget", "com.termux.styling",
            "com.sonelli.juicessh", "org.connectbot", "org.kde.kdeconnect_tp",
            "com.github.catfriend1.syncthingandroid", "com.nutomic.syncthingandroid",
            "org.localsend.localsend_app", "com.deepseek.chat", "ai.character.app", "com.replit.app",
            "com.codeium.windsurf", "com.sourcegraph.cody", "com.jetbrains.space", "com.miro.board",
            "com.notion.calendar", "com.craft.docs", "com.bear.app", "com.logseq.logseq", "com.capacities.app",
            "com.heynote.app", "com.google.android.apps.workspace", "com.microsoft.office.officehubrow",
            "com.microsoft.sharepoint", "com.microsoft.stream", "com.microsoft.planner",
            "com.cloudflare.zero.trust", "com.github.mobile", "com.azure.mobile", "com.oracle.oci",
            "com.digitalocean.app", "com.heroku.mobile", "com.postman.app", "com.ngrok.agent",
            "com.upwork.android.apps.main", "com.fiverr.fiverr", "com.deel.app", "com.gusto.mobile",
            "com.rippling.app", "com.expensify.chat", "com.concur.breeze", "com.workday.workdroidapp",
            "com.bamboohr.app", "com.lattice.mobile", "com.krisp.app", "com.loom.android",
            "com.calendly.android", "com.superlist.app", "com.sunsama.app", "com.amie.so",
            "com.nhn.android.office", "com.hancom.office.editor", "com.polaris.office", "com.flexwork.app",
            "com.wanted.space", "com.shiftee.app", "com.albam.app", "com.daou.office", "com.hiworks.mail",
            "com.toss.business", "com.cashnote.app", "com.jobplanet.app", "com.albamon.app", "com.alba.heaven"
    );

    private static final Set<String> EXTRA_SYSTEM_PACKAGES = setOf(
            "com.facebook.aura", "com.android.shell", "com.android.bluetooth", "com.android.nfc",
            "com.android.settings", "com.android.vending.billing", "com.android.updater",
            "com.sec.android.app.myfiles", "com.samsung.android.scloud", "com.samsung.android.goodlock",
            "com.samsung.android.forest", "com.google.android.apps.wellbeing", "com.sec.android.easyMover",
            "com.google.android.apps.restore", "com.samsung.android.game.gamehome",
            "com.samsung.android.app.smartswitch", "com.samsung.android.app.tips",
            "com.samsung.android.themestore", "com.samsung.android.honeyboard",
            "com.samsung.android.arzone", "com.samsung.android.visionintelligence",
            "com.samsung.android.app.aodservice", "com.samsung.android.mobileservice",
            "com.sony.songpal.mdr", "com.bose.bosemusic", "com.nothing.smartcenter",
            "com.apple.android.airpods", "com.jbl.headphones", "com.sennheiser.control",
            "com.garmin.android.apps.express", "com.samsung.android.waterplugin",
            "com.lg.thinq", "com.daikin.comfort", "com.carrier.home", "com.dyson.mobile.android",
            "com.irobot.home", "com.dreame.home", "com.ecovacs.home", "com.tuya.smart",
            "com.eufy.security", "com.wyze.beta", "com.blink.mobile", "com.aqara.home",
            "com.homey.android", "com.smartthings.companion", "com.google.android.apps.home",
            "com.polestar.app", "com.rivian.android", "com.volkswagen.carnet", "com.mercedes.me",
            "com.audi.myaudi", "com.toyota.oneapp", "com.honda.link", "com.nissan.connect",
            "com.chargepoint.app", "com.evgo.app", "com.electrifyamerica.app", "com.plugshare.app",
            "com.kenc.ev", "com.evinfra.app", "com.softberry.ev", "com.charzin.app",
            "com.sk.tguard", "com.ahnlab.v3mobileplus", "com.estsoft.alyac",
            "com.bitwarden.authenticator", "com.keepassdroid", "org.keepassdx.free",
            "com.mullvad.mullvadvpn", "org.mozilla.vpn", "com.adguard.android", "io.nextdns.app"
    );

    private static final Set<String> EXTRA_FINANCE_PACKAGES = setOf(
            "com.revolut.business", "com.mercury.app", "com.brex.app", "com.ramp.app",
            "com.gusto.wallet", "com.dave.app", "com.brigit.app", "com.earnin.app",
            "com.step.app", "com.current.app", "com.greenlight.app", "com.acorns.android",
            "com.stash.stashinvest", "com.betterment.app", "com.wealthfront.app", "com.public.app",
            "com.sofi.invest", "com.m1finance.app", "com.trading212", "com.degiro.app",
            "com.nubank.app", "com.n26.mobile", "com.bunq.android", "com.wise.business",
            "com.curve.app", "com.klarna.app", "com.sezzle.app", "com.zip.co",
            "com.tosspayments.app", "com.nicepay.app", "com.inicis.app", "com.danal.paycoin",
            "com.payco.app", "com.zeropay.app", "com.seoulpay.plus", "com.gyeonggi.localpay",
            "com.busan.dongbaekjeon", "com.incheon.ieum", "com.samsung.card.monimo",
            "com.kebhana.hanamembers", "com.shinhan.solpay", "com.woori.wonbanking",
            "com.kb.kbpay", "com.hyundaicard.weather", "com.lottecard.digiloca",
            "com.nh.nonghyupcard", "com.ibk.card", "com.citibank.global", "com.postbank.kr",
            "com.epost.banking", "com.kebhana.bank", "com.scbank.mobile", "com.kyongnam.bank",
            "com.gwangju.bank", "com.jeju.bank", "com.jeonbuk.bank", "com.kakaopay.insurance",
            "com.carrot.insurance", "com.kyobo.life", "com.samsunglife.app", "com.db.direct",
            "com.kbank.app", "com.toss.securities", "com.fintech.bankx", "com.kiwoom.hero4"
    );

    private static final Set<String> EXTRA_ECOMMERCE_PACKAGES = setOf(
            "com.zalando.mobile", "com.shein.android", "com.boohoo.android", "com.abercrombie.app",
            "com.gap.app", "com.oldnavy.app", "com.nordstrom.app", "com.macys.android",
            "com.kohls.mcommerce", "com.tjmaxx.app", "com.dollargeneral.app", "com.walgreens.shop",
            "com.cvs.retail", "com.bathandbodyworks.app", "com.footlocker.app", "com.adidas.app",
            "com.underarmour.shop", "com.patagonia.app", "com.rei.app", "com.dickssportinggoods.app",
            "com.acehardware.app", "com.menards.app", "com.doordash.driver", "com.instacart.shopper",
            "com.shipt.app", "com.freshdirect.app", "com.gopuff.market", "com.boxx.app",
            "com.helloFresh.android", "com.blueapron.app", "com.factor75.app", "com.thrivemarket.app",
            "com.caviar.app", "com.slice.pizza", "com.shake.shack", "com.sweetgreen.app",
            "com.cava.app", "com.wingstop.app", "com.jersey.mikes", "com.fiveguys.app",
            "com.lotte.department", "com.shinsegae.ssg", "com.hyundai.thehyundai", "com.galleria.app",
            "com.emart.traders", "com.costco.kr", "com.ikea.kr", "com.uniqlo.kr", "com.zara.kr",
            "com.29cm.app", "com.wconcept.kr", "com.musinsa.player", "com.zigzag.kr", "com.brandy.kr",
            "com.aladin.ebook", "com.interpark.shop", "com.yes24.shop", "com.kyobobook.app",
            "com.bunjang.app", "com.hellomarket.app", "com.fruitsfamily.app", "com.soldout.app",
            "com.shilla.dutyfree", "com.lotte.dutyfree", "com.hyundai.dutyfree", "com.baemin.mart",
            "com.coupang.fresh", "com.kurly.beauty", "com.oasis.fresh", "com.ssg.dawn",
            "com.gs.fresh", "com.homeplus.express", "com.cu.pocket", "com.emart24.smart",
            "com.korean.dhl", "com.pantos.logistics", "com.epost.parcel", "com.hanjin.courier"
    );

    private static final Set<String> EXTRA_MEDIA_PACKAGES = setOf(
            "com.paramountplus.app", "com.amcplus.app", "com.starz.app", "com.mgmplus.app",
            "com.britbox.app", "com.acorn.tv", "com.mubi.app", "com.criterion.channel",
            "com.hidive.app", "com.funimation.app", "com.webtoon.en", "com.tapas.app",
            "com.tappytoon.app", "com.lezhin.comics", "com.bomtoon.app", "com.mrblue.app",
            "com.munpia.app", "com.novelpia.app", "com.joara.app", "com.bookcube.app",
            "com.storytel.app", "com.scribd.app", "com.blinkist.app", "com.castbox.fm",
            "com.stitcher.app", "com.overcast.fm", "com.tunein.player", "com.iheartradio.app",
            "com.siriusxm.app", "com.bandcamp.android", "com.qobuz.music", "com.last.fm",
            "com.vibe.naver", "com.flo.music", "com.bugs.music", "com.genie.music",
            "com.afreecatv.soop", "com.wavve.player", "com.seezn.app", "com.bing.video",
            "com.kick.streaming", "com.rumble.battles", "com.nebula.app", "com.curiositystream.app",
            "com.masterclass.app", "com.letterboxd.app", "com.imdb.mobile", "com.myanimelist.app",
            "com.supercell.brawlstars", "com.supercell.clashroyale", "com.supercell.clashofclans",
            "com.nianticlabs.pokemongo", "com.mojang.minecraftpe", "com.ea.gp.fifamobile",
            "com.nexon.maplem", "com.nexon.fcm", "com.krafton.pubg", "com.kakaogames.odin"
    );

    private static final Set<String> EXTRA_NEWS_HEALTH_EDU_PACKAGES = setOf(
            "com.apnews.app", "com.aljazeera.mobile", "com.npr.news", "com.pbs.newshour",
            "com.axios.news", "com.theinformation.app", "com.techcrunch.app", "com.theverge.app",
            "com.wired.app", "com.arstechnica.app", "com.hackernews.app", "com.flipboard.news",
            "com.newsbreak.app", "com.ground.news", "com.apple.news", "com.samsung.news",
            "com.naver.news", "com.daum.news", "com.kweather.app", "com.weather.radar",
            "com.carrot.weather", "com.myradar.app", "com.ventusky.app", "com.airvisual.app",
            "com.kma.weather", "com.koreameteo.app", "com.foreca.weather", "com.meteoblue.app",
            "com.onepeloton.app", "com.beachbody.app", "com.nike.runclub", "com.mapmyfitness.app",
            "com.runkeeper.app", "com.endurance.zwift", "com.trainingpeaks.app", "com.polar.flow",
            "com.oura.ring", "com.eight.sleep", "com.sleep.as.android", "com.tenpercent.happier",
            "com.wakingup.app", "com.insight.timer", "com.betterhelp.app", "com.talkspace.app",
            "com.khealth.app", "com.zocdoc.patient", "com.mychart.app", "com.quest.diagnostics",
            "com.labcorp.patient", "com.omada.health", "com.noom.weight", "com.lifesum.app",
            "com.yazio.diet", "com.cronometer.app", "com.loseit.app", "com.samsung.shealth",
            "com.kakao.health", "com.naver.healthcare", "com.doctornow.app", "com.ddocdoc.app",
            "com.goodoc.hospital", "com.cashdoc.app", "com.timewalk.app", "com.moneywalk.app",
            "com.balancet.app", "com.pilates.app", "com.golfzon.app", "com.kakao.vx"
    );

    // Delimited package-segment tokens (strictly collision-free multi-word or unambiguous nouns)
    private static final String[] AUTH_PKG_TOKENS = {"authenticator", "smartotp", "tauth", "ktauth", "passkey"};
    private static final String[] FINANCE_PKG_TOKENS = {"banking", "mobilebank", "smartbank", "smartbanking", "mobilebanking", "internetbanking", "appcard", "cardapp", "payapp", "creditunion", "securities", "brokerage"};
    private static final String[] DELIVERY_PKG_TOKENS = {"courier", "logistics", "fooddelivery", "parceltrack"};
    private static final String[] BOOKING_PKG_TOKENS = {"airlines", "airways", "cinemas"};
    private static final String[] NEWS_PKG_TOKENS = {"weather", "breakingnews"};
    private static final String[] MEDIA_PKG_TOKENS = {"webtoon", "podcast", "audiobook", "musicplayer", "videoplayer", "livestream"};
    private static final String[] HEALTH_PKG_TOKENS = {"fitness", "workout", "shealth", "medisafe", "sleepcycle", "healthconnect", "pedometer", "pillreminder", "telehealth"};
    private static final String[] WORK_PKG_TOKENS = {"termux", "kdeconnect", "syncthing", "gitclient"};
    private static final String[] SYSTEM_PKG_TOKENS = {"wearable", "smarthome", "watchmanager", "wireguard"};

    // App label priors (for custom OEM/regional builds)
    private static final String[] BROWSER_LABELS = {
            "chrome", "크롬", "samsung internet", "삼성 인터넷", "whale", "웨일", "edge", "firefox", "brave", "opera", "vivaldi", "duckduckgo"
    };
    private static final String[] AUTH_LABELS = {
            "authenticator", "authy", "duo mobile", "okta verify", "aegis", "2fas", "모바일 신분증", "pass", "넥슨플레이", "nc 인증기"
    };
    private static final String[] HEALTH_LABELS = {
            "samsung health", "삼성 헬스", "google fit", "health connect", "fitbit", "garmin", "strava",
            "nike run", "peloton", "myfitnesspal", "noom", "yazio", "sleep cycle", "calm", "headspace",
            "oura", "whoop", "withings", "medisafe", "mytherapy", "캐시워크", "인바디", "런데이", "번핏", "플랜핏",
            "화해", "강남언니", "바비톡", "필라이즈", "닥터나우", "지니어트"
    };
    private static final String[] HOME_UTILITY_LABELS = {
            "아파트아이", "아파트너", "직방", "다방", "호갱노노", "아실", "한전on", "가스앱", "숨고", "크몽",
            "미소", "런드리고", "세탁특공대", "빼기", "zillow", "redfin", "realtor", "trulia", "rightmove", "zoopla", "thumbtack", "taskrabbit"
    };
    private static final String[] REWARD_LABELS = {
            "t멤버십", "kt 멤버십", "u+멤버십", "cj one", "해피포인트", "l.point", "신세계포인트", "ok캐쉬백", "h.point",
            "기프티스타", "팔라고", "니콘내콘", "rakuten", "fetch", "ibotta", "honey", "groupon", "slickdeals", "upside", "gasbuddy"
    };
    private static final String[] EDU_LABELS = {
            "아이엠스쿨", "하이클래스", "클래스팅", "e알리미", "말해보카", "스픽", "클래스101", "인프런", "콴다",
            "duolingo", "babbel", "quizlet", "anki", "udemy", "coursera", "khan academy", "classdojo", "remind", "powerschool", "blackboard", "moodle", "kahoot"
    };
    private static final String[] BOOKING_LABELS = {
            "airbnb", "에어비앤비", "booking.com", "expedia", "익스피디아", "tripadvisor", "skyscanner", "스카이스캐너",
            "ticketmaster", "eventbrite", "opentable", "resy", "amtrak", "trainline", "mychart", "zocdoc",
            "코레일톡", "srt", "티머니go", "야놀자", "여기어때", "마이리얼트립", "아고다", "트립닷컴", "인터파크",
            "캐치테이블", "테이블링", "cgv", "롯데시네마", "메가박스", "대한항공", "아시아나항공", "제주항공", "진에어", "티웨이항공",
            "똑닥", "굿닥", "나만의닥터"
    };
    private static final String[] FOOD_ECOMMERCE_LABELS = {
            "배달의민족", "배민", "쿠팡이츠", "쿠팡", "요기요", "땡겨요",
            "마켓컬리", "컬리", "오늘의집", "무신사", "29cm", "지그재그", "에이블리", "올리브영",
            "홈플러스", "롯데온", "11번가", "g마켓", "옥션", "다이소몰", "kream", "번개장터", "중고나라",
            "스타벅스", "메가커피", "투썸하트", "해피오더", "포켓cu", "우리동네gs", "패스오더", "컴포즈커피", "빽다방",
            "대한통운", "우체국택배", "한진택배", "롯데택배", "로젠택배",
            "amazon", "walmart", "target", "costco", "best buy", "home depot", "ikea", "etsy", "ebay",
            "poshmark", "mercari", "depop", "vinted", "stockx", "shein", "temu", "aliexpress", "shopee",
            "doordash", "uber eats", "grubhub", "postmates", "deliveroo", "just eat", "instacart", "gopuff",
            "starbucks", "mcdonald", "chipotle", "domino", "dunkin", "fedex", "ups", "dhl", "usps", "royal mail"
    };
    private static final String[] MEDIA_LABELS = {
            "youtube", "유튜브", "netflix", "넷플릭스", "twitch", "트위치", "spotify", "스포티파이",
            "disney+", "prime video", "hulu", "peacock", "paramount+", "crunchyroll", "soundcloud", "audible",
            "pocket casts", "kindle", "libby", "steam", "playstation", "xbox", "battle.net", "riot mobile",
            "hoyolab", "epic games", "roblox", "치지직", "chzzk", "soop", "아프리카tv", "티빙", "웨이브",
            "쿠팡플레이", "왓챠", "라프텔", "웹툰", "카카오페이지", "리디", "밀리의 서재", "멜론", "지니뮤직", "벅스", "stove"
    };
    private static final String[] FINANCE_LABELS = {
            "토스", "카카오뱅크", "케이뱅크", "국민은행", "kb스타뱅킹", "신한은행", "sol뱅크", "우리은행", "우리won",
            "하나은행", "하나원큐", "농협은행", "올원뱅크", "기업은행", "새마을금고", "저축은행",
            "카카오페이", "삼성페이", "삼성월렛", "네이버페이", "페이코", "모니모", "뱅크샐러드", "삼쩜삼",
            "홈택스", "손택스", "정부24", "the건강보험", "업비트", "빗썸", "키움증권", "미래에셋", "한국투자",
            "현대카드", "삼성카드", "신한카드", "국민카드", "롯데카드", "우리카드", "하나카드", "bc카드", "페이북",
            "chase", "bank of america", "wells fargo", "capital one", "discover", "amex", "chime", "sofi",
            "paypal", "venmo", "cash app", "zelle", "revolut", "wise", "monzo", "starling", "klarna", "affirm",
            "afterpay", "stripe", "robinhood", "coinbase", "binance", "kraken", "fidelity", "schwab", "ynab", "turbotax"
    };
    private static final String[] WORK_LABELS = {
            "github", "gitlab", "jira", "confluence", "linear", "trello", "asana", "clickup", "monday.com", "airtable",
            "notion", "miro", "figma", "canva", "obsidian", "evernote", "onenote", "dropbox", "zoom",
            "pagerduty", "datadog", "sentry", "grafana", "vercel", "netlify", "aws", "termius",
            "chatgpt", "claude", "gemini", "perplexity", "copilot", "poe", "grok", "뤼튼", "에이닷", "클로바노트",
            "otter", "ntfy", "pushover", "mybox", "synology", "nextcloud",
            "잡코리아", "사람인", "원티드", "리멤버", "indeed", "glassdoor", "canvas"
    };
    private static final String[] NEWS_LABELS = {
            "안전안내문자", "안전디딤돌", "재난문자", "미세미세", "날씨", "weather", "accuweather", "windy",
            "google news", "bbc news", "nytimes", "reuters", "ap news", "cnn", "wsj", "guardian",
            "bloomberg", "cnbc", "smartnews", "feedly", "flipboard", "substack", "espn", "the athletic",
            "연합뉴스", "매일경제", "한국경제", "조선일보", "중앙일보", "동아일보", "한겨레", "브런치", "티스토리"
    };
    private static final String[] SYSTEM_LABELS = {
            "galaxy wearable", "smartthings", "google home", "alexa", "home assistant", "ring", "arlo", "wyze",
            "eufy", "tapo", "lg thinq", "roborock", "bluelink", "kia connect", "my bmw", "fordpass", "tesla",
            "android auto", "tailscale", "wireguard", "protonvpn", "nordvpn", "1password", "bitwarden"
    };
    private static final String[] MOBILITY_LABELS = {
            "google maps", "waze", "uber", "lyft", "bolt", "citymapper", "gojek", "didi", "lime",
            "네이버지도", "티맵", "tmap", "카카오내비", "카카오 t", "카카오버스", "카카오지하철", "쏘카", "그린카", "모두의주차장"
    };
    private static final String[] SOCIAL_LABELS = {
            "instagram", "threads", "reddit", "tiktok", "bluesky", "pinterest", "snapchat",
            "mastodon", "tumblr", "bereal", "nextdoor", "quora", "patreon", "meetup",
            "당근", "당근마켓", "에브리타임", "블라인드", "디시인사이드", "뽐뿌", "아카라이브", "에펨코리아", "클리앙", "루리웹", "카카오스토리", "소모임", "키즈노트"
    };

    // =========================================================================
    // 2. Signal Vocabularies (Channels, Structural Entities, Lexical Cues)
    // =========================================================================

    private static final String[] OTP_CHANNEL_HINTS = {"otp", "2fa", "auth", "verify", "verification", "passcode", "security_code"};
    private static final String[] OTP_KEYWORDS = {
            "인증번호", "인증 번호", "인증코드", "인증 코드", "본인인증", "본인 인증", "보안코드", "보안 코드",
            "일회용 비밀번호", "일회용비밀번호", "확인코드", "확인 코드", "스팀 가드", "로그인 승인",
            "verification code", "one-time password", "one-time code", "2fa", "mfa",
            "passcode", "otp", "security code", "pin code", "auth code", "login code", "sign-in code", "steam guard"
    };
    private static final String[] AUTH_SENDER_HINTS = {
            "인증", "보안", "auth", "bot", "봇", "web발신", "security", "verify", "otp", "2fa", "mfa", "알림톡", "guard"
    };
    private static final String[] CALL_CHANNEL_HINTS = {"call", "calls", "missed_call", "incoming_call", "voicemail", "phone_call"};
    private static final String[] CALL_KEYWORDS = {
            "부재중 전화", "부재중전화", "수신 전화", "음성사서함", "보이스톡 부재중", "페이스톡 부재중",
            "missed call", "incoming call", "voicemail", "missed voice call", "missed video call"
    };
    private static final String[] TEAM_CALL_KEYWORDS = {
            "started a huddle", "huddle started", "joined voice", "started a call", "허들을 시작", "음성 채널에", "통화를 시작"
    };
    private static final String[] EMAIL_CHANNEL_HINTS = {"email", "new_mail", "gmail", "outlook"};
    private static final String[] DM_CHANNEL_HINTS = {"dm", "direct", "direct_message", "ig_direct", "messages_dm"};
    private static final String[] CHAT_CHANNEL_HINTS = {
            "chat", "talk", "dm", "direct", "direct_message", "group_chat",
            "new_message", "quiet_new_message", "messages", "messaging",
            "message_channel", "messages_channel", "kakao", "telegram", "slack", "discord", "line"
    };
    private static final String[] SCHEDULE_CHANNEL_HINTS = {"reminders", "reminder", "calendar", "schedule", "alarm", "stopwatch"};
    private static final String[] WORK_CHANNEL_HINTS = {"agent", "tasks", "task", "workflow", "ci", "deploy", "build", "incident", "healthcheck", "monitor", "pull_request"};
    private static final String[] MEDIA_CHANNEL_HINTS = {"upload_notifications", "uploads", "livestream", "live_stream", "releases", "episodes"};
    private static final String[] NEWS_CHANNEL_HINTS = {"weather", "breaking_news", "news_alerts", "emergency", "disaster"};
    private static final String[] HEALTH_CHANNEL_HINTS = {"workout", "fitness", "health", "sleep", "medication", "steps", "heart_rate", "activity"};
    private static final String[] SOCIAL_CHANNEL_HINTS = {"social", "likes", "followers", "mentions"};
    private static final String[] PAYMENT_CHANNEL_HINTS = {"payment", "pay", "card", "bank", "billing", "finance", "transaction", "account"};
    private static final String[] DELIVERY_CHANNEL_HINTS = {"delivery", "shipping", "parcel", "courier", "logistics", "order_status"};
    private static final String[] PROMO_CHANNEL_HINTS = {"promo", "promotion", "marketing", "ad", "ads", "event", "coupon", "benefit", "newsletter", "recommend", "recommendation", "recommendations"};
    private static final String[] SYSTEM_CHANNEL_HINTS = {"system", "sys", "service", "foreground", "sync", "backup", "update", "status", "alert_system", "background", "restriction", "navigation", "car", "ongoing"};

    private static final String[] EXPLICIT_AD_MARKERS = {"(광고)", "[광고]", "광고)", "무료수신거부", "수신거부 080"};

    private static final String[] BIZ_FRAMING_KEYWORDS = {
            "알림톡", "[web발신]", "[국외발신]", "고객센터", "알림", "안내",
            "페이", "카드", "은행", "저축은행", "증권", "보험",
            "택배", "배송", "물류", "예약", "의원", "병원", "약국", "코레일"
    };
    private static final String[] TEAM_BOT_MARKERS = {
            "github", "gitlab", "sentry", "pagerduty", "datadog", "vercel", "netlify",
            "jenkins", "grafana", "alertmanager", "healthcheck", "buildkite", "[ci]", "[deploy]", "[alert]", "bot", "봇", "webhook"
    };

    // High-precision structural entity / grammar phrases (2nd-order conjunctions)
    private static final String[] DEVOPS_ARTIFACTS = {
            "pull request", "merge request", "workflow run", "build failed", "build succeeded",
            "deployment failed", "deployment succeeded", "incident triggered", "healthcheck",
            "shared a document", "issue assigned", "code review", "pr #", "mr #",
            "빌드 실패", "배포 완료", "배포 실패", "이슈가 할당", "작업 완료"
    };
    private static final String[] VIDEO_UPLOAD_GRAMMAR = {
            "새 동영상", "동영상을 업로드", "실시간 스트리밍", "라이브 방송", "최초 공개", "오프라인 저장 완료", "신규 회차",
            "uploaded a video", "new video from", "went live", "live stream", "new episode", "season premiere", "now streaming", "patch notes"
    };
    private static final String[] NEWS_HEADLINE_GRAMMAR = {
            "[속보]", "속보:", "오늘의 날씨", "내일 날씨", "비 예보", "눈 예보", "강수 확률",
            "미세먼지", "초미세먼지", "폭염", "호우", "대설", "한파", "환율 알림", "장 마감 시황", "환율 브리핑",
            "weather forecast", "weather alert", "chance of rain", "breaking news", "air quality alert", "market wrap"
    };
    private static final String[] COMMENT_SOCIAL_GRAMMAR = {
            "댓글에 답글", "회원님의 댓글", "댓글을 좋아", "하트를 눌렀", "응원을 보냈", "회원님을 팔로우",
            "좋아요를 눌렀", "댓글을 남겼", "회원님을 언급", "답글이 달렸", "종목토론",
            "replied to your comment", "liked your comment", "pinned your comment", "mentioned you in a comment",
            "started following you", "liked your post", "commented on your activity", "kudos"
    };
    private static final String[] DIRECT_MSG_GRAMMAR = {
            "메시지를 보냈", "쪽지가 도착", "새 쪽지", "당근채팅", "채팅이 도착",
            "sent you a message", "new direct message", "sent a message"
    };
    private static final String[] RECRUITER_JOB_GRAMMAR = {
            "채용 공고", "입사 지원", "서류 합격", "면접 제안", "리크루터",
            "job alert", "jobs matching", "recruiter", "application was viewed", "interview invitation"
    };
    private static final String[] HEALTH_METRIC_GRAMMAR = {
            "걸음 수 목표", "목표 걸음", "운동 완료", "운동을 기록", "수면 점수", "수면 분석", "심박수",
            "혈압", "혈당", "체성분", "복약 시간", "약 드실 시간", "복약 안내", "건강검진 결과", "예방접종", "명상 시간",
            "step goal", "workout complete", "workout logged", "sleep score", "heart rate", "blood pressure",
            "blood glucose", "time to take your medication", "medication reminder", "lab results", "test results ready",
            "daily goal reached", "calories burned", "km run"
    };
    private static final String[] REWARD_QUIZ_GRAMMAR = {
            "돈버는퀴즈", "행운퀴즈", "만보기", "모니스쿨", "출석체크", "캐시 적립", "포인트 받기", "원 받기", "미션", "캐시백 이벤트"
    };
    private static final String[] TX_PAYMENT_VERBS = {
            "결제", "승인", "취소승인", "승인취소", "결제취소", "환불", "입금", "출금", "이체", "자동이체", "송금", "납부", "체결", "정산",
            "paid", "charged", "deposit", "direct deposit", "withdrawal", "refund", "autopay", "sent you $", "bill is due", "statement is ready", "fare"
    };
    private static final String[] UTILITY_BILL_KEYWORDS = {
            "관리비", "전기요금", "가스요금", "수도요금", "고지서", "청구서", "납부기한", "invoice", "billing", "receipt", "membership renewed"
    };
    private static final String[] DELIVERY_STRONG = {
            "배송예정", "배송 예정", "배송출발", "배송 출발", "배송완료", "배송 완료", "도착예정", "도착 예정",
            "발송완료", "발송 완료", "새벽배송", "당일배송", "로켓배송", "반값택배", "끼리택배", "택배함 도착",
            "주문접수", "주문이 접수", "주문 완료", "사이렌 오더", "음료가 준비", "조리가 시작", "조리 중",
            "배차 완료", "배차가 완료", "픽업 완료", "픽업했", "곧 도착", "배달 완료", "배달이 완료", "배달이 시작",
            "음식이 도착", "문 앞", "택배가", "택배 배송", "운송장", "송장번호", "상품이 출고", "수거 완료", "세탁물", "퀵 배송",
            "has shipped", "arriving today", "out for delivery", "package arrived", "package delivered",
            "left at front door", "order confirmed", "order shipped", "preparing your food", "ready for pickup"
    };
    private static final String[] DELIVERY_WEAK = {"배송", "택배", "출고", "수령", "집하", "delivery", "delivered", "shipped", "shipping", "parcel", "tracking", "courier", "배달"};
    private static final String[] SCHEDULE_STRONG = {
            "회의 시작", "일정 알림", "리마인더", "예약 확정", "예약이 확정", "예약 완료", "예약이 완료",
            "예매 완료", "진료 예약", "검진 예약", "방문 예정", "탑승권", "탑승구", "체크인 안내", "대기 순서",
            "탑승 예정", "대여 시작", "반납 시간", "소방점검", "소독 일정", "단수 예정", "정전 예정", "투표",
            "방문 예약", "견적 예약", "연속 학습", "학습 시간", "수업 시작", "등원", "하원",
            "meeting starts", "calendar reminder", "upcoming event", "appointment reminder", "appointment confirmed",
            "upcoming appointment", "reservation confirmed", "boarding pass", "check-in is open", "gate changed",
            "your table is ready", "scheduled ride", "ride scheduled", "flight departs", "tour confirmed",
            "inspection scheduled", "time to practice", "assignment due", "class starts", "streak"
    };
    private static final String[] SCHOOL_NOTICE_KEYWORDS = {"가정통신문", "공지사항", "알림장", "급식", "announcement", "school notice"};
    private static final String[] PROMO_KEYWORDS = {
            "할인", "쿠폰", "특가", "프로모션", "세일", "혜택", "적립", "이벤트", "기획전", "선착순", "무료 체험",
            "찜한 게임", "채널 추가", "친구추가", "promo", "promo code", "promotion", "discount", "coupon",
            "sale", "special offer", "limited-time offer", "% off", "deal", "cashback", "free trial", "on your wishlist is on sale"
    };
    private static final String[] SYSTEM_KEYWORDS = {
            "시스템", "업데이트", "동기화", "백업", "백그라운드", "배터리", "저장공간", "권한", "다운로드 완료", "보안 업데이트",
            "워치 연결", "연결 해제", "연결이 끊어졌", "원격제어", "원격 시동", "운전점수", "세탁이 완료", "건조가 완료",
            "청소를 완료", "동작 감지", "입차", "출차", "방문차량", "원격검침", "펌웨어 업데이트", "배터리 부족",
            "system", "update available", "software update", "syncing", "backup complete", "download complete",
            "foreground service", "low battery", "watch disconnected", "disconnected", "firmware update",
            "remote start", "motion detected", "person detected", "cycle complete", "incognito"
    };
    private static final String[] CHAT_KEYWORDS = {
            "새 메시지", "메시지", "답장", "채팅", "대화", "쪽지", "멘션", "사진을 보냈습니다", "동영상을 보냈습니다",
            "new message", "replied", "mentioned you", "sent a photo", "sent a message", "direct message", "group chat"
    };
    private static final String[] PAYMENT_GENERAL = {
            "결제", "승인", "취소승인", "승인취소", "결제취소", "환불", "입금", "출금", "이체", "자동이체",
            "계좌", "잔액", "청구서", "고지서", "납부기한", "카드", "체크카드", "신용카드", "송금", "납부",
            "payment", "paid", "charged", "transaction", "deposit", "direct deposit", "withdrawal",
            "invoice", "receipt", "billing", "purchase", "refund", "autopay", "card ending in",
            "bill is due", "statement is ready", "sent you $", "balance alert", "available funds", "당근페이"
    };
    private static final String[] MARKET_NEWS_KEYWORDS = {"환율", "증시", "시황", "장 마감", "브리핑", "뉴스", "exchange rate", "market"};
    private static final String[] REFUND_KEYWORDS = {"환불", "결제취소", "승인취소", "청구", "refund"};

    // v3 Human-readable NotificationChannel.getName() vocabularies
    private static final String[] GENERIC_CHANNEL_NAMES = {
            "general", "default", "miscellaneous", "other", "notifications", "notification",
            "uncategorized", "일반", "기본", "기본 알림", "알림", "기타", "thread", "unread",
            "download", "headline", "display"
    };
    private static final String[] CHAN_NAME_OTP = {
            "인증번호", "보안 코드", "2단계 인증", "본인인증", "verification code", "two-factor", "otp", "2fa", "passcode"
    };
    private static final String[] CHAN_NAME_CALL = {
            "부재중 전화", "수신 전화", "음성사서함", "통화", "missed call", "incoming call", "voicemail", "phone calls"
    };
    private static final String[] CHAN_NAME_PROMO = {
            "마케팅", "광고", "프로모션", "혜택 알림", "이벤트·혜택", "이벤트 및 쿠폰", "할인·혜택", "쇼핑 혜택",
            "marketing", "promotions", "offers & deals", "deals & discounts", "special offers", "sponsored"
    };
    private static final String[] CHAN_NAME_EMAIL = {
            "새 메일", "이메일", "받은편지함", "new mail", "email notifications"
    };
    private static final String[] CHAN_NAME_PAYMENT = {
            "결제", "승인", "입출금", "계좌", "청구", "거래 내역", "요금", "payments", "billing", "transactions", "account activity"
    };
    private static final String[] CHAN_NAME_DELIVERY = {
            "배송", "배달", "택배", "주문 현황", "주문 상태", "출고", "delivery", "shipping", "order updates", "order status", "shipment"
    };
    private static final String[] CHAN_NAME_CHAT = {
            "채팅", "대화", "다이렉트 메시지", "쪽지", "새 메시지", "direct messages", "chat messages", "private messages"
    };
    private static final String[] CHAN_NAME_SOCIAL = {
            "댓글", "답글", "좋아요", "팔로우", "멘션", "소셜", "커뮤니티", "comments", "replies", "mentions", "likes", "followers", "community"
    };
    private static final String[] CHAN_NAME_MEDIA = {
            "새 동영상", "업로드", "라이브", "스트리밍", "신규 회차", "재생", "new videos", "uploads", "live streams", "new episodes", "releases"
    };
    private static final String[] CHAN_NAME_NEWS = {
            "날씨", "속보", "주요 뉴스", "재난", "긴급", "시황", "weather", "breaking news", "top stories", "news alerts", "emergency"
    };
    private static final String[] CHAN_NAME_HEALTH = {
            "운동", "건강", "수면", "복약", "걸음", "심박", "활동", "workouts", "fitness", "health", "sleep", "medication"
    };
    private static final String[] CHAN_NAME_SCHEDULE = {
            "일정", "예약", "리마인더", "알람", "타이머", "캘린더", "reminders", "appointments", "reservations", "calendar", "alarms", "timers"
    };
    private static final String[] CHAN_NAME_WORK = {
            "업무", "작업", "빌드", "배포", "이슈", "에이전트", "모니터링", "builds", "deployments", "incidents", "pull requests", "tasks", "workflows"
    };
    private static final String[] CHAN_NAME_SYSTEM = {
            "백그라운드", "동기화", "백업", "기기 상태", "기기 연결", "시스템", "보안 알림", "데이터 사용량",
            "background", "device status", "connectivity", "system alerts", "sync", "security alerts"
    };

    // v3 Notification action button hint vocabularies
    private static final String[] ACTION_OTP_HINTS = {"인증번호 복사", "코드 복사", "copy code", "copy otp"};
    private static final String[] ACTION_DELIVERY_HINTS = {"배송조회", "배송 조회", "배달 현황", "track package", "track order"};
    private static final String[] ACTION_CHAT_HINTS = {"답장", "보내기", "읽음으로 표시", "reply", "mark as read"};
    private static final String[] ACTION_SCHEDULE_HINTS = {"다시 알림", "스누즈", "알람 해제", "snooze"};
    private static final String[] ACTION_CALL_HINTS = {"전화 걸기", "콜백", "call back"};

    // v3 Intra-app sub-intent disambiguation grammars
    private static final String[] ACCOUNT_SECURITY_GRAMMAR = {
            "새 기기에서 로그인", "새로운 기기에서 로그인", "로그인 알림", "해외 로그인", "비밀번호가 변경",
            "보안 경고", "보안 알림", "new sign-in", "new login from", "unusual sign-in",
            "security alert", "password was changed", "passkey added"
    };
    private static final String[] REVIEW_CART_PROMO_GRAMMAR = {
            "리뷰를 작성", "리뷰 작성", "후기를 남겨", "별점을 남겨", "재입고 알림", "장바구니에 담은", "품절 임박",
            "rate your order", "leave a review", "review your purchase", "back in stock", "left in your cart", "price drop alert"
    };
    private static final String[] TELECOM_USAGE_GRAMMAR = {
            "데이터 사용량", "데이터를 80%", "데이터를 100%", "기본 제공 데이터", "데이터 소진", "속도 제어",
            "로밍 안내", "해외 로밍", "high-speed data", "data usage alert", "roaming in"
    };
    private static final String[] SPORTS_SCORE_GRAMMAR = {
            "경기 시작", "최종 스코어", "final score", "kickoff", "half-time", "full-time"
    };

    private static final String[] WORK_WORDS = {"pull request", "merge request", "workflow run", "build failed", "build succeeded", "deployment", "incident", "healthcheck", "shared a document", "issue assigned"};
    private static final String[] MEDIA_WORDS = {"youtube", "video", "live stream", "episode", "premiere", "streaming", "동영상", "라이브", "회차"};
    private static final String[] NEWS_WORDS = {"속보", "breaking news", "weather", "날씨", "미세먼지", "환율", "증시"};

    private ClassifierEngine() {}

    // =========================================================================
    // 3. Public Entry Points
    // =========================================================================

    public static String classify(
            String pkg,
            String appLabel,
            String channelId,
            String sender,
            String category,
            String subText,
            String title,
            String body,
            boolean isMessagingStyle,
            boolean isOngoing,
            Map<String, String> overrides) {
        return evaluateOs(pkg, appLabel, channelId, "", sender, category, subText, title, body,
                "", APP_CAT_UNDEFINED, false, false, isMessagingStyle, false, isOngoing, overrides).tag;
    }

    public static String classifyOs(
            String pkg,
            String appLabel,
            String channelId,
            String channelName,
            String sender,
            String category,
            String subText,
            String title,
            String body,
            String actionHints,
            int appCategory,
            boolean isGame,
            boolean isSystemApp,
            boolean isMessagingStyle,
            boolean isConversation,
            boolean isOngoing,
            Map<String, String> overrides) {
        return evaluateOs(pkg, appLabel, channelId, channelName, sender, category, subText, title, body,
                actionHints, appCategory, isGame, isSystemApp, isMessagingStyle, isConversation,
                isOngoing, overrides).tag;
    }

    public static ScoreResult evaluate(
            String pkg,
            String appLabel,
            String channelId,
            String sender,
            String category,
            String subText,
            String title,
            String body,
            boolean isMessagingStyle,
            boolean isOngoing,
            Map<String, String> overrides) {
        return evaluateOs(pkg, appLabel, channelId, "", sender, category, subText, title, body,
                "", APP_CAT_UNDEFINED, false, false, isMessagingStyle, false, isOngoing, overrides);
    }

    public static ScoreResult evaluateOs(
            String pkg,
            String appLabel,
            String channelId,
            String channelName,
            String sender,
            String category,
            String subText,
            String title,
            String body,
            String actionHints,
            int appCategory,
            boolean isGame,
            boolean isSystemApp,
            boolean isMessagingStyle,
            boolean isConversation,
            boolean isOngoing,
            Map<String, String> overrides) {
        // Layer 0: 3-tier user/AI override always wins immediately
        if (overrides != null) {
            String overrideTag = lookupThreeTierOverride(pkg, channelId, sender, overrides);
            if (overrideTag != null) {
                return new ScoreResult(overrideTag, overrideTag, 10.0f, "none", 0.0f, 1.0f);
            }
        }

        String normPkg = pkg == null ? "" : pkg.trim().toLowerCase(Locale.US);
        String label = appLabel == null ? "" : appLabel.trim().toLowerCase(Locale.US);
        String cat = category == null ? "" : category.trim().toLowerCase(Locale.US);
        String chan = channelId == null ? "" : channelId.trim().toLowerCase(Locale.US);
        String rawChanName = EventRules.safe(channelName).trim().toLowerCase(Locale.US);
        String chanName = isGenericChannelName(rawChanName) ? "" : rawChanName;
        String act = EventRules.safe(actionHints).trim().toLowerCase(Locale.US);
        String sSender = EventRules.safe(sender).toLowerCase(Locale.US);
        String sSub = EventRules.safe(subText).toLowerCase(Locale.US);
        String sTitle = EventRules.safe(title).toLowerCase(Locale.US);
        String sBody = EventRules.safe(body).toLowerCase(Locale.US);
        String meta = sSender + "\n" + sSub + "\n" + sTitle;
        String combined = sTitle + "\n" + sBody;
        String full = meta + "\n" + sBody;
        boolean isSmsProtected = "sms".equals(chan) || EventRules.isProtectedIgnorePackage(normPkg);
        boolean isChatPkg = EventRules.KNOWN_CHAT_PACKAGES.contains(normPkg);
        boolean isTeamChat = TEAM_MESSENGER_PACKAGES.contains(normPkg);
        boolean isChatChan = containsChannelHint(chan, CHAT_CHANNEL_HINTS);
        boolean isHumanChatContext = isChatPkg || isMessagingStyle || isConversation;

        // Layer 1: High-certainty safety & OS hard guardrails
        boolean otpChan = containsChannelHint(chan, OTP_CHANNEL_HINTS)
                || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_OTP));
        boolean otpAction = !act.isEmpty() && containsAny(act, ACTION_OTP_HINTS) && hasDigitRun(combined, 4, 8);
        if (otpChan || otpAction || containsAny(combined, OTP_KEYWORDS) || containsGCode(combined)) {
            boolean hasAuthFraming = containsAny(meta, AUTH_SENDER_HINTS)
                    || containsAny(sBody, new String[]{"[web발신]", "[국외발신]"});
            if (!isHumanChatContext || hasAuthFraming || otpAction || hasDigitRun(combined, 4, 8)) {
                return fixedResult("otp", 9.0f);
            }
        }
        if ("call".equals(cat) || "missed_call".equals(cat) || "voicemail".equals(cat)
                || EventRules.KNOWN_CALL_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, CALL_CHANNEL_HINTS)
                || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_CALL))
                || containsAny(combined, CALL_KEYWORDS)
                || (isTeamChat && containsAny(full, TEAM_CALL_KEYWORDS))) {
            return fixedResult("call", 9.0f);
        }
        if ("sys".equals(cat) || "progress".equals(cat) || "transport".equals(cat) || "service".equals(cat)
                || "navigation".equals(cat) || "status".equals(cat) || "err".equals(cat)) {
            return fixedResult("system", 8.0f);
        }
        if (isOngoing && !"alarm".equals(cat) && !"event".equals(cat) && !"reminder".equals(cat)
                && !"workout".equals(cat) && !"stopwatch".equals(cat)) {
            return fixedResult("system", 7.5f);
        }
        if ("promo".equals(cat) || containsChannelHint(chan, PROMO_CHANNEL_HINTS)
                || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_PROMO))
                || hasExplicitAdMarker(full)) {
            return fixedResult("promo", 8.5f);
        }
        // Email client continuity (except Stage 1 OTP & call already returned above)
        if ("email".equals(cat) || EventRules.KNOWN_EMAIL_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, EMAIL_CHANNEL_HINTS)
                || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_EMAIL))) {
            return fixedResult("email", 7.5f);
        }

        // Human chat vs Team bot vs AlimTalk business disambiguation
        if (isChatPkg || isChatChan) {
            String bizOrBot = classifyChatOrTeam(isTeamChat, meta, combined, full);
            if (bizOrBot != null) {
                return fixedResult(bizOrBot, 6.0f);
            }
            return fixedResult("chat", 5.5f);
        }

        // Layer 2: Multi-field additive log-odds scoring vector
        float[] s = new float[NUM_CLASSES];
        boolean isBrowser = KNOWN_BROWSER_PACKAGES.contains(normPkg) || matchesLabel(label, BROWSER_LABELS);
        boolean isHealthApp = matchesDomain(normPkg, label, KNOWN_HEALTH_PACKAGES, HEALTH_LABELS)
                || EXTRA_NEWS_HEALTH_EDU_PACKAGES.contains(normPkg) && containsPkgToken(normPkg, new String[]{"health", "sleep", "run", "fit", "med", "walk", "doc", "peloton", "zwift", "polar", "oura", "whoop", "calm", "mind", "noom", "yazio", "lifesum", "diet", "cronometer", "loseit", "quest", "labcorp", "omada", "betterhelp", "talkspace", "golfzon"})
                || containsPkgToken(normPkg, HEALTH_PKG_TOKENS);
        boolean isSocialApp = matchesDomain(normPkg, label, EventRules.KNOWN_SOCIAL_PACKAGES, SOCIAL_LABELS)
                || KNOWN_COMMUNITY_EXT.contains(normPkg);
        boolean isMediaApp = matchesDomain(normPkg, label, KNOWN_MEDIA_PACKAGES, MEDIA_LABELS)
                || EXTRA_MEDIA_PACKAGES.contains(normPkg)
                || containsPkgToken(normPkg, MEDIA_PKG_TOKENS);
        boolean isFinanceApp = matchesDomain(normPkg, label, KNOWN_FINANCE_PACKAGES, FINANCE_LABELS)
                || EXTRA_FINANCE_PACKAGES.contains(normPkg)
                || containsPkgToken(normPkg, FINANCE_PKG_TOKENS);
        boolean isHomeApp = matchesDomain(normPkg, label, KNOWN_HOME_UTILITY_PACKAGES, HOME_UTILITY_LABELS);
        boolean isEduApp = matchesDomain(normPkg, label, KNOWN_EDU_PACKAGES, EDU_LABELS);
        boolean isRewardApp = matchesDomain(normPkg, label, KNOWN_REWARD_PROMO_PACKAGES, REWARD_LABELS);
        boolean isPortalApp = PORTAL_PACKAGES.contains(normPkg);
        boolean isWorkApp = matchesDomain(normPkg, label, KNOWN_WORK_PACKAGES, WORK_LABELS)
                || EXTRA_WORK_PACKAGES.contains(normPkg)
                || containsPkgToken(normPkg, WORK_PKG_TOKENS);
        boolean isNewsWeatherApp = matchesDomain(normPkg, label, KNOWN_NEWS_WEATHER_PACKAGES, NEWS_LABELS)
                || (EXTRA_NEWS_HEALTH_EDU_PACKAGES.contains(normPkg) && !isHealthApp)
                || containsPkgToken(normPkg, NEWS_PKG_TOKENS);
        boolean isSystemExtApp = EventRules.KNOWN_SYSTEM_PACKAGES.contains(normPkg)
                || matchesDomain(normPkg, label, KNOWN_SYSTEM_EXT, SYSTEM_LABELS)
                || EXTRA_SYSTEM_PACKAGES.contains(normPkg)
                || containsPkgToken(normPkg, SYSTEM_PKG_TOKENS)
                || hasAnyPrefix(normPkg, SYSTEM_PKG_PREFIXES);
        boolean isEcomApp = matchesDomain(normPkg, label, KNOWN_FOOD_ECOMMERCE_PACKAGES, FOOD_ECOMMERCE_LABELS)
                || EXTRA_ECOMMERCE_PACKAGES.contains(normPkg)
                || containsPkgToken(normPkg, DELIVERY_PKG_TOKENS);
        boolean isBookingApp = matchesDomain(normPkg, label, KNOWN_BOOKING_SCHEDULE_PACKAGES, BOOKING_LABELS)
                || containsPkgToken(normPkg, BOOKING_PKG_TOKENS);
        boolean isAuthApp = matchesDomain(normPkg, label, KNOWN_AUTH_PACKAGES, AUTH_LABELS)
                || containsPkgToken(normPkg, AUTH_PKG_TOKENS);
        boolean isSchedPkg = EventRules.KNOWN_SCHEDULE_PACKAGES.contains(normPkg);
        boolean isMobilityApp = matchesDomain(normPkg, label, KNOWN_MAPS_MOBILITY_PACKAGES, MOBILITY_LABELS);

        boolean hasExplicitDomainPrior = isBrowser || isAuthApp || isSchedPkg || isBookingApp || isEcomApp
                || isMediaApp || isFinanceApp || isWorkApp || isPortalApp || isNewsWeatherApp
                || isSocialApp || isHealthApp || isHomeApp || isRewardApp || isEduApp
                || isMobilityApp || isSystemExtApp;

        // 2A. Browser Web-Push origin resolution -> apply target site's multi-modal prior
        boolean browserOriginMatched = false;
        boolean softProductivityPrior = false;
        if (isBrowser) {
            int originPrior = applyBrowserWebPushPrior(sSub + "\n" + sSender + "\n" + chan + "\n" + sTitle, s);
            if (originPrior == T_EMAIL) {
                return fixedResult("email", 7.0f);
            }
            browserOriginMatched = originPrior >= 0;
        }

        // 2B. App & Package-segment multi-modal priors
        if (!browserOriginMatched) {
            if (isAuthApp) {
                s[T_OTP] += 3.6f;
                s[T_PROMO] += 0.2f;
            }
            if (isSchedPkg) s[T_SCHEDULE] += 3.8f;
            if (isBookingApp) s[T_SCHEDULE] += 2.8f;
            if (isEcomApp) s[T_DELIVERY] += 2.6f;
            if (isMediaApp) s[T_MEDIA] += 2.8f;
            if (isFinanceApp) s[T_PAYMENT] += 2.8f;
            if (isWorkApp) s[T_WORK] += 2.8f;
            if (isPortalApp) s[T_NEWS] += 2.2f;
            if (isNewsWeatherApp) s[T_NEWS] += 2.8f;
            if (isSocialApp) s[T_SOCIAL] += 2.8f;
            if (isHealthApp) s[T_HEALTH] += 2.8f;
            if (isHomeApp) s[T_NEWS] += 2.2f;
            if (isRewardApp) s[T_PROMO] += 2.8f;
            if (isEduApp) s[T_SCHEDULE] += 2.4f;
            if (isMobilityApp) s[T_SYSTEM] += 2.5f;
            if (isSystemExtApp) s[T_SYSTEM] += 3.2f;

            // 2B-OS: Play Store ApplicationInfo.category / FLAG_IS_GAME / system-app fallback prior
            if (!hasExplicitDomainPrior && !isSmsProtected) {
                if (isGame || appCategory == APP_CAT_GAME) {
                    s[T_MEDIA] += 2.5f;
                } else if (appCategory == APP_CAT_AUDIO || appCategory == APP_CAT_VIDEO) {
                    s[T_MEDIA] += 2.6f;
                } else if (appCategory == APP_CAT_SOCIAL) {
                    s[T_SOCIAL] += 2.6f;
                } else if (appCategory == APP_CAT_NEWS) {
                    s[T_NEWS] += 2.6f;
                } else if (appCategory == APP_CAT_MAPS) {
                    s[T_SYSTEM] += 2.4f;
                } else if (appCategory == APP_CAT_PRODUCTIVITY) {
                    s[T_WORK] += 2.2f;
                    softProductivityPrior = true;
                } else if (appCategory == APP_CAT_IMAGE || appCategory == APP_CAT_ACCESSIBILITY) {
                    s[T_SYSTEM] += isSystemApp ? 2.4f : 1.6f;
                } else if (isSystemApp) {
                    s[T_SYSTEM] += 2.4f;
                }
            }
        }

        // 2C. Android OS notification category + Conversation shortcut priors
        if ("event".equals(cat) || "reminder".equals(cat) || "alarm".equals(cat) || "stopwatch".equals(cat)) {
            s[T_SCHEDULE] += 3.4f;
        } else if ("workout".equals(cat)) {
            s[T_HEALTH] += 3.6f;
        } else if ("social".equals(cat)) {
            s[T_SOCIAL] += 2.4f;
        }
        if (isConversation && !isSmsProtected) {
            String bizOrBot = classifyChatOrTeam(isTeamChat, meta, combined, full);
            if (bizOrBot != null) {
                return fixedResult(bizOrBot, 6.0f);
            }
            s[T_CHAT] += 3.4f;
        }

        // 2D. Channel ID + Human-Readable Channel Name semantics with NEGATIVE cross-domain dampening
        if (containsChannelHint(chan, MEDIA_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_MEDIA))) {
            s[T_MEDIA] += containsChannelHint(chan, MEDIA_CHANNEL_HINTS) ? 4.0f : 3.6f;
            s[T_PAYMENT] -= 2.6f;
            s[T_PROMO] -= 2.4f;
            s[T_DELIVERY] -= 2.4f;
        }
        if (containsChannelHint(chan, NEWS_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_NEWS))) {
            s[T_NEWS] += containsChannelHint(chan, NEWS_CHANNEL_HINTS) ? 3.8f : 3.6f;
            s[T_PAYMENT] -= 2.2f;
            s[T_PROMO] -= 2.2f;
            s[T_SCHEDULE] -= 1.2f;
        }
        if (containsChannelHint(chan, WORK_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_WORK))) {
            s[T_WORK] += containsChannelHint(chan, WORK_CHANNEL_HINTS) ? 3.8f : 3.6f;
            s[T_PAYMENT] -= 2.4f;
            s[T_PROMO] -= 2.4f;
            s[T_DELIVERY] -= 2.0f;
        }
        if (containsChannelHint(chan, HEALTH_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_HEALTH))) {
            s[T_HEALTH] += containsChannelHint(chan, HEALTH_CHANNEL_HINTS) ? 3.0f : 3.4f;
        }
        if (containsChannelHint(chan, SCHEDULE_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_SCHEDULE))) {
            s[T_SCHEDULE] += containsChannelHint(chan, SCHEDULE_CHANNEL_HINTS) ? 2.8f : 3.4f;
        }
        if (containsChannelHint(chan, PAYMENT_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_PAYMENT))) {
            s[T_PAYMENT] += containsChannelHint(chan, PAYMENT_CHANNEL_HINTS) ? 2.8f : 3.4f;
        }
        if (containsChannelHint(chan, DELIVERY_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_DELIVERY))) {
            s[T_DELIVERY] += containsChannelHint(chan, DELIVERY_CHANNEL_HINTS) ? 2.8f : 3.4f;
        }
        if (containsChannelHint(chan, SOCIAL_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_SOCIAL))) {
            s[T_SOCIAL] += containsChannelHint(chan, SOCIAL_CHANNEL_HINTS) ? 2.6f : 3.2f;
        }
        if ((containsChannelHint(chan, SYSTEM_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_SYSTEM)))
                && !isMediaApp && !isHealthApp && !isHomeApp && !isEduApp) {
            s[T_SYSTEM] += containsChannelHint(chan, SYSTEM_CHANNEL_HINTS) ? 2.6f : 2.8f;
        }
        if (!isSmsProtected && (containsChannelHint(chan, DM_CHANNEL_HINTS) || (!chanName.isEmpty() && containsAny(chanName, CHAN_NAME_CHAT)))) {
            s[T_CHAT] += containsChannelHint(chan, DM_CHANNEL_HINTS) ? 4.0f : 3.8f;
            s[T_SOCIAL] -= 1.8f;
        }

        // 2D-Action: Notification action button labels
        if (!act.isEmpty()) {
            if (containsAny(act, ACTION_CALL_HINTS)) s[T_CALL] += 2.6f;
            if (containsAny(act, ACTION_DELIVERY_HINTS)) s[T_DELIVERY] += 2.6f;
            if (containsAny(act, ACTION_SCHEDULE_HINTS)) s[T_SCHEDULE] += 2.2f;
            if (!isSmsProtected && !isSocialApp && !isMediaApp && !isPortalApp && containsAny(act, ACTION_CHAT_HINTS)) {
                s[T_CHAT] += 2.2f;
            }
        }

        // 2E. Structural Entities & 2nd-Order Cross-Feature Conjunctions
        boolean hasMoney = hasCurrencyAmount(combined);
        boolean hasTxVerb = containsAny(combined, TX_PAYMENT_VERBS);
        boolean hasBill = containsAny(combined, UTILITY_BILL_KEYWORDS);
        boolean hasRewardQuiz = containsAny(combined, REWARD_QUIZ_GRAMMAR);
        boolean hasPromo = containsAny(combined, PROMO_KEYWORDS);
        boolean hasStrongDelivery = containsAny(combined, DELIVERY_STRONG);
        boolean hasWeakDelivery = containsAny(combined, DELIVERY_WEAK);
        boolean hasStrongSchedule = containsAny(combined, SCHEDULE_STRONG);
        boolean hasDevops = containsAny(combined, DEVOPS_ARTIFACTS) || containsPrOrIssueRef(sTitle);
        boolean hasVideoUpload = containsAny(combined, VIDEO_UPLOAD_GRAMMAR);
        boolean hasNewsGrammar = containsAny(combined, NEWS_HEADLINE_GRAMMAR);
        boolean hasCommentSocial = containsAny(combined, COMMENT_SOCIAL_GRAMMAR);
        boolean hasDirectMsg = containsAny(full, DIRECT_MSG_GRAMMAR);
        boolean hasRecruiter = containsAny(full, RECRUITER_JOB_GRAMMAR);
        boolean hasHealthMetric = containsAny(combined, HEALTH_METRIC_GRAMMAR);
        boolean hasSchoolNotice = containsAny(combined, SCHOOL_NOTICE_KEYWORDS);
        boolean hasAccountSecurity = containsAny(combined, ACCOUNT_SECURITY_GRAMMAR);
        boolean hasReviewCart = containsAny(combined, REVIEW_CART_PROMO_GRAMMAR);
        boolean hasTelecomUsage = containsAny(combined, TELECOM_USAGE_GRAMMAR);

        // High-precision structural conjunctions that override generic app priors
        if (hasAccountSecurity) {
            s[T_SYSTEM] += 3.8f;
            s[T_NEWS] -= 2.0f;
            s[T_PAYMENT] -= 1.8f;
            s[T_WORK] -= 1.4f;
        }
        if (hasReviewCart) {
            s[T_PROMO] += 3.8f;
            s[T_DELIVERY] -= 2.2f;
        }
        if (hasTelecomUsage) {
            s[T_SYSTEM] += 3.8f;
            s[T_PAYMENT] -= 2.2f;
        }
        if (isPortalApp && containsAny(combined, SPORTS_SCORE_GRAMMAR)) {
            s[T_NEWS] += 3.6f;
        }
        if (isPortalApp && hasStrongDelivery) {
            s[T_DELIVERY] += 2.2f;
            s[T_NEWS] -= 1.6f;
        }
        if (hasDevops) {
            s[T_WORK] += 4.2f;
            s[T_PAYMENT] -= 2.4f;
            s[T_PROMO] -= 2.2f;
            s[T_DELIVERY] -= 2.0f;
        }
        if (hasVideoUpload) {
            s[T_MEDIA] += 3.8f;
            s[T_PAYMENT] -= 2.2f;
            s[T_PROMO] -= 2.0f;
        }
        if (hasNewsGrammar) {
            s[T_NEWS] += 3.8f;
            s[T_PAYMENT] -= 2.0f;
            s[T_PROMO] -= 2.0f;
            s[T_SCHEDULE] -= 1.2f;
        }
        if (hasCommentSocial) {
            s[T_SOCIAL] += 4.2f;
            s[T_MEDIA] -= 1.6f;
            s[T_HEALTH] -= 1.6f;
        }
        if (hasDirectMsg && !isSmsProtected) {
            s[T_CHAT] += 4.2f;
            s[T_SOCIAL] -= 1.8f;
            s[T_SCHEDULE] -= 1.6f;
        }
        if (hasRecruiter) {
            s[T_WORK] += 4.0f;
            s[T_SOCIAL] -= 1.8f;
        }
        if (hasRewardQuiz) {
            s[T_PROMO] += 4.4f;
            s[T_HEALTH] -= 2.2f;
            s[T_PAYMENT] -= 1.4f;
        }
        if (hasHealthMetric && !hasRewardQuiz) {
            s[T_HEALTH] += 3.8f;
        }
        if (hasSchoolNotice && isEduApp) {
            s[T_NEWS] += 3.8f;
            s[T_SCHEDULE] -= 1.4f;
        }
        if (hasMoney && hasTxVerb) {
            s[T_PAYMENT] += 3.8f;
            s[T_DELIVERY] -= 1.0f;
        }
        if (hasBill) {
            s[T_PAYMENT] += 3.6f;
            s[T_NEWS] -= 1.2f;
            s[T_SCHEDULE] -= 1.2f;
        }
        if (containsAny(combined, REFUND_KEYWORDS)) {
            s[T_PAYMENT] += 3.8f;
            s[T_DELIVERY] -= 1.6f;
        }
        if (hasStrongDelivery) {
            s[T_DELIVERY] += 3.8f;
            s[T_PAYMENT] -= 1.0f;
            s[T_PROMO] -= 1.8f;
        }
        if (hasStrongSchedule) {
            s[T_SCHEDULE] += 3.8f;
            s[T_HEALTH] -= 1.4f;
            s[T_SYSTEM] -= 1.4f;
        }
        if (hasPromo) {
            float promoBoost = hasStrongDelivery ? 0.6f : (hasTxVerb && hasMoney ? 0.8f : 3.4f);
            s[T_PROMO] += promoBoost;
            if (promoBoost >= 3.0f && !hasDevops && !hasVideoUpload && !hasNewsGrammar) {
                s[T_DELIVERY] -= 1.6f;
                s[T_MEDIA] -= 1.4f;
                s[T_HEALTH] -= 1.2f;
                s[T_WORK] -= 1.2f;
                s[T_SCHEDULE] -= 1.2f;
                s[T_PAYMENT] -= (isFinanceApp && hasTxVerb) ? 0.0f : 1.2f;
                s[T_NEWS] -= (isPortalApp || hasNewsGrammar) ? 0.0f : 1.2f;
                s[T_SOCIAL] -= 1.2f;
            }
        }
        if (isFinanceApp && !hasTxVerb && !hasMoney && containsAny(combined, MARKET_NEWS_KEYWORDS)) {
            s[T_NEWS] += 3.6f;
            s[T_PAYMENT] -= 1.6f;
        }
        if (isFinanceApp && containsAny(combined, new String[]{"커뮤니티", "종목토론", "회원님의 글에 댓글"})) {
            s[T_SOCIAL] += 3.8f;
            s[T_PAYMENT] -= 1.8f;
        }

        // 2F. Field-weighted general lexical fallback (title weighted slightly higher than body)
        if (containsAny(sTitle, PAYMENT_GENERAL)) s[T_PAYMENT] += 2.2f;
        else if (containsAny(sBody, PAYMENT_GENERAL)) s[T_PAYMENT] += 2.0f;

        if (hasWeakDelivery) {
            s[T_DELIVERY] += (hasMoney && hasTxVerb) ? 0.8f : 2.1f;
        }
        if (containsAny(combined, new String[]{"알람", "일정", "예약", "reminder", "calendar"})) {
            s[T_SCHEDULE] += 1.6f;
        }
        if (containsAny(combined, new String[]{"네이버페이"})) {
            s[T_PAYMENT] += 3.2f;
        }
        if (containsAny(sTitle, SYSTEM_KEYWORDS) || containsAny(sBody, SYSTEM_KEYWORDS)) {
            if (!(isMediaApp && containsAny(combined, new String[]{"신화 등록", "업데이트"}) && !containsAny(combined, new String[]{"보안 업데이트", "소프트웨어 업데이트", "software update", "update available", "다운로드 완료", "download complete"}))) {
                s[T_SYSTEM] += 2.4f;
            }
            if (isHealthApp && containsAny(combined, new String[]{"연결 해제", "연결이 끊어졌", "배터리 부족", "펌웨어 업데이트", "disconnected", "low battery", "firmware update"})) {
                s[T_SYSTEM] += 2.2f;
                s[T_HEALTH] -= 1.6f;
            }
        }
        if (isHomeApp && containsAny(combined, new String[]{"입차", "출차", "방문차량", "원격검침"})) {
            s[T_SYSTEM] += 3.6f;
            s[T_NEWS] -= 1.4f;
        }
        if (containsAny(combined, WORK_WORDS)) s[T_WORK] += 2.1f;
        if (containsAny(combined, MEDIA_WORDS)) s[T_MEDIA] += 1.6f;
        if (containsAny(combined, NEWS_WORDS)) s[T_NEWS] += 1.8f;
        if (!isSmsProtected && containsAny(combined, CHAT_KEYWORDS)) {
            s[T_CHAT] += (isSocialApp || isEduApp) ? 3.2f : 2.1f;
        }
        if (containsAny(combined, new String[]{"결제 완료", "결제완료", "승인", "입금", "출금", "송금 완료", "정산 완료", "pay", "charged", "fare", "receipt"})) {
            if (isSocialApp || isHomeApp || isEduApp || isRewardApp || isMediaApp || isPortalApp) {
                s[T_PAYMENT] += 2.4f;
            }
        }
        if (isMediaApp && containsAny(combined, new String[]{"댓글에 답글", "회원님의 댓글", "댓글을 좋아"})) {
            s[T_SOCIAL] += 4.2f;
            s[T_MEDIA] -= 1.8f;
        }
        // Negative-control safeguard: plain SMS carrier noise with no structured signal stays unclassified
        if (isSmsProtected && !hasMoney && !hasTxVerb && !hasBill && !hasStrongDelivery && !hasPromo && !hasStrongSchedule && !hasNewsGrammar && !hasHealthMetric && !hasAccountSecurity && !hasTelecomUsage) {
            if (s[T_PAYMENT] < 2.2f && s[T_DELIVERY] < 2.2f && s[T_NEWS] < 2.2f && s[T_PROMO] < 2.2f
                    && s[T_SYSTEM] < 2.6f && s[T_SCHEDULE] < 2.6f && s[T_HEALTH] < 2.6f) {
                return new ScoreResult("unclassified", "unclassified", 0.0f, "none", 0.0f, 0.0f);
            }
        }

        // Broad Play Store CATEGORY_PRODUCTIVITY yields cleanly to explicit competing evidence
        if (softProductivityPrior) {
            for (int i = 0; i < NUM_CLASSES; i++) {
                if (i != T_WORK && s[i] >= 1.6f) {
                    s[T_WORK] -= 2.2f;
                    break;
                }
            }
        }

        // Layer 3: Calibrated Argmax + Softmax Confidence + Margin Abstention Gate
        int bestIdx = 0;
        int secondIdx = 1;
        if (s[1] > s[0]) {
            bestIdx = 1;
            secondIdx = 0;
        }
        for (int i = 2; i < NUM_CLASSES; i++) {
            if (s[i] > s[bestIdx]) {
                secondIdx = bestIdx;
                bestIdx = i;
            } else if (s[i] > s[secondIdx]) {
                secondIdx = i;
            }
        }
        float best = s[bestIdx];
        float second = s[secondIdx];
        float margin = best - second;

        double sumExp = 0.0;
        for (int i = 0; i < NUM_CLASSES; i++) {
            sumExp += Math.exp(s[i] - best);
        }
        float confidence = sumExp > 0.0 ? (float) (1.0 / sumExp) : 0.0f;
        String bestTag = CLASS_NAMES[bestIdx];
        String secondTag = CLASS_NAMES[secondIdx];
        boolean accept = best >= MIN_ACCEPT_SCORE && (margin >= MIN_MARGIN || best >= STRONG_ACCEPT_SCORE);
        return new ScoreResult(accept ? bestTag : "unclassified", bestTag, best, secondTag, second, confidence);
    }

    // =========================================================================
    // 4. Browser Web-Push Origin Resolution & Chat/Team Disambiguation
    // =========================================================================

    private static int applyBrowserWebPushPrior(String originHay, float[] s) {
        if (containsAny(originHay, new String[]{
                "mail.google.com", "outlook.live.com", "outlook.office", "mail.naver.com", "mail.daum.net", "proton.me"
        })) {
            return T_EMAIL;
        }
        if (containsAny(originHay, new String[]{
                "github.com", "gitlab.com", "bitbucket.org", "linear.app", "notion.so", "figma.com",
                "atlassian.net", "vercel.com", "netlify.com", "sentry.io", "datadoghq.com",
                "chatgpt.com", "claude.ai", "perplexity.ai", "docs.google.com"
        })) {
            s[T_WORK] += 3.0f;
            return T_WORK;
        }
        if (containsAny(originHay, new String[]{
                "youtube.com", "youtu.be", "twitch.tv", "chzzk.naver.com", "sooplive.co.kr",
                "netflix.com", "spotify.com", "soundcloud.com", "comic.naver.com"
        })) {
            s[T_MEDIA] += 3.0f;
            return T_MEDIA;
        }
        if (containsAny(originHay, new String[]{
                "x.com", "twitter.com", "instagram.com", "threads.net", "facebook.com", "reddit.com",
                "bsky.app", "linkedin.com", "arca.live", "dcinside.com", "fmkorea.com", "clien.net",
                "ruliweb.com", "ppomppu.co.kr", "theqoo.net", "inven.co.kr", "everytime.kr", "velog.io"
        })) {
            s[T_SOCIAL] += 3.0f;
            return T_SOCIAL;
        }
        if (containsAny(originHay, new String[]{
                "calendar.google.com", "calendly.com", "airbnb.", "booking.com", "agoda.com",
                "yanolja.com", "yeogi.com", "catchtable.co.kr", "ticketmaster."
        })) {
            s[T_SCHEDULE] += 3.0f;
            return T_SCHEDULE;
        }
        if (containsAny(originHay, new String[]{
                "amazon.", "coupang.com", "aliexpress.com", "temu.com", "ebay.",
                "gmarket.co.kr", "11st.co.kr", "musinsa.com", "oliveyoung.co.kr",
                "kurly.com", "ssg.com", "smartstore.naver.com"
        })) {
            s[T_DELIVERY] += 2.8f;
            return T_DELIVERY;
        }
        if (containsAny(originHay, new String[]{
                "bbc.", "nytimes.com", "cnn.com", "reuters.com", "bloomberg.com", "wsj.com",
                "theguardian.com", "yna.co.kr", "news.naver.com", "v.daum.net", "mk.co.kr",
                "hankyung.com", "chosun.com", "joongang.co.kr", "substack.com", "medium.com", "weather.com"
        })) {
            s[T_NEWS] += 3.0f;
            return T_NEWS;
        }
        return -1;
    }

    private static String classifyChatOrTeam(boolean isTeamChat, String meta, String combined, String full) {
        if (isTeamChat) {
            boolean hasBotFrame = containsAny(meta, TEAM_BOT_MARKERS);
            if (containsAny(combined, DEVOPS_ARTIFACTS) || (hasBotFrame && containsPrOrIssueRef(combined))) {
                return "work";
            }
            if ((hasBotFrame || containsAny(meta, new String[]{"google calendar", "outlook calendar", "calendar bot"}))
                    && containsAny(combined, new String[]{"회의 시작", "meeting starts", "calendar", "google calendar", "outlook calendar"})) {
                return "schedule";
            }
            if (containsAny(combined, NEWS_HEADLINE_GRAMMAR) || (hasBotFrame && containsAny(combined, MARKET_NEWS_KEYWORDS))) {
                return "news";
            }
        }
        boolean hasBizFrame = containsAny(meta, BIZ_FRAMING_KEYWORDS)
                || containsAny(full, new String[]{"알림톡", "[web발신]", "[국외발신]"});
        boolean hasMoney = hasCurrencyAmount(combined);
        if (containsAny(combined, new String[]{"쿠폰 증정", "할인 쿠폰", "특가", "채널 추가", "친구추가", "프로모션", "캐시백 이벤트", "전용 이벤트", "무료수신거부"})
                || (hasBizFrame && containsAny(combined, PROMO_KEYWORDS))) {
            return "promo";
        }
        if (containsAny(combined, new String[]{"결제 승인", "승인취소", "취소승인", "결제 완료", "결제취소", "입금", "출금", "자동이체", "계좌 잔액", "청구서", "환불 완료", "송금 완료"})
                || (hasMoney && containsAny(combined, new String[]{"결제", "승인", "입금", "출금", "환불", "이체", "송금"}))
                || (hasBizFrame && containsAny(combined, PAYMENT_GENERAL))) {
            return "payment";
        }
        if (containsAny(combined, new String[]{"배송 완료", "배송완료", "배송 출발", "배송출발", "배송예정", "배송 예정", "도착예정", "도착 예정", "발송완료", "발송 완료", "택배가", "택배 배송", "운송장", "송장번호", "상품이 출고", "배달이 시작", "배달 완료", "조리가 시작"})
                || (hasBizFrame && (containsAny(combined, DELIVERY_STRONG) || containsAny(combined, DELIVERY_WEAK)))) {
            return "delivery";
        }
        if (hasBizFrame && containsAny(combined, new String[]{"건강검진 결과", "복약 안내", "약 드실 시간", "예방접종"})) {
            return "health";
        }
        if (containsAny(combined, new String[]{"예약 확정", "예약이 확정", "예약 완료", "방문 예정", "진료 예약", "검진 예약", "탑승권", "체크인 안내"})
                || (hasBizFrame && containsAny(combined, SCHEDULE_STRONG))) {
            return "schedule";
        }
        if (hasBizFrame && containsAny(combined, ACCOUNT_SECURITY_GRAMMAR)) {
            return "system";
        }
        if (hasBizFrame && containsAny(combined, new String[]{"전자문서가 도착", "고지서가 도착"})) {
            return "payment";
        }
        return null;
    }

    private static boolean isGenericChannelName(String lowerName) {
        if (lowerName == null || lowerName.isEmpty()) return true;
        for (int i = 0; i < GENERIC_CHANNEL_NAMES.length; i++) {
            if (GENERIC_CHANNEL_NAMES[i].equals(lowerName)) return true;
        }
        return false;
    }

    // =========================================================================
    // 5. O(L) Zero-Regex Helpers
    // =========================================================================

    private static ScoreResult fixedResult(String tag, float score) {
        return new ScoreResult(tag, tag, score, "none", 0.0f, 0.99f);
    }

    private static boolean containsPrOrIssueRef(String text) {
        int len = text.length();
        for (int i = 0; i + 3 < len; i++) {
            char c = text.charAt(i);
            if (c == '#') {
                boolean leftOk = (i == 0) || text.charAt(i - 1) == ' ' || text.charAt(i - 1) == '[' || text.charAt(i - 1) == '(';
                if (leftOk && isDigit(text.charAt(i + 1))) {
                    boolean hasWord = text.indexOf("pr ") >= 0 || text.indexOf("issue") >= 0
                            || text.indexOf("merge") >= 0 || text.indexOf("commit") >= 0
                            || text.indexOf("deploy") >= 0 || text.indexOf("fix ") >= 0;
                    if (hasWord) return true;
                }
            }
        }
        return false;
    }

    private static String lookupThreeTierOverride(String pkg, String channelId, String sender, Map<String, String> overrides) {
        String rawExact = EventRules.groupKey(pkg, channelId, sender);
        String exact = lookupOverride(overrides, rawExact);
        if (exact != null) return exact;
        String normExact = EventRules.normalizedGroupKey(pkg, channelId, sender);
        if (!normExact.equals(rawExact)) {
            exact = lookupOverride(overrides, normExact);
            if (exact != null) return exact;
        }
        String rawChanWildcard = EventRules.channelWildcardKey(pkg, channelId);
        String wildcard = lookupOverride(overrides, rawChanWildcard);
        if (wildcard != null) return wildcard;
        String normChanWildcard = EventRules.sanitizeKeyPart(pkg) + "|" + EventRules.sanitizeKeyPart(channelId) + "|*";
        if (!normChanWildcard.equals(rawChanWildcard)) {
            wildcard = lookupOverride(overrides, normChanWildcard);
            if (wildcard != null) return wildcard;
        }
        String normPkg = EventRules.sanitizeKeyPart(pkg);
        return normPkg.isEmpty() ? null : lookupOverride(overrides, EventRules.pkgWildcardKey(normPkg));
    }

    private static String lookupOverride(Map<String, String> overrides, String key) {
        if (key == null) return null;
        String val = overrides.get(key);
        if (val != null) {
            String trimmed = val.trim();
            if (!trimmed.isEmpty()) return trimmed;
        }
        return null;
    }

    private static boolean hasExplicitAdMarker(String text) {
        if (containsAny(text, EXPLICIT_AD_MARKERS)) return true;
        int idx = text.indexOf("080-");
        return idx >= 0 && text.indexOf("수신거부", idx) >= 0;
    }

    private static boolean matchesLabel(String label, String[] labels) {
        return label != null && !label.isEmpty() && containsAny(label, labels);
    }

    private static boolean matchesDomain(String normPkg, String label, Set<String> pkgs, String[] labels) {
        return (!normPkg.isEmpty() && pkgs.contains(normPkg)) || matchesLabel(label, labels);
    }

    private static boolean containsPkgToken(String normPkg, String[] tokens) {
        if (normPkg == null || normPkg.isEmpty()) return false;
        for (int i = 0; i < tokens.length; i++) {
            if (hasDelimitedToken(normPkg, tokens[i])) return true;
        }
        return false;
    }

    private static boolean hasAnyPrefix(String text, String[] prefixes) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < prefixes.length; i++) {
            if (text.startsWith(prefixes[i])) return true;
        }
        return false;
    }

    private static boolean containsGCode(String text) {
        int len = text.length();
        for (int i = 0; i + 7 < len; i++) {
            if (text.charAt(i) == 'g' && text.charAt(i + 1) == '-' && (i == 0 || !isLowerAlphaNum(text.charAt(i - 1)))) {
                int digits = 0, j = i + 2;
                while (j < len && isDigit(text.charAt(j))) { digits++; j++; }
                if (digits >= 4 && digits <= 8 && (j == len || !isDigit(text.charAt(j)))) return true;
            }
        }
        return false;
    }

    private static boolean hasDigitRun(String text, int minLen, int maxLen) {
        int len = text.length(), run = 0;
        for (int i = 0; i < len; i++) {
            if (isDigit(text.charAt(i))) run++;
            else {
                if (run >= minLen && run <= maxLen) return true;
                run = 0;
            }
        }
        return run >= minLen && run <= maxLen;
    }

    private static boolean hasCurrencyAmount(String text) {
        if (text.indexOf("원") >= 0 || text.indexOf('$') >= 0
                || text.indexOf("usd") >= 0 || text.indexOf("krw") >= 0
                || text.indexOf("eur") >= 0 || text.indexOf("jpy") >= 0
                || text.indexOf('€') >= 0 || text.indexOf('¥') >= 0 || text.indexOf('£') >= 0) {
            return hasDigitRun(text, 1, 12);
        }
        return false;
    }

    static boolean containsChannelHint(String chan, String[] hints) {
        if (chan == null || chan.isEmpty() || hints == null) return false;
        for (int i = 0; i < hints.length; i++) {
            if (hasDelimitedToken(chan, hints[i])) return true;
        }
        return false;
    }

    private static boolean hasDelimitedToken(String text, String token) {
        if (token == null || token.isEmpty()) return false;
        int from = 0, len = text.length(), tokLen = token.length();
        while (from <= len - tokLen) {
            int idx = text.indexOf(token, from);
            if (idx < 0) return false;
            int end = idx + tokLen;
            if ((idx == 0 || !isLowerAlphaNum(text.charAt(idx - 1)))
                    && (end == len || !isLowerAlphaNum(text.charAt(end)))) {
                return true;
            }
            from = idx + 1;
        }
        return false;
    }

    private static boolean isDigit(char ch) { return ch >= '0' && ch <= '9'; }
    private static boolean isLowerAlphaNum(char ch) { return (ch >= 'a' && ch <= 'z') || isDigit(ch); }

    static boolean containsAny(String haystack, String[] needles) {
        if (haystack == null || haystack.isEmpty() || needles == null) return false;
        for (int i = 0; i < needles.length; i++) {
            if (haystack.indexOf(needles[i]) >= 0) return true;
        }
        return false;
    }

    private static Set<String> setOf(String... items) {
        Set<String> s = new LinkedHashSet<String>();
        for (int i = 0; i < items.length; i++) {
            if (items[i] != null && !items[i].isEmpty()) s.add(items[i].toLowerCase(Locale.US));
        }
        return Collections.unmodifiableSet(s);
    }

    public static int knownDomainPackageCount() {
        Set<String> all = new LinkedHashSet<String>();
        all.addAll(KNOWN_BROWSER_PACKAGES);
        all.addAll(KNOWN_AUTH_PACKAGES);
        all.addAll(KNOWN_HEALTH_PACKAGES);
        all.addAll(KNOWN_HOME_UTILITY_PACKAGES);
        all.addAll(KNOWN_REWARD_PROMO_PACKAGES);
        all.addAll(KNOWN_EDU_PACKAGES);
        all.addAll(KNOWN_BOOKING_SCHEDULE_PACKAGES);
        all.addAll(KNOWN_FOOD_ECOMMERCE_PACKAGES);
        all.addAll(KNOWN_MEDIA_PACKAGES);
        all.addAll(KNOWN_FINANCE_PACKAGES);
        all.addAll(KNOWN_WORK_PACKAGES);
        all.addAll(KNOWN_NEWS_WEATHER_PACKAGES);
        all.addAll(KNOWN_COMMUNITY_EXT);
        all.addAll(PORTAL_PACKAGES);
        all.addAll(KNOWN_SYSTEM_EXT);
        all.addAll(KNOWN_MAPS_MOBILITY_PACKAGES);
        all.addAll(TEAM_MESSENGER_PACKAGES);
        all.addAll(EventRules.KNOWN_CHAT_PACKAGES);
        all.addAll(EventRules.KNOWN_EMAIL_PACKAGES);
        all.addAll(EventRules.KNOWN_SOCIAL_PACKAGES);
        all.addAll(EventRules.KNOWN_SCHEDULE_PACKAGES);
        all.addAll(EventRules.KNOWN_CALL_PACKAGES);
        all.addAll(EventRules.KNOWN_SYSTEM_PACKAGES);
        all.addAll(EXTRA_WORK_PACKAGES);
        all.addAll(EXTRA_SYSTEM_PACKAGES);
        all.addAll(EXTRA_FINANCE_PACKAGES);
        all.addAll(EXTRA_ECOMMERCE_PACKAGES);
        all.addAll(EXTRA_MEDIA_PACKAGES);
        all.addAll(EXTRA_NEWS_HEALTH_EDU_PACKAGES);
        return all.size();
    }
}
