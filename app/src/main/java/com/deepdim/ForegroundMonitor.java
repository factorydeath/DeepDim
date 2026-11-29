package com.deepdim;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;

/**
 * Определяет активное приложение для правил.
 *
 * <p>Если включена служба доступности, пакет приходит из её событий
 * TYPE_WINDOW_STATE_CHANGED — без опроса и без доступа к статистике. Иначе
 * раз в 2,5 с опрашивается UsageStats на фоновом потоке (IPC не блокирует
 * главный поток); результат доставляется на главный поток.
 */
public final class ForegroundMonitor {

    public interface Callback {
        void onForeground(String pkg);
    }

    private static final long POLL_MS = 2500L;
    private static final long QUERY_WINDOW_MS = 8000L;

    private static volatile ForegroundMonitor sActive;

    private final Context context;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final UsageStatsManager usage;
    private HandlerThread thread;
    private Handler background;
    private volatile boolean running;
    private String lastPackage = "";

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            if (!VolumeKeyService.overlayConnected()) {
                String pkg = query();
                if (pkg != null) main.post(() -> deliver(pkg));
            }
            Handler h = background;
            if (running && h != null) h.postDelayed(this, POLL_MS);
        }
    };

    public ForegroundMonitor(Context context, Callback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
        this.usage = (UsageStatsManager) this.context.getSystemService(Context.USAGE_STATS_SERVICE);
    }

    /** Событие от службы доступности: на экране новое окно приложения {@code pkg}. */
    public static void onWindowStateChanged(String pkg) {
        ForegroundMonitor m = sActive;
        if (m == null || pkg == null || pkg.isEmpty()) return;
        if (m.isTransient(pkg)) return;
        m.main.post(() -> m.deliver(pkg));
    }

    /** Есть ли хоть один источник активного приложения. */
    public boolean hasPermission() {
        return VolumeKeyService.overlayConnected() || hasUsageAccess();
    }

    private boolean hasUsageAccess() {
        return usageAccessGranted(context);
    }

    /** Выдан ли доступ к статистике использования (app-op GET_USAGE_STATS). */
    @SuppressWarnings("deprecation") // checkOpNoThrow — единственный вариант до API 29
    public static boolean usageAccessGranted(Context context) {
        try {
            AppOpsManager ops = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode = android.os.Build.VERSION.SDK_INT >= 29
                    ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                            Process.myUid(), context.getPackageName())
                    : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                            Process.myUid(), context.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    public void start() {
        if (running || !hasPermission()) return;
        running = true;
        lastPackage = "";
        sActive = this;
        if (usage != null && hasUsageAccess()) {
            thread = new HandlerThread("deepdim-foreground");
            thread.start();
            background = new Handler(thread.getLooper());
            background.post(tick);
        }
    }

    public void stop() {
        running = false;
        if (sActive == this) sActive = null;
        if (background != null) background.removeCallbacks(tick);
        background = null;
        if (thread != null) thread.quitSafely();
        thread = null;
    }

    private void deliver(String pkg) {
        if (!running || pkg.equals(lastPackage)) return;
        lastPackage = pkg;
        callback.onForeground(pkg);
    }

    /** Окна, которые не меняют активное приложение: шторка и клавиатура. */
    private boolean isTransient(String pkg) {
        if ("com.android.systemui".equals(pkg)) return true;
        try {
            String ime = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.DEFAULT_INPUT_METHOD);
            ComponentName cn = ime == null ? null : ComponentName.unflattenFromString(ime);
            return cn != null && pkg.equals(cn.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** Только с фонового потока. */
    private String query() {
        if (usage == null) return null;
        long now = System.currentTimeMillis();
        try {
            UsageEvents events = usage.queryEvents(now - QUERY_WINDOW_MS, now);
            if (events == null) return null;
            UsageEvents.Event event = new UsageEvents.Event();
            String pkg = null;
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                // MOVE_TO_FOREGROUND — устаревшее имя той же константы (1).
                if (event.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                    pkg = event.getPackageName();
                }
            }
            return pkg;
        } catch (Throwable t) {
            return null;
        }
    }
}
