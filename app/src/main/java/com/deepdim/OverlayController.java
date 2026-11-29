package com.deepdim;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.input.InputManager;
import android.os.Build;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Полноэкранная затемняющая вуаль, кнопка сброса и плашка подтверждения
 * глубокого затемнения. Может жить как обычный overlay
 * (TYPE_APPLICATION_OVERLAY) или как accessibility overlay — второй вариант
 * перекрывает системные панели и не скрывается приложениями с hideOverlayWindows.
 *
 * <p>Глубина вуали задаётся прозрачностью <b>окна</b>
 * ({@link WindowManager.LayoutParams#alpha}), а содержимое рисуется сплошным
 * цветом. Начиная с Android 12 система пропускает касания сквозь чужое окно,
 * только если прозрачность самого окна не выше
 * {@code InputManager.getMaximumObscuringOpacityForTouch()} (обычно 0.8);
 * прозрачность содержимого при этом не учитывается. Поэтому обычный overlay
 * ограничен этим пределом, а глубже затемняют accessibility-оверлей
 * (доверенное окно), Extra Dim и яркость.
 */
public final class OverlayController {

    private static final float HANDLE_ALPHA = 0.78f;

    private final Context context;
    private final WindowManager wm;
    private final boolean accessibilityType;

    private DimView dimView;
    private WindowManager.LayoutParams dimParams;
    private boolean dimAdded;
    private boolean dimHiding;

    private ImageView handleView;
    private WindowManager.LayoutParams handleParams;
    private boolean handleAdded;
    private boolean handleHiding;

    private TextView confirmView;
    private WindowManager.LayoutParams confirmParams;
    private boolean confirmAdded;
    private Runnable onConfirm;

    private int dimPercent;
    private int warmPercent;

    /**
     * @param context для accessibility-оверлея — сам AccessibilityService:
     *                окна этого типа создаются только через его WindowManager.
     */
    public OverlayController(Context context, boolean accessibilityType) {
        this.accessibilityType = accessibilityType;
        this.context = accessibilityType ? context : context.getApplicationContext();
        this.wm = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
    }

    public boolean isAccessibilityType() {
        return accessibilityType;
    }

    public boolean canDraw() {
        if (accessibilityType) return true;
        try {
            return Settings.canDrawOverlays(context);
        } catch (Throwable t) {
            return false;
        }
    }

    private int windowType() {
        return accessibilityType
                ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }

    /**
     * Предел прозрачности окна вуали (0..1). Accessibility-оверлей — доверенное
     * окно, для него предела нет. Обычный overlay на Android 12+ ограничен
     * максимумом, при котором касания ещё проходят сквозь него.
     */
    public static float veilCap(Context context, boolean accessibilityType) {
        if (accessibilityType || Build.VERSION.SDK_INT < 31) return 1f;
        float max = SafetyPolicy.DEFAULT_MAX_OBSCURING_OPACITY;
        try {
            InputManager im = context.getSystemService(InputManager.class);
            if (im != null) max = im.getMaximumObscuringOpacityForTouch();
        } catch (Throwable ignored) {
        }
        return SafetyPolicy.untrustedCap(max);
    }

    // ---------------------------------------------------------------- veil

    public boolean showDim(int dim, int warm) {
        if (!canDraw() || wm == null) return false;
        this.warmPercent = clamp(warm, 0, 100);
        this.dimPercent = clamp(dim, 0, 100);
        float alpha = SafetyPolicy.veilWindowAlpha(dim, warm, veilCap(context, accessibilityType));
        if (dimView == null) {
            dimView = new DimView(context);
            dimParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    windowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            dimParams.gravity = Gravity.TOP | Gravity.START;
            dimParams.x = 0;
            dimParams.y = 0;
            dimParams.setTitle("DeepDim veil");
            if (Build.VERSION.SDK_INT >= 30) {
                dimParams.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            } else if (Build.VERSION.SDK_INT >= 28) {
                dimParams.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
        }
        boolean alphaChanged = Math.abs(dimParams.alpha - alpha) > 0.0005f;
        dimParams.alpha = alpha;
        dimHiding = false;
        dimView.invalidate();
        if (!dimAdded) {
            try {
                dimView.setAlpha(0f);
                wm.addView(dimView, dimParams);
                dimAdded = true;
                dimView.animate().alpha(1f).setDuration(230).start();
            } catch (Throwable t) {
                Toast.makeText(context, context.getString(R.string.overlay_failed),
                        Toast.LENGTH_SHORT).show();
                return false;
            }
        } else {
            dimView.animate().cancel();
            dimView.setAlpha(1f);
            if (alphaChanged) {
                try {
                    wm.updateViewLayout(dimView, dimParams);
                } catch (Throwable ignored) {
                }
            }
        }
        // Кнопка и плашка должны оставаться поверх вуали.
        raiseControls();
        return true;
    }

    public void hideDim() {
        if (!dimAdded || dimView == null || dimHiding) return;
        final DimView view = dimView;
        dimHiding = true;
        view.animate().cancel();
        view.animate().alpha(0f).setDuration(165).withEndAction(() -> {
            if (!dimHiding || dimView != view) return;
            try {
                wm.removeView(view);
            } catch (Throwable ignored) {
            }
            dimAdded = false;
            dimHiding = false;
            view.setAlpha(1f);
        }).start();
    }

    // -------------------------------------------------------------- handle

    public void setHandleWanted(boolean wanted) {
        if (wanted) addHandle(); else removeHandle();
    }

    private void addHandle() {
        if (wm == null || !canDraw()) return;
        if (handleView == null) {
            handleView = new ImageView(context);
            handleView.setImageResource(R.drawable.ic_moon);
            handleView.setColorFilter(Color.parseColor("#1B1206"));
            handleView.setBackgroundResource(R.drawable.bg_handle);
            handleView.setPadding(dp(11), dp(11), dp(11), dp(11));
            handleView.setContentDescription(context.getString(R.string.handle_desc));
            handleView.setOnTouchListener(new HandleTouch());

            handleParams = new WindowManager.LayoutParams(
                    dp(42), dp(42),
                    windowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            handleParams.gravity = Gravity.TOP | Gravity.END;
            handleParams.x = dp(5);
            handleParams.y = initialHandleY();
            handleParams.setTitle("DeepDim reset");
        }
        handleHiding = false;
        handleView.animate().cancel();
        handleView.setAlpha(HANDLE_ALPHA);
        if (handleAdded) return;
        try {
            handleView.setAlpha(0f);
            wm.addView(handleView, handleParams);
            handleAdded = true;
            handleView.animate().alpha(HANDLE_ALPHA).setDuration(220).start();
        } catch (Throwable ignored) {
        }
    }

    private void removeHandle() {
        if (!handleAdded || handleView == null || handleHiding) return;
        final ImageView view = handleView;
        handleHiding = true;
        view.animate().cancel();
        view.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (!handleHiding || handleView != view) return;
            try {
                wm.removeView(view);
            } catch (Throwable ignored) {
            }
            handleAdded = false;
            handleHiding = false;
            view.setAlpha(HANDLE_ALPHA);
        }).start();
    }

    private int initialHandleY() {
        int height = context.getResources().getDisplayMetrics().heightPixels;
        return Math.max(dp(40), (int) (height * 0.33f));
    }

    // ------------------------------------------------------------- confirm

    /**
     * Плашка «Оставить глубокое затемнение?» с обратным отсчётом. Тап по ней
     * подтверждает, что пользователь видит экран; без тапа сервис откатит
     * затемнение (dead man's switch).
     */
    public void showConfirm(int secondsLeft, Runnable onConfirm) {
        if (wm == null || !canDraw()) return;
        this.onConfirm = onConfirm;
        if (confirmView == null) {
            confirmView = new TextView(context);
            confirmView.setBackgroundResource(R.drawable.bg_handle);
            confirmView.setTextColor(Color.parseColor("#1B1206"));
            confirmView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            confirmView.setGravity(Gravity.CENTER);
            confirmView.setPadding(dp(20), dp(14), dp(20), dp(14));
            confirmView.setOnClickListener(v -> {
                v.performHapticFeedback(Build.VERSION.SDK_INT >= 30
                        ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY);
                Runnable r = this.onConfirm;
                hideConfirm();
                if (r != null) r.run();
            });
            confirmParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    windowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            confirmParams.gravity = Gravity.CENTER;
            confirmParams.setTitle("DeepDim confirm");
        }
        confirmView.setText(context.getString(R.string.confirm_deep, secondsLeft));
        if (confirmAdded) return;
        try {
            wm.addView(confirmView, confirmParams);
            confirmAdded = true;
        } catch (Throwable ignored) {
        }
    }

    public void hideConfirm() {
        onConfirm = null;
        if (!confirmAdded || confirmView == null) return;
        try {
            wm.removeView(confirmView);
        } catch (Throwable ignored) {
        }
        confirmAdded = false;
    }

    /** Переносит кнопку и плашку поверх только что добавленной вуали. */
    private void raiseControls() {
        if (handleAdded && handleView != null && !handleHiding) {
            try {
                wm.removeViewImmediate(handleView);
                wm.addView(handleView, handleParams);
            } catch (Throwable ignored) {
            }
        }
        if (confirmAdded && confirmView != null) {
            try {
                wm.removeViewImmediate(confirmView);
                wm.addView(confirmView, confirmParams);
            } catch (Throwable ignored) {
            }
        }
    }

    public void onConfigurationChanged() {
        if (handleAdded && handleParams != null && wm != null) {
            handleParams.y = Math.max(dp(40),
                    Math.min(initialHandleY(),
                            context.getResources().getDisplayMetrics().heightPixels - dp(60)));
            try {
                wm.updateViewLayout(handleView, handleParams);
            } catch (Throwable ignored) {
            }
        }
    }

    public void destroy() {
        dimHiding = false;
        handleHiding = false;
        if (dimAdded && dimView != null) {
            dimView.animate().cancel();
            try {
                wm.removeView(dimView);
            } catch (Throwable ignored) {
            }
            dimAdded = false;
        }
        if (handleAdded && handleView != null) {
            handleView.animate().cancel();
            try {
                wm.removeView(handleView);
            } catch (Throwable ignored) {
            }
            handleAdded = false;
        }
        hideConfirm();
        dimView = null;
        handleView = null;
        confirmView = null;
    }

    // --------------------------------------------------------------- touch

    private final class HandleTouch implements View.OnTouchListener {
        private float downRawY;
        private int startY;
        private long downTime;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawY = event.getRawY();
                    startY = handleParams.y;
                    downTime = event.getEventTime();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dy = event.getRawY() - downRawY;
                    if (Math.abs(dy) > dp(7)) moved = true;
                    if (moved) {
                        int max = context.getResources().getDisplayMetrics().heightPixels - dp(54);
                        handleParams.y = (int) Math.max(dp(4), Math.min(max, startY + dy));
                        try {
                            wm.updateViewLayout(handleView, handleParams);
                        } catch (Throwable ignored) {
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) {
                        if (event.getEventTime() - downTime > 620) {
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            disable();
                        } else {
                            v.performClick();
                            openApp();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    return true;
                default:
                    return false;
            }
        }
    }

    private void openApp() {
        try {
            Intent intent = new Intent(context, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            context.startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    private void disable() {
        try {
            DimService.startAction(context, DimService.ACTION_DISABLE);
            Toast.makeText(context, R.string.toast_dim_off, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ----------------------------------------------------------------- view

    /**
     * Содержимое вуали — сплошной цвет; глубину задаёт прозрачность окна.
     * Без LAYER_TYPE_HARDWARE: однотонной заливке отдельная текстура не нужна.
     */
    private final class DimView extends View {
        DimView(Context context) {
            super(context);
            setWillNotDraw(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            // Тонировка: вместо чистого чёрного вуаль рисуется тёмно-янтарной.
            // Это не фильтр синего (он не убирает спектр), а тёплый оттенок
            // затемнения — так он и называется в интерфейсе.
            float d = dimPercent / 100f;
            float w = SafetyPolicy.warmAlpha(warmPercent);
            float combined = 1f - (1f - d) * (1f - w);
            float k = combined > 0f ? w / combined : 0f;
            canvas.drawColor(Color.rgb(Math.round(255 * k), Math.round(105 * k),
                    Math.round(20 * k)));
        }
    }
}
