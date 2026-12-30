package io.github.nowwcastle.naru;

import java.io.IOException;

/**
 * Typed HTTP / transport failure carrier for Drive and Webhook clients.
 * Pure Java; zero android.* or org.json.* dependencies.
 */
public final class DriveException extends IOException {

    private static final long serialVersionUID = 1L;

    public static final int LOCAL = -1;

    public final int status;
    public final long retryAfterMs;

    public DriveException(int status, String reason, long retryAfterMs) {
        super(status + " " + (reason == null ? "" : reason));
        this.status = status;
        this.retryAfterMs = Math.max(0L, retryAfterMs);
    }

    public boolean isAuthError() {
        return status == 401 || status == 403;
    }

    public boolean isNotFound() {
        return status == 404;
    }

    public boolean isRateLimited() {
        return status == 429;
    }

    public boolean isConflict() {
        return status == 409;
    }

    public boolean isServerError() {
        return status >= 500 && status < 600;
    }

    public boolean isLocalError() {
        return status == LOCAL;
    }
}
