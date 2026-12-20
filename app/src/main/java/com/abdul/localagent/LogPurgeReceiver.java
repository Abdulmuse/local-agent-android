package com.abdul.localagent;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/** Daily retention purge via inexact alarm + immutable PendingIntent.
 *  Also purged on every launch and after every session, so logs expire
 *  even if HyperOS kills the alarm. */
public class LogPurgeReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        new LogStore(ctx).purgeExpired();
        schedule(ctx);
    }

    public static void schedule(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(ctx, LogPurgeReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 7, i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_DAY,
                    AlarmManager.INTERVAL_DAY, pi);
        } catch (Exception ignored) {}
    }
}
