package com.deepdim;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AccessibilityListTest {

    private static final String CLS = "com.deepdim.VolumeKeyService";

    @Test
    public void exactMatch() {
        assertTrue(AccessibilityList.contains("com.deepdim/com.deepdim.VolumeKeyService",
                "com.deepdim", CLS));
        assertTrue(AccessibilityList.contains("a.b/.X:com.deepdim/.VolumeKeyService",
                "com.deepdim", CLS));
    }

    @Test
    public void releaseDoesNotSeeDebug() {
        String debugOnly = "com.deepdim.debug/com.deepdim.VolumeKeyService";
        assertFalse(AccessibilityList.contains(debugOnly, "com.deepdim", CLS));
        assertTrue(AccessibilityList.contains(debugOnly, "com.deepdim.debug", CLS));
    }

    @Test
    public void garbageAndEmpty() {
        assertFalse(AccessibilityList.contains(null, "com.deepdim", CLS));
        assertFalse(AccessibilityList.contains("", "com.deepdim", CLS));
        assertFalse(AccessibilityList.contains("com.deepdim:/x:/", "com.deepdim", CLS));
        assertFalse(AccessibilityList.contains("com.deepdim/com.deepdim.VolumeKeyServiceX",
                "com.deepdim", CLS));
    }
}
