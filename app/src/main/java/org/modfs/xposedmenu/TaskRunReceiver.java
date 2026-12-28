package org.modfs.xposedmenu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class TaskRunReceiver extends BroadcastReceiver {

    private static final String TAG = "XposedPocoController";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }

        String action = intent.getAction();
        boolean runTasks = IpcProtocol.ACTION_RUN_TASKS.equals(action);
        boolean dumpClickables = IpcProtocol.ACTION_DUMP_CLICKABLES.equals(action);
        if (!runTasks && !dumpClickables) {
            return;
        }

        Log.i(TAG, dumpClickables
                ? "DUMP_CLICKABLES broadcast received"
                : "RUN_TASKS broadcast received");

        Intent serviceIntent = new Intent(
                context,
                TaskControllerService.class
        );

        serviceIntent.setAction(action);
        if (dumpClickables) {
            serviceIntent.putExtra(
                    IpcProtocol.KEY_PACKAGE,
                    intent.getStringExtra(IpcProtocol.KEY_PACKAGE)
            );
        }

        try {
            context.startService(serviceIntent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start TaskControllerService", e);
        }
    }
}