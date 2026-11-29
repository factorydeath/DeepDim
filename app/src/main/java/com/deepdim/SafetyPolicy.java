package com.deepdim;

/**
 * Пределы, которые не дают затемнению превратить экран в «чёрный кирпич».
 * Чистая логика без Android API — покрыта unit-тестами.
 */
public final class SafetyPolicy {

    /**
     * Нижний предел аппаратной яркости, %. Аппаратные слои переживают процесс:
     * если вуаль пропадёт (краш, Force stop), экран без неё должен оставаться
     * читаемым.
     */
    public static final int HW_MIN = 3;

    /** Верхний предел системного Extra Dim, %. 100% вместе с яркостью у минимума почти не читается. */
    public static final int EXTRA_MAX = 80;

    /** Максимальная глубина вуали, которую принимает сервис, %. */
    public static final int VEIL_MAX = 95;

    /** С этой глубины вуали затемнение считается «глубоким» и требует подтверждения. */
    public static final int DEEP_VEIL = 85;

    /** Сколько секунд ждать подтверждения глубокого затемнения до автосброса. */
    public static final int CONFIRM_SECONDS = 10;

    /**
     * Android 12+ пропускает касания сквозь чужое окно, только если прозрачность
     * самого окна не выше этого значения ({@code InputManager.getMaximumObscuringOpacityForTouch()}).
     */
    public static final float DEFAULT_MAX_OBSCURING_OPACITY = 0.8f;

    private SafetyPolicy() {
    }

    public static int clampHw(int value) {
        return clamp(value, HW_MIN, 100);
    }

    public static int clampExtra(int value) {
        return clamp(value, 0, EXTRA_MAX);
    }

    /**
     * Глубокое затемнение: вуаль от {@link #DEEP_VEIL}% или сильная вуаль вместе
     * с сильным Extra Dim и яркостью у минимума. В таком режиме экран почти не
     * виден, поэтому сервис просит подтверждение и сам откатывается без него.
     */
    public static boolean isDeep(DimState s) {
        if (s == null || !s.enabled) return false;
        int veil = s.effectiveDim();
        if (veil >= DEEP_VEIL) return true;
        boolean strongExtra = s.extraEnabled && s.extra >= 70;
        boolean lowHw = s.hwEnabled && s.hw <= 6;
        return veil >= 70 && strongExtra && lowHw;
    }

    /**
     * Прозрачность окна вуали (0..1) для глубины {@code dimPercent}.
     *
     * @param cap предел прозрачности окна; для недоверенного окна на Android 12+
     *            это максимум, при котором касания ещё проходят сквозь вуаль,
     *            для accessibility-оверлея — 1.
     */
    public static float veilAlpha(int dimPercent, float cap) {
        float alpha = clamp(dimPercent, 0, 100) / 100f;
        return Math.max(0f, Math.min(alpha, cap));
    }

    /** Доля тонировки в вуали (0..0.3) — как и раньше, не больше 30% непрозрачности. */
    public static float warmAlpha(int warmPercent) {
        return 0.30f * clamp(warmPercent, 0, 100) / 100f;
    }

    /**
     * Прозрачность окна для вуали глубиной {@code dimPercent} с тонировкой
     * {@code warmPercent}: тот же итог, что чёрный слой и тонировка поверх него,
     * но одним окном, ограниченным {@code cap}.
     */
    public static float veilWindowAlpha(int dimPercent, int warmPercent, float cap) {
        float d = clamp(dimPercent, 0, 100) / 100f;
        float w = warmAlpha(warmPercent);
        float combined = 1f - (1f - d) * (1f - w);
        return Math.max(0f, Math.min(combined, cap));
    }

    /** Предел окна с небольшим запасом на округление float в системе. */
    public static float untrustedCap(float maxObscuringOpacity) {
        float max = maxObscuringOpacity > 0f ? maxObscuringOpacity : DEFAULT_MAX_OBSCURING_OPACITY;
        return Math.max(0f, Math.min(1f, max) - 0.005f);
    }

    /** Реальная глубина вуали в процентах после ограничения окна. */
    public static int shownVeilPercent(int dimPercent, float cap) {
        return Math.round(veilAlpha(dimPercent, cap) * 100f);
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
