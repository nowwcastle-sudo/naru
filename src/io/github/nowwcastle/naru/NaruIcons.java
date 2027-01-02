package io.github.nowwcastle.naru;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

final class NaruIcons {

    static final int BRAND = 1;
    static final int SUN = 2;
    static final int MOON = 3;
    static final int CHECK_CIRCLE = 4;
    static final int SHIELD = 5;
    static final int KEY = 6;
    static final int REFRESH = 8;
    static final int FOLDER = 10;
    static final int LOCK = 11;
    static final int WEBHOOK = 12;
    static final int SEARCH = 13;
    static final int CLOSE = 14;
    static final int CHEVRON_DOWN = 15;
    static final int ARROW_RIGHT = 16;
    static final int PAUSE = 17;
    static final int PLAY = 18;
    static final int MIC = 19;
    static final int WARN = 20;
    static final int TAG_OTP = 30;
    static final int TAG_PAYMENT = 31;
    static final int TAG_DELIVERY = 32;
    static final int TAG_CHAT = 33;
    static final int TAG_PROMO = 34;
    static final int TAG_SYSTEM = 35;
    static final int TAG_IGNORE = 36;
    static final int TAG_GENERIC = 37;
    static final int TAG_CALL = 38;
    static final int TAG_EMAIL = 39;
    static final int TAG_SCHEDULE = 40;
    static final int TAG_SOCIAL = 41;
    static final int TAG_WORK = 42;
    static final int TAG_MEDIA = 43;
    static final int TAG_NEWS = 44;
    static final int TAG_HEALTH = 45;

    private NaruIcons() {}

    static Drawable icon(Context c, int kind, int color) {
        return new StrokeIcon(kind, color, NaruTheme.dp(c, 24), 1.6f);
    }

    static Drawable icon(Context c, int kind, int color, float strokeDp) {
        return new StrokeIcon(kind, color, NaruTheme.dp(c, 24), strokeDp);
    }

    static int forTag(String tag) {
        if ("otp".equals(tag)) {
            return TAG_OTP;
        }
        if ("payment".equals(tag)) {
            return TAG_PAYMENT;
        }
        if ("delivery".equals(tag)) {
            return TAG_DELIVERY;
        }
        if ("chat".equals(tag)) {
            return TAG_CHAT;
        }
        if ("promo".equals(tag)) {
            return TAG_PROMO;
        }
        if ("system".equals(tag)) {
            return TAG_SYSTEM;
        }
        if ("ignore".equals(tag)) {
            return TAG_IGNORE;
        }
        if ("call".equals(tag)) {
            return TAG_CALL;
        }
        if ("email".equals(tag)) {
            return TAG_EMAIL;
        }
        if ("schedule".equals(tag)) {
            return TAG_SCHEDULE;
        }
        if ("social".equals(tag)) {
            return TAG_SOCIAL;
        }
        if ("work".equals(tag)) {
            return TAG_WORK;
        }
        if ("media".equals(tag)) {
            return TAG_MEDIA;
        }
        if ("news".equals(tag)) {
            return TAG_NEWS;
        }
        if ("health".equals(tag)) {
            return TAG_HEALTH;
        }
        return TAG_GENERIC;
    }

    private static final class StrokeIcon extends Drawable {
        private final int kind;
        private final int sizePx;
        private final float strokeScale;
        private final Paint paint;
        private final Paint fill;

        StrokeIcon(int kind, int color, int sizePx, float strokeScale) {
            this.kind = kind;
            this.sizePx = sizePx;
            this.strokeScale = strokeScale;
            this.paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.paint.setStyle(Paint.Style.STROKE);
            this.paint.setColor(color);
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            this.paint.setStrokeJoin(Paint.Join.ROUND);

            this.fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.fill.setStyle(Paint.Style.FILL);
            this.fill.setColor(color);
        }

        @Override
        public int getIntrinsicWidth() {
            return sizePx;
        }

        @Override
        public int getIntrinsicHeight() {
            return sizePx;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) {
                return;
            }
            float s = Math.min(b.width(), b.height()) / 24f;
            float ox = b.left + (b.width() - 24f * s) * 0.5f;
            float oy = b.top + (b.height() - 24f * s) * 0.5f;
            paint.setStrokeWidth(strokeScale * s);

