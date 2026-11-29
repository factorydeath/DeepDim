package com.deepdim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Восстанавливает затемнение после перезагрузки или обновления приложения. */
public final class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        // Только защищённые системные broadcast'ы: их не может прислать стороннее
        // приложение. QUICKBOOT_POWERON не защищён и убран.
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }

        final Context app = context.getApplicationContext();
        final Prefs prefs = Prefs.get(app);
        if (prefs.scheduleEnabled()) {
            ScheduleController.scheduleNext(app);
        }

        boolean restart = prefs.enabled() && prefs.startOnBoot();
        if (prefs.enabled() && !prefs.startOnBoot()) {
            prefs.setEnabled(false);
            prefs.setScheduleActive(false);
        }

        // Откат «хвостов» выполняется в очереди движка (App.onCreate уже поставил
        // его туда). goAsync() держит процесс живым, пока очередь не дойдёт до
        // нашей задачи, — иначе процесс могли убить посреди su-команды.
        final PendingResult pending = goAsync();
        BrightnessEngine engine = BrightnessEngine.get(app);
        engine.execute(() -> {
            try {
                engine.restoreStaleNow();
            } finally {
                pending.finish();
            }
        });

        if (restart) {
            DimService.startAction(app, DimService.ACTION_START);
        }
    }
}
