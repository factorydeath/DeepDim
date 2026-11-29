package com.deepdim;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SafetyPolicyTest {

    private static DimState state(int dim, boolean hwOn, int hw, boolean extraOn, int extra) {
        DimState s = new DimState();
        s.enabled = true;
        s.dim = dim;
        s.hwEnabled = hwOn;
        s.hw = hw;
        s.extraEnabled = extraOn;
        s.extra = extra;
        return s;
    }

    @Test
    public void hardwareBrightnessNeverBelowFloor() {
        assertEquals(SafetyPolicy.HW_MIN, SafetyPolicy.clampHw(0));
        assertEquals(SafetyPolicy.HW_MIN, SafetyPolicy.clampHw(-10));
        assertEquals(50, SafetyPolicy.clampHw(50));
        assertEquals(100, SafetyPolicy.clampHw(200));
    }

    @Test
    public void extraDimNeverAboveCeiling() {
        assertEquals(SafetyPolicy.EXTRA_MAX, SafetyPolicy.clampExtra(100));
        assertEquals(0, SafetyPolicy.clampExtra(-1));
        assertEquals(40, SafetyPolicy.clampExtra(40));
    }

    @Test
    public void presetsRespectSafetyLimits() {
        for (Preset p : Preset.values()) {
            if (!p.on) continue;
            assertTrue(p.id + " hw", p.hw >= SafetyPolicy.HW_MIN);
            assertTrue(p.id + " extra", p.extra <= SafetyPolicy.EXTRA_MAX);
        }
    }

    @Test
    public void veilWindowIsCappedForUntrustedOverlay() {
        float cap = SafetyPolicy.untrustedCap(0.8f);
        assertTrue(cap < 0.8f);
        assertTrue(SafetyPolicy.veilAlpha(95, cap) <= 0.8f);
        assertTrue(SafetyPolicy.veilWindowAlpha(95, 100, cap) <= 0.8f);
        assertEquals(0.5f, SafetyPolicy.veilAlpha(50, cap), 1e-6);
        // Accessibility-оверлей: без предела.
        assertEquals(0.95f, SafetyPolicy.veilAlpha(95, 1f), 1e-6);
        assertEquals(80, SafetyPolicy.shownVeilPercent(95, cap), 1);
    }

    @Test
    public void untrustedCapFallsBackToDefault() {
        float cap = SafetyPolicy.untrustedCap(0f);
        assertTrue(cap > 0.79f && cap < 0.8f);
    }

    @Test
    public void tintedVeilMatchesTwoLayerComposition() {
        // Чёрный 50% + тонировка 30% поверх него: 1 - 0.5 * 0.7 = 0.65.
        assertEquals(0.65f, SafetyPolicy.veilWindowAlpha(50, 100, 1f), 1e-6);
        assertEquals(0.5f, SafetyPolicy.veilWindowAlpha(50, 0, 1f), 1e-6);
    }

    @Test
    public void deepDetection() {
        assertTrue(SafetyPolicy.isDeep(state(92, true, 3, true, 80)));   // MAX
        assertTrue(SafetyPolicy.isDeep(state(85, false, 50, false, 0)));
        assertTrue(SafetyPolicy.isDeep(state(78, true, 3, true, 80)));   // CINEMA
        assertFalse(SafetyPolicy.isDeep(state(65, true, 6, true, 70)));  // NIGHT
        assertFalse(SafetyPolicy.isDeep(state(30, true, 28, true, 25))); // READ
        DimState off = state(95, true, 3, true, 80);
        off.enabled = false;
        assertFalse(SafetyPolicy.isDeep(off));
        assertFalse(SafetyPolicy.isDeep(null));
    }

    @Test
    public void appBoostCountsTowardsDeep() {
        DimState s = state(70, false, 50, false, 0);
        assertFalse(SafetyPolicy.isDeep(s));
        s.appBoost = 20;
        assertTrue(SafetyPolicy.isDeep(s));
    }
}