            canvas.save();
            canvas.translate(ox, oy);
            canvas.scale(s, s);
            drawGlyph(canvas);
            canvas.restore();
        }

        private void drawGlyph(Canvas cv) {
            switch (kind) {
                case BRAND: {
                    Path p = new Path();
                    p.moveTo(5f, 7f);
                    p.lineTo(10.5f, 12f);
                    p.lineTo(5f, 17f);
                    cv.drawPath(p, paint);
                    cv.drawLine(12.5f, 17f, 19f, 17f, paint);
                    cv.drawCircle(18f, 7.5f, 1.5f, fill);
                    break;
                }
                case SUN: {
                    cv.drawCircle(12f, 12f, 4f, paint);
                    float[][] rays = {
                            {12, 2.5f, 12, 5f}, {12, 19f, 12, 21.5f},
                            {2.5f, 12, 5f, 12}, {19f, 12, 21.5f, 12},
                            {5.3f, 5.3f, 7.1f, 7.1f}, {16.9f, 16.9f, 18.7f, 18.7f},
                            {5.3f, 18.7f, 7.1f, 16.9f}, {16.9f, 7.1f, 18.7f, 5.3f}
                    };
                    for (float[] r : rays) {
                        cv.drawLine(r[0], r[1], r[2], r[3], paint);
                    }
                    break;
                }
                case MOON: {
                    Path p = new Path();
                    p.moveTo(19f, 14.5f);
                    p.cubicTo(17.5f, 18.2f, 13.5f, 20.5f, 9.5f, 19.5f);
                    p.cubicTo(5.8f, 18.6f, 3.8f, 14.8f, 4.8f, 11f);
                    p.cubicTo(5.6f, 7.7f, 8.3f, 5.5f, 11.4f, 5.1f);
                    p.cubicTo(9.8f, 7.6f, 10.1f, 11f, 12.2f, 13.1f);
                    p.cubicTo(14.1f, 15f, 16.7f, 15.3f, 19f, 14.5f);
                    p.close();
                    cv.drawPath(p, paint);
                    break;
                }
                case CHECK_CIRCLE: {
                    cv.drawCircle(12f, 12f, 9f, paint);
                    Path p = new Path();
                    p.moveTo(8.2f, 12.2f);
                    p.lineTo(10.8f, 14.8f);
                    p.lineTo(15.8f, 9.4f);
                    cv.drawPath(p, paint);
                    break;
                }
                case SHIELD: {
                    Path p = new Path();
                    p.moveTo(12f, 3f);
                    p.lineTo(19.5f, 6f);
                    p.lineTo(19.5f, 12f);
                    p.cubicTo(19.5f, 16.4f, 16.3f, 19.7f, 12f, 21.2f);
                    p.cubicTo(7.7f, 19.7f, 4.5f, 16.4f, 4.5f, 12f);
                    p.lineTo(4.5f, 6f);
                    p.close();
                    cv.drawPath(p, paint);
                    Path c = new Path();
                    c.moveTo(9f, 12.2f);
                    c.lineTo(11f, 14.2f);
                    c.lineTo(15.2f, 9.8f);
                    cv.drawPath(c, paint);
                    break;
                }
                case KEY: {
                    cv.drawCircle(8.5f, 14.5f, 4.2f, paint);
                    cv.drawLine(11.6f, 11.4f, 19.5f, 4f, paint);
                    cv.drawLine(16.8f, 6.6f, 19.8f, 9.5f, paint);
                    cv.drawLine(14.5f, 8.8f, 16.8f, 11.1f, paint);
                    break;
                }
                case REFRESH: {
                    cv.drawArc(new RectF(4.5f, 4.5f, 19.5f, 19.5f), -35f, 250f, false, paint);
                    Path a1 = new Path();
                    a1.moveTo(16.5f, 3.5f);
                    a1.lineTo(19f, 7.6f);
                    a1.lineTo(14.5f, 8.2f);
                    cv.drawPath(a1, paint);
                    Path a2 = new Path();
                    a2.moveTo(7.5f, 20.5f);
                    a2.lineTo(5f, 16.4f);
                    a2.lineTo(9.5f, 15.8f);
                    cv.drawPath(a2, paint);
                    break;
                }
                case FOLDER: {
                    Path p = new Path();
                    p.moveTo(3.5f, 7.5f);
                    p.quadTo(3.5f, 5.5f, 5.5f, 5.5f);
                    p.lineTo(9.5f, 5.5f);
                    p.lineTo(11.5f, 8f);
                    p.lineTo(18.5f, 8f);
                    p.quadTo(20.5f, 8f, 20.5f, 10f);
                    p.lineTo(20.5f, 17f);
                    p.quadTo(20.5f, 19f, 18.5f, 19f);
                    p.lineTo(5.5f, 19f);
                    p.quadTo(3.5f, 19f, 3.5f, 17f);
                    p.close();
                    cv.drawPath(p, paint);
                    break;
                }
                case LOCK:
                case TAG_OTP: {
                    cv.drawRoundRect(new RectF(5.5f, 10.5f, 18.5f, 19.5f), 2.5f, 2.5f, paint);
                    Path sh = new Path();
                    sh.moveTo(8.5f, 10.5f);
                    sh.lineTo(8.5f, 8f);
                    sh.arcTo(new RectF(8.5f, 4.5f, 15.5f, 11.5f), 180f, 180f, false);
                    sh.lineTo(15.5f, 10.5f);
                    cv.drawPath(sh, paint);
                    cv.drawCircle(12f, 14.8f, 1.1f, fill);
                    break;
                }
                case WEBHOOK: {
                    cv.drawCircle(12f, 6.5f, 2.3f, paint);
                    cv.drawCircle(6.5f, 17.5f, 2.3f, paint);
                    cv.drawCircle(17.5f, 17.5f, 2.3f, paint);
                    cv.drawLine(10.8f, 8.6f, 7.7f, 15.4f, paint);
                    cv.drawLine(13.2f, 8.6f, 16.3f, 15.4f, paint);
                    cv.drawLine(8.8f, 17.5f, 15.2f, 17.5f, paint);
                    break;
                }
                case SEARCH: {
                    cv.drawCircle(11f, 11f, 6.2f, paint);
                    cv.drawLine(15.8f, 15.8f, 20f, 20f, paint);
                    break;
                }
                case CLOSE: {
                    cv.drawLine(6.5f, 6.5f, 17.5f, 17.5f, paint);
                    cv.drawLine(17.5f, 6.5f, 6.5f, 17.5f, paint);
                    break;
                }
                case CHEVRON_DOWN: {
                    Path p = new Path();
                    p.moveTo(6.5f, 9.5f);
                    p.lineTo(12f, 15f);
                    p.lineTo(17.5f, 9.5f);
                    cv.drawPath(p, paint);
                    break;
                }
                case ARROW_RIGHT: {
                    cv.drawLine(5.5f, 12f, 18.5f, 12f, paint);
                    Path p = new Path();
                    p.moveTo(13f, 6.5f);
                    p.lineTo(18.5f, 12f);
                    p.lineTo(13f, 17.5f);
                    cv.drawPath(p, paint);
                    break;
                }
                case PAUSE: {
                    cv.drawLine(9f, 6.5f, 9f, 17.5f, paint);
                    cv.drawLine(15f, 6.5f, 15f, 17.5f, paint);
                    break;
                }
                case PLAY: {
                    Path p = new Path();
                    p.moveTo(8.5f, 6.2f);
                    p.lineTo(18f, 12f);
                    p.lineTo(8.5f, 17.8f);
                    p.close();
                    cv.drawPath(p, paint);
                    break;
                }
                case MIC: {
                    cv.drawRoundRect(new RectF(9f, 4f, 15f, 13.5f), 3f, 3f, paint);
                    cv.drawArc(new RectF(6f, 8.5f, 18f, 17f), 0f, 180f, false, paint);
                    cv.drawLine(12f, 17f, 12f, 20.5f, paint);
                    cv.drawLine(9f, 20.5f, 15f, 20.5f, paint);
                    break;
                }
                case WARN: {
                    Path p = new Path();
                    p.moveTo(12f, 4f);
                    p.lineTo(20.5f, 19.2f);
                    p.lineTo(3.5f, 19.2f);
                    p.close();
                    cv.drawPath(p, paint);
                    cv.drawLine(12f, 9.8f, 12f, 14.2f, paint);
                    cv.drawCircle(12f, 16.8f, 0.9f, fill);
                    break;
                }
                case TAG_PAYMENT: {
                    cv.drawRoundRect(new RectF(3.5f, 6f, 20.5f, 18f), 2.5f, 2.5f, paint);
                    cv.drawLine(3.5f, 10.2f, 20.5f, 10.2f, paint);
                    cv.drawLine(7f, 14.5f, 11f, 14.5f, paint);
                    break;
                }
                case TAG_DELIVERY: {
                    Path hex = new Path();
                    hex.moveTo(12f, 3.5f);
                    hex.lineTo(19.5f, 7.6f);
                    hex.lineTo(19.5f, 16.4f);
                    hex.lineTo(12f, 20.5f);
                    hex.lineTo(4.5f, 16.4f);
                    hex.lineTo(4.5f, 7.6f);
                    hex.close();
                    cv.drawPath(hex, paint);
                    cv.drawLine(4.5f, 7.6f, 12f, 11.8f, paint);
                    cv.drawLine(19.5f, 7.6f, 12f, 11.8f, paint);
                    cv.drawLine(12f, 11.8f, 12f, 20.5f, paint);
                    break;
                }
                case TAG_CHAT: {
                    Path p = new Path();
                    p.moveTo(5f, 6f);
                    p.lineTo(19f, 6f);
                    p.quadTo(20.5f, 6f, 20.5f, 7.5f);
                    p.lineTo(20.5f, 14.5f);
                    p.quadTo(20.5f, 16f, 19f, 16f);
                    p.lineTo(10f, 16f);
                    p.lineTo(5.5f, 19.5f);
                    p.lineTo(5.5f, 16f);
                    p.lineTo(5f, 16f);
                    p.quadTo(3.5f, 16f, 3.5f, 14.5f);
                    p.lineTo(3.5f, 7.5f);
                    p.quadTo(3.5f, 6f, 5f, 6f);
                    p.close();
                    cv.drawPath(p, paint);
                    break;
                }
                case TAG_PROMO:
                case TAG_GENERIC: {
                    Path p = new Path();
                    p.moveTo(4f, 12f);
                    p.lineTo(11.5f, 4.5f);
                    p.lineTo(18.5f, 4.5f);
                    p.quadTo(19.5f, 4.5f, 19.5f, 5.5f);
                    p.lineTo(19.5f, 12.5f);
                    p.lineTo(12f, 20f);
                    p.close();
                    cv.drawPath(p, paint);
                    cv.drawCircle(15.2f, 8.8f, 1.2f, fill);
                    break;
                }
                case TAG_SYSTEM: {
                    cv.drawCircle(12f, 12f, 3.1f, paint);
                    cv.drawCircle(12f, 12f, 6.8f, paint);
                    cv.drawLine(12f, 3.2f, 12f, 5.2f, paint);
                    cv.drawLine(12f, 18.8f, 12f, 20.8f, paint);
                    cv.drawLine(3.2f, 12f, 5.2f, 12f, paint);
                    cv.drawLine(18.8f, 12f, 20.8f, 12f, paint);
                    break;
                }
                case TAG_IGNORE: {
                    cv.drawCircle(12f, 12f, 8.5f, paint);
                    cv.drawLine(6.2f, 6.2f, 17.8f, 17.8f, paint);
                    break;
                }
                case TAG_CALL: {
                    Path p = new Path();
                    p.moveTo(6.5f, 4.5f);
                    p.lineTo(9.5f, 4.5f);
                    p.lineTo(10.8f, 8.2f);
                    p.lineTo(8.8f, 10.2f);
                    p.quadTo(10.5f, 13.5f, 13.8f, 15.2f);
                    p.lineTo(15.8f, 13.2f);
                    p.lineTo(19.5f, 14.5f);
                    p.lineTo(19.5f, 17.5f);
                    p.quadTo(19.5f, 19.5f, 17f, 19.5f);
                    p.cubicTo(10.2f, 19.5f, 4.5f, 13.8f, 4.5f, 7f);
                    p.quadTo(4.5f, 4.5f, 6.5f, 4.5f);
                    p.close();
                    cv.drawPath(p, paint);
                    break;
                }
                case TAG_EMAIL: {
                    cv.drawRoundRect(new RectF(3.5f, 6f, 20.5f, 18f), 2f, 2f, paint);
                    Path p = new Path();
                    p.moveTo(4.2f, 6.8f);
                    p.lineTo(12f, 13f);
                    p.lineTo(19.8f, 6.8f);
                    cv.drawPath(p, paint);
                    break;
                }
                case TAG_SCHEDULE: {
                    cv.drawRoundRect(new RectF(4f, 5.5f, 20f, 19.5f), 2f, 2f, paint);
                    cv.drawLine(4f, 10f, 20f, 10f, paint);
                    cv.drawLine(8.5f, 3.5f, 8.5f, 7f, paint);
                    cv.drawLine(15.5f, 3.5f, 15.5f, 7f, paint);
                    cv.drawCircle(12f, 14.5f, 1.4f, fill);
                    break;
                }
                case TAG_SOCIAL: {
                    cv.drawCircle(9.2f, 9f, 3f, paint);
                    cv.drawArc(new RectF(4f, 14f, 14.4f, 21f), 180f, 180f, false, paint);
                    cv.drawCircle(16.2f, 10f, 2.2f, paint);
                    cv.drawArc(new RectF(13.2f, 14.5f, 20f, 20.5f), 205f, 155f, false, paint);
                    break;
                }
                case TAG_WORK: {
                    cv.drawRoundRect(new RectF(3.5f, 7.5f, 20.5f, 19.5f), 2f, 2f, paint);
                    Path handle = new Path();
                    handle.moveTo(8.5f, 7.5f);
                    handle.lineTo(8.5f, 5.5f);
                    handle.quadTo(8.5f, 4.5f, 9.5f, 4.5f);
                    handle.lineTo(14.5f, 4.5f);
                    handle.quadTo(15.5f, 4.5f, 15.5f, 5.5f);
                    handle.lineTo(15.5f, 7.5f);
                    cv.drawPath(handle, paint);
                    cv.drawLine(3.5f, 12.5f, 20.5f, 12.5f, paint);
                    break;
                }
                case TAG_MEDIA: {
                    cv.drawRoundRect(new RectF(3.5f, 5.5f, 20.5f, 18.5f), 3f, 3f, paint);
                    Path tri = new Path();
                    tri.moveTo(10f, 8.8f);
                    tri.lineTo(15.8f, 12f);
                    tri.lineTo(10f, 15.2f);
                    tri.close();
                    cv.drawPath(tri, paint);
                    break;
                }
                case TAG_NEWS: {
                    cv.drawRoundRect(new RectF(4f, 4.5f, 20f, 19.5f), 2f, 2f, paint);
                    cv.drawLine(7.5f, 8.5f, 16.5f, 8.5f, paint);
                    cv.drawLine(7.5f, 12f, 16.5f, 12f, paint);
                    cv.drawLine(7.5f, 15.5f, 12.5f, 15.5f, paint);
                    break;
                }
                case TAG_HEALTH: {
                    Path p = new Path();
                    p.moveTo(3.5f, 12f);
                    p.lineTo(7.5f, 12f);
                    p.lineTo(9.8f, 6.2f);
                    p.lineTo(13.2f, 17.8f);
                    p.lineTo(15.8f, 10.2f);
                    p.lineTo(17.2f, 12f);
                    p.lineTo(20.5f, 12f);
                    cv.drawPath(p, paint);
                    break;
                }
                default:
                    cv.drawCircle(12f, 12f, 5f, paint);
                    break;
            }
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            fill.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
