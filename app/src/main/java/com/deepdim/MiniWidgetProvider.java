package com.deepdim;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.widget.RemoteViews;

/** Компактный виджет: статус и переключение одним тапом. */
public final class MiniWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, build(context));
        }
    }

    static RemoteViews build(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_mini);
        boolean on = WidgetHelper.isOn(context);
        int percent = WidgetHelper.percent(context);

        views.setTextViewText(R.id.miniStatus, WidgetHelper.status(context, on, percent));
        views.setTextViewText(R.id.miniValue, percent + "%");
        views.setTextColor(R.id.miniValue,
                context.getColor(on ? R.color.accent : R.color.text3));
        views.setInt(R.id.miniIcon, "setColorFilter",
                context.getColor(on ? R.color.accent : R.color.text3));

        views.setOnClickPendingIntent(R.id.miniRoot,
                WidgetHelper.toggle(context));
        views.setOnClickPendingIntent(R.id.miniOpen,
                WidgetHelper.open(context));
        return views;
    }
}
