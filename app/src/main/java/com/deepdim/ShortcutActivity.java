package com.deepdim;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.Bundle;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Невидимая неэкспортированная activity для ярлыков приложения. Ярлыки
 * запускаются лаунчером от имени DeepDim, поэтому exported не нужен, и
 * сторонние приложения не могут включить затемнение через MainActivity.
 * Ярлыки публикуются динамически (ShortcutManager) с именем пакета текущей
 * сборки — работают и в debug ({@code com.deepdim.debug}).
 */
public final class ShortcutActivity extends Activity {

    static final String ACTION_NIGHT = "com.deepdim.action.PRESET_NIGHT";
    static final String ACTION_CINEMA = "com.deepdim.action.PRESET_CINEMA";
    static final String ACTION_OFF = "com.deepdim.action.PRESET_OFF";

    private static final int SHORTCUTS_VERSION = 2;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        // Повторный запуск из «Недавних» не должен снова выполнять действие.
        boolean fromHistory = intent != null
                && (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        if (savedInstanceState == null && !fromHistory && intent != null) {
            handle(intent.getAction());
        }
        finish();
    }

    private void handle(String action) {
        if (action == null) return;
        switch (action) {
            case ACTION_NIGHT:
                DimService.startPreset(this, Preset.NIGHT.id);
                break;
            case ACTION_CINEMA:
                DimService.startPreset(this, Preset.CINEMA.id);
                break;
            case ACTION_OFF:
                DimService.startAction(this, DimService.ACTION_DISABLE);
                break;
            default:
                break;
        }
    }

    /**
     * Публикует ярлыки, если их ещё нет или сменился язык. Вызывать, когда
     * приложение на экране: в фоне ShortcutManager ограничивает частоту вызовов.
     */
    static void publish(Context context) {
        try {
            ShortcutManager manager = context.getSystemService(ShortcutManager.class);
            if (manager == null) return;
            String key = SHORTCUTS_VERSION + ":" + Locale.getDefault().toLanguageTag();
            Prefs prefs = Prefs.get(context);
            if (key.equals(prefs.shortcutsKey()) && !manager.getDynamicShortcuts().isEmpty()) return;
            List<ShortcutInfo> list = Arrays.asList(
                    build(context, "night", ACTION_NIGHT, R.string.shortcut_night_short,
                            R.string.shortcut_night, R.drawable.ic_moon),
                    build(context, "cinema", ACTION_CINEMA, R.string.shortcut_cinema_short,
                            R.string.shortcut_cinema, R.drawable.ic_film),
                    build(context, "off", ACTION_OFF, R.string.shortcut_off_short,
                            R.string.shortcut_off, R.drawable.ic_close));
            if (manager.setDynamicShortcuts(list)) prefs.setShortcutsKey(key);
        } catch (Throwable ignored) {
        }
    }

    private static ShortcutInfo build(Context context, String id, String action,
                                      int shortLabel, int longLabel, int icon) {
        Intent intent = new Intent(action).setClass(context, ShortcutActivity.class);
        return new ShortcutInfo.Builder(context, id)
                .setShortLabel(context.getString(shortLabel))
                .setLongLabel(context.getString(longLabel))
                .setIcon(Icon.createWithResource(context, icon))
                .setIntent(intent)
                .build();
    }
}
