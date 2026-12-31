package io.github.nowwcastle.naru;

import android.content.Context;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Process-scoped coordinator for active OAuth loopback sockets and best-effort token revocation.
 * Survives Activity configuration changes or recreation during browser login and buffers
 * callback delivery if MainActivity is temporarily detached.
 */
final class OAuthCoordinator {

    interface Callback {
        void onLoopbackResult(String callbackUri);
        void onLoopbackError(String message);
    }

    private static final Object LOCK = new Object();
    private static final ExecutorService REVOKE_EXEC = Executors.newSingleThreadExecutor();

    private static OAuthPkce.LoopbackReceiver activeLoopback;
    private static Thread activeThread;
    private static Callback activeCallback;
    private static String pendingResultUri;
    private static String pendingError;

    private OAuthCoordinator() {}

    static void attachCallback(Callback cb) {
        String deliverUri = null;
        String deliverErr = null;
        synchronized (LOCK) {
            activeCallback = cb;
            if (cb != null) {
                deliverUri = pendingResultUri;
                deliverErr = pendingError;
                pendingResultUri = null;
                pendingError = null;
            }
        }
        if (cb != null) {
            if (deliverUri != null) {
                cb.onLoopbackResult(deliverUri);
            } else if (deliverErr != null) {
                cb.onLoopbackError(deliverErr);
            }
        }
    }

    static void detachCallback(Callback cb) {
        synchronized (LOCK) {
            if (activeCallback == cb) {
                activeCallback = null;
            }
        }
    }

    static void startLoopback(
            final OAuthPkce.LoopbackReceiver receiver,
            final long timeoutMs,
            final String expectedState,
            final Context appCtx) {
        closeLoopback();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String uri = receiver.awaitRedirectUri(timeoutMs, expectedState);
                    Callback cb;
                    synchronized (LOCK) {
                        if (activeLoopback != receiver) {
                            return;
                        }
                        cb = activeCallback;
                        if (cb == null) {
                            pendingResultUri = uri;
                            pendingError = null;
                        }
                    }
                    if (cb != null) {
                        cb.onLoopbackResult(uri);
                    }
                } catch (Exception e) {
                    String errMsg = (e.getMessage() != null && !e.getMessage().isEmpty())
                            ? e.getMessage() : e.getClass().getSimpleName();
                    Callback cb;
                    synchronized (LOCK) {
                        if (activeLoopback != receiver) {
                            return;
                        }
                        cb = activeCallback;
                        if (cb == null) {
                            pendingResultUri = null;
                            pendingError = errMsg;
                        }
                    }
                    Config.clearPkcePendingIfState(appCtx, expectedState);
                    if (cb != null) {
                        cb.onLoopbackError(errMsg);
                    }
                } finally {
                    try {
                        receiver.close();
                    } catch (IOException ignored) {
                        // Best-effort close.
                    }
                    synchronized (LOCK) {
                        if (activeLoopback == receiver) {
                            activeLoopback = null;
                            activeThread = null;
                        }
                    }
                }
            }
        }, "naru-oauth-loopback");
        t.setDaemon(true);
        synchronized (LOCK) {
            activeLoopback = receiver;
            activeThread = t;
            pendingResultUri = null;
            pendingError = null;
        }
        t.start();
    }

    static void closeLoopback() {
        OAuthPkce.LoopbackReceiver prev;
        Thread prevThread;
        synchronized (LOCK) {
            prev = activeLoopback;
            prevThread = activeThread;
            activeLoopback = null;
            activeThread = null;
            pendingResultUri = null;
            pendingError = null;
        }
        if (prev != null) {
            try {
                prev.close();
            } catch (IOException ignored) {
                // Best-effort close.
            }
        }
        if (prevThread != null) {
            prevThread.interrupt();
        }
    }

    static void revokeTokenAsync(final String token) {
        if (token == null || token.trim().isEmpty()) {
            return;
        }
        try {
            REVOKE_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        OAuthPkce.revokeToken(null, token);
                    } catch (Exception ignored) {
                        // Best-effort OAuth revocation.
                    }
                }
            });
        } catch (Exception ignored) {
            // Best-effort executor submission.
        }
    }
}
