package com.deepdim;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Ядро: состояние, слои, расписание, уведомление, мониторинг приложений. */
public final class DimService extends Service {

    private static final String TAG = "DeepDim/Service";

    public static final String ACTION_START = "com.deepdim.action.START";
    public static final String ACTION_ENABLE = "com.deepdim.action.ENABLE";
    public static final String ACTION_DISABLE = "com.deepdim.action.DISABLE";
    public static final String ACTION_TOGGLE = "com.deepdim.action.TOGGLE";
    public static final String ACTION_PRESET = "com.deepdim.action.PRESET";
    public static final String ACTION_NUDGE = "com.deepdim.action.NUDGE";
    public static final String ACTION_SCHEDULE = "com.deepdim.action.SCHEDULE";
    public static final String ACTION_RESTORE = "com.deepdim.action.RESTORE";
    public static final String ACTION_SLEEP = "com.deepdim.action.SLEEP";
    private static final String ACTION_SLEEP_DONE = "com.deepdim.action.SLEEP_DONE";
    private static final String ACTION_KEEP = "com.deepdim.action.KEEP";
    public static final String EXTRA_PRESET = "preset";
    public static final String EXTRA_DELTA = "delta";
    public static final String EXTRA_MINUTES = "minutes";

    private static final int NOTIFICATION_ID = 0x0D1D;
    private static final int REQ_DISABLE = 11;
    private static final int REQ_MINUS = 12;
    private static final int REQ_PLUS = 13;
    private static final int REQ_SLEEP = 14;

    /** Задержка обновления уведомления, плитки и виджетов: NotificationManager режет частоту. */
    private static final long SYSTEM_UI_DEBOUNCE_MS = 400L;

    public interface Listener {
        void onStateChanged(DimState state);
    }

    public final class LocalBinder extends Binder {
        public DimService service() {
            return DimService.this;
        }
    }

    private static volatile DimService sInstance;

    private final LocalBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final DimState state = new DimState();

    private Prefs prefs;
    private OverlayController overlay;
    private BrightnessEngine engine;
    private ForegroundMonitor monitor;
    private BroadcastReceiver screenReceiver;

    private boolean screenOn = true;
    private boolean foregroundStarted;
    private boolean evaluatingSchedule;
    private boolean stopping;
    private boolean warnedTooDark;
    private boolean started;
    private int confirmLeft;
    private boolean deepConfirmed;
    private DimState lastSafeState;

    private final Runnable scheduleApplyRunnable = new Runnable() {
        @Override
        public void run() {
            final DimState snapshot = state.copy();
            final boolean cleanShots = prefs.cleanScreenshots();
            engine.execute(() -> {
                try {
                    engine.applyAll(LayerPlan.applied(snapshot, cleanShots,
                            RootShell.usable(DimService.this)));
                } catch (Throwable t) {
                    Log.e(TAG, "applyAll failed", t);
                }
                if (!snapshot.enabled) {
                    main.post(DimService.this::maybeStopIfIdle);
                }
            });
        }
    };

    /** Уведомление, плитка и виджеты обновляются с задержкой, а не на каждый тик регулятора. */
    private final Runnable systemUiRunnable = () -> {
        updateNotification();
        updateTile();
        WidgetHelper.refreshAll(this);
    };

    /**
     * Только обновляет обратный отсчёт в уведомлении. Само срабатывание таймера
     * сна — через AlarmManager (ACTION_SLEEP_DONE): в глубоком сне Handler стоит.
     */
    private final Runnable sleepUiRunnable = new Runnable() {
        @Override
        public void run() {
            long until = prefs.sleepUntil();
            if (until <= 0L) return;
            long now = System.currentTimeMillis();
            if (until <= now) {
                finishSleepTimer();
                return;
            }
            updateNotification();
            main.postDelayed(this, Math.min(60000L, Math.max(1000L, until - now + 120L)));
        }
    };

    // ------------------------------------------------------------ lifecycle

    public static DimService peek() {
        return sInstance;
    }

    public static boolean isActive() {
        DimService s = sInstance;
        return s != null && s.state.enabled;
    }

