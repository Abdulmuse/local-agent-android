package com.abdul.localagent;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: one tap opens the Agent tab from anywhere
 *  (including over other apps / lock-screen shade). No background
 *  listening of its own. Add it via Setup tab
 *  ("Add Quick Settings tile") or by editing the QS panel. */
public class AgentTileService extends TileService {
    @Override public void onStartListening() {
        super.onStartListening();
        Tile t = getQsTile();
        if (t == null) return;
        boolean a11y = AgentAccessibilityService.instance != null;
        t.setState(a11y ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("Local Agent");
        if (Build.VERSION.SDK_INT >= 29) {
            String wake = WakeLogic.label(WakeLogic.modeFromPref(
                    getSharedPreferences("settings", MODE_PRIVATE)
                            .getString(WakeLogic.PREF_MODE, null)));
            t.setSubtitle(a11y ? "Offline · wake: " + wake
                    : "Accessibility OFF — tap for Setup");
        }
        t.updateTile();
    }

    @Override public void onClick() {
        boolean a11y = AgentAccessibilityService.instance != null;
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("open_tab", a11y ? "Agent" : "Setup");
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                    PendingIntent.FLAG_IMMUTABLE
                            | PendingIntent.FLAG_UPDATE_CURRENT);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(i);
        }
    }
}
