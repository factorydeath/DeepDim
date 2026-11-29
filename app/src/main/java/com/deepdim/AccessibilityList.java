package com.deepdim;

/** Разбор Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES. Чистая логика без Android API. */
final class AccessibilityList {

    private AccessibilityList() {
    }

    /**
     * Точное сравнение компонента в списке служб «pkg/cls:pkg/.Cls». Подстрока не
     * годится: release {@code com.deepdim} «видел» бы {@code com.deepdim.debug}.
     */
    static boolean contains(String list, String pkg, String cls) {
        if (list == null || list.isEmpty()) return false;
        for (String item : list.split(":")) {
            item = item.trim();
            int slash = item.indexOf('/');
            if (slash <= 0 || slash == item.length() - 1) continue;
            String itemPkg = item.substring(0, slash);
            String itemCls = item.substring(slash + 1);
            if (itemCls.startsWith(".")) itemCls = itemPkg + itemCls;
            if (itemPkg.equals(pkg) && itemCls.equals(cls)) return true;
        }
        return false;
    }
}