    public static void startAction(Context context, String action) {
        Intent intent = new Intent(context, DimService.class).setAction(action);
        launch(context, intent, !ACTION_DISABLE.equals(action) && !ACTION_RESTORE.equals(action));
    }

    public static void startPreset(Context context, String preset) {
        Intent intent = new Intent(context, DimService.class)
                .setAction(ACTION_PRESET)
                .putExtra(EXTRA_PRESET, preset);
        launch(context, intent, true);
    }

    public static void startNudge(Context context, int delta) {
        Intent intent = new Intent(context, DimService.class)
                .setAction(ACTION_NUDGE)
                .putExtra(EXTRA_DELTA, delta);
        launch(context, intent, true);
    }

    public static void startSleep(Context context, int minutes) {
        Intent intent = new Intent(context, DimService.class)
                .setAction(ACTION_SLEEP)
                .putExtra(EXTRA_MINUTES, minutes);
        launch(context, intent, false);
    }

    /** @return false, если система не дала запустить сервис (например, FGS из фона). */
    static boolean launch(Context context, Intent intent, boolean foreground) {
        try {
            if (foreground) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "launch failed", t);
            try {
                context.startService(intent);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static void onAccessibilityChanged() {
        DimService s = sInstance;
        if (s != null) s.main.post(s::syncOverlay);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        prefs = Prefs.get(this);
        engine = BrightnessEngine.get(this);
        overlay = new OverlayController(this, false);
        App.createChannel(this);
        copyPrefsToState();

        long sleepUntil = prefs.sleepUntil();
        if (state.enabled && sleepUntil > 0L && sleepUntil <= System.currentTimeMillis()) {
            state.enabled = false;
            prefs.setEnabled(false);
            clearSleepTimer();
        }

        if (state.enabled) {
            if (!canDim()) {
                state.enabled = false;
                prefs.setEnabled(false);
            } else {
                ensureForeground();
                scheduleSleepUi();
                main.post(() -> {
                    syncOverlay();
                    startMonitorIfNeeded();
                    scheduleApply(0);
                    render();
                });
            }
        }

        registerScreenReceiver();
        if (prefs.scheduleEnabled()) main.post(this::evaluateSchedule);
        Log.i(TAG, "service created, enabled=" + state.enabled);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        started = true;
        String action = intent != null && intent.getAction() != null
                ? intent.getAction() : ACTION_START;

        // Сервис мог быть запущен через startForegroundService (виджет, ярлык,
        // плитка): startForeground() обязателен для любого действия. В конце
        // команды, если затемнение выключено, foreground снимается.
        ensureForeground();

        switch (action) {
            case ACTION_ENABLE:
                setEnabled(true);
                break;
            case ACTION_DISABLE:
                setEnabled(false);
                break;
            case ACTION_TOGGLE:
                setEnabled(!state.enabled);
                break;
            case ACTION_PRESET:
                applyPreset(Preset.byId(intent != null
                        ? intent.getStringExtra(EXTRA_PRESET) : "night").id);
                break;
            case ACTION_NUDGE:
                nudgeDim(intent != null ? intent.getIntExtra(EXTRA_DELTA, 0) : 0);
                break;
            case ACTION_SCHEDULE:
                evaluateSchedule();
                break;
            case ACTION_RESTORE:
                restoreNow();
                break;
            case ACTION_SLEEP:
                setSleepTimer(intent != null ? intent.getIntExtra(EXTRA_MINUTES, 0) : 0);
                break;
            case ACTION_SLEEP_DONE:
                if (prefs.sleepUntil() > 0L
                        && prefs.sleepUntil() <= System.currentTimeMillis() + 1500L) {
                    finishSleepTimer();
                }
                break;
            case ACTION_KEEP:
                break;
            case ACTION_START:
            default:
                applyCurrentState();
                break;
        }

        if (prefs.scheduleEnabled()) ScheduleController.scheduleNext(this);
        // Ничего не затемняем — не висим в foreground с уведомлением «активно»
        // (кнопки ± виджета при выключенном затемнении, пресет без разрешения).
        if (!state.enabled) {
            stopForegroundNow();
            maybeStopIfIdle();
        }
        // START_STICKY: после убийства процесса система поднимет сервис снова, и он
        // либо вернёт затемнение, либо (если оно выключено) просто остановится.
        // Системные слои к этому моменту уже откатил App.onCreate().
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // Активное затемнение не должно зависеть от того, открыт ли экран
        // приложения: закрепляем сервис как запущенный.
        if (state.enabled) ensureStarted();
        else maybeStopIfIdle();
        return false;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (overlay != null) overlay.onConfigurationChanged();
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "service destroy, enabled=" + state.enabled);
        stopping = true;
        sInstance = null;
        main.removeCallbacksAndMessages(null);
        if (screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Throwable ignored) {
            }
            screenReceiver = null;
        }
        if (monitor != null) monitor.stop();
        if (overlay != null) overlay.destroy();
        OverlayController a11y = VolumeKeyService.overlay();
        if (a11y != null) {
            a11y.hideDim();
            a11y.setHandleWanted(false);
            a11y.hideConfirm();
        }
        cancelSleepAlarm();

        state.enabled = false;
        prefs.setEnabled(false);
        // Ночь, прерванная уничтожением сервиса, не должна блокировать
        // расписание до конца окна.
        prefs.setScheduleActive(false);
        if (engine != null) {
            final BrightnessEngine e = engine;
            e.execute(e::restoreAll);
        }
        super.onDestroy();
    }

