package com.deepdim;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.widget.RemoteViews;

/** Виджет с пятью быстрыми пресетами. */
public final class DimWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, build(context));
        }
    }

    static RemoteViews build(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_deepdim);
        boolean on = WidgetHelper.isOn(context);
        int percent = WidgetHelper.percent(context);

        views.setTextViewText(R.id.widgetStatus,
                WidgetHelper.status(context, on, percent));

        String lastPreset = Prefs.get(context).lastPreset();
        WidgetHelper.styleButton(context, views, R.id.widgetOff, !on);
        WidgetHelper.styleButton(context, views, R.id.widgetRead,
                on && Preset.READ.id.equals(lastPreset));
        WidgetHelper.styleButton(context, views, R.id.widgetNight,
                on && Preset.NIGHT.id.equals(lastPreset));
        WidgetHelper.styleButton(context, views, R.id.widgetCinema,
                on && Preset.CINEMA.id.equals(lastPreset));
        WidgetHelper.styleButton(context, views, R.id.widgetMax,
                on && Preset.MAX.id.equals(lastPreset));

        views.setOnClickPendingIntent(R.id.widgetStatus,
                WidgetHelper.open(context));
        views.setOnClickPendingIntent(R.id.widgetOff,
                WidgetHelper.off(context));
        views.setOnClickPendingIntent(R.id.widgetRead,
                WidgetHelper.preset(context, Preset.READ));
        views.setOnClickPendingIntent(R.id.widgetNight,
                WidgetHelper.preset(context, Preset.NIGHT));
        views.setOnClickPendingIntent(R.id.widgetCinema,
                WidgetHelper.preset(context, Preset.CINEMA));
        views.setOnClickPendingIntent(R.id.widgetMax,
                WidgetHelper.preset(context, Preset.MAX));
        return views;
    }
}
