package io.github.nowwcastle.naru;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

public final class Config {

    public static final String PREFS_NAME = "naru_prefs";

    public static final String ERR_NONE = "NONE";
    public static final String ERR_AUTH_401 = "AUTH_401";
    public static final String ERR_SCOPE_403_404 = "SCOPE_403_404";
    public static final String ERR_RATE_429 = "RATE_429";
    public static final String ERR_NET_IO = "NET_IO";
    public static final String ERR_CACHE_IO = "CACHE_IO";
    public static final String ERR_SERVER_5XX = "SERVER_5XX";

    public static final String OVR_OK = "OK";
    public static final String OVR_NOT_MODIFIED = "NOT_MODIFIED";
    public static final String OVR_KEY_MISMATCH = "KEY_MISMATCH";
    public static final String OVR_SCHEMA_REJECTED = "SCHEMA_REJECTED";
    public static final String OVR_UNAVAILABLE = "UNAVAILABLE";

    private static final String K_ENABLED = "enabled";
    private static final String K_NOTI_ENABLED = "noti_enabled";
    private static final String K_SMS_ENABLED = "sms_enabled";
    private static final String K_AUDIO_ENABLED = "audio_enabled";
    private static final String K_ENCRYPT_TEXT = "encrypt_text";
    private static final String K_ENCRYPT_AUDIO = "encrypt_audio";
    private static final String K_MASK_SENSITIVE = "mask_sensitive";
    private static final String K_NARU_KEY = "naru_key";
    private static final String K_NARU_KEYRING = "naru_keyring";
    public static final int MAX_KEYRING_HISTORY = 16;

    private static final String K_CUSTOM_CLIENT_ID = "custom_client_id";
    private static final String K_CUSTOM_CLIENT_SECRET = "custom_client_secret";
    private static final String K_OAUTH_REDIRECT_MODE = "oauth_redirect_mode";
    private static final String K_PKCE_VERIFIER = "pkce_code_verifier";
    private static final String K_PKCE_STATE = "pkce_state";
    private static final String K_PKCE_CLIENT_ID = "pkce_client_id";
    private static final String K_PKCE_REDIRECT_URI = "pkce_redirect_uri";
    private static final String K_PKCE_STARTED_MS = "pkce_started_ms";
    static final long PKCE_TTL_MS = 10L * 60_000L;

    private static final String K_DRIVE_REFRESH = "drive_refresh_token";
    private static final String K_DRIVE_EMAIL = "drive_email";
    private static final String K_DRIVE_ROOT_ID = "drive_root_id";
    private static final String K_DRIVE_PAUSED = "drive_paused";
    private static final String K_DRIVE_KIT_VER = "drive_kit_version";
    private static final String K_LAST_DRIVE_FLUSH_MS = "last_drive_flush_ms";

    private static final String K_LAST_DRIVE_OK_MS = "last_drive_ok_ms";
    private static final String K_LAST_DRIVE_ERROR_CODE = "last_drive_error_code";
    private static final String K_LAST_DRIVE_ERROR_MSG = "last_drive_error_msg";
    private static final String K_LAST_DRIVE_ERROR_MS = "last_drive_error_ms";
    private static final String K_DRIVE_ERROR_STREAK = "drive_error_streak";
    private static final String K_OVERRIDES_STATUS = "overrides_status";
    private static final String K_OVERRIDES_REV = "overrides_rev";
    private static final String K_OVERRIDES_FILE_ID = "overrides_file_id";
    private static final String K_LAST_OVERRIDES_CHECK_MS = "last_overrides_check_ms";
    private static final String K_OVERRIDES_MODIFIED_TIME = "overrides_modified_time";

    private static final String K_SAF_TREE_URI = "saf_tree_uri";
    private static final String K_SAF_TREE_LABEL = "saf_tree_label";
    private static final String K_AUDIO_SINCE_MS = "audio_since_ms";

    private static final String K_EXCLUDED_APPS = "excluded_apps_json";

    private static final String K_WEBHOOK_ENABLED = "webhook_enabled";
    private static final String K_WEBHOOK_PRESET = "webhook_preset";
    private static final String K_WEBHOOK_URL = "webhook_url";
    private static final String K_WEBHOOK_BATCH_MS = "webhook_batch_ms";
    private static final String K_WEBHOOK_APP_FILTERS = "webhook_app_filters_json";
    private static final String K_WEBHOOK_TAG_FILTERS = "webhook_tag_filters_json";
    private static final String K_THEME_MODE = "theme_mode";

    private static final String K_PKCE_PROVIDER = "pkce_provider";
    private static final String K_OD_REFRESH = "onedrive_refresh_token";
    private static final String K_OD_EMAIL = "onedrive_email";
    private static final String K_OD_PAUSED = "onedrive_paused";
    private static final String K_OD_CUSTOM_CID = "onedrive_custom_client_id";
    private static final String K_OD_KIT_VER = "onedrive_kit_version";
    private static final String K_LAST_OD_FLUSH_MS = "last_onedrive_flush_ms";
    private static final String K_OD_LAST_OVR_MS = "onedrive_last_ovr_ms";

    private static final String K_WD_ENABLED = "webdav_enabled";
    private static final String K_WD_URL = "webdav_url";
    private static final String K_WD_USER = "webdav_user";
    private static final String K_WD_SECRET = "webdav_secret";
    private static final String K_WD_PRESET = "webdav_preset";
    private static final String K_ONBOARDING_COMPLETED = "onboarding_completed";
    private static final String K_ONBOARDING_DISMISSED = "onboarding_dismissed";
    private static final String K_AI_PAIRING_CONFIRMED = "ai_pairing_confirmed";
    private static final String K_PAUSE_UNTIL_MS = "pause_until_ms";
    private static final String K_NOTI_EVER_GRANTED = "noti_ever_granted";
    private static final String K_WD_KIT_VER = "webdav_kit_version";
    private static final String K_LAST_WD_FLUSH_MS = "last_webdav_flush_ms";
    private static final String K_WD_LAST_OVR_MS = "webdav_last_ovr_ms";
    private static final String K_OD_ERR_CODE = "onedrive_last_err_code";
    private static final String K_OD_ERR_MSG = "onedrive_last_err_msg";
    private static final String K_OD_ERR_MS = "onedrive_last_err_ms";
    private static final String K_OD_ERR_STREAK = "onedrive_err_streak";
    private static final String K_WD_ERR_CODE = "webdav_last_err_code";
    private static final String K_WD_ERR_MSG = "webdav_last_err_msg";
    private static final String K_WD_ERR_MS = "webdav_last_err_ms";
    private static final String K_WD_ERR_STREAK = "webdav_err_streak";
    private static final String K_LAST_ALERT_NOTI_MS = "last_health_alert_noti_ms";

    public static final String PKCE_PROVIDER_GOOGLE = "google";
    public static final String PKCE_PROVIDER_ONEDRIVE = "onedrive";

    public static final String THEME_SYSTEM = "system";
    public static final String THEME_DARK = "dark";
    public static final String THEME_LIGHT = "light";

    private static final int MAX_ERROR_MSG_CHARS = 240;
    private static final Pattern TAG_PATTERN = Pattern.compile("^[a-z0-9_-]{1,32}$");

