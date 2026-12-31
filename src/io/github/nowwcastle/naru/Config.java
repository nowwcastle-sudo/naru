package io.github.nowwcastle.naru;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe MODE_PRIVATE SharedPreferences configuration for Naru v2.0.
 */
public final class Config {

    public static final String PREFS_NAME = "naru_prefs";

    private static final String K_ENABLED = "enabled";
    private static final String K_NOTI_ENABLED = "noti_enabled";
    private static final String K_SMS_ENABLED = "sms_enabled";
    private static final String K_AUDIO_ENABLED = "audio_enabled";
    private static final String K_ENCRYPT_TEXT = "encrypt_text";
    private static final String K_ENCRYPT_AUDIO = "encrypt_audio";
    private static final String K_MASK_SENSITIVE = "mask_sensitive";
    private static final String K_NARU_KEY = "naru_key";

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

    public static final String THEME_SYSTEM = "system";
    public static final String THEME_DARK = "dark";
    public static final String THEME_LIGHT = "light";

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
            PackageManager pm = app.getPackageManager();
            String pkg = app.getPackageName();
            PackageInfo pi = getPackageInfoWithPermissions(pm, pkg);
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

    public static boolean enabled(Context c) {
        return prefs(c).getBoolean(K_ENABLED, true);
    }

    public static void setEnabled(Context c, boolean val) {
        prefs(c).edit().putBoolean(K_ENABLED, val).apply();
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

    public static boolean hasValidNaruKey(Context c) {
        return Crypto.isValidKey(getNaruKey(c));
    }

    /**
     * Thread-safe lazy initialization of NARU_KEY. Generates and commits synchronously
     * so pre-Step-3 notifications never fail or fall back to plaintext.
     */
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

    public static String regenerateNaruKey(Context c) {
        synchronized (KEY_LOCK) {
            String generated = Crypto.generateKey();
            prefs(c).edit().putString(K_NARU_KEY, generated).commit();
            return generated;
        }
    }

    public static void setNaruKey(Context c, String rawKey) {
        Crypto.KeySet parsed = Crypto.parseKey(rawKey);
        synchronized (KEY_LOCK) {
            prefs(c).edit().putString(K_NARU_KEY, parsed.encoded()).commit();
        }
    }

    public static Crypto.KeySet getKeySet(Context c) {
        return Crypto.parseKey(ensureNaruKey(c));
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

    public static void savePkcePending(Context c, String verifier, String state, String clientId) {
        savePkcePending(c, verifier, state, clientId, OAuthPkce.REDIRECT_URI);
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
        String current = pkceState(c);
        if (expectedState.equals(current)) {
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
                prefs(c).edit()
                        .putString(K_DRIVE_REFRESH, newRt)
                        .putString(K_DRIVE_EMAIL, newEmail)
                        .remove(K_DRIVE_ROOT_ID)
                        .putInt(K_DRIVE_KIT_VER, 0)
                        .putBoolean(K_DRIVE_PAUSED, false)
                        .commit();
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

    public static void setDriveEmail(Context c, String email) {
        prefs(c).edit().putString(K_DRIVE_EMAIL, email == null ? "" : email.trim()).apply();
    }

    public static void disconnectDrive(Context c) {
        String oldToken;
        synchronized (DRIVE_STATE_LOCK) {
            DRIVE_ACCOUNT_EPOCH.incrementAndGet();
            oldToken = driveRefreshToken(c);
            prefs(c).edit()
                    .remove(K_DRIVE_REFRESH)
                    .remove(K_DRIVE_EMAIL)
                    .remove(K_DRIVE_ROOT_ID)
                    .putInt(K_DRIVE_KIT_VER, 0)
                    .putBoolean(K_DRIVE_PAUSED, false)
                    .commit();
            try {
                OutboxStore.get(c).clearDriveAccountState();
            } catch (Exception ignored) {
                // Best-effort local state reset.
            }
            SinkDispatcher.resetDriveCaches();
        }
        OAuthCoordinator.revokeTokenAsync(oldToken);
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

    public static void setWebhookBatchMs(Context c, long ms) {
        prefs(c).edit().putLong(K_WEBHOOK_BATCH_MS, EventRules.clampWebhookBatchMs(ms)).apply();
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

    public static DriveClient newDriveClient(Context c) {
        return new DriveClient(driveRefreshToken(c), effectiveClientId(c), effectiveClientSecret(c));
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
