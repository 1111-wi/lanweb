package cn.lanweb.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.GradientDrawable;

/**
 * 会跟着「沉浸光感」开关实时变化的卡片底：
 * 开 = 半透明玻璃渐变 + 淡高光边；关 = 原来的纯色。
 * 这样在设置里一关，已经打开的页面不用重建，下一帧就变回纯色。
 */
class GlassDrawable extends GradientDrawable {
    private final Context ctx;
    private final int solid;
    private final boolean strong;
    private int customStrokeW = -1;
    private int customStrokeColor;
    private int applied = -1;
    private int appliedAlpha = -1;
    private boolean appliedLight = false;

    GlassDrawable(Context c, int solidColor, float radiusDp, boolean strongCard) {
        ctx = c.getApplicationContext();
        solid = solidColor;
        strong = strongCard;
        setCornerRadius(Ui.dp(c, radiusDp));
        apply(Settings.aura(ctx), Settings.glassAlpha(ctx));
    }

    @Override
    public void setStroke(int width, int color) {
        customStrokeW = width;
        customStrokeColor = color;
        super.setStroke(width, color);
    }

    @Override
    public void setStroke(int width, int color, float dashWidth, float dashGap) {
        customStrokeW = width;
        customStrokeColor = color;
        super.setStroke(width, color, dashWidth, dashGap);
    }

    @Override
    public void draw(Canvas canvas) {
        boolean on = Settings.aura(ctx);
        int alpha = Settings.glassAlpha(ctx);
        boolean light = Settings.light(ctx);
        if ((on ? 1 : 0) != applied || alpha != appliedAlpha || light != appliedLight) {
            apply(on, alpha);
        }
        super.draw(canvas);
    }

    private void apply(boolean on, int alpha) {
        applied = on ? 1 : 0;
        appliedAlpha = alpha;
        appliedLight = Settings.light(ctx);
        float f = alpha / 100f;
        if (on) {
            if (appliedLight) {
                // 浅色玻璃：半透明白 + 很淡的冷色收边，让白色卡片在浅底上仍有层次
                if (strong) {
                    setColors(new int[]{scaleAlpha(0xF2FFFFFF, f), scaleAlpha(0xE6F4F8FF, f)});
                } else {
                    setColors(new int[]{scaleAlpha(0xE8FFFFFF, f), scaleAlpha(0xD9F0F5FE, f)});
                }
            } else if (strong) {
                setColors(new int[]{scaleAlpha(0x782A354B, f), scaleAlpha(0x4A1A2130, f)});
            } else {
                setColors(new int[]{scaleAlpha(0x6E1F293C, f), scaleAlpha(0x44151B28, f)});
            }
            setOrientation(Orientation.TOP_BOTTOM);
            if (customStrokeW >= 0) {
                super.setStroke(customStrokeW, scaleAlpha(customStrokeColor, f));
            } else if (appliedLight) {
                super.setStroke(Ui.dp(ctx, 1), scaleAlpha(strong ? 0x1A000000 : 0x14000000, f));
            } else {
                super.setStroke(Ui.dp(ctx, 1), scaleAlpha(0x3AFFFFFF, f));
            }
        } else {
            setColor(scaleAlpha(solid, f));
            if (customStrokeW >= 0) {
                super.setStroke(customStrokeW, scaleAlpha(customStrokeColor, f));
            } else if (appliedLight) {
                super.setStroke(Ui.dp(ctx, 1), scaleAlpha(0x14000000, f));
            } else {
                super.setStroke(0, 0);
            }
        }
    }

    private static int scaleAlpha(int color, float factor) {
        int a = (int) (((color >>> 24) & 0xFF) * factor);
        return (Math.max(0, Math.min(255, a)) << 24) | (color & 0x00FFFFFF);
    }
}
