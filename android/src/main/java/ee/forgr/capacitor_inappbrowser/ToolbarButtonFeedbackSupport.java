package ee.forgr.capacitor_inappbrowser;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;

/**
 * Press feedback for the native toolbar buttons.
 *
 * <p>The buttons used to get a flat background color matching the toolbar, which removed every
 * pressed state. A borderless ripple tinted from the icon color keeps the toolbar color visible at
 * rest and stays legible on both light and dark toolbars.
 */
final class ToolbarButtonFeedbackSupport {

    /** Ripple opacity (about 20%), close to the Material state-layer pressed opacity. */
    static final int RIPPLE_ALPHA = 0x33;

    /** Ripple radius for a 48dp touch target. */
    static final int RIPPLE_RADIUS_DP = 20;

    private ToolbarButtonFeedbackSupport() {}

    static int rippleColor(int iconColor) {
        return Color.argb(RIPPLE_ALPHA, Color.red(iconColor), Color.green(iconColor), Color.blue(iconColor));
    }

    /** A borderless ripple: no content and no mask, so it draws on the toolbar's background. */
    static RippleDrawable borderlessRipple(int iconColor, int radiusPx) {
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(rippleColor(iconColor)), null, null);
        ripple.setRadius(radiusPx);
        return ripple;
    }
}
