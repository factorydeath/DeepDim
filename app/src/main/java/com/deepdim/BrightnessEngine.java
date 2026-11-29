package com.deepdim;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Применяет и откатывает аппаратные слои: системную яркость, sysfs-подсветку
 * и системный Reduce Bright Colors (Extra Dim).
 *
 * <p>Один экземпляр на процесс со своим однопоточным исполнителем: сервис,
 * BootReceiver и откат при старте процесса идут через одну очередь, поэтому
 * журнал не могут одновременно менять два потока. Журнал исходных значений
 * пишется через {@code commit()} до изменения системной настройки и стирается
 * только после успешного отката.
 */
public final class BrightnessEngine {

    private static final String TAG = "DeepDim/Brightness";

    private static volatile BrightnessEngine sInstance;

    private final Context context;
    private final Prefs prefs;
    private final ExecutorService executor;

    private BrightnessEngine(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = Prefs.get(this.context);
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "deepdim-engine");
            t.setDaemon(true);
            return t;
        });
    }

    public static BrightnessEngine get(Context context) {
        BrightnessEngine e = sInstance;
        if (e == null) {
            synchronized (BrightnessEngine.class) {
                e = sInstance;
                if (e == null) {
                    e = new BrightnessEngine(context);
                    sInstance = e;
                }
            }
        }
        return e;
    }

    /** Выполнить задачу в очереди движка (фоновый поток). */
    public void execute(Runnable task) {
        executor.execute(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                Log.e(TAG, "engine task failed", t);
            }
        });
    }

    /**
     * Откат «хвостов» после смерти процесса, краша или перезагрузки: если журнал
     * грязный, значит системные слои остались применёнными, а вуали уже нет.
     */
    public void restoreStaleAsync() {
        execute(this::restoreStaleNow);
    }

    /** Синхронный вариант {@link #restoreStaleAsync()}; только из очереди движка. */
    public synchronized void restoreStaleNow() {
        if (!prefs.journalDirty()) return;
        Log.i(TAG, "restoreStale: откатываем системные слои после сбоя/перезагрузки");
        restoreAll();
    }

    public synchronized void applyAll(DimState state) {
        if (!state.enabled) {
            restoreAll();
            return;
        }

        // Root проверяется в момент применения: выдали или отозвали su — движок
        // сразу это видит.
        boolean root = RootShell.usable(context);
        int hw = SafetyPolicy.clampHw(state.hw);
        boolean useSysfs = root && prefs.sysfsEnabled() && !Backlight.nodes(false).isEmpty();

        if (state.hwEnabled) {
            if (useSysfs) {
                if (!"sysfs".equals(prefs.hwMethod())) restoreSystem(root);
                if (writeSysfs(hw)) {
                    prefs.setHwMethod("sysfs");
                } else {
                    restoreSysfs(root);
                    if (applySystem(hw, root)) prefs.setHwMethod("system");
                }
            } else {
                if ("sysfs".equals(prefs.hwMethod())) restoreSysfs(root);
                if (applySystem(hw, root)) prefs.setHwMethod("system");
            }
        } else {
            restoreSystem(root);
            restoreSysfs(root);
            prefs.setHwMethod("");
        }

        int extra = SafetyPolicy.clampExtra(state.extra);
        if (state.extraEnabled && root && extra > 0) {
            applyExtra(extra);
        } else {
            restoreExtra(root);
        }
    }

    public synchronized void restoreAll() {
        boolean root = prefs.journalDirty() && RootShell.usable(context);
        restoreSystem(root);
        restoreSysfs(root);
        restoreExtra(root);
        if (prefs.origSys() < 0 && prefs.origSysfs().isEmpty()) prefs.setHwMethod("");
    }

    // ------------------------------------------------------------ system

    /** Сохраняет исходную яркость в журнал. false — записать журнал не удалось. */
    private boolean captureSystem() {
        if (prefs.origSys() >= 0) return true;
        ContentResolver cr = context.getContentResolver();
        try {
            int brightness = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS);
            int mode = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            boolean ok = prefs.setOrigSys(clamp(brightness, 0, 255), mode);
            Log.d(TAG, "captured system brightness=" + brightness + " mode=" + mode + " ok=" + ok);
            return ok;
        } catch (Settings.SettingNotFoundException e) {
            Log.w(TAG, "captureSystem: нет screen_brightness, не трогаем яркость");
            return false;
        }
    }

    /**
     * Пишет яркость одним способом: WRITE_SETTINGS, если оно выдано, иначе
     * через root. На Android 16.1+ дополнительно сообщает значение
     * DisplayManager — это отдельная шкала (проценты), которая умеет Even Dimmer.
     */
    private boolean applySystem(int percent, boolean root) {
        percent = SafetyPolicy.clampHw(percent);
        boolean canWrite = Settings.System.canWrite(context);
        if (!canWrite && !root) return false;
        if (!captureSystem()) return false;
        int value = Math.round(percent * 255f / 100f);

        boolean ok = false;
        if (canWrite) {
            try {
                ContentResolver cr = context.getContentResolver();
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, value);
                ok = true;
            } catch (Throwable t) {
                Log.w(TAG, "write settings failed", t);
            }
        }
        if (!ok && root) {
            ok = RootShell.run("settings put system screen_brightness_mode 0\n"
                    + "settings put system screen_brightness " + value, 9000).ok();
        }
        if (ok) tryDisplayManagerPercent(percent);
        Log.d(TAG, "applySystem percent=" + percent + " value=" + value + " ok=" + ok);
        return ok;
    }

    private void restoreSystem(boolean root) {
        int original = prefs.origSys();
        if (original < 0) return;
        int mode = prefs.origMode();
        if (mode != Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) {
            mode = Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL;
        }

        // Возвращаем и значение, и режим: при исходном авто-режиме ручная
        // яркость тоже должна вернуться, иначе при выключении авто останется 0.
        boolean ok = false;
        if (Settings.System.canWrite(context)) {
            try {
                ContentResolver cr = context.getContentResolver();
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, original);
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, mode);
                ok = true;
            } catch (Throwable t) {
                Log.w(TAG, "restore settings failed", t);
            }
        }
        if (!ok && root) {
            ok = RootShell.run("settings put system screen_brightness " + original + "\n"
                    + "settings put system screen_brightness_mode " + mode, 9000).ok();
        }
        if (ok && mode == Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) {
            tryDisplayManagerPercent(Math.round(original * 100f / 255f));
        }

        // Журнал стираем только после успешного отката: иначе исходная яркость
        // потеряется и экран останется у минимума.
        if (ok) prefs.setOrigSys(-1, -1);
        Log.d(TAG, "restoreSystem original=" + original + " mode=" + mode + " ok=" + ok);
    }

    /** DisplayManager.setBrightness/getBrightness появились в Android 16.1 (API 36.1), а не в 36.0. */
    static boolean displayManagerBrightnessSupported() {
        return Build.VERSION.SDK_INT >= 36
                && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1;
    }

    @SuppressLint("NewApi") // проверено в displayManagerBrightnessSupported()
    private void tryDisplayManagerPercent(int percent) {
        if (!displayManagerBrightnessSupported()) return;
        try {
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;
            dm.setBrightness(Display.DEFAULT_DISPLAY, clamp(percent, 0, 100),
                    DisplayManager.BRIGHTNESS_UNIT_PERCENTAGE);
        } catch (Throwable t) {
            Log.d(TAG, "DisplayManager.setBrightness недоступен: " + t);
        }
    }

    @SuppressLint("NewApi") // проверено в displayManagerBrightnessSupported()
    public String readSystemInfo() {
        ContentResolver cr = context.getContentResolver();
        int brightness = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1);
        int mode = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, -1);
        String dm = "";
        if (displayManagerBrightnessSupported()) {
            try {
                DisplayManager manager = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
                if (manager != null) {
                    float p = manager.getBrightness(Display.DEFAULT_DISPLAY,
                            DisplayManager.BRIGHTNESS_UNIT_PERCENTAGE);
                    dm = ", display=" + p + "%";
                }
            } catch (Throwable ignored) {
            }
        }
        return "screen_brightness=" + brightness + ", mode=" + mode + dm;
    }

    // ------------------------------------------------------------- sysfs

    private boolean captureSysfs() {
        if (!prefs.origSysfs().isEmpty()) return true;
        List<Backlight.Node> nodes = Backlight.nodes(true);
        if (nodes.isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject();
            for (Backlight.Node n : nodes) {
                obj.put(n.path, n.current);
            }
            boolean ok = prefs.setOrigSysfs(obj.toString());
            Log.d(TAG, "captured sysfs " + obj + " ok=" + ok);
            return ok;
        } catch (Exception e) {
            Log.w(TAG, "captureSysfs", e);
            return false;
        }
    }

    private boolean writeSysfs(int percent) {
        List<Backlight.Node> nodes = Backlight.nodes(false);
        if (nodes.isEmpty()) return false;
        if (!captureSysfs()) return false;
        int success = 0;
        for (Backlight.Node n : nodes) {
            int got = Backlight.write(n.path, n.max, percent);
            if (got >= 0) success++;
        }
        Log.d(TAG, "writeSysfs " + percent + "% success=" + success + "/" + nodes.size());
        return success > 0;
    }

    private void restoreSysfs(boolean root) {
        String raw = prefs.origSysfs();
        if (raw == null || raw.isEmpty() || !root) return;
        try {
            JSONObject obj = new JSONObject(raw);
            List<Backlight.Node> nodes = Backlight.nodes(false);
            if (nodes.isEmpty()) return; // не смогли прочитать узлы — журнал не трогаем
            Iterator<String> keys = obj.keys();
            boolean allOk = true;
            while (keys.hasNext()) {
                String path = keys.next();
                int value = obj.getInt(path);
                boolean known = false;
                for (Backlight.Node n : nodes) {
                    if (n.path.equals(path)) {
                        known = true;
                        break;
                    }
                }
                if (!known) continue; // узел исчез (другое ядро) — восстанавливать некуда
                if (Backlight.writeRaw(path, value) < 0) allOk = false;
            }
            if (allOk) prefs.setOrigSysfs("");
        } catch (Exception e) {
            Log.w(TAG, "restoreSysfs", e);
        }
    }

    // ------------------------------------------------------------- extra

    /**
     * Сохраняет исходное состояние Extra Dim. Если прочитать его не удалось,
     * журнал не пишется и слой не применяется: иначе откат выключил бы
     * Extra Dim, который пользователь включал сам.
     */
    private boolean captureExtra() {
        if (!prefs.origExtraLevel().isEmpty()) return true;
        RootShell.Result r = RootShell.run(
                "echo ACT=$(settings get secure reduce_bright_colors_activated)\n"
                        + "echo LVL=$(settings get secure reduce_bright_colors_level)",
                9000);
        if (!r.ok()) return false;
        String act = null;
        String lvl = null;
        for (String line : r.out.split("\n")) {
            line = line.trim();
            if (line.startsWith("ACT=")) act = line.substring(4).trim();
            if (line.startsWith("LVL=")) lvl = line.substring(4).trim();
        }
        if (act == null || lvl == null) return false;
        if (!act.equals("0") && !act.equals("1") && !act.equals("null")) return false;
        if ("null".equals(act)) act = "0";
        if (lvl.isEmpty()) lvl = "null";
        if (!"null".equals(lvl) && !lvl.matches("\\d{1,3}")) return false;
        boolean ok = prefs.setOrigExtra(lvl, act);
        Log.d(TAG, "captured extra act=" + act + " level=" + lvl + " ok=" + ok);
        return ok;
    }

    private boolean applyExtra(int level) {
        if (!captureExtra()) {
            Log.w(TAG, "applyExtra: не удалось прочитать исходный Extra Dim, слой не применяем");
            return false;
        }
        level = SafetyPolicy.clampExtra(level);
        RootShell.Result r = RootShell.run(
                "settings put secure reduce_bright_colors_level " + level + "\n"
                        + "settings put secure reduce_bright_colors_activated 1\n"
                        + "settings get secure reduce_bright_colors_activated",
                9000);
        String last = "";
        String[] lines = r.out.split("\n");
        if (lines.length > 0) last = lines[lines.length - 1].trim();
        boolean ok = "1".equals(last);
        Log.d(TAG, "applyExtra level=" + level + " ok=" + ok);
        return ok;
    }

    private void restoreExtra(boolean root) {
        String level = prefs.origExtraLevel();
        if (level == null || level.isEmpty() || !root) return;
        String act = prefs.origExtraActivated();
        StringBuilder cmd = new StringBuilder();
        if (!"null".equals(level)) {
            cmd.append("settings put secure reduce_bright_colors_level ").append(level).append('\n');
        }
        cmd.append("settings put secure reduce_bright_colors_activated ")
                .append("1".equals(act) ? "1" : "0");
        RootShell.Result r = RootShell.run(cmd.toString(), 9000);
        if (r.ok()) prefs.setOrigExtra("", "");
        Log.d(TAG, "restoreExtra act=" + act + " level=" + level + " ok=" + r.ok());
    }

    /** Только из фонового потока. */
    public String readExtraInfo() {
        if (!RootShell.usable(context)) return context.getString(R.string.diag_secure_no_root);
        RootShell.Result r = RootShell.run(
                "echo -n 'activated='; settings get secure reduce_bright_colors_activated\n"
                        + "echo -n 'level='; settings get secure reduce_bright_colors_level",
                9000);
        return r.out.replace('\n', ' ');
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
