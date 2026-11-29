package com.deepdim;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * Общая логика всех виджетов DeepDim: состояние, стили и кнопки.
 *
 * <p>Кнопки виджетов — это {@link PendingIntent} прямо на неэкспортированный
 * {@link DimService} (или на {@link MainActivity}), а не broadcast на
 * провайдер. Провайдеры виджетов обязаны быть exported, поэтому собственные
 * действия в них принимать нельзя: любое приложение могло бы прислать явный
 * broadcast и включить «Макс».
 */
final class WidgetHelper {

    private static final Class<?>[] PROVIDERS = {
            DimWidgetProvider.class,
            MiniWidgetProvider.class,
            PanelWidgetProvider.class,
            ToggleWidgetProvider.class
    };

    private WidgetHelper() {
    }

    static boolean isOn(Context context) {
        DimService service = DimService.peek();
        return service != null ? service.getState().enabled : Prefs.get(context).enabled();
    }

    static int percent(Context context) {
        DimService service = DimService.peek();
        return service != null ? service.getState().effectiveDim() : Prefs.get(context).dim();
    }

    static String status(Context context, boolean on, int percent) {
        return context.getString(on
                ? R.string.widget_status_on : R.string.widget_status_off, percent);
    }

    /** Открыть приложение: обычный PendingIntent на activity, без запуска из receiver'а. */
    static PendingIntent open(Context context) {
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 0x0D10, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent toggle(Context context) {
        return service(context, 0x0D11,
                new Intent(context, DimService.class).setAction(DimService.ACTION_TOGGLE));
    }

    static PendingIntent off(Context context) {
        return service(context, 0x0D12,
                new Intent(context, DimService.class).setAction(DimService.ACTION_DISABLE));
    }

    static PendingIntent nudge(Context context, int delta) {
        return service(context, delta < 0 ? 0x0D13 : 0x0D14,
                new Intent(context, DimService.class)
                        .setAction(DimService.ACTION_NUDGE)
                        .putExtra(DimService.EXTRA_DELTA, delta));
    }

    static PendingIntent preset(Context context, Preset preset) {
        return service(context, 0x0D20 + preset.ordinal(),
                new Intent(context, DimService.class)
                        .setAction(DimService.ACTION_PRESET)
                        .putExtra(DimService.EXTRA_PRESET, preset.id));
    }

    /**
     * Нажатие на виджет разрешает приложению запустить foreground-сервис из
     * фона; сервис сразу вызывает startForeground() и снимает его, если
     * затемнение выключено.
     */
    private static PendingIntent service(Context context, int request, Intent intent) {
        return PendingIntent.getForegroundService(context, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void styleButton(Context context, RemoteViews views, int viewId, boolean active) {
        views.setInt(viewId, "setBackgroundResource", active
                ? R.drawable.bg_widget_button_active : R.drawable.bg_widget_button);
        views.setTextColor(viewId, context.getColor(active
                ? R.color.accent : R.color.text));
    }

    static void stylePill(Context context, RemoteViews views, int viewId, boolean active) {
        views.setInt(viewId, "setBackgroundResource", active
                ? R.drawable.bg_widget_button_active : R.drawable.bg_widget_button);
        views.setTextColor(viewId, context.getColor(active
                ? R.color.accent : R.color.text2));
    }

    static void refreshAll(Context context) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            if (manager == null) return;
            for (Class<?> provider : PROVIDERS) {
                refresh(manager, context, provider);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refresh(AppWidgetManager manager, Context context, Class<?> provider) {
        ComponentName component = new ComponentName(context, provider);
        int[] ids = manager.getAppWidgetIds(component);
        if (ids == null || ids.length == 0) return;
        RemoteViews views = build(context, provider);
        for (int id : ids) {
            manager.updateAppWidget(id, views);
        }
    }

    static RemoteViews build(Context context, Class<?> provider) {
        if (provider == MiniWidgetProvider.class) return MiniWidgetProvider.build(context);
        if (provider == PanelWidgetProvider.class) return PanelWidgetProvider.build(context);
        if (provider == ToggleWidgetProvider.class) return ToggleWidgetProvider.build(context);
        return DimWidgetProvider.build(context);
    }
}
