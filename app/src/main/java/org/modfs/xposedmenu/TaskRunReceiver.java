package org.modfs.xposedmenu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class TaskRunReceiver extends BroadcastReceiver {

    private static final String TAG = "XposedPocoController";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null
                || !IpcProtocol.ACTION_RUN_TASKS.equals(
                        intent.getAction())) {
            return;
        }

        Log.i(TAG, "RUN_TASKS broadcast received");

        Intent serviceIntent = new Intent(
                context,
                TaskControllerService.class
        );

        serviceIntent.setAction(IpcProtocol.ACTION_RUN_TASKS);

        try {
            context.startService(serviceIntent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start TaskControllerService", e);
        }
    }
}