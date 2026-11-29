package com.deepdim;

import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Общая поддержка TalkBack для собственных регуляторов (ParamSlider, DialView):
 * диапазон значений, жесты прокрутки и установка значения.
 */
final class A11yRange {

    interface Target {
        int min();

        int max();

        int value();

        /** Установить значение от имени пользователя (как при перетаскивании). */
        void setValueFromUser(int value);
    }

    private static final int STEP = 5;

    private A11yRange() {
    }

    @SuppressWarnings("deprecation") // RangeInfo.obtain — единственный вариант до API 33
    static void initNode(View view, AccessibilityNodeInfo info, Target target) {
        info.setClassName("android.widget.SeekBar");
        AccessibilityNodeInfo.RangeInfo range;
        if (Build.VERSION.SDK_INT >= 33) {
            range = new AccessibilityNodeInfo.RangeInfo(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                    target.min(), target.max(), target.value());
        } else {
            range = AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                    target.min(), target.max(), target.value());
        }
        info.setRangeInfo(range);
        if (!view.isEnabled()) return;
        if (target.value() < target.max()) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        }
        if (target.value() > target.min()) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
    }

    /** @return true, если действие обработано. */
    static boolean perform(Target target, int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
            target.setValueFromUser(Math.min(target.max(), target.value() + STEP));
            return true;
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            target.setValueFromUser(Math.max(target.min(), target.value() - STEP));
            return true;
        }
        if (action == android.R.id.accessibilityActionSetProgress && arguments != null
                && arguments.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)) {
            float v = arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE);
            target.setValueFromUser(Math.max(target.min(), Math.min(target.max(), Math.round(v))));
            return true;
        }
        return false;
    }
}
