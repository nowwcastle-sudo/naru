package io.github.nowwcastle.naru;

import android.animation.ValueAnimator;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * Tactile micro-interaction choreography modeled on physical detents:
 * instant ACTION_DOWN scale compression, interruptible release, commit-time haptics,
 * and automatic reduced-motion fallback.
 */
final class NaruMotion {

    static final PathInterpolator EASE_PRESS = new PathInterpolator(0.2f, 0f, 0f, 1f);
    static final PathInterpolator EASE_OUT = new PathInterpolator(0.23f, 1f, 0.32f, 1f);
    static final PathInterpolator EASE_DRAWER = new PathInterpolator(0.16f, 1f, 0.3f, 1f);

    private NaruMotion() {}

    static boolean animationsEnabled() {
        return ValueAnimator.areAnimatorsEnabled();
    }

    static View.OnClickListener wrapWithCommitHaptic(
            final View.OnClickListener delegate, final boolean commitHaptic) {
        if (delegate == null || !commitHaptic) {
            return delegate;
        }
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(
                        Build.VERSION.SDK_INT >= 30
                                ? HapticFeedbackConstants.CONFIRM
                                : HapticFeedbackConstants.VIRTUAL_KEY);
                delegate.onClick(v);
            }
        };
    }

    static void attachPressFeedback(final View v) {
        if (v == null) {
            return;
        }
        v.setStateListAnimator(null);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    if (!view.isEnabled()) {
                        return false;
                    }
                    if (animationsEnabled()) {
                        view.animate()
                                .scaleX(0.965f)
                                .scaleY(0.965f)
                                .setDuration(90L)
                                .setInterpolator(EASE_PRESS)
                                .start();
                    }
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (animationsEnabled()) {
                        view.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(160L)
                                .setInterpolator(EASE_OUT)
                                .start();
                    } else {
                        view.setScaleX(1f);
                        view.setScaleY(1f);
                    }
                }
                return false;
            }
        });
    }

    static void animateTabEnter(View v) {
        if (v == null || !animationsEnabled()) {
            return;
        }
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationY(NaruTheme.dp(v.getContext(), 8));
        v.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .setInterpolator(EASE_OUT)
                .start();
    }

    static void rotateChevron(View arrow, boolean expanded) {
        if (arrow == null) {
            return;
        }
        float target = expanded ? 180f : 0f;
        if (!animationsEnabled()) {
            arrow.setRotation(target);
            return;
        }
        arrow.animate()
                .rotation(target)
                .setDuration(220L)
                .setInterpolator(EASE_DRAWER)
                .start();
    }

    static void animateCardDismiss(final View card, final Runnable onEnd) {
        if (card == null || !animationsEnabled() || !card.isAttachedToWindow()) {
            if (onEnd != null) {
                onEnd.run();
            }
            return;
        }
        card.animate().cancel();
        card.animate()
                .alpha(0f)
                .scaleX(0.95f)
                .scaleY(0.95f)
                .setDuration(160L)
                .setInterpolator(EASE_PRESS)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (onEnd != null) {
                            onEnd.run();
                        }
                    }
                })
                .start();
    }
}
