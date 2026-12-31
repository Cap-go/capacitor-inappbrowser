package ee.forgr.capacitor_inappbrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ToolbarButtonFeedbackSupportTest {

    @Test
    public void rippleColorKeepsIconHueAtPressedOpacity() {
        assertEquals(Color.argb(0x33, 0, 0, 0), ToolbarButtonFeedbackSupport.rippleColor(Color.BLACK));
        assertEquals(Color.argb(0x33, 255, 255, 255), ToolbarButtonFeedbackSupport.rippleColor(Color.WHITE));
        assertEquals(Color.argb(0x33, 0x12, 0x34, 0x56), ToolbarButtonFeedbackSupport.rippleColor(Color.argb(128, 0x12, 0x34, 0x56)));
    }

    @Test
    public void rippleIsBorderlessAndSizedForTheTouchTarget() {
        RippleDrawable ripple = ToolbarButtonFeedbackSupport.borderlessRipple(Color.BLACK, 60);
        assertEquals(0, ripple.getNumberOfLayers());
        assertNull(ripple.findDrawableByLayerId(android.R.id.mask));
        assertEquals(60, ripple.getRadius());
    }
}
