package com.abdul.localagent;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Home-screen widget: one tap to the Agent tab, one tap to offline
 *  push-to-talk. No background work, no network, no data shown. */
public class AgentWidgetProvider extends AppWidgetProvider {
    @Override public void onUpdate(Context ctx, AppWidgetManager mgr,
                                   int[] ids) {
        for (int id : ids) {
            RemoteViews v = new RemoteViews(ctx.getPackageName(),
                    R.layout.widget_agent);
            v.setOnClickPendingIntent(R.id.widget_open,
                    pending(ctx, false, id * 2));
            v.setOnClickPendingIntent(R.id.widget_voice,
                    pending(ctx, true, id * 2 + 1));
            mgr.updateAppWidget(id, v);
        }
    }

    private PendingIntent pending(Context ctx, boolean voice, int code) {
        Intent i = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("open_tab", "Agent")
                .putExtra("start_voice", voice);
        return PendingIntent.getActivity(ctx, code, i,
                PendingIntent.FLAG_IMMUTABLE
                        | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