    // -------------------------------------------------------------- public

    /** Снимок состояния. Только с главного потока. */
    public DimState getState() {
        return state.copy();
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void setEnabled(boolean enabled) {
        if (enabled) {
            if (state.enabled) {
                ensureForeground();
                return;
            }
            if (!canDim()) {
                toast(getString(prefs.cleanScreenshots()
                        ? R.string.clean_shots_need_access : R.string.toast_overlay_needed));
                prefs.setEnabled(false);
                state.enabled = false;
                stopForegroundNow();
                render();
                maybeStopIfIdle();
                return;
            }
            long sleepUntil = prefs.sleepUntil();
            if (sleepUntil > 0L && sleepUntil <= System.currentTimeMillis()) {
                clearSleepTimer();
            }
            state.enabled = true;
            long now = System.currentTimeMillis();
            if (prefs.scheduleEnabled() && !prefs.scheduleActive()
                    && ScheduleController.inWindow(prefs, now)) {
                // Ручное включение внутри окна откладывает ночной профиль до конца
                // окна — главный экран показывает это явно.
                long end = ScheduleController.currentWindowEndMillis(prefs, now);
                if (end > 0) prefs.setScheduleSnoozeUntil(end);
            }
            ensureForeground();
            ensureStarted();
            scheduleSleepUi();
            syncOverlay();
            startMonitorIfNeeded();
            scheduleApply(60);
            persistAll();
            render();
        } else {
            boolean was = state.enabled;
            state.enabled = false;
            state.appBoost = 0;
            state.appWarm = 0;
            state.activePackage = "";
            clearSleepTimer();
            if (prefs.scheduleActive()) {
                prefs.setScheduleActive(false);
                long end = ScheduleController.currentWindowEndMillis(prefs, System.currentTimeMillis());
                prefs.setScheduleSnoozeUntil(end > 0 ? end : System.currentTimeMillis());
            }
            if (monitor != null) monitor.stop();
            syncOverlay();
            stopForegroundNow();
            main.removeCallbacks(scheduleApplyRunnable);
            scheduleApply(0);
            persistAll();
            render();
            if (!was) maybeStopIfIdle();
        }
    }

    public void setDim(int value) {
        int clamped = clamp(value, 0, SafetyPolicy.VEIL_MAX);
        if (clamped == state.dim) return;
        state.dim = clamped;
        prefs.setDim(clamped);
        prefs.setLastPreset("");
        if (clamped >= 88 && !warnedTooDark) {
            warnedTooDark = true;
            toast(getString(R.string.toast_too_dark));
        }
        if (clamped < 80) warnedTooDark = false;
        syncOverlay();
        if (prefs.cleanScreenshots()) scheduleApply(120);
        render();
    }

    public void setWarmth(int value) {
        int clamped = clamp(value, 0, 100);
        if (state.warmth == clamped) return;
        state.warmth = clamped;
        prefs.setWarmth(clamped);
        prefs.setLastPreset("");
        syncOverlay();
        render();
    }

    public void setWarmEnabled(boolean enabled) {
        state.warmEnabled = enabled;
        prefs.setWarmEnabled(enabled);
        prefs.setLastPreset("");
        syncOverlay();
        render();
    }

    public void setHwEnabled(boolean enabled) {
        state.hwEnabled = enabled;
        prefs.setHwEnabled(enabled);
        prefs.setLastPreset("");
        scheduleApply(40);
        render();
    }

    public void setHw(int value) {
        int clamped = SafetyPolicy.clampHw(value);
        if (state.hw == clamped) return;
        state.hw = clamped;
        prefs.setHw(clamped);
        prefs.setLastPreset("");
        scheduleApply(140);
        render();
    }

    public void setExtraEnabled(boolean enabled) {
        state.extraEnabled = enabled;
        prefs.setExtraEnabled(enabled);
        prefs.setLastPreset("");
        scheduleApply(40);
        render();
    }

    public void setExtra(int value) {
        int clamped = SafetyPolicy.clampExtra(value);
        if (state.extra == clamped) return;
        state.extra = clamped;
        prefs.setExtra(clamped);
        prefs.setLastPreset("");
        scheduleApply(140);
        render();
    }

    public void applyPreset(String id) {
        Preset preset = Preset.byId(id);
        if (!preset.on) {
            prefs.setLastPreset(preset.id);
            setEnabled(false);
            return;
        }
        if (!canDim()) {
            toast(getString(prefs.cleanScreenshots()
                    ? R.string.clean_shots_need_access : R.string.toast_overlay_needed));
            return;
        }
        state.dim = preset.dim;
        state.warmth = preset.warmth;
        state.warmEnabled = preset.warmEnabled;
        state.hwEnabled = preset.hwEnabled;
        state.hw = SafetyPolicy.clampHw(preset.hw);
        state.extraEnabled = preset.extraEnabled();
        state.extra = SafetyPolicy.clampExtra(preset.extra);
        prefs.setLastPreset(preset.id);
        if (preset.dim >= 88) toast(getString(R.string.toast_too_dark));
        if (state.enabled) {
            syncOverlay();
            scheduleApply(60);
            persistAll();
            render();
        } else {
            persistAll();
            setEnabled(true);
        }
    }

    public void nudgeDim(int delta) {
        if (!state.enabled) return;
        setDim(state.dim + delta);
    }

    public void setSleepTimer(int minutes) {
        if (minutes <= 0) {
            cancelSleepTimer();
            return;
        }
        if (!state.enabled) {
            toast(getString(R.string.sleep_need_active));
            maybeStopIfIdle();
            return;
        }
        ensureForeground();
        long until = System.currentTimeMillis() + minutes * 60000L;
        prefs.setSleepUntil(until);
        prefs.setSleepMinutes(minutes);
        scheduleSleepAlarm(until);
        scheduleSleepUi();
        toast(getString(R.string.sleep_set, minutes));
        render();
    }

    public void cancelSleepTimer() {
        clearSleepTimer();
        toast(getString(R.string.sleep_cancelled));
        render();
    }

    private void clearSleepTimer() {
        prefs.setSleepUntil(0L);
        prefs.setSleepMinutes(0);
        main.removeCallbacks(sleepUiRunnable);
        cancelSleepAlarm();
    }

    private void finishSleepTimer() {
        clearSleepTimer();
        if (state.enabled) {
            setEnabled(false);
            toast(getString(R.string.sleep_done));
        } else {
            stopForegroundNow();
            maybeStopIfIdle();
        }
        render();
    }

    private void scheduleSleepUi() {
        main.removeCallbacks(sleepUiRunnable);
        if (prefs.sleepUntil() > 0L) main.post(sleepUiRunnable);
    }

    private PendingIntent sleepPendingIntent() {
        return PendingIntent.getService(this, REQ_SLEEP,
                new Intent(this, DimService.class).setAction(ACTION_SLEEP_DONE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Будильник срабатывает и в глубоком сне, в отличие от Handler.postDelayed. */
    private void scheduleSleepAlarm(long at) {
        AlarmManager am = getSystemService(AlarmManager.class);
        if (am == null) return;
        PendingIntent pi = sleepPendingIntent();
        try {
            if (ScheduleController.exactAlarmsAllowed(this)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Throwable t) {
            Log.w(TAG, "sleep alarm failed", t);
        }
    }

    private void cancelSleepAlarm() {
        AlarmManager am = getSystemService(AlarmManager.class);
        if (am != null) am.cancel(sleepPendingIntent());
    }

    public void setShowHandle(boolean show) {
        prefs.setShowHandle(show);
        syncOverlay();
    }

    public void setSysfsEnabled(boolean enabled) {
        prefs.setSysfsEnabled(enabled);
        if (enabled) Backlight.invalidate();
        scheduleApply(0);
    }

    public void rulesChanged() {
        startMonitorIfNeeded();
        String pkg = state.activePackage;
        if (pkg != null && !pkg.isEmpty()) onForegroundApp(pkg);
        render();
    }

    public void onScheduleChanged() {
        ScheduleController.scheduleNext(this);
        evaluateSchedule();
        if (!state.enabled) maybeStopIfIdle();
    }

    public void restoreNow() {
        setEnabled(false);
    }

    public void refreshOverlay() {
        syncOverlay();
    }

    /** Режим чистых скриншотов: вуаль скрыта, диммирование идёт через яркость и Extra Dim. */
    public void onCleanScreenshotsChanged() {
        syncOverlay();
        scheduleApply(0);
        render();
    }

    // ------------------------------------------------------------- internals

    private void applyCurrentState() {
        if (state.enabled) {
            if (!canDim()) {
                state.enabled = false;
                prefs.setEnabled(false);
                toast(getString(R.string.toast_overlay_needed));
                stopForegroundNow();
                maybeStopIfIdle();
                return;
            }
            ensureForeground();
            syncOverlay();
            startMonitorIfNeeded();
            scheduleApply(0);
            render();
        } else {
            syncOverlay();
            scheduleApply(0);
            stopForegroundNow();
            maybeStopIfIdle();
        }
    }

    private void copyPrefsToState() {
        DimState p = DimState.fromPrefs(this);
        state.enabled = p.enabled;
        state.dim = p.dim;
        state.warmth = p.warmth;
        state.warmEnabled = p.warmEnabled;
        state.hwEnabled = p.hwEnabled;
        state.hw = p.hw;
        state.extraEnabled = p.extraEnabled;
        state.extra = p.extra;
    }

    private void persistAll() {
        prefs.setEnabled(state.enabled);
        prefs.setDim(state.dim);
        prefs.setWarmth(state.warmth);
        prefs.setWarmEnabled(state.warmEnabled);
        prefs.setHwEnabled(state.hwEnabled);
        prefs.setHw(state.hw);
        prefs.setExtraEnabled(state.extraEnabled);
        prefs.setExtra(state.extra);
    }

    /**
     * Единственное место, где показывается вуаль. С подключённой службой
     * доступности она живёт в её доверенном окне (поверх системных панелей),
     * иначе — в обычном overlay, ограниченном 80% на Android 12+. Кнопка сброса
     * и плашка подтверждения всегда в том же окне, что и вуаль, — поверх неё.
     */
    private void syncOverlay() {
        if (overlay == null) return;
        OverlayController a11y = VolumeKeyService.overlay();
        OverlayController target = a11y != null ? a11y : overlay;
        OverlayController other = target == overlay ? a11y : overlay;
        if (other != null) {
            other.hideDim();
            other.setHandleWanted(false);
            other.hideConfirm();
        }

        boolean active = state.enabled && screenOn;
        if (!active) {
            target.hideDim();
            target.setHandleWanted(false);
            target.hideConfirm();
            return;
        }

        boolean ok = true;
        if (prefs.cleanScreenshots()) {
            target.hideDim();
        } else {
            ok = target.showDim(state.effectiveDim(), state.effectiveWarmth());
            if (!ok) toast(getString(R.string.toast_overlay_needed));
        }
        // В глубоком затемнении кнопка сброса показывается принудительно —
        // в любом режиме, в том числе со службой доступности.
        boolean forceHandle = state.effectiveDim() >= 80 || SafetyPolicy.isDeep(state);
        target.setHandleWanted(ok && (prefs.showHandle() || forceHandle));
        if (confirmLeft > 0) {
            target.showConfirm(confirmLeft, this::confirmDeep);
        } else {
            target.hideConfirm();
        }
    }

    // ------------------------------------------------------ dead man's switch

    /**
     * Следит за переходом в глубокое затемнение. При входе в него запускается
     * отсчёт {@link SafetyPolicy#CONFIRM_SECONDS} секунд и показывается плашка
     * поверх вуали. Тап по ней — подтверждение; без него сервис возвращает
     * последнее неглубокое состояние (или выключает затемнение).
     */
    private void checkDeep() {
        boolean deep = SafetyPolicy.isDeep(state);
        if (!deep) {
            lastSafeState = state.copy();
            deepConfirmed = false;
            if (confirmLeft > 0) cancelConfirm();
            return;
        }
        if (deepConfirmed || confirmLeft > 0) return;
        confirmLeft = SafetyPolicy.CONFIRM_SECONDS;
        main.removeCallbacks(confirmTick);
        main.postDelayed(confirmTick, 1000L);
        syncOverlay();
    }

    private final Runnable confirmTick = new Runnable() {
        @Override
        public void run() {
            if (confirmLeft <= 0) return;
            confirmLeft--;
            if (confirmLeft > 0) {
                syncOverlay();
                main.postDelayed(this, 1000L);
            } else {
                revertDeep();
            }
        }
    };

    private void confirmDeep() {
        deepConfirmed = true;
        cancelConfirm();
    }

    private void cancelConfirm() {
        confirmLeft = 0;
        main.removeCallbacks(confirmTick);
        syncOverlay();
    }

    private void revertDeep() {
        confirmLeft = 0;
        main.removeCallbacks(confirmTick);
        DimState safe = lastSafeState;
        toast(getString(R.string.toast_deep_reverted));
        if (safe == null || !safe.enabled) {
            setEnabled(false);
            return;
        }
        state.dim = safe.dim;
        state.warmth = safe.warmth;
        state.warmEnabled = safe.warmEnabled;
        state.hwEnabled = safe.hwEnabled;
        state.hw = safe.hw;
        state.extraEnabled = safe.extraEnabled;
        state.extra = safe.extra;
        prefs.setLastPreset("");
        if (SafetyPolicy.isDeep(state)) {
            // Глубину держит правило приложения — откатывать некуда, выключаем.
            setEnabled(false);
            return;
        }
        persistAll();
        syncOverlay();
        scheduleApply(0);
        render();
    }

    // ------------------------------------------------------------ app rules

    private void startMonitorIfNeeded() {
        Map<String, AppRule> rules = prefs.rules();
        if (rules.isEmpty() || !state.enabled) {
            if (monitor != null) monitor.stop();
            return;
        }
        if (monitor == null) {
            monitor = new ForegroundMonitor(this, this::onForegroundApp);
        }
        if (!monitor.hasPermission()) {
            monitor.stop();
            return;
        }
        monitor.start();
    }

    private void onForegroundApp(String pkg) {
        AppRule rule = prefs.rules().get(pkg);
        state.activePackage = pkg == null ? "" : pkg;
        state.appBoost = rule == null ? 0 : clamp(rule.boost, 0, AppRule.MAX);
        state.appWarm = rule == null ? 0 : clamp(rule.warm, 0, AppRule.MAX);
        syncOverlay();
        if (prefs.cleanScreenshots()) scheduleApply(80);
        render();
    }

    private boolean canDim() {
        if (prefs.cleanScreenshots()) {
            // Без вуали затемнять можно только системными слоями.
            return prefs.rootState() == Prefs.ROOT_YES || Settings.System.canWrite(this);
        }
        return VolumeKeyService.overlayConnected()
                || (overlay != null && overlay.canDraw())
                || Settings.canDrawOverlays(this);
    }

    private void scheduleApply(long delayMs) {
        if (engine == null) return;
        main.removeCallbacks(scheduleApplyRunnable);
        main.postDelayed(scheduleApplyRunnable, Math.max(0, delayMs));
    }

    // ---------------------------------------------------------- foreground

    private void ensureForeground() {
        if (foregroundStarted) return;
        try {
            Notification notification = buildNotification();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            foregroundStarted = true;
        } catch (Throwable t) {
            Log.e(TAG, "startForeground failed", t);
        }
    }

    /**
     * Сервис мог быть создан только через bindService. В этом случае после
     * выхода из приложения система уничтожит его и снимет затемнение. Явный
     * startService закрепляет сервис как запущенный, пока затемнение активно.
     */
    private void ensureStarted() {
        if (started) return;
        started = true;
        try {
            startService(new Intent(this, DimService.class).setAction(ACTION_KEEP));
        } catch (Throwable t) {
            started = false;
            Log.w(TAG, "ensureStarted failed", t);
        }
    }

    private void stopForegroundNow() {
        if (!foregroundStarted) return;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        foregroundStarted = false;
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 1, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        PendingIntent minus = PendingIntent.getService(this, REQ_MINUS,
                new Intent(this, DimService.class).setAction(ACTION_NUDGE).putExtra(EXTRA_DELTA, -10),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent plus = PendingIntent.getService(this, REQ_PLUS,
                new Intent(this, DimService.class).setAction(ACTION_NUDGE).putExtra(EXTRA_DELTA, 10),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent off = PendingIntent.getService(this, REQ_DISABLE,
                new Intent(this, DimService.class).setAction(ACTION_DISABLE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = new Notification.Builder(this, App.CHANNEL_DIM)
                .setSmallIcon(R.drawable.ic_moon)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(notificationText())
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setColor(0xFFFFB454)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(action(R.string.notif_minus, minus))
                .addAction(action(R.string.notif_plus, plus))
                .addAction(action(R.string.notif_off, off));
        long sleepUntil = prefs.sleepUntil();
        if (sleepUntil > System.currentTimeMillis()) {
            long minutes = Math.max(1L,
                    (sleepUntil - System.currentTimeMillis() + 59999L) / 60000L);
            b.setSubText(getString(R.string.notif_sleep, minutes));
        }
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private Notification.Action action(int title, PendingIntent intent) {
        return new Notification.Action.Builder((Icon) null, getString(title), intent).build();
    }

    /** Только реально работающие слои: что показано, то и применено. */
    private String notificationText() {
        boolean root = prefs.rootState() == Prefs.ROOT_YES
                && !Boolean.FALSE.equals(RootShell.cached());
        boolean clean = prefs.cleanScreenshots();
        DimState plan = LayerPlan.applied(state.copy(), clean, root);
        List<String> parts = new ArrayList<>();
        if (!clean) {
            float cap = OverlayController.veilCap(this, VolumeKeyService.overlayConnected());
            parts.add(getString(R.string.notif_part_veil,
                    SafetyPolicy.shownVeilPercent(plan.effectiveDim(), cap)));
        }
        if (plan.extraEnabled && root && plan.extra > 0) {
            parts.add(getString(R.string.notif_part_extra, SafetyPolicy.clampExtra(plan.extra)));
        }
        if (plan.hwEnabled && (root || Settings.System.canWrite(this))) {
            parts.add(getString(R.string.notif_part_hw, SafetyPolicy.clampHw(plan.hw)));
        }
        if (parts.isEmpty()) return getString(R.string.notif_no_layers);
        return String.join(" · ", parts);
    }

    private void updateNotification() {
        if (!foregroundStarted) return;
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private void render() {
        checkDeep();
        DimState snapshot = state.copy();
        for (Listener l : listeners) {
            try {
                l.onStateChanged(snapshot);
            } catch (Throwable t) {
                Log.w(TAG, "listener failed", t);
            }
        }
        // Уведомление, плитка и виджеты (IPC) — с debounce: при движении регулятора
        // обновится один раз с итоговым значением, а не застрянет на старом.
        main.removeCallbacks(systemUiRunnable);
        main.postDelayed(systemUiRunnable, SYSTEM_UI_DEBOUNCE_MS);
    }

    private void updateTile() {
        try {
            TileService.requestListeningState(this,
                    new ComponentName(this, DimTileService.class));
        } catch (Throwable ignored) {
        }
    }

    /**
     * Останавливает сервис, если затемнение выключено. Пока к нему привязана
     * activity, Android сам держит его живым (started + bound) — счётчик клиентов
     * не нужен.
     */
    private void maybeStopIfIdle() {
        if (stopping || state.enabled) return;
        Log.i(TAG, "stopping idle service");
        started = false;
        stopSelf();
    }

    private void registerScreenReceiver() {
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent == null ? null : intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    screenOn = false;
                    syncOverlay();
                    if (monitor != null) monitor.stop();
                } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    screenOn = true;
                    if (prefs.scheduleEnabled()) evaluateSchedule();
                    if (state.enabled) {
                        syncOverlay();
                        startMonitorIfNeeded();
                        scheduleApply(700);
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }
    }

    // ------------------------------------------------------------ schedule

    /**
     * Проверяет ночное окно. Вызывается будильником на границах окна, при
     * старте сервиса, при включении экрана и при изменении расписания —
     * без постоянного тика.
     */
    private void evaluateSchedule() {
        if (evaluatingSchedule || stopping) return;
        evaluatingSchedule = true;
        try {
            if (!prefs.scheduleEnabled()) {
                if (prefs.scheduleActive()) restorePreSchedule();
                ScheduleController.cancel(this);
                return;
            }

            long now = System.currentTimeMillis();
            boolean inWindow = ScheduleController.inWindow(prefs, now)
                    && now >= prefs.scheduleSnoozeUntil();

            if (inWindow && !prefs.scheduleActive() && canDim()) {
                prefs.savePreSchedule(state.enabled, state.dim, state.warmth, state.warmEnabled,
                        state.hwEnabled, state.hw, state.extraEnabled, state.extra);
                prefs.setScheduleActive(true);
                state.enabled = true;
                state.dim = prefs.scheduleDim();
                state.warmth = prefs.scheduleWarm();
                state.warmEnabled = state.warmth > 0;
                state.hwEnabled = prefs.scheduleHwEnabled();
                state.hw = prefs.scheduleHw();
                state.extraEnabled = prefs.scheduleExtraEnabled();
                state.extra = prefs.scheduleExtra();
                prefs.setLastPreset("");
                ensureForeground();
                ensureStarted();
                syncOverlay();
                startMonitorIfNeeded();
                scheduleApply(80);
                persistAll();
                render();
                Log.i(TAG, "schedule: night on");
            } else if (!inWindow && prefs.scheduleActive()) {
                restorePreSchedule();
                Log.i(TAG, "schedule: night off");
            }
        } finally {
            // Следующий будильник ставится всегда — даже если сейчас затемнять
            // нечем (нет разрешения): иначе расписание умирает.
            if (prefs.scheduleEnabled()) ScheduleController.scheduleNext(this);
            evaluatingSchedule = false;
        }
    }

    private void restorePreSchedule() {
        if (!prefs.scheduleActive()) return;
        state.enabled = prefs.preEnabled();
        state.dim = prefs.preDim();
        state.warmth = prefs.preWarm();
        state.warmEnabled = prefs.preWarmEnabled();
        state.hwEnabled = prefs.preHwEnabled();
        state.hw = prefs.preHw();
        state.extraEnabled = prefs.preExtraEnabled();
        state.extra = prefs.preExtra();
        prefs.setScheduleActive(false);
        persistAll();
        if (state.enabled) {
            ensureForeground();
            syncOverlay();
            startMonitorIfNeeded();
            scheduleApply(80);
        } else {
            syncOverlay();
            if (monitor != null) monitor.stop();
            stopForegroundNow();
            scheduleApply(0);
        }
        render();
    }

    private void toast(String message) {
        main.post(() -> {
            try {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        });
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