    private static final Object KEY_LOCK = new Object();
    static final Object DRIVE_STATE_LOCK = new Object();
    private static final AtomicLong DRIVE_ACCOUNT_EPOCH = new AtomicLong(0L);
    private static volatile Boolean cachedIsFull;

    static long driveAccountEpoch() {
        return DRIVE_ACCOUNT_EPOCH.get();
    }

    private Config() {}

    public static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isFullVariant(Context c) {
        Boolean cached = cachedIsFull;
        if (cached != null) {
            return cached.booleanValue();
        }
        if (!BuildConfig.IS_FULL) {
            cachedIsFull = Boolean.FALSE;
            return false;
        }
        if (c == null) {
            return false;
        }
        boolean found = false;
        try {
            Context app = c.getApplicationContext();
            PackageInfo pi = getPackageInfoWithPermissions(app.getPackageManager(), app.getPackageName());
            String[] perms = pi == null ? null : pi.requestedPermissions;
            if (perms != null) {
                for (String p : perms) {
                    if (Manifest.permission.RECEIVE_SMS.equals(p)) {
                        found = true;
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
            found = false;
        }
        cachedIsFull = Boolean.valueOf(found);
        return found;
    }

    @SuppressWarnings("deprecation")
    private static PackageInfo getPackageInfoWithPermissions(PackageManager pm, String pkg)
            throws PackageManager.NameNotFoundException {
        if (Build.VERSION.SDK_INT >= 33) {
            return pm.getPackageInfo(pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS));
        }
        return pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
    }

    @SuppressWarnings("deprecation")
    private static String getAppVersionName(Context c) {
        try {
            Context app = c.getApplicationContext();
            PackageManager pm = app.getPackageManager();
            PackageInfo pi = Build.VERSION.SDK_INT >= 33
                    ? pm.getPackageInfo(app.getPackageName(), PackageManager.PackageInfoFlags.of(0))
                    : pm.getPackageInfo(app.getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.trim().isEmpty()) {
                return pi.versionName.trim();
            }
        } catch (Exception ignored) {
            return "unknown";
        }
        return "unknown";
    }

    public static boolean enabled(Context c) {
        SharedPreferences p = prefs(c);
        boolean en = p.getBoolean(K_ENABLED, true);
        if (!en) {
            long until = p.getLong(K_PAUSE_UNTIL_MS, 0L);
            if (until > 0L && System.currentTimeMillis() >= until) {
                p.edit().putBoolean(K_ENABLED, true).putLong(K_PAUSE_UNTIL_MS, 0L).commit();
                return true;
            }
        }
        return en;
    }

    public static void setEnabled(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_ENABLED, val).putLong(K_PAUSE_UNTIL_MS, 0L).commit();
        AlarmReceiver.scheduleSnoozeWakeup(c, 0L);
    }

    public static long pauseUntilMs(Context c) {
        return Math.max(0L, prefs(c).getLong(K_PAUSE_UNTIL_MS, 0L));
    }

    public static void setPausedWithOptionalSnooze(Context c, boolean paused, long resumeAtMs) {
        long safeUntil = (paused && resumeAtMs > 0L) ? resumeAtMs : 0L;
        prefs(c).edit()
                .putBoolean(K_ENABLED, !paused)
                .putLong(K_PAUSE_UNTIL_MS, safeUntil)
                .commit();
        AlarmReceiver.scheduleSnoozeWakeup(c, safeUntil);
    }

    public static boolean notiEverGranted(Context c) {
        return prefs(c).getBoolean(K_NOTI_EVER_GRANTED, false);
    }

    public static void setNotiEverGranted(Context c, boolean val) {
        if (prefs(c).getBoolean(K_NOTI_EVER_GRANTED, false) != val) {
            prefs(c).edit().putBoolean(K_NOTI_EVER_GRANTED, val).apply();
        }
    }

    public static boolean notiEnabled(Context c) {
        return prefs(c).getBoolean(K_NOTI_ENABLED, true);
    }

    public static void setNotiEnabled(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_NOTI_ENABLED, val).apply();
    }

    public static boolean smsEnabled(Context c) {
        return isFullVariant(c) && prefs(c).getBoolean(K_SMS_ENABLED, true);
    }

    public static boolean rawSmsEnabled(Context c) {
        return prefs(c).getBoolean(K_SMS_ENABLED, true);
    }

