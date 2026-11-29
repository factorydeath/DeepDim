package com.deepdim;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

public class ScheduleControllerTest {

    private TimeZone saved;

    @Before
    public void setUp() {
        saved = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Moscow"));
    }

    @After
    public void tearDown() {
        TimeZone.setDefault(saved);
    }

    private static long at(int year, int month, int day, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(year, month - 1, day, hour, minute, 0);
        return c.getTimeInMillis();
    }

    @Test
    public void windowWithinOneDay() {
        assertTrue(ScheduleController.inWindow(60, 120, 60));
        assertTrue(ScheduleController.inWindow(60, 120, 119));
        assertFalse(ScheduleController.inWindow(60, 120, 120));
        assertFalse(ScheduleController.inWindow(60, 120, 59));
    }

    @Test
    public void windowAcrossMidnight() {
        int start = 22 * 60, end = 7 * 60;
        assertTrue(ScheduleController.inWindow(start, end, 23 * 60));
        assertTrue(ScheduleController.inWindow(start, end, 0));
        assertTrue(ScheduleController.inWindow(start, end, 6 * 60 + 59));
        assertFalse(ScheduleController.inWindow(start, end, 7 * 60));
        assertFalse(ScheduleController.inWindow(start, end, 12 * 60));
        assertTrue(ScheduleController.inWindow(start, end, 22 * 60));
    }

    @Test
    public void emptyWindow() {
        assertFalse(ScheduleController.inWindow(600, 600, 600));
    }

    @Test
    public void nextOccurrenceIsStrictlyInFuture() {
        long now = at(2026, 11, 28, 22, 0);
        assertEquals(at(2026, 11, 29, 22, 0), ScheduleController.nextOccurrence(22 * 60, now));
        assertEquals(at(2026, 11, 29, 7, 0), ScheduleController.nextOccurrence(7 * 60, now));
        assertEquals(at(2026, 11, 28, 22, 1), ScheduleController.nextOccurrence(22 * 60 + 1, now));
    }

    @Test
    public void nextOccurrenceAtMidnight() {
        long now = at(2026, 12, 31, 23, 30);
        assertEquals(at(2027, 1, 1, 0, 0), ScheduleController.nextOccurrence(0, now));
    }

    @Test
    public void nextBoundaryPicksNearest() {
        int start = 22 * 60, end = 7 * 60;
        assertEquals(at(2026, 11, 28, 22, 0),
                ScheduleController.nextBoundaryMillis(start, end, at(2026, 11, 28, 12, 0)));
        assertEquals(at(2026, 11, 29, 7, 0),
                ScheduleController.nextBoundaryMillis(start, end, at(2026, 11, 28, 23, 0)));
    }

    @Test
    public void nextOccurrenceAcrossDstChange() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
        // 29.03.2026 02:00 → 03:00 (переход на летнее время).
        long now = at(2026, 3, 28, 23, 0);
        assertEquals(at(2026, 3, 29, 7, 0), ScheduleController.nextOccurrence(7 * 60, now));
    }
}
