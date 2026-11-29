package com.deepdim;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.Calendar;
import java.util.Locale;

/**
 * Ночное окно: вычисление границ и будильник на ближайшей границе.
 *
 * <p>С разрешением «Точные будильники» ставится setExactAndAllowWhileIdle —
 * точный будильник срабатывает в Doze и разрешает запуск foreground-сервиса
 * из фона. Без разрешения (на Android 14+ оно по умолчанию не выдано)
 * ставится неточный будильник; если система не даст запустить сервис из фона,
 * {@link ScheduleReceiver} покажет уведомление «нажмите, чтобы включить ночь»,
 * а главный экран предупреждает об этом заранее.
 */
public final class ScheduleController {

    public static final String ACTION_ALARM = "com.deepdim.action.SCHEDULE_ALARM";
    private static final int REQUEST_CODE = 0x0D1A;
    private static final int NOTIFICATION_TAP = 0x0D1E;

    private ScheduleController() {
    }

    public static boolean inWindow(Prefs p, long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        int minutes = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        return inWindow(p.scheduleStart(), p.scheduleEnd(), minutes);
    }

    /** Окно [start, end) в минутах от полуночи; если start > end, окно переходит через полночь. */
    public static boolean inWindow(int start, int end, int minutes) {
        if (start == end) return false;
        if (start < end) return minutes >= start && minutes < end;
        return minutes >= start || minutes < end;
    }

    /** Ближайшая точка старта или конца окна. */
    public static long nextBoundaryMillis(Prefs p, long now) {
        return nextBoundaryMillis(p.scheduleStart(), p.scheduleEnd(), now);
    }

    static long nextBoundaryMillis(int start, int end, long now) {
        return Math.min(nextOccurrence(start, now), nextOccurrence(end, now));
    }

    /** Конец текущего ночного окна (или 0, если мы не в нём). */
    public static long currentWindowEndMillis(Prefs p, long now) {
        if (!inWindow(p, now)) return 0L;
        long end = nextOccurrence(p.scheduleEnd(), now);
        return end > now ? end : 0L;
    }

    /** Ближайший момент строго после {@code now}, когда часы покажут {@code minutes}. */
    static long nextOccurrence(int minutes, long now) {
        Calendar base = Calendar.getInstance();
        base.setTimeInMillis(now);
        long best = Long.MAX_VALUE;
        // -1..2 дня: переходы на летнее время сдвигают сутки на час.
        for (int offset = -1; offset <= 2; offset++) {
            Calendar c = (Calendar) base.clone();
            c.add(Calendar.DAY_OF_YEAR, offset);
            c.set(Calendar.HOUR_OF_DAY, minutes / 60);
            c.set(Calendar.MINUTE, minutes % 60);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            long t = c.getTimeInMillis();
            if (t > now && t < best) best = t;
        }
        return best == Long.MAX_VALUE ? now + 24L * 60L * 60L * 1000L : best;
    }

    private static PendingIntent alarmIntent(Context context) {
        Intent intent = new Intent(context, ScheduleReceiver.class).setAction(ACTION_ALARM);
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static void scheduleNext(Context context) {
        Prefs p = Prefs.get(context);
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        PendingIntent pi = alarmIntent(context);

        if (!p.scheduleEnabled()) {
            am.cancel(pi);
            return;
        }

        long at = nextBoundaryMillis(p, System.currentTimeMillis());
        try {
            if (exactAlarmsAllowed(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Throwable t) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void cancel(Context context) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am != null) am.cancel(alarmIntent(context));
    }

    public static boolean exactAlarmsAllowed(Context context) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = context.getSystemService(AlarmManager.class);
        return am != null && am.canScheduleExactAlarms();
    }

    /**
     * Система не дала запустить сервис из фона (неточный будильник на
     * Android 12+). Нажатие на уведомление — действие пользователя, после
     * которого запуск разрешён.
     */
    static void notifyNeedsTap(Context context) {
        try {
            App.createChannel(context);
            PendingIntent tap = PendingIntent.getForegroundService(context, NOTIFICATION_TAP,
                    new Intent(context, DimService.class).setAction(DimService.ACTION_SCHEDULE),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(context, App.CHANNEL_DIM)
                    .setSmallIcon(R.drawable.ic_moon)
                    .setContentTitle(context.getString(R.string.schedule_tap_title))
                    .setContentText(context.getString(R.string.schedule_tap_text))
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(context.getString(R.string.schedule_tap_text)))
                    .setContentIntent(tap)
                    .setAutoCancel(true)
                    .build();
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION_TAP, n);
        } catch (Throwable ignored) {
        }
    }

    public static String format(int minutes) {
        return String.format(Locale.getDefault(), "%02d:%02d", minutes / 60, minutes % 60);
    }
}
