package org.modfs.xposedmenu;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

public final class AgentConnection {
    private static final String TAG = "XposedPocoAgent";
    private static final String CONTROLLER_PACKAGE =
            "org.modfs.xposedmenu";

    private static AgentConnection instance;

    private final Context context;
    private final String packageName;
    private final String processName;

    private final HandlerThread handlerThread;
    private final Handler handler;
    private final Messenger agentMessenger;

    private Messenger serviceMessenger;
    private boolean bound = false;
    private boolean polling = false;

    private AgentConnection(Context context) {
        Context appContext = context.getApplicationContext();

        this.context = appContext != null ? appContext : context;
        this.packageName = this.context.getPackageName();

        String name = android.app.Application.getProcessName();
        this.processName = name != null ? name : packageName;

        handlerThread = new HandlerThread("XposedPocoAgent");
        handlerThread.start();

        handler = new Handler(
                handlerThread.getLooper(),
                this::handleMessage
        );

        agentMessenger = new Messenger(handler);
    }

    public static synchronized void start(Context context) {
        if (context == null) {
            Log.e(TAG, "start called with null Context");
            return;
        }

        Log.i(TAG, "start called package=" + context.getPackageName());

        if (instance != null) {
            Log.i(TAG, "Already started");
            return;
        }

        try {
            instance = new AgentConnection(context);
            Log.i(TAG, "AgentConnection instance created");
            instance.connect();
        } catch (Throwable t) {
            Log.e(TAG, "AgentConnection initialization failed", t);
            instance = null;
        }
    }

    private void connect() {
        Intent intent = new Intent();

        intent.setClassName(
                CONTROLLER_PACKAGE,
                CONTROLLER_PACKAGE + ".TaskControllerService"
        );

        bound = context.bindService(
                intent,
                serviceConnection,
                Context.BIND_AUTO_CREATE
        );

        Log.i(TAG, "bindService requested: " + bound);

        if (!bound) {
            Log.e(TAG, "Failed to bind Controller Service");

            handlerThread.quitSafely();

            synchronized (AgentConnection.class) {
                if (instance == this) {
                    instance = null;
                }
            }
        }
    }

    private final ServiceConnection serviceConnection =
            new ServiceConnection() {
                @Override
                public void onServiceConnected(
                        ComponentName name,
                        android.os.IBinder binder
                ) {
                    Log.i(
                            TAG,
                            "onServiceConnected: " + name.flattenToShortString()
                    );
                    serviceMessenger = new Messenger(binder);

                    Message register = Message.obtain(
                            null,
                            IpcProtocol.MSG_AGENT_REGISTER
                    );

                    Bundle data = new Bundle();
                    data.putString(
                            IpcProtocol.KEY_PACKAGE,
                            packageName
                    );
                    data.putString(
                            IpcProtocol.KEY_PROCESS,
                            processName
                    );

                    register.setData(data);
                    register.replyTo = agentMessenger;

                    sendToService(register);

                    Log.i(TAG, "Connected to Controller Service");
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    serviceMessenger = null;
                    Log.w(TAG, "Controller Service disconnected");
                }
            };

    private boolean handleMessage(Message msg) {
        switch (msg.what) {
            case IpcProtocol.MSG_AGENT_REGISTERED:
                Log.i(TAG, "Agent registration accepted");
                startPolling();
                return true;

            case IpcProtocol.MSG_AGENT_SUBMIT_TASK:
                handleTask(msg);
                return true;

            default:
                return false;
        }
    }

    private void handleTask(Message msg) {
        Bundle data = msg.getData();

        String taskId = data.getString(
                IpcProtocol.KEY_TASK_ID,
                ""
        );

        int timeoutMs = data.getInt(
                IpcProtocol.KEY_TIMEOUT_MS,
                300000
        );

        // 結果送信先は Controller Service の Messenger
        serviceMessengerForResult = msg.replyTo;

        String taskJson = data.getString(IpcProtocol.KEY_TASK_JSON);
        boolean accepted;

        if (taskJson != null && !taskJson.trim().isEmpty()) {
            accepted = NativeAutomation.nativeSubmitTaskJson(
                    taskId,
                    timeoutMs,
                    taskJson
            );
        } else {
            // 旧形式の配列タスクとの後方互換性
            int[] types = data.getIntArray(IpcProtocol.KEY_TYPES);
            String[] componentTypes = data.getStringArray(
                    IpcProtocol.KEY_COMPONENT_TYPES
            );
            String[] targets = data.getStringArray(IpcProtocol.KEY_TARGETS);
            int[] durationsMs = data.getIntArray(
                    IpcProtocol.KEY_DURATIONS_MS
            );

            if (types == null || componentTypes == null ||
                    targets == null || durationsMs == null ||
                    types.length != componentTypes.length ||
                    types.length != targets.length ||
                    types.length != durationsMs.length) {
                sendFailureResult(taskId, "Invalid task data");
                serviceMessengerForResult = null;
                return;
            }

            accepted = NativeAutomation.nativeSubmitTask(
                    taskId, timeoutMs, types,
                    componentTypes, targets, durationsMs
            );
        }

        if (!accepted) {
            sendFailureResult(taskId, "Native task submission rejected");
            serviceMessengerForResult = null;
            sendStatus(
                    msg.replyTo,
                    "Native task submission rejected: " + taskId
            );
            return;
        }

        

        sendStatus(
                msg.replyTo,
                "Task accepted by native runner: " + taskId
        );
    }

