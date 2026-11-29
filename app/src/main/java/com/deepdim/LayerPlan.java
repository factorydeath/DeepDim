package com.deepdim;

/**
 * Раскладка глубины по системным слоям. Чистая логика без Android API.
 */
public final class LayerPlan {

    private LayerPlan() {
    }

    /**
     * В режиме чистых скриншотов вуаль не рисуется вообще. Чтобы затемнение
     * оставалось видимым, глубина раскладывается на системные слои, которые
     * не попадают в скриншот. С root используется Extra Dim, без root —
     * аппаратная яркость. Одновременно оба слоя не включаются, иначе экран
     * затемняется дважды и уходит почти в чёрный.
     *
     * @param snapshot копия состояния; меняется на месте и возвращается
     */
    public static DimState applied(DimState snapshot, boolean cleanScreenshots, boolean root) {
        if (!snapshot.enabled || !cleanScreenshots) return snapshot;
        int level = snapshot.effectiveDim();
        if (root) {
            snapshot.extraEnabled = true;
            snapshot.extra = SafetyPolicy.clampExtra(level);
            snapshot.hwEnabled = false;
        } else {
            snapshot.extraEnabled = false;
            snapshot.hwEnabled = true;
            snapshot.hw = SafetyPolicy.clampHw(100 - level);
        }
        return snapshot;
    }
}
