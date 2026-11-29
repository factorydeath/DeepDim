package com.deepdim;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

public final class App extends Application {

    public static final String CHANNEL_DIM = "dim";

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel(this);
        // Новый процесс: DimService в нём ещё не работает. Если журнал грязный,
        // процесс умер с применёнными системными слоями (LMK, краш, Force stop) —
        // откатываем их. Если затемнение должно продолжаться, DimService
        // (START_STICKY или следующий запуск) применит слои заново через ту же
        // очередь движка, уже после отката.
        BrightnessEngine.get(this).restoreStaleAsync();
    }

    public static void createChannel(Context context) {
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_DIM,
                context.getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(context.getString(R.string.notif_channel_desc));
        channel.setShowBadge(false);
        channel.enableVibration(false);
        channel.setSound(null, null);
        channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(channel);
    }
}