    private void sendFailureResult(String taskId, String error) {
        Messenger destination = serviceMessengerForResult;

        if (destination == null) {
            Log.e(TAG, "Cannot report task failure: no destination");
            return;
        }

        Message message = Message.obtain(
                null,
                IpcProtocol.MSG_AGENT_RESULT
        );

        Bundle data = new Bundle();

        data.putString(IpcProtocol.KEY_PACKAGE, packageName);
        data.putString(IpcProtocol.KEY_TASK_ID, taskId);
        data.putInt(IpcProtocol.KEY_STATUS, -1);
        data.putInt(IpcProtocol.KEY_STEP_INDEX, 0);
        data.putString(IpcProtocol.KEY_ERROR, error);

        message.setData(data);

        try {
            destination.send(message);
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to report task failure", e);
        }
    }

    private Messenger serviceMessengerForResult;

    private void startPolling() {
        if (polling) {
            return;
        }

        polling = true;
        handler.post(pollRunnable);
    }

    private long lastHeartbeat = 0;
    private int reportedNativeState = 0;

    private void reportNativeState(int state) {
        if (serviceMessenger == null) return;

        Message message = Message.obtain(null,
                state > 0 ? IpcProtocol.MSG_AGENT_READY
                        : IpcProtocol.MSG_AGENT_INIT_FAILED);
        Bundle data = new Bundle();
        data.putString(IpcProtocol.KEY_PACKAGE, packageName);
        data.putString(IpcProtocol.KEY_PROCESS, processName);
        data.putString(IpcProtocol.KEY_TEXT,
                state > 0 ? "BNM ready" : "BNM initialization failed");
        message.setData(data);
        sendToService(message);

        Log.i(TAG, "Reported native initialization state=" + state);
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!polling) {
                return;
            }

            int nativeState = NativeAutomation.nativeGetInitializationState();
            if (nativeState != 0 && nativeState != reportedNativeState) {
                reportedNativeState = nativeState;
                reportNativeState(nativeState);
            }

            String[] result = NativeAutomation.nativePollResult();
            /*
            long now = SystemClock.elapsedRealtime();

            if (now - lastHeartbeat >= 1000) {
                Log.i(TAG, "AgentConnection heartbeat");
                lastHeartbeat = now;
            }
            */

            if (result != null && result.length >= 4) {
                sendResult(result);
            }

            handler.postDelayed(this, 100);
        }
    };

    private void sendResult(String[] result) {
        Messenger destination = serviceMessengerForResult;

        if (destination == null) {
            Log.w(TAG, "Result received but no destination Messenger");
            return;
        }

        Message message = Message.obtain(
                null,
                IpcProtocol.MSG_AGENT_RESULT
        );

        Bundle data = new Bundle();

        data.putString(
                IpcProtocol.KEY_PACKAGE,
                packageName
        );

        data.putString(
                IpcProtocol.KEY_TASK_ID,
                result[0]
        );

        data.putInt(
                IpcProtocol.KEY_STATUS,
                parseInt(result[1], -1)
        );

        data.putInt(
                IpcProtocol.KEY_STEP_INDEX,
                parseInt(result[2], 0)
        );

        data.putString(
                IpcProtocol.KEY_ERROR,
                result[3]
        );

        message.setData(data);

        try {
            destination.send(message);
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to send task result", e);
        }
    }

    private void sendStatus(Messenger destination, String text) {
        if (destination == null) {
            return;
        }

        Message message = Message.obtain(
                null,
                IpcProtocol.MSG_AGENT_STATUS
        );

        Bundle data = new Bundle();
        data.putString(IpcProtocol.KEY_PACKAGE, packageName);
        data.putString(IpcProtocol.KEY_TEXT, text);
        message.setData(data);

        try {
            destination.send(message);
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to send status", e);
        }
    }

    private void sendToService(Message message) {
        if (serviceMessenger == null) {
            Log.w(TAG, "Service Messenger is not ready");
            return;
        }

        try {
            serviceMessenger.send(message);
        } catch (RemoteException e) {
            Log.e(TAG, "Service communication failed", e);
        }
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}