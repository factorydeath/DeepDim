package com.deepdim;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;

import org.junit.Test;

public class DimStateTest {

    @Test
    public void effectiveDimAddsAppBoostAndCaps() {
        DimState s = new DimState();
        s.dim = 50;
        s.appBoost = 20;
        assertEquals(70, s.effectiveDim());
        s.appBoost = 60;
        assertEquals(SafetyPolicy.VEIL_MAX, s.effectiveDim());
    }

    @Test
    public void effectiveWarmthAppliesRuleWarmth() {
        DimState s = new DimState();
        s.warmth = 20;
        s.warmEnabled = true;
        s.appWarm = 10;
        assertEquals(30, s.effectiveWarmth());
        s.warmEnabled = false;
        assertEquals(10, s.effectiveWarmth()); // правило работает и без базовой тонировки
        s.appWarm = 0;
        assertEquals(0, s.effectiveWarmth());
        s.warmEnabled = true;
        s.warmth = 90;
        s.appWarm = 60;
        assertEquals(100, s.effectiveWarmth());
    }

    @Test
    public void copyIsIndependent() {
        DimState s = new DimState();
        s.enabled = true;
        s.dim = 40;
        s.appWarm = 5;
        s.activePackage = "a.b";
        DimState c = s.copy();
        assertNotSame(s, c);
        assertEquals(40, c.dim);
        assertEquals(5, c.appWarm);
        assertEquals("a.b", c.activePackage);
        c.dim = 10;
        assertEquals(40, s.dim);
    }
}
