package com.spendwise.expensetracker;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class QuickExpenseTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        try {
            Tile tile = getQsTile();
            if (tile != null) {
                tile.setState(Tile.STATE_INACTIVE);
                tile.setLabel("Add Expense");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.setSubtitle("Quick popup");
                }
                tile.updateTile();
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onClick() {
        super.onClick();
        Runnable open = this::launchPopup;
        try {
            if (isLocked()) {
                unlockAndRun(open);
            } else {
                open.run();
            }
        } catch (Exception ignored) {}
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private void launchPopup() {
        try {
            Intent intent = new Intent(this, QuickEntryActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            intent.putExtra("quick_tile_action", "expense");

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                PendingIntent pi = PendingIntent.getActivity(
                    this,
                    401,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                );
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(intent);
            }
        } catch (Exception ignored) {}
    }
}
