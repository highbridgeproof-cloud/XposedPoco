package org.modfs.xposedmenu;

import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class TaskControllerService extends Service {
    private static final String TAG = "XposedPocoController";
    private static final String PREFS = "controller";
    private static final String KEY_ALLOWED_PACKAGE = "allowed_package";
    private static final String KEY_ALLOWED_PACKAGES = "allowed_packages";

    private final Map<String, AgentRecord> agents = new HashMap<>();
    private final Set<Messenger> uiClients = new HashSet<>();

    private Messenger serviceMessenger;

    private static final class AgentRecord {
        final String packageName;
        final String processName;
        final int uid;
        final Messenger messenger;

        AgentRecord(
                String packageName,
                String processName,
                int uid,
                Messenger messenger
        ) {
            this.packageName = packageName;
            this.processName = processName;
            this.uid = uid;
            this.messenger = messenger;
        }
    }

    private final Handler handler = new Handler(msg -> {
        handleMessage(msg);
        return true;
    });

    @Override
    public void onCreate() {
        super.onCreate();
        serviceMessenger = new Messenger(handler);
        Log.i(TAG, "TaskControllerService created");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return serviceMessenger.getBinder();
    }

    private void handleMessage(Message msg) {
        switch (msg.what) {
            case IpcProtocol.MSG_UI_REGISTER:
                if (!isControllerProcess(msg)) return;

                if (msg.replyTo != null) {
                    uiClients.add(msg.replyTo);
                }

                sendCurrentStatus();
                break;

            case IpcProtocol.MSG_UI_UNREGISTER:
                if (!isControllerProcess(msg)) return;

                if (msg.replyTo != null) {
                    uiClients.remove(msg.replyTo);
                }
                break;

            case IpcProtocol.MSG_SET_ALLOWED_PACKAGE:
                if (!isControllerProcess(msg)) return;

                String packageName =
                        msg.getData().getString(
                                IpcProtocol.KEY_PACKAGE,
                                ""
                        ).trim();

                if (!packageName.isEmpty()) {
                    addAllowedPackage(packageName);
                }
                break;

            case IpcProtocol.MSG_SUBMIT_TASK:
                if (!isControllerProcess(msg)) return;

                submitTaskToAgent(msg);
                break;

            case IpcProtocol.MSG_AGENT_REGISTER:
                registerAgent(msg);
                break;

            case IpcProtocol.MSG_AGENT_RESULT:
                receiveAgentResult(msg);
                break;

            case IpcProtocol.MSG_AGENT_STATUS:
                receiveAgentStatus(msg);
                break;

            default:
                Log.w(TAG, "Unknown message: " + msg.what);
                break;
        }
    }

    private SharedPreferences getPreferences() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private Set<String> getAllowedPackages() {
        SharedPreferences prefs = getPreferences();

        Set<String> stored = prefs.getStringSet(
                KEY_ALLOWED_PACKAGES,
                null
        );

        if (stored != null) {
            return new HashSet<>(stored);
        }

        // 旧バージョンの単一パッケージ設定を移行
        Set<String> migrated = new HashSet<>();

        String legacyPackage = prefs.getString(
                KEY_ALLOWED_PACKAGE,
                ""
        );

        if (!legacyPackage.isEmpty()) {
            migrated.add(legacyPackage);
        }

        return migrated;
    }

    private void addAllowedPackage(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) {
            return;
        }

        packageName = packageName.trim();

        Set<String> allowedPackages = getAllowedPackages();

        if (!allowedPackages.add(packageName)) {
            sendStatus("Package already allowed: " + packageName);
            return;
        }

        getPreferences()
                .edit()
                .putStringSet(KEY_ALLOWED_PACKAGES, allowedPackages)
                .apply();

        Log.i(TAG, "Allowed package added: " + packageName);

        sendStatus("Allowed package added: " + packageName);
    }    

    private boolean isControllerProcess(Message msg) {
        return msg.sendingUid == android.os.Process.myUid();
    }

    private boolean isAllowedAgent(int uid, String claimedPackage) {
        if (claimedPackage == null || claimedPackage.isEmpty()) {
            return false;
        }

        Set<String> allowedPackages = getAllowedPackages();

        if (!allowedPackages.contains(claimedPackage)) {
            Log.w(
                    TAG,
                    "Agent package is not in allowlist: " + claimedPackage
                            + " allowed=" + allowedPackages
            );
            return false;
        }

        String[] packages =
                getPackageManager().getPackagesForUid(uid);

        if (packages == null) {
            Log.w(TAG, "No packages found for UID: " + uid);
            return false;
        }

        for (String packageName : packages) {
            if (claimedPackage.equals(packageName)) {
                return true;
            }
        }

        Log.w(
                TAG,
                "Agent UID/package mismatch: uid=" + uid
                        + " claimed=" + claimedPackage
                        + " actual=" + java.util.Arrays.toString(packages)
        );

        return false;
    }

    private void registerAgent(Message msg) {
        if (msg.replyTo == null) {
            Log.w(TAG, "Agent registration rejected: replyTo is null");
            return;
        }

        String packageName =
                msg.getData().getString(IpcProtocol.KEY_PACKAGE, "");

        String processName =
                msg.getData().getString(IpcProtocol.KEY_PROCESS, "");

        int uid = msg.sendingUid;

        if (!isAllowedAgent(uid, packageName)) {
            Log.w(
                    TAG,
                    "Agent registration rejected: package="
                            + packageName + " uid=" + uid
            );
            return;
        }

        AgentRecord record = new AgentRecord(
                packageName,
                processName,
                uid,
                msg.replyTo
        );

        agents.put(packageName, record);

        Log.i(
                TAG,
                "Agent registered package=" + packageName
                        + " process=" + processName
                        + " uid=" + uid
        );

        sendSimpleMessage(
                record.messenger,
                IpcProtocol.MSG_AGENT_REGISTERED
        );

        sendStatus(
                "Agent connected: " + packageName + " (" + processName + ")"
        );
    }

    private void submitTaskToAgent(Message msg) {
        String packageName =
                msg.getData().getString(IpcProtocol.KEY_PACKAGE, "");

        AgentRecord agent = agents.get(packageName);

        if (agent == null) {
            sendStatus("Agent is not connected: " + packageName);
            return;
        }

        try {
            Message taskMessage = Message.obtain(
                    null,
                    IpcProtocol.MSG_AGENT_SUBMIT_TASK
            );

            taskMessage.setData(msg.getData());
            taskMessage.replyTo = serviceMessenger;

            agent.messenger.send(taskMessage);

            String taskId =
                    msg.getData().getString(IpcProtocol.KEY_TASK_ID, "");

            sendStatus("Task sent: " + taskId);

        } catch (RemoteException e) {
            agents.remove(packageName);
            Log.e(TAG, "Failed to send task", e);
            sendStatus("Failed to send task: " + e.getMessage());
        }
    }

    private void receiveAgentResult(Message msg) {
        String packageName =
                msg.getData().getString(IpcProtocol.KEY_PACKAGE, "");

        AgentRecord agent = agents.get(packageName);

        if (agent == null || agent.uid != msg.sendingUid) {
            Log.w(TAG, "Rejected result from unknown agent");
            return;
        }

        String taskId =
                msg.getData().getString(IpcProtocol.KEY_TASK_ID, "");

        int status =
                msg.getData().getInt(IpcProtocol.KEY_STATUS, -1);

        int stepIndex =
                msg.getData().getInt(IpcProtocol.KEY_STEP_INDEX, 0);

        String error =
                msg.getData().getString(IpcProtocol.KEY_ERROR, "");

        Log.i(
                TAG,
                "Task result id=" + taskId
                        + " status=" + status
                        + " step=" + stepIndex
                        + " error=" + error
        );

        for (Messenger client : uiClients) {
            try {
                Message result = Message.obtain(
                        null,
                        IpcProtocol.MSG_UI_RESULT
                );

                result.setData(msg.getData());
                client.send(result);

            } catch (RemoteException e) {
                uiClients.remove(client);
                break;
            }
        }
    }

    private void receiveAgentStatus(Message msg) {
        String packageName =
                msg.getData().getString(IpcProtocol.KEY_PACKAGE, "");

        AgentRecord agent = agents.get(packageName);

        if (agent == null || agent.uid != msg.sendingUid) {
            return;
        }

        String text =
                msg.getData().getString(IpcProtocol.KEY_TEXT, "");

        sendStatus(packageName + ": " + text);
    }

    private void sendSimpleMessage(Messenger target, int what) {
        try {
            target.send(Message.obtain(null, what));
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to send message", e);
        }
    }

    private void sendStatus(String text) {
        Log.i(TAG, text);

        for (Messenger client : uiClients) {
            try {
                Message message = Message.obtain(
                        null,
                        IpcProtocol.MSG_UI_STATUS
                );

                message.getData().putString(
                        IpcProtocol.KEY_TEXT,
                        text
                );

                client.send(message);

            } catch (RemoteException e) {
                uiClients.remove(client);
                break;
            }
        }
    }

    private void sendCurrentStatus() {
        Set<String> allowedPackages = getAllowedPackages();

        sendStatus(
                "Allowed packages: "
                        + (allowedPackages.isEmpty()
                        ? "(not set)"
                        : allowedPackages)
        );

        for (AgentRecord agent : agents.values()) {
            sendStatus(
                    "Agent connected: " + agent.packageName
                            + " (" + agent.processName + ")"
            );
        }
    }
}