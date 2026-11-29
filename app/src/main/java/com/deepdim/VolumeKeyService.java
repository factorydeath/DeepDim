package com.deepdim;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

/**
 * Необязательная служба доступности. Даёт:
 * <ul>
 *   <li>TYPE_ACCESSIBILITY_OVERLAY — доверенное окно: перекрывает системные
 *       панели, не скрывается hideOverlayWindows() и не ограничено 80% на
 *       Android 12+. Вуаль в нём рисует только {@link DimService}
 *       (через {@link #overlay()}), служба сама ничего не показывает;</li>
 *   <li>аварийное выключение: три нажатия «тише» подряд при активном затемнении;</li>
 *   <li>управление кнопками громкости (если включено в настройках);</li>
 *   <li>активное приложение из TYPE_WINDOW_STATE_CHANGED для правил приложений.</li>
 * </ul>
 */
public final class VolumeKeyService extends AccessibilityService {

    private static final long TRIPLE_WINDOW_MS = 1500L;

    private static volatile VolumeKeyService sInstance;
    private OverlayController overlay;
    private Prefs prefs;
    private final long[] downPresses = new long[3];
    private int pressIndex;
    /** Код клавиши, нажатие которой мы поглотили: её ACTION_UP тоже нужно поглотить. */
    private int consumingCode = -1;

    public static boolean overlayConnected() {
        VolumeKeyService s = sInstance;
        return s != null && s.overlay != null;
    }

    /** Контроллер accessibility-оверлея или null, если служба не подключена. */
    public static OverlayController overlay() {
        VolumeKeyService s = sInstance;
        return s == null ? null : s.overlay;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        prefs = Prefs.get(this);
        overlay = new OverlayController(this, true);
        // Вуаль здесь не рисуем: её покажет DimService, если он жив и затемнение
        // включено. Иначе после краша служба затемнила бы экран без уведомления,
        // правил и кнопки сброса.
        DimService.onAccessibilityChanged();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        if (pkg != null) ForegroundMonitor.onWindowStateChanged(pkg.toString());
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        if (prefs == null) prefs = Prefs.get(this);
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }
        int action = event.getAction();

        if (action == KeyEvent.ACTION_UP && consumingCode == code) {
            consumingCode = -1;
            return true;
        }
        if (!DimService.isActive()) return false;

        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                && code == KeyEvent.KEYCODE_VOLUME_DOWN && isTriplePress()) {
            emergencyOff();
            consumingCode = code;
            return true;
        }

        if (!prefs.volumeKeys() || !volumeKeysFree()) return false;

        if (action == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                boolean up = code == KeyEvent.KEYCODE_VOLUME_UP;
                boolean darker = up == prefs.volumeUpDarker();
                DimService.startNudge(this, darker ? 5 : -5);
            }
            consumingCode = code;
            return true;
        }
        return false;
    }

    /**
     * Кнопки громкости перехватываются только когда ими не управляют звуком:
     * нет звонка (MODE_NORMAL) и не играет музыка/видео.
     */
    private boolean volumeKeysFree() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return true;
        return am.getMode() == AudioManager.MODE_NORMAL && !am.isMusicActive();
    }

    private boolean isTriplePress() {
        long now = SystemClock.uptimeMillis();
        downPresses[pressIndex] = now;
        pressIndex = (pressIndex + 1) % downPresses.length;
        long oldest = downPresses[pressIndex];
        if (oldest > 0 && now - oldest <= TRIPLE_WINDOW_MS) {
            downPresses[0] = downPresses[1] = downPresses[2] = 0L;
            return true;
        }
        return false;
    }

    private void emergencyOff() {
        DimService.startAction(this, DimService.ACTION_DISABLE);
        try {
            Toast.makeText(this, R.string.toast_emergency_off, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        teardown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        teardown();
        super.onDestroy();
    }

    private void teardown() {
        sInstance = null;
        if (overlay != null) {
            overlay.destroy();
            overlay = null;
        }
        DimService.onAccessibilityChanged();
    }
}