    public static void setSmsEnabled(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_SMS_ENABLED, val).apply();
    }

    public static boolean audioEnabled(Context c) {
        return prefs(c).getBoolean(K_AUDIO_ENABLED, false);
    }

    public static void setAudioEnabled(Context c, boolean val) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor ed = p.edit().putBoolean(K_AUDIO_ENABLED, val);
        if (val && p.getLong(K_AUDIO_SINCE_MS, 0L) <= 0L) {
            ed.putLong(K_AUDIO_SINCE_MS, System.currentTimeMillis());
        }
        ed.apply();
    }

    public static boolean encryptText(Context c) {
        return prefs(c).getBoolean(K_ENCRYPT_TEXT, true);
    }

    public static void setEncryptText(Context c, boolean val) {
        SharedPreferences.Editor ed = prefs(c).edit().putBoolean(K_ENCRYPT_TEXT, val);
        if (!val) {
            ed.putBoolean(K_MASK_SENSITIVE, true);
        }
        ed.apply();
    }

    public static boolean encryptAudio(Context c) {
        return prefs(c).getBoolean(K_ENCRYPT_AUDIO, true);
    }

    public static void setEncryptAudio(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_ENCRYPT_AUDIO, val).apply();
    }

    public static boolean maskSensitive(Context c) {
        return prefs(c).getBoolean(K_MASK_SENSITIVE, true) || !encryptText(c);
    }

    public static void setMaskSensitive(Context c, boolean val) {
        boolean effective = val || !encryptText(c);
        prefs(c).edit().putBoolean(K_MASK_SENSITIVE, effective).apply();
    }

    public static String getNaruKey(Context c) {
        return prefs(c).getString(K_NARU_KEY, "");
    }

    public static String ensureNaruKey(Context c) {
        synchronized (KEY_LOCK) {
            SharedPreferences p = prefs(c);
            String cur = p.getString(K_NARU_KEY, "");
            if (cur != null && Crypto.isValidKey(cur)) {
                return cur.trim();
            }
            String generated = Crypto.generateKey();
            p.edit().putString(K_NARU_KEY, generated).commit();
            return generated;
        }
    }

    public static List<String> getNaruKeyring(Context c) {
        String raw = prefs(c).getString(K_NARU_KEYRING, "");
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String active = getNaruKey(c);
        List<String> out = new ArrayList<String>();
        for (String part : raw.split(",")) {
            String t = part.trim();
            if (!t.isEmpty() && Crypto.isValidKey(t) && !t.equals(active) && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    public static String getNaruKeyringCsv(Context c) {
        List<String> ring = getNaruKeyring(c);
        if (ring.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ring.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(ring.get(i));
        }
        return sb.toString();
    }

    private static void saveKeyWithArchiveLocked(SharedPreferences p, String newKey) {
        String prev = p.getString(K_NARU_KEY, "");
        prev = prev == null ? "" : prev.trim();
        SharedPreferences.Editor ed = p.edit().putString(K_NARU_KEY, newKey);
        if (!prev.isEmpty() && Crypto.isValidKey(prev) && !prev.equals(newKey)) {
            List<String> ring = new ArrayList<String>();
            ring.add(prev);
            String rawRing = p.getString(K_NARU_KEYRING, "");
            if (rawRing != null && !rawRing.trim().isEmpty()) {
                for (String part : rawRing.split(",")) {
                    String t = part.trim();
                    if (!t.isEmpty() && Crypto.isValidKey(t) && !t.equals(newKey) && !ring.contains(t)) {
                        ring.add(t);
                    }
                    if (ring.size() >= MAX_KEYRING_HISTORY) {
                        break;
                    }
                }
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < ring.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(ring.get(i));
            }
            ed.putString(K_NARU_KEYRING, sb.toString());
        } else {
            String rawRing = p.getString(K_NARU_KEYRING, "");
            if (rawRing != null && rawRing.contains(newKey)) {
                List<String> ring = new ArrayList<String>();
                for (String part : rawRing.split(",")) {
                    String t = part.trim();
                    if (!t.isEmpty() && Crypto.isValidKey(t) && !t.equals(newKey) && !ring.contains(t)) {
                        ring.add(t);
                    }
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ring.size(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(ring.get(i));
                }
                ed.putString(K_NARU_KEYRING, sb.toString());
            }
        }
        if (!prev.equals(newKey)) {
            ed.putString(K_OVERRIDES_MODIFIED_TIME, "")
                    .putLong(K_LAST_OVERRIDES_CHECK_MS, 0L)
                    .putLong(K_OD_LAST_OVR_MS, 0L)
                    .putLong(K_WD_LAST_OVR_MS, 0L)
                    .putInt(K_DRIVE_KIT_VER, 0)
                    .putInt(K_OD_KIT_VER, 0)
                    .putInt(K_WD_KIT_VER, 0);
        }
        ed.commit();
    }

    public static int purgeNaruKeyring(Context c) {
        synchronized (KEY_LOCK) {
            int count = getNaruKeyring(c).size();
            prefs(c).edit().remove(K_NARU_KEYRING).commit();
            return count;
        }
    }

    public static String regenerateNaruKey(Context c) {
        synchronized (KEY_LOCK) {
            String generated = Crypto.generateKey();
            saveKeyWithArchiveLocked(prefs(c), generated);
            return generated;
        }
    }

    public static void setNaruKey(Context c, String rawKey) {
        Crypto.KeySet parsed = Crypto.parseKey(rawKey);
        synchronized (KEY_LOCK) {
            saveKeyWithArchiveLocked(prefs(c), parsed.encoded());
        }
    }

    public static Crypto.KeySet getKeySet(Context c) {
        return Crypto.parseKey(ensureNaruKey(c));
    }

    public static List<Crypto.KeySet> getAllKeySets(Context c) {
        List<Crypto.KeySet> out = new ArrayList<Crypto.KeySet>();
        out.add(getKeySet(c));
        for (String oldKey : getNaruKeyring(c)) {
            try {
                out.add(Crypto.parseKey(oldKey));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static String customClientId(Context c) {
        String s = prefs(c).getString(K_CUSTOM_CLIENT_ID, "");
        return s == null ? "" : s.trim();
    }

    public static void setCustomClientId(Context c, String clientId) {
        String val = clientId == null ? "" : clientId.trim();
        SharedPreferences.Editor ed = prefs(c).edit().putString(K_CUSTOM_CLIENT_ID, val);
        if (val.isEmpty() && hasBuiltInClientId()) {
            ed.remove(K_OAUTH_REDIRECT_MODE);
        }
        ed.apply();
    }

    public static String customClientSecret(Context c) {
        String s = prefs(c).getString(K_CUSTOM_CLIENT_SECRET, "");
        return s == null ? "" : s.trim();
    }

    public static String effectiveClientSecret(Context c) {
        if (customClientId(c).isEmpty()) {
            return "";
        }
        return customClientSecret(c);
    }

    public static void setCustomClientSecret(Context c, String clientSecret) {
        String val = clientSecret == null ? "" : clientSecret.trim();
        prefs(c).edit().putString(K_CUSTOM_CLIENT_SECRET, val).apply();
    }

    public static boolean hasBuiltInClientId() {
        String s = BuildConfig.DEFAULT_OAUTH_CLIENT_ID;
        return s != null && !s.trim().isEmpty();
    }

    public static String oauthRedirectMode(Context c) {
        SharedPreferences p = prefs(c);
        if (p.contains(K_OAUTH_REDIRECT_MODE)) {
            return normalizeRedirectMode(p.getString(K_OAUTH_REDIRECT_MODE, OAuthPkce.REDIRECT_MODE_LOOPBACK));
        }
        String effCid = effectiveClientId(c);
        if (SettingsTab.isReverseRedirectSupported(c, effCid)) {
            return OAuthPkce.REDIRECT_MODE_REVERSE;
        }
        if (!effCid.isEmpty() && customClientSecret(c).isEmpty()) {
            return OAuthPkce.REDIRECT_MODE_CUSTOM;
        }
        return OAuthPkce.REDIRECT_MODE_LOOPBACK;
    }

    public static void setOauthRedirectMode(Context c, String mode) {
        prefs(c).edit().putString(K_OAUTH_REDIRECT_MODE, normalizeRedirectMode(mode)).apply();
    }

    private static String normalizeRedirectMode(String mode) {
        if (OAuthPkce.REDIRECT_MODE_CUSTOM.equals(mode)) {
            return OAuthPkce.REDIRECT_MODE_CUSTOM;
        }
        if (OAuthPkce.REDIRECT_MODE_REVERSE.equals(mode)) {
            return OAuthPkce.REDIRECT_MODE_REVERSE;
        }
        return OAuthPkce.REDIRECT_MODE_LOOPBACK;
    }

    public static String effectiveClientId(Context c) {
        String custom = customClientId(c);
        if (!custom.isEmpty()) {
            return custom;
        }
        return BuildConfig.DEFAULT_OAUTH_CLIENT_ID == null ? "" : BuildConfig.DEFAULT_OAUTH_CLIENT_ID.trim();
    }

    public static void savePkcePending(
            Context c,
            String verifier,
            String state,
            String clientId,
            String redirectUri) {
        String effectiveRedirect = (redirectUri == null || redirectUri.trim().isEmpty())
                ? OAuthPkce.REDIRECT_URI : redirectUri.trim();
        prefs(c).edit()
                .putString(K_PKCE_VERIFIER, verifier == null ? "" : verifier)
                .putString(K_PKCE_STATE, state == null ? "" : state)
                .putString(K_PKCE_CLIENT_ID, clientId == null ? "" : clientId)
                .putString(K_PKCE_REDIRECT_URI, effectiveRedirect)
                .putLong(K_PKCE_STARTED_MS, System.currentTimeMillis())
                .commit();
    }

    public static boolean hasActivePkceSession(Context c) {
        SharedPreferences p = prefs(c);
        String state = p.getString(K_PKCE_STATE, "");
        String verifier = p.getString(K_PKCE_VERIFIER, "");
        long started = p.getLong(K_PKCE_STARTED_MS, 0L);
        if (state == null || state.isEmpty() || verifier == null || verifier.isEmpty()) {
            return false;
        }
        if (started <= 0L) {
            return false;
        }
        return (System.currentTimeMillis() - started) <= PKCE_TTL_MS;
    }

    public static String pkceVerifier(Context c) {
        return prefs(c).getString(K_PKCE_VERIFIER, "");
    }

    public static String pkceState(Context c) {
        return prefs(c).getString(K_PKCE_STATE, "");
    }

    public static String pkceClientId(Context c) {
        return prefs(c).getString(K_PKCE_CLIENT_ID, "");
    }

    public static String pkceRedirectUri(Context c) {
        String s = prefs(c).getString(K_PKCE_REDIRECT_URI, "");
        return s == null ? "" : s.trim();
    }

    public static void clearPkcePending(Context c) {
        prefs(c).edit()
                .remove(K_PKCE_VERIFIER)
                .remove(K_PKCE_STATE)
                .remove(K_PKCE_CLIENT_ID)
                .remove(K_PKCE_REDIRECT_URI)
                .remove(K_PKCE_STARTED_MS)
                .commit();
    }

    public static void clearPkcePendingIfState(Context c, String expectedState) {
        if (expectedState == null || expectedState.isEmpty()) {
            return;
        }
        if (expectedState.equals(pkceState(c))) {
            clearPkcePending(c);
        }
    }

    public static String driveRefreshToken(Context c) {
        return prefs(c).getString(K_DRIVE_REFRESH, "");
    }

    public static String driveEmail(Context c) {
        return prefs(c).getString(K_DRIVE_EMAIL, "");
    }

    public static String driveRootFolderId(Context c) {
        return prefs(c).getString(K_DRIVE_ROOT_ID, "");
    }

    public static void setDriveRootFolderId(Context c, String id) {
        prefs(c).edit().putString(K_DRIVE_ROOT_ID, id == null ? "" : id).commit();
    }

    public static boolean drivePaused(Context c) {
        return prefs(c).getBoolean(K_DRIVE_PAUSED, false);
    }

    public static void setDrivePaused(Context c, boolean paused) {
        prefs(c).edit().putBoolean(K_DRIVE_PAUSED, paused).commit();
    }

    public static boolean isDriveConnected(Context c) {
        String rt = driveRefreshToken(c);
        String cid = effectiveClientId(c);
        return rt != null && !rt.trim().isEmpty() && cid != null && !cid.trim().isEmpty();
    }

    public static boolean driveActive(Context c) {
        return enabled(c) && !drivePaused(c) && isDriveConnected(c);
    }

    public static void saveDriveConnection(Context c, String refreshToken, String email) {
        String newRt = refreshToken == null ? "" : refreshToken.trim();
        String newEmail = email == null ? "" : email.trim();
        String oldRt = driveRefreshToken(c);
        String oldEmail = driveEmail(c);
        boolean emailChanged = !oldEmail.isEmpty() && !newEmail.isEmpty()
                && !oldEmail.equalsIgnoreCase(newEmail);
        boolean emailLostOnNewToken = !oldEmail.isEmpty() && newEmail.isEmpty()
                && !oldRt.isEmpty() && !oldRt.equals(newRt);
        boolean tokenChanged = !oldRt.isEmpty() && !newRt.isEmpty() && !oldRt.equals(newRt);
        boolean switchedAccount = emailChanged || emailLostOnNewToken
                || (oldEmail.isEmpty() && tokenChanged);

        if (switchedAccount) {
            synchronized (DRIVE_STATE_LOCK) {
                DRIVE_ACCOUNT_EPOCH.incrementAndGet();
                SharedPreferences.Editor ed = prefs(c).edit()
                        .putString(K_DRIVE_REFRESH, newRt)
                        .putString(K_DRIVE_EMAIL, newEmail)
                        .remove(K_DRIVE_ROOT_ID)
                        .putInt(K_DRIVE_KIT_VER, 0)
                        .putBoolean(K_DRIVE_PAUSED, false);
                resetSyncHealthFields(ed);
                ed.commit();
                try {
                    OutboxStore.get(c).clearDriveAccountState();
                } catch (Exception ignored) {
                    // Best-effort local state reset.
                }
                SinkDispatcher.resetDriveCaches();
            }
            OAuthCoordinator.revokeTokenAsync(oldRt);
            return;
        }
        prefs(c).edit()
                .putString(K_DRIVE_REFRESH, newRt)
                .putString(K_DRIVE_EMAIL, newEmail)
                .putBoolean(K_DRIVE_PAUSED, false)
                .commit();
    }

    public static void disconnectDrive(Context c) {
        String oldToken;
        synchronized (DRIVE_STATE_LOCK) {
            DRIVE_ACCOUNT_EPOCH.incrementAndGet();
            oldToken = driveRefreshToken(c);
            SharedPreferences.Editor ed = prefs(c).edit()
                    .remove(K_DRIVE_REFRESH)
                    .remove(K_DRIVE_EMAIL)
                    .remove(K_DRIVE_ROOT_ID)
                    .putInt(K_DRIVE_KIT_VER, 0)
                    .putBoolean(K_DRIVE_PAUSED, false);
            resetSyncHealthFields(ed);
            ed.commit();
            try {
                OutboxStore.get(c).clearDriveAccountState();
            } catch (Exception ignored) {
                // Best-effort local state reset.
            }
            SinkDispatcher.resetDriveCaches();
        }
        OAuthCoordinator.revokeTokenAsync(oldToken);
    }

    private static void resetSyncHealthFields(SharedPreferences.Editor ed) {
        ed.remove(K_LAST_DRIVE_OK_MS)
                .putString(K_LAST_DRIVE_ERROR_CODE, ERR_NONE)
                .putString(K_LAST_DRIVE_ERROR_MSG, "")
                .putLong(K_LAST_DRIVE_ERROR_MS, 0L)
                .putInt(K_DRIVE_ERROR_STREAK, 0)
                .putString(K_OVERRIDES_STATUS, OVR_UNAVAILABLE)
                .putLong(K_OVERRIDES_REV, 0L)
                .remove(K_OVERRIDES_FILE_ID)
                .putLong(K_LAST_OVERRIDES_CHECK_MS, 0L)
                .remove(K_OVERRIDES_MODIFIED_TIME);
    }

    public static int driveKitVersion(Context c) {
        return prefs(c).getInt(K_DRIVE_KIT_VER, 0);
    }

    public static void setDriveKitVersion(Context c, int version) {
        prefs(c).edit().putInt(K_DRIVE_KIT_VER, version).commit();
    }

    public static long lastDriveFlushMs(Context c) {
        return prefs(c).getLong(K_LAST_DRIVE_FLUSH_MS, 0L);
    }

    public static void setLastDriveFlushMs(Context c, long tsMs) {
        prefs(c).edit().putLong(K_LAST_DRIVE_FLUSH_MS, tsMs).apply();
    }

    public static long lastDriveOkMs(Context c) {
        return prefs(c).getLong(K_LAST_DRIVE_OK_MS, 0L);
    }

    public static void setLastDriveOkMs(Context c, long tsMs) {
        prefs(c).edit().putLong(K_LAST_DRIVE_OK_MS, Math.max(0L, tsMs)).apply();
    }

    public static String lastDriveErrorCode(Context c) {
        return normalizeDriveErrorCode(prefs(c).getString(K_LAST_DRIVE_ERROR_CODE, ERR_NONE));
    }

    public static void setLastDriveErrorCode(Context c, String code) {
        prefs(c).edit().putString(K_LAST_DRIVE_ERROR_CODE, normalizeDriveErrorCode(code)).apply();
    }

    public static String lastDriveErrorMsg(Context c) {
        String s = prefs(c).getString(K_LAST_DRIVE_ERROR_MSG, "");
        return s == null ? "" : s;
    }

    public static void setLastDriveErrorMsg(Context c, String msg) {
        prefs(c).edit().putString(K_LAST_DRIVE_ERROR_MSG, sanitizeErrorMsg(msg)).apply();
    }

    public static long lastDriveErrorMs(Context c) {
        return prefs(c).getLong(K_LAST_DRIVE_ERROR_MS, 0L);
    }

    public static void setLastDriveErrorMs(Context c, long tsMs) {
        prefs(c).edit().putLong(K_LAST_DRIVE_ERROR_MS, Math.max(0L, tsMs)).apply();
    }

    public static int driveErrorStreak(Context c) {
        return Math.max(0, prefs(c).getInt(K_DRIVE_ERROR_STREAK, 0));
    }

    public static void setDriveErrorStreak(Context c, int streak) {
        prefs(c).edit().putInt(K_DRIVE_ERROR_STREAK, Math.max(0, streak)).apply();
    }

    public static String overridesStatus(Context c) {
        return normalizeOverridesStatus(prefs(c).getString(K_OVERRIDES_STATUS, OVR_UNAVAILABLE));
    }

    public static void setOverridesStatus(Context c, String status) {
        prefs(c).edit().putString(K_OVERRIDES_STATUS, normalizeOverridesStatus(status)).apply();
    }

    public static long overridesRev(Context c) {
        return Math.max(0L, prefs(c).getLong(K_OVERRIDES_REV, 0L));
    }

    public static void setOverridesRev(Context c, long rev) {
        prefs(c).edit().putLong(K_OVERRIDES_REV, Math.max(0L, rev)).apply();
    }

    public static String overridesFileId(Context c) {
        String s = prefs(c).getString(K_OVERRIDES_FILE_ID, "");
        return s == null ? "" : s.trim();
    }

    public static void setOverridesFileId(Context c, String fileId) {
        prefs(c).edit().putString(K_OVERRIDES_FILE_ID, fileId == null ? "" : fileId.trim()).commit();
    }

    public static long lastOverridesCheckMs(Context c) {
        return Math.max(0L, prefs(c).getLong(K_LAST_OVERRIDES_CHECK_MS, 0L));
    }

    public static void setLastOverridesCheckMs(Context c, long tsMs) {
        prefs(c).edit().putLong(K_LAST_OVERRIDES_CHECK_MS, Math.max(0L, tsMs)).apply();
    }

    public static String overridesModifiedTime(Context c) {
        String s = prefs(c).getString(K_OVERRIDES_MODIFIED_TIME, "");
        return s == null ? "" : s.trim();
    }

    public static void setOverridesModifiedTime(Context c, String modifiedTime) {
        prefs(c).edit()
                .putString(K_OVERRIDES_MODIFIED_TIME, modifiedTime == null ? "" : modifiedTime.trim())
                .apply();
    }

    public static void recordDriveSuccess(Context c, long tsMs) {
        prefs(c).edit()
                .putLong(K_LAST_DRIVE_OK_MS, Math.max(0L, tsMs))
                .putString(K_LAST_DRIVE_ERROR_CODE, ERR_NONE)
                .putString(K_LAST_DRIVE_ERROR_MSG, "")
                .putInt(K_DRIVE_ERROR_STREAK, 0)
                .apply();
    }

    public static void recordDriveError(Context c, String code, String msg, long tsMs) {
        SharedPreferences p = prefs(c);
        int nextStreak = Math.max(0, p.getInt(K_DRIVE_ERROR_STREAK, 0)) + 1;
        p.edit()
                .putString(K_LAST_DRIVE_ERROR_CODE, normalizeDriveErrorCode(code))
                .putString(K_LAST_DRIVE_ERROR_MSG, sanitizeErrorMsg(msg))
                .putLong(K_LAST_DRIVE_ERROR_MS, Math.max(0L, tsMs))
                .putInt(K_DRIVE_ERROR_STREAK, nextStreak)
                .apply();
    }

    public static void recordOneDriveSuccess(Context c, long tsMs) {
        prefs(c).edit()
                .putLong(K_LAST_OD_FLUSH_MS, Math.max(0L, tsMs))
                .putString(K_OD_ERR_CODE, ERR_NONE)
                .putString(K_OD_ERR_MSG, "")
                .putInt(K_OD_ERR_STREAK, 0)
                .apply();
    }

    public static void recordOneDriveError(Context c, String code, String msg, long tsMs) {
        SharedPreferences p = prefs(c);
        p.edit()
                .putString(K_OD_ERR_CODE, normalizeDriveErrorCode(code))
                .putString(K_OD_ERR_MSG, sanitizeErrorMsg(msg))
                .putLong(K_OD_ERR_MS, Math.max(0L, tsMs))
                .putInt(K_OD_ERR_STREAK, Math.max(0, p.getInt(K_OD_ERR_STREAK, 0)) + 1)
                .apply();
    }

    public static String onedriveErrorCode(Context c) {
        return prefs(c).getString(K_OD_ERR_CODE, ERR_NONE);
    }

    public static int onedriveErrorStreak(Context c) {
        return Math.max(0, prefs(c).getInt(K_OD_ERR_STREAK, 0));
    }

    public static void recordWebdavSuccess(Context c, long tsMs) {
        prefs(c).edit()
                .putLong(K_LAST_WD_FLUSH_MS, Math.max(0L, tsMs))
                .putString(K_WD_ERR_CODE, ERR_NONE)
                .putString(K_WD_ERR_MSG, "")
                .putInt(K_WD_ERR_STREAK, 0)
                .apply();
    }

    public static void recordWebdavError(Context c, String code, String msg, long tsMs) {
        SharedPreferences p = prefs(c);
        p.edit()
                .putString(K_WD_ERR_CODE, normalizeDriveErrorCode(code))
                .putString(K_WD_ERR_MSG, sanitizeErrorMsg(msg))
                .putLong(K_WD_ERR_MS, Math.max(0L, tsMs))
                .putInt(K_WD_ERR_STREAK, Math.max(0, p.getInt(K_WD_ERR_STREAK, 0)) + 1)
                .apply();
    }

    public static String webdavErrorCode(Context c) {
        return prefs(c).getString(K_WD_ERR_CODE, ERR_NONE);
    }

    public static int webdavErrorStreak(Context c) {
        return Math.max(0, prefs(c).getInt(K_WD_ERR_STREAK, 0));
    }

    public static long lastHealthAlertNotiMs(Context c) {
        return prefs(c).getLong(K_LAST_ALERT_NOTI_MS, 0L);
    }

    public static void setLastHealthAlertNotiMs(Context c, long tsMs) {
        prefs(c).edit().putLong(K_LAST_ALERT_NOTI_MS, Math.max(0L, tsMs)).apply();
    }

    private static String normalizeDriveErrorCode(String code) {
        if (ERR_AUTH_401.equals(code)
                || ERR_SCOPE_403_404.equals(code)
                || ERR_RATE_429.equals(code)
                || ERR_NET_IO.equals(code)
                || ERR_CACHE_IO.equals(code)
                || ERR_SERVER_5XX.equals(code)) {
            return code;
        }
        return ERR_NONE;
    }

    private static String normalizeOverridesStatus(String status) {
        if (OVR_OK.equals(status)
                || OVR_NOT_MODIFIED.equals(status)
                || OVR_KEY_MISMATCH.equals(status)
                || OVR_SCHEMA_REJECTED.equals(status)) {
            return status;
        }
        return OVR_UNAVAILABLE;
    }

    private static String sanitizeErrorMsg(String msg) {
        if (msg == null) {
            return "";
        }
        String flat = msg.replace('\r', ' ').replace('\n', ' ').trim();
        return EventRules.clip(flat, MAX_ERROR_MSG_CHARS);
    }

    public static String safTreeUri(Context c) {
        return prefs(c).getString(K_SAF_TREE_URI, "");
    }

    public static String safTreeLabel(Context c) {
        return prefs(c).getString(K_SAF_TREE_LABEL, "");
    }

    public static long audioSinceMs(Context c) {
        return prefs(c).getLong(K_AUDIO_SINCE_MS, 0L);
    }

    public static void setSafTree(Context c, Uri newUri, String label) {
        SharedPreferences p = prefs(c);
        String oldUriStr = p.getString(K_SAF_TREE_URI, "");
        String newUriStr = newUri == null ? "" : newUri.toString();
        if (oldUriStr != null && !oldUriStr.isEmpty() && !oldUriStr.equals(newUriStr)) {
            try {
                c.getApplicationContext().getContentResolver().releasePersistableUriPermission(
                        Uri.parse(oldUriStr), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
                // Best-effort release if permission was already revoked or unavailable.
            }
        }
        long existingSince = p.getLong(K_AUDIO_SINCE_MS, 0L);
        boolean sameUri = !newUriStr.isEmpty() && newUriStr.equals(oldUriStr);
        long nextSince = (sameUri && existingSince > 0L) ? existingSince : System.currentTimeMillis();
        p.edit()
                .putString(K_SAF_TREE_URI, newUriStr)
                .putString(K_SAF_TREE_LABEL, label == null ? "" : label)
                .putLong(K_AUDIO_SINCE_MS, nextSince)
                .commit();
        try {
            OutboxStore.get(c).resetFailedAudioUploads();
        } catch (Exception ignored) {
            // Best-effort retry reset.
        }
    }

    public static Set<String> excludedApps(Context c) {
        String raw = prefs(c).getString(K_EXCLUDED_APPS, null);
        if (raw == null) {
            return new LinkedHashSet<String>(EventRules.DEFAULT_EXCLUDED_PACKAGES);
        }
        Set<String> parsed = parseStringSet(raw);
        parsed.add(c.getApplicationContext().getPackageName());
        return Collections.unmodifiableSet(parsed);
    }

    public static void setExcludedApps(Context c, Set<String> pkgs) {
        Set<String> copy = new LinkedHashSet<String>();
        if (pkgs != null) {
            for (String p : pkgs) {
                if (p != null && !p.trim().isEmpty()) {
                    copy.add(p.trim());
                }
            }
        }
        copy.add(c.getApplicationContext().getPackageName());
        prefs(c).edit().putString(K_EXCLUDED_APPS, MiniJson.stringify(copy)).apply();
    }

    public static boolean webhookEnabled(Context c) {
        return prefs(c).getBoolean(K_WEBHOOK_ENABLED, false);
    }

    public static void setWebhookEnabled(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_WEBHOOK_ENABLED, val).commit();
    }

    public static boolean webhookActive(Context c) {
        String url = webhookUrl(c);
        return enabled(c) && webhookEnabled(c) && !url.isEmpty();
    }

    public static WebhookClient.WebhookPreset webhookPreset(Context c) {
        return WebhookClient.WebhookPreset.fromString(prefs(c).getString(K_WEBHOOK_PRESET, "STANDARD"));
    }

    public static void setWebhookPreset(Context c, WebhookClient.WebhookPreset preset) {
        WebhookClient.WebhookPreset p = preset == null ? WebhookClient.WebhookPreset.STANDARD : preset;
        prefs(c).edit().putString(K_WEBHOOK_PRESET, p.name()).apply();
    }

    public static String webhookUrl(Context c) {
        String s = prefs(c).getString(K_WEBHOOK_URL, "");
        return s == null ? "" : s.trim();
    }

    public static void setWebhookUrl(Context c, String url) {
        prefs(c).edit().putString(K_WEBHOOK_URL, url == null ? "" : url.trim()).apply();
    }

    public static long webhookBatchMs(Context c) {
        long raw = prefs(c).getLong(K_WEBHOOK_BATCH_MS, EventRules.WEBHOOK_DIGEST_DEFAULT_MS);
        return EventRules.clampWebhookBatchMs(raw);
    }

    public static Set<String> webhookAppFilters(Context c) {
        return Collections.unmodifiableSet(parseStringSet(prefs(c).getString(K_WEBHOOK_APP_FILTERS, "[]")));
    }

    public static void setWebhookAppFilters(Context c, Set<String> pkgs) {
        prefs(c).edit().putString(K_WEBHOOK_APP_FILTERS, MiniJson.stringify(cleanSet(pkgs))).apply();
    }

    public static Set<String> webhookTagFilters(Context c) {
        return Collections.unmodifiableSet(parseStringSet(prefs(c).getString(K_WEBHOOK_TAG_FILTERS, "[]")));
    }

    public static void setWebhookTagFilters(Context c, Set<String> tags) {
        prefs(c).edit().putString(K_WEBHOOK_TAG_FILTERS, MiniJson.stringify(cleanSet(tags))).apply();
    }

    public static String themeMode(Context c) {
        String v = prefs(c).getString(K_THEME_MODE, THEME_SYSTEM);
        if (THEME_DARK.equals(v) || THEME_LIGHT.equals(v)) {
            return v;
        }
        return THEME_SYSTEM;
    }

    public static void setThemeMode(Context c, String mode) {
        String safe = (THEME_DARK.equals(mode) || THEME_LIGHT.equals(mode)) ? mode : THEME_SYSTEM;
        prefs(c).edit().putString(K_THEME_MODE, safe).apply();
    }

    public static String pkceProvider(Context c) {
        String p = prefs(c).getString(K_PKCE_PROVIDER, PKCE_PROVIDER_GOOGLE);
        return PKCE_PROVIDER_ONEDRIVE.equals(p) ? PKCE_PROVIDER_ONEDRIVE : PKCE_PROVIDER_GOOGLE;
    }

    public static void setPkceProvider(Context c, String provider) {
        String safe = PKCE_PROVIDER_ONEDRIVE.equals(provider) ? PKCE_PROVIDER_ONEDRIVE : PKCE_PROVIDER_GOOGLE;
        prefs(c).edit().putString(K_PKCE_PROVIDER, safe).commit();
    }

    public static boolean hasBuiltInOneDriveClientId() {
        return BuildConfig.DEFAULT_ONEDRIVE_CLIENT_ID != null
                && !BuildConfig.DEFAULT_ONEDRIVE_CLIENT_ID.trim().isEmpty();
    }

    public static String onedriveCustomClientId(Context c) {
        String s = prefs(c).getString(K_OD_CUSTOM_CID, "");
        return s == null ? "" : s.trim();
    }

    public static void setOnedriveCustomClientId(Context c, String id) {
        prefs(c).edit().putString(K_OD_CUSTOM_CID, id == null ? "" : id.trim()).commit();
    }

    public static String effectiveOneDriveClientId(Context c) {
        String custom = onedriveCustomClientId(c);
        if (!custom.isEmpty()) {
            return custom;
        }
        return BuildConfig.DEFAULT_ONEDRIVE_CLIENT_ID == null ? "" : BuildConfig.DEFAULT_ONEDRIVE_CLIENT_ID.trim();
    }

    public static String onedriveRefreshToken(Context c) {
        String s = prefs(c).getString(K_OD_REFRESH, "");
        return s == null ? "" : s.trim();
    }

    public static String onedriveEmail(Context c) {
        String s = prefs(c).getString(K_OD_EMAIL, "");
        return s == null ? "" : s.trim();
    }

    public static boolean isOneDriveConnected(Context c) {
        return !onedriveRefreshToken(c).isEmpty();
    }

    public static boolean onedrivePaused(Context c) {
        return prefs(c).getBoolean(K_OD_PAUSED, false);
    }

    public static void setOnedrivePaused(Context c, boolean paused) {
        prefs(c).edit().putBoolean(K_OD_PAUSED, paused).commit();
    }

    public static boolean onedriveActive(Context c) {
        return enabled(c) && isOneDriveConnected(c) && !onedrivePaused(c);
    }

    public static void saveOneDriveConnection(Context c, String refreshToken, String email) {
        prefs(c).edit()
                .putString(K_OD_REFRESH, refreshToken == null ? "" : refreshToken.trim())
                .putString(K_OD_EMAIL, email == null ? "" : email.trim())
                .putBoolean(K_OD_PAUSED, false)
                .putInt(K_OD_KIT_VER, 0)
                .commit();
    }

    public static void updateOneDriveRefreshToken(Context c, String refreshToken) {
        if (refreshToken != null && !refreshToken.trim().isEmpty()) {
            prefs(c).edit().putString(K_OD_REFRESH, refreshToken.trim()).commit();
        }
    }

    public static void disconnectOneDrive(Context c) {
        prefs(c).edit()
                .remove(K_OD_REFRESH)
                .remove(K_OD_EMAIL)
                .putBoolean(K_OD_PAUSED, false)
                .putInt(K_OD_KIT_VER, 0)
                .putLong(K_OD_LAST_OVR_MS, 0L)
                .commit();
        CloudKitHelper.clearSinkCache(c, OutboxStore.SINK_ONEDRIVE);
    }

    public static int onedriveKitVersion(Context c) {
        return prefs(c).getInt(K_OD_KIT_VER, 0);
    }

    public static void setOnedriveKitVersion(Context c, int ver) {
        prefs(c).edit().putInt(K_OD_KIT_VER, ver).apply();
    }

    public static long lastOneDriveFlushMs(Context c) {
        return prefs(c).getLong(K_LAST_OD_FLUSH_MS, 0L);
    }

    public static void setLastOneDriveFlushMs(Context c, long ms) {
        prefs(c).edit().putLong(K_LAST_OD_FLUSH_MS, ms).apply();
    }

    public static long onedriveLastOverridesCheckMs(Context c) {
        return prefs(c).getLong(K_OD_LAST_OVR_MS, 0L);
    }

    public static void setOnedriveLastOverridesCheckMs(Context c, long ms) {
        prefs(c).edit().putLong(K_OD_LAST_OVR_MS, ms).apply();
    }

    public static boolean webdavEnabled(Context c) {
        return prefs(c).getBoolean(K_WD_ENABLED, false);
    }

    public static void setWebdavEnabled(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_WD_ENABLED, val).commit();
    }

    public static String webdavUrl(Context c) {
        String s = prefs(c).getString(K_WD_URL, "");
        return s == null ? "" : s.trim();
    }

    public static String webdavUser(Context c) {
        String s = prefs(c).getString(K_WD_USER, "");
        return s == null ? "" : s.trim();
    }

    public static String webdavSecret(Context c) {
        String s = prefs(c).getString(K_WD_SECRET, "");
        return s == null ? "" : s;
    }

    public static void saveWebdavConfig(Context c, String url, String user, String secret) {
        String cleanUrl = WebDavClient.validateBaseUrl(url);
        prefs(c).edit()
                .putString(K_WD_URL, cleanUrl)
                .putString(K_WD_USER, user == null ? "" : user.trim())
                .putString(K_WD_SECRET, secret == null ? "" : secret)
                .putInt(K_WD_KIT_VER, 0)
                .commit();
    }

    public static void clearWebdav(Context c) {
        prefs(c).edit()
                .putBoolean(K_WD_ENABLED, false)
                .remove(K_WD_URL)
                .remove(K_WD_USER)
                .remove(K_WD_SECRET)
                .putInt(K_WD_KIT_VER, 0)
                .putLong(K_WD_LAST_OVR_MS, 0L)
                .commit();
        CloudKitHelper.clearSinkCache(c, OutboxStore.SINK_WEBDAV);
    }

    public static boolean webdavActive(Context c) {
        return enabled(c) && webdavEnabled(c) && !webdavUrl(c).isEmpty();
    }

    public static int webdavKitVersion(Context c) {
        return prefs(c).getInt(K_WD_KIT_VER, 0);
    }

    public static void setWebdavKitVersion(Context c, int ver) {
        prefs(c).edit().putInt(K_WD_KIT_VER, ver).apply();
    }

    public static long lastWebdavFlushMs(Context c) {
        return prefs(c).getLong(K_LAST_WD_FLUSH_MS, 0L);
    }

    public static void setLastWebdavFlushMs(Context c, long ms) {
        prefs(c).edit().putLong(K_LAST_WD_FLUSH_MS, ms).apply();
    }

    public static long webdavLastOverridesCheckMs(Context c) {
        return prefs(c).getLong(K_WD_LAST_OVR_MS, 0L);
    }

    public static void setWebdavLastOverridesCheckMs(Context c, long ms) {
        prefs(c).edit().putLong(K_WD_LAST_OVR_MS, ms).apply();
    }

    public static boolean anyCloudConnected(Context c) {
        return isDriveConnected(c) || isOneDriveConnected(c) || webdavActive(c);
    }

    public static boolean anyCloudConfigured(Context c) {
        return isDriveConnected(c)
                || isOneDriveConnected(c)
                || (webdavEnabled(c) && !webdavUrl(c).isEmpty());
    }

    public static boolean onboardingCompleted(Context c) {
        return prefs(c).getBoolean(K_ONBOARDING_COMPLETED, false);
    }

    public static void setOnboardingCompleted(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_ONBOARDING_COMPLETED, val).commit();
    }

    public static boolean onboardingDismissed(Context c) {
        return prefs(c).getBoolean(K_ONBOARDING_DISMISSED, false);
    }

    public static void setOnboardingDismissed(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_ONBOARDING_DISMISSED, val).commit();
    }

    public static boolean aiPairingConfirmed(Context c) {
        return prefs(c).getBoolean(K_AI_PAIRING_CONFIRMED, false);
    }

    public static void setAiPairingConfirmed(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_AI_PAIRING_CONFIRMED, val).commit();
    }

    public static String webdavPreset(Context c) {
        return WebDavPresets.normalizePreset(prefs(c).getString(K_WD_PRESET, WebDavPresets.PRESET_CUSTOM));
    }

    public static void setWebdavPreset(Context c, String preset) {
        prefs(c).edit().putString(K_WD_PRESET, WebDavPresets.normalizePreset(preset)).commit();
    }

    public static String buildHealthJson(Context c, OutboxStore db) {
        OutboxStore store = db != null ? db : OutboxStore.get(c);
        String kfp = "";
        try {
            kfp = PhoneOverridesCodec.keyFingerprint(getKeySet(c));
        } catch (Exception ignored) {
            kfp = "";
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("app_version", getAppVersionName(c));
        m.put("kit_version", Integer.valueOf(GoogleDriveSink.KIT_VERSION));
        m.put("db_version", Integer.valueOf(OutboxStore.DB_VERSION));
        m.put("kfp", kfp);
        m.put("keyring_count", Integer.valueOf(getNaruKeyring(c).size()));
        m.put("drivePending", Integer.valueOf(store.pendingEventsCount(OutboxStore.SINK_GDRIVE)));
        m.put("audioPending", Integer.valueOf(store.pendingAudioCount()));
        m.put("audioFailed", Integer.valueOf(store.failedAudioCount()));
        m.put("unclassified", Integer.valueOf(store.unclassifiedCount()));
        m.put("lastDriveOkMs", Long.valueOf(lastDriveOkMs(c)));
        m.put("lastDriveErrorCode", lastDriveErrorCode(c));
        m.put("lastDriveErrorMsg", lastDriveErrorMsg(c));
        m.put("lastDriveErrorMs", Long.valueOf(lastDriveErrorMs(c)));
        m.put("driveErrorStreak", Integer.valueOf(driveErrorStreak(c)));
        m.put("onedrivePending", Integer.valueOf(store.pendingEventsCount(OutboxStore.SINK_ONEDRIVE)));
        m.put("onedriveErrorCode", onedriveErrorCode(c));
        m.put("onedriveErrorStreak", Integer.valueOf(onedriveErrorStreak(c)));
        m.put("lastOneDriveOkMs", Long.valueOf(lastOneDriveFlushMs(c)));
        m.put("webdavPending", Integer.valueOf(store.pendingEventsCount(OutboxStore.SINK_WEBDAV)));
        m.put("webdavErrorCode", webdavErrorCode(c));
        m.put("webdavErrorStreak", Integer.valueOf(webdavErrorStreak(c)));
        m.put("lastWebdavOkMs", Long.valueOf(lastWebdavFlushMs(c)));
        m.put("overridesStatus", overridesStatus(c));
        m.put("overridesRev", Long.valueOf(overridesRev(c)));
        m.put("lastOverridesCheckMs", Long.valueOf(lastOverridesCheckMs(c)));
        m.put("classifierAudit", ClassifierAudit.buildSummaryMap(c, store));
        return MiniJson.stringify(m);
    }

    public static String exportNonSecretSettingsJson(Context c, OutboxStore db) {
        OutboxStore store = db != null ? db : OutboxStore.get(c);
        List<Object> localOverrides = new ArrayList<Object>();
        List<OutboxStore.TagOverrideRow> rows = store.listTagOverrides();
        for (int i = 0; i < rows.size(); i++) {
            OutboxStore.TagOverrideRow r = rows.get(i);
            if (OutboxStore.SOURCE_LOCAL.equals(r.source)) {
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("group_key", r.groupKey);
                item.put("tag", r.tag);
                item.put("updated_ms", Long.valueOf(r.updatedMs));
                localOverrides.add(item);
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("v", Integer.valueOf(1));
        out.put("excluded_apps", new ArrayList<String>(excludedApps(c)));
        out.put("tag_overrides", localOverrides);
        out.put("mask_sensitive", Boolean.valueOf(maskSensitive(c)));
        out.put("encrypt_text", Boolean.valueOf(encryptText(c)));
        out.put("encrypt_audio", Boolean.valueOf(encryptAudio(c)));
        out.put("sms_enabled", Boolean.valueOf(rawSmsEnabled(c)));
        return MiniJson.stringify(out);
    }

    public static int importNonSecretSettingsJson(Context c, OutboxStore db, String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("Settings JSON is empty");
        }
        OutboxStore store = db != null ? db : OutboxStore.get(c);
        Map<String, Object> root = MiniJson.parseObject(json);
        int applied = 0;

        Object exclObj = root.get("excluded_apps");
        if (exclObj instanceof List) {
            Set<String> pkgs = new LinkedHashSet<String>();
            for (Object item : (List<?>) exclObj) {
                if (item instanceof String) {
                    String s = ((String) item).trim();
                    if (!s.isEmpty()) {
                        pkgs.add(s);
                    }
                }
            }
            setExcludedApps(c, pkgs);
            applied++;
        }

        // Apply encrypt_text before mask_sensitive since encrypt_text=false forces masking on.
        Object encTextObj = root.get("encrypt_text");
        if (encTextObj instanceof Boolean) {
            setEncryptText(c, ((Boolean) encTextObj).booleanValue());
            applied++;
        }
        Object maskObj = root.get("mask_sensitive");
        if (maskObj instanceof Boolean) {
            setMaskSensitive(c, ((Boolean) maskObj).booleanValue());
            applied++;
        }
        Object encAudioObj = root.get("encrypt_audio");
        if (encAudioObj instanceof Boolean) {
            setEncryptAudio(c, ((Boolean) encAudioObj).booleanValue());
            applied++;
        }
        Object smsObj = root.get("sms_enabled");
        if (smsObj instanceof Boolean) {
            setSmsEnabled(c, ((Boolean) smsObj).booleanValue());
            applied++;
        }

        Object ovrObj = root.get("tag_overrides");
        if (ovrObj instanceof List) {
            long now = System.currentTimeMillis();
            for (Object item : (List<?>) ovrObj) {
                if (!(item instanceof Map)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) item;
                String gk = MiniJson.str(m, "group_key", "");
                String tag = MiniJson.str(m, "tag", "").trim();
                long updMs = MiniJson.lng(m, "updated_ms", now);
                if (gk == null || gk.isEmpty() || gk.length() > PhoneOverridesCodec.MAX_KEY_CHARS) {
                    continue;
                }
                if (!TAG_PATTERN.matcher(tag).matches() || gk.indexOf('|') < 0) {
                    continue;
                }
                String normKey = OutboxStore.normalizeStoredGroupKey(gk);
                String pkg = OutboxStore.extractPackagePart(normKey);
                if ("ignore".equals(tag) && EventRules.isProtectedIgnorePackage(pkg)) {
                    continue;
                }
                store.restoreTagOverride(
                        normKey, tag, OutboxStore.SOURCE_LOCAL, updMs > 0L ? updMs : now);
                applied++;
            }
        }
        return applied;
    }

    private static Set<String> cleanSet(Set<String> src) {
        Set<String> out = new LinkedHashSet<String>();
        if (src != null) {
            for (String s : src) {
                if (s != null && !s.trim().isEmpty()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }

    private static Set<String> parseStringSet(String json) {
        Set<String> out = new LinkedHashSet<String>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            List<Object> list = MiniJson.parseArray(json);
            for (Object item : list) {
                if (item instanceof String) {
                    String s = ((String) item).trim();
                    if (!s.isEmpty()) {
                        out.add(s);
                    }
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Return empty set on corrupt preference JSON.
        }
        return out;
    }
}
