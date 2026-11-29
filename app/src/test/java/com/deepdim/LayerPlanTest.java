package com.deepdim;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LayerPlanTest {

    private static DimState state(int dim) {
        DimState s = new DimState();
        s.enabled = true;
        s.dim = dim;
        s.hwEnabled = true;
        s.hw = 40;
        s.extraEnabled = true;
        s.extra = 30;
        return s;
    }

    @Test
    public void untouchedWithoutCleanScreenshots() {
        DimState s = state(60);
        DimState out = LayerPlan.applied(s, false, true);
        assertSame(s, out);
        assertEquals(40, out.hw);
        assertEquals(30, out.extra);
    }

    @Test
    public void cleanScreenshotsWithRootUsesExtraDimOnly() {
        DimState out = LayerPlan.applied(state(60), true, true);
        assertTrue(out.extraEnabled);
        assertEquals(60, out.extra);
        assertFalse(out.hwEnabled);
    }

    @Test
    public void cleanScreenshotsWithRootCapsExtraDim() {
        DimState out = LayerPlan.applied(state(95), true, true);
        assertEquals(SafetyPolicy.EXTRA_MAX, out.extra);
    }

    @Test
    public void cleanScreenshotsWithoutRootUsesBrightnessWithFloor() {
        DimState out = LayerPlan.applied(state(60), true, false);
        assertFalse(out.extraEnabled);
        assertTrue(out.hwEnabled);
        assertEquals(40, out.hw);
        // Максимальная вуаль 95% → яркость 5%, всё ещё не ниже пола.
        int hw = LayerPlan.applied(state(SafetyPolicy.VEIL_MAX), true, false).hw;
        assertEquals(100 - SafetyPolicy.VEIL_MAX, hw);
        assertTrue(hw >= SafetyPolicy.HW_MIN);
    }

    @Test
    public void disabledStateIsNotRemapped() {
        DimState s = state(60);
        s.enabled = false;
        DimState out = LayerPlan.applied(s, true, true);
        assertEquals(40, out.hw);
        assertTrue(out.hwEnabled);
    }
}
