package org.modfs.xposedmenu;

import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;

public class TaskControllerService extends Service {
    private static final String TAG = "XposedPocoController";
    private static final String PREFS = "controller";
    private static final String KEY_ALLOWED_PACKAGE = "allowed_package";
    private static final String KEY_ALLOWED_PACKAGES = "allowed_packages";

    private final Map<String, AgentRecord> agents = new HashMap<>();
    private final Set<Messenger> uiClients = new HashSet<>();
    private final List<DisplaySlot> displaySlots = new ArrayList<>();
    private final Queue<QueuedTask> taskQueue = new ArrayDeque<>();
    private final Map<String, DisplaySlot> activeTasks = new HashMap<>();
    private final Map<String, QueuedTask> pendingTasks = new HashMap<>();
    // 通常タスクのDisplay/force-stop管理を使わない、単発DUMPの追跡。
    private final Map<String, String> standaloneDumpTasks = new HashMap<>();
    private static final long AGENT_WAIT_TIMEOUT_MS = 100000;
    // 古い非同期display検出結果が、後から開始した再検出結果を上書きしないための世代番号。
    private int displayInspectionGeneration = 0;

    private Messenger serviceMessenger;

    private static final class AgentRecord {
        final String packageName;
        final String processName;
        final int uid;
        final Messenger messenger;
        boolean ready = false;
        IBinder.DeathRecipient deathRecipient;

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
        inspectVirtualDisplays();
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

            case IpcProtocol.MSG_AGENT_READY:
                receiveAgentReady(msg);
                break;

            case IpcProtocol.MSG_AGENT_INIT_FAILED:
                receiveAgentInitFailed(msg);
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

        // UIでの事前登録がなくても、ソース内TaskCatalogに定義された
        // パッケージからのAgent登録は許可する。
        if (!allowedPackages.contains(claimedPackage)
                && !TaskCatalog.containsPackage(claimedPackage)) {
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

        // Agentプロセスが予期せず終了した場合、タスクのタイムアウトを待たずに
        // アプリを停止してDisplayスロットを解放する。
        record.deathRecipient = () -> handler.post(() -> handleAgentDeath(record));
        try {
            record.messenger.getBinder().linkToDeath(record.deathRecipient, 0);
        } catch (RemoteException e) {
            Log.w(TAG, "Agent already dead during registration: " + packageName, e);
            return;
        }

        AgentRecord previous = agents.put(packageName, record);
        if (previous != null) {
            unlinkAgentDeathRecipient(previous);
        }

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
        dispatchWaitingTask(packageName, record);
    }

    private void handleAgentDeath(AgentRecord deadAgent) {
        if (agents.get(deadAgent.packageName) != deadAgent) {
            return;
        }

        agents.remove(deadAgent.packageName);
        Log.e(TAG, "Agent process died: package=" + deadAgent.packageName
                + " process=" + deadAgent.processName);
        sendStatus("Agent process died unexpectedly: " + deadAgent.packageName);

        for (DisplaySlot slot : new ArrayList<>(displaySlots)) {
            if (slot.isBusy()
                    && deadAgent.packageName.equals(slot.packageName)
                    && slot.state != DisplaySlot.State.STOPPING) {
                finishTask(slot.taskId, true);
                return;
            }
        }
    }

    private void unlinkAgentDeathRecipient(AgentRecord agent) {
        if (agent == null || agent.deathRecipient == null) {
            return;
        }
        try {
            agent.messenger.getBinder().unlinkToDeath(agent.deathRecipient, 0);
        } catch (RuntimeException e) {
            // Binderが既に死亡・解除済みの場合も後続のクリーンアップを続ける。
            Log.w(TAG, "Agent death recipient already cleared: "
                    + agent.packageName, e);
        }
    }

    private void receiveAgentReady(Message msg) {
        String packageName = msg.getData().getString(
                IpcProtocol.KEY_PACKAGE, ""
        );
        AgentRecord agent = agents.get(packageName);
        if (agent == null || agent.uid != msg.sendingUid) {
            Log.w(TAG, "Rejected native-ready signal from unknown agent");
            return;
        }

        if (agent.ready) return;
        agent.ready = true;
        Log.i(TAG, "Agent native runtime ready: " + packageName);
        sendStatus("Agent native runtime ready: " + packageName);
        dispatchWaitingTask(packageName, agent);
    }

    private void receiveAgentInitFailed(Message msg) {
        String packageName = msg.getData().getString(
                IpcProtocol.KEY_PACKAGE, ""
        );
        AgentRecord agent = agents.get(packageName);
        if (agent == null || agent.uid != msg.sendingUid) {
            Log.w(TAG, "Rejected native-init failure from unknown agent");
            return;
        }

        String reason = msg.getData().getString(
                IpcProtocol.KEY_TEXT, "BNM initialization failed"
        );
        Log.e(TAG, "Agent native initialization failed: "
                + packageName + " reason=" + reason);
        sendStatus("Agent initialization failed: " + packageName
                + " / " + reason);

        for (DisplaySlot slot : new ArrayList<>(displaySlots)) {
            if (slot.isBusy()
                    && packageName.equals(slot.packageName)
                    && slot.state == DisplaySlot.State.WAITING_AGENT) {
                finishTask(slot.taskId, true);
                return;
            }
        }
    }

    private void submitTaskToAgent(Message msg) {
        if (enqueueTask(msg.getData())) {
            scheduleNextTasks();
        }
    }

    
    private boolean containsQueuedTask(String taskId) {
        for (QueuedTask task : taskQueue) {
            if (task.taskId.equals(taskId)) {
                return true;
            }
        }

        return false;
    }
    private void scheduleNextTasks() {
        while (true) {
            DisplaySlot slot = getFreeDisplaySlot();

            if (slot == null) {
                Log.i(TAG, "No free display slot");
                return;
            }

            QueuedTask task = pollRunnableTask();

            if (task == null) {
                return;
            }

            slot.assign(task.packageName, task.taskId);

            activeTasks.put(task.taskId, slot);
            pendingTasks.put(task.taskId, task);

            // Agent登録待ち状態にする。
            // アプリ起動直後にAgentが登録される可能性があるため、
            // rootコマンド実行前に状態を変更しておく。
            slot.state = DisplaySlot.State.WAITING_AGENT;

            Log.i(TAG,
                    "Task assigned id=" + task.taskId
                            + " package=" + task.packageName
                            + " display=" + slot.displayId
            );

            launchTask(task, slot);
        }
    }

    private QueuedTask pollRunnableTask() {
        Iterator<QueuedTask> iterator = taskQueue.iterator();

        while (iterator.hasNext()) {
            QueuedTask task = iterator.next();

            if (isPackageActive(task.packageName)) {
                continue;
            }

            iterator.remove();
            return task;
        }

        return null;
    }

    private boolean isPackageActive(String packageName) {
        for (DisplaySlot slot : displaySlots) {
            if (slot.isBusy()
                    && packageName.equals(slot.packageName)) {
                return true;
            }
        }

        return false;
    }
    private void launchTask(QueuedTask task, DisplaySlot slot) {
        new Thread(() -> {
            boolean success = false;
            String output = "";

            try {
                String stopCommand =
                        "am force-stop " + task.packageName;

                RootShell.Result stopResult =
                        RootShell.exec(stopCommand, 10000);

                if (!stopResult.isSuccess()) {
                    throw new RuntimeException(
                            "force-stop failed: " + stopResult.output
                    );
                }
                String cmdStartResolve = "cmd package resolve-activity --brief " + task.packageName;
                String[] activityResulver = RootShell.exec(cmdStartResolve, 15000).output.split("\n");   
                Log.i(TAG, RootShell.exec(cmdStartResolve, 15000).output);             
                String startActivity = activityResulver[activityResulver.length - 1];
                String startCommand =  "am start --display " + slot.displayId + " -n " + startActivity;

                RootShell.Result startResult = RootShell.exec(startCommand, 15000);

                output = startResult.output;

                if (!startResult.isSuccess()
                        || output.contains("Error:")) {
                    throw new RuntimeException(
                            "App launch failed: " + output
                    );
                }

                success = true;

            } catch (Exception e) {
                output = e.toString();
                Log.e(TAG, "Task launch failed: " + task.taskId, e);
            }

            final boolean launchSuccess = success;
            final String launchOutput = output;

            handler.post(() -> {
                DisplaySlot current = activeTasks.get(task.taskId);

                // すでに別の処理で解放されていた場合は何もしない
                if (current != slot) {
                    return;
                }

                if (!launchSuccess) {
                    sendStatus(
                            "App launch failed: " + task.packageName
                                    + " / " + launchOutput
                    );

                    finishTask(task.taskId, false);
                    return;
                }

                Log.i(TAG,
                        "App launch command completed task=" + task.taskId
                                + " display=" + slot.displayId
                );

                sendStatus(
                        "Waiting for Agent: " + task.packageName
                                + " display=" + slot.displayId
                );

                handler.postDelayed(() -> {
                    DisplaySlot waiting = activeTasks.get(task.taskId);

                    if (waiting == slot
                            && slot.state == DisplaySlot.State.WAITING_AGENT) {
                        sendStatus(
                                "Agent registration timeout: "
                                        + task.packageName
                        );

                        finishTask(task.taskId, true);
                    }
                }, AGENT_WAIT_TIMEOUT_MS);
            });
        }, "Launch-" + task.taskId).start();
    }
    private void dispatchWaitingTask(
            String packageName,
            AgentRecord agent
    ) {
        if (!agent.ready) {
            Log.i(TAG, "Agent connected; waiting for native runtime: " + packageName);
            return;
        }

        for (DisplaySlot slot : displaySlots) {
            if (slot.state != DisplaySlot.State.WAITING_AGENT
                    || !packageName.equals(slot.packageName)) {
                continue;
            }

            QueuedTask task = pendingTasks.get(slot.taskId);

            if (task == null) {
                Log.e(TAG,
                        "Pending task not found: " + slot.taskId
                );
                finishTask(slot.taskId, false);
                return;
            }

            sendTaskToAgent(task, slot, agent);
            return;
        }

        Log.i(TAG,
                "Agent registered without waiting task: " + packageName
        );
    }

    private void sendTaskToAgent(
            QueuedTask task,
            DisplaySlot slot,
            AgentRecord agent
    ) {
        try {
            Message taskMessage = Message.obtain(
                    null,
                    IpcProtocol.MSG_AGENT_SUBMIT_TASK
            );

            taskMessage.setData(new Bundle(task.data));
            taskMessage.replyTo = serviceMessenger;

            agent.messenger.send(taskMessage);

            slot.state = DisplaySlot.State.RUNNING;

            Log.i(TAG,
                    "Task dispatched id=" + task.taskId
                            + " package=" + task.packageName
                            + " display=" + slot.displayId
            );

            sendStatus("Task started: " + task.taskId);

            long timeoutMs = Math.max(1000L,
                    task.data.getInt(IpcProtocol.KEY_TIMEOUT_MS, 300000));
            handler.postDelayed(() -> {
                DisplaySlot current = activeTasks.get(task.taskId);
                if (current == slot
                        && current.state == DisplaySlot.State.RUNNING) {
                    Log.e(TAG, "Task execution timeout: " + task.taskId);
                    sendStatus("Task execution timeout: " + task.taskId);
                    finishTask(task.taskId, true);
                }
            }, timeoutMs + 15000L);

        } catch (RemoteException e) {
            Log.e(TAG,
                    "Failed to dispatch task: " + task.taskId, e
            );

            agents.remove(task.packageName);
            finishTask(task.taskId, false);
        }
    }

    private void receiveAgentResult(Message msg) {
        String packageName = msg.getData().getString(
                IpcProtocol.KEY_PACKAGE, ""
        );

        String taskId = msg.getData().getString(
                IpcProtocol.KEY_TASK_ID, ""
        );

        AgentRecord agent = agents.get(packageName);

        if (agent == null || agent.uid != msg.sendingUid) {
            Log.w(TAG, "Rejected result from unknown agent");
            return;
        }

        String standalonePackage = standaloneDumpTasks.get(taskId);
        boolean standaloneDump = packageName.equals(standalonePackage);
        DisplaySlot slot = activeTasks.get(taskId);

        if (!standaloneDump
                && (slot == null || !packageName.equals(slot.packageName))) {
            Log.w(TAG, "Rejected result for unknown task: " + taskId);
            return;
        }

        int status = msg.getData().getInt(
                IpcProtocol.KEY_STATUS, -1
        );
        int stepIndex = msg.getData().getInt(
                IpcProtocol.KEY_STEP_INDEX, 0
        );
        String error = msg.getData().getString(
                IpcProtocol.KEY_ERROR, ""
        );

        Log.i(TAG,
                "Task result id=" + taskId
                        + " status=" + status
                        + " step=" + stepIndex
                        + " error=" + error
        );

        for (Messenger client : new ArrayList<>(uiClients)) {
            try {
                Message result = Message.obtain(
                        null,
                        IpcProtocol.MSG_UI_RESULT
                );
                result.setData(new Bundle(msg.getData()));
                client.send(result);
            } catch (RemoteException e) {
                uiClients.remove(client);
            }
        }

        if (standaloneDump) {
            standaloneDumpTasks.remove(taskId);
            sendStatus("ClickableObjects dump finished: " + packageName
                    + " status=" + status);
            // DUMPはアプリもDisplayも終了・解放しない。
            return;
        }

        finishTask(taskId, true);
    }

    private void dispatchStandaloneDumps(String requestedPackage) {
        List<Bundle> dumpTasks = TaskCatalog.createDumpTasks(requestedPackage);
        if (dumpTasks.isEmpty()) {
            sendStatus("Invalid package name for ClickableObjects dump");
            return;
        }

        // 明示指定されたパッケージはインストール済みであることを確認してから
        // Agent登録許可リストへ追加する。Agent UID/package照合はregisterAgent側で行う。
        if (requestedPackage != null && !requestedPackage.trim().isEmpty()) {
            String target = requestedPackage.trim();
            try {
                getPackageManager().getApplicationInfo(target, 0);
                addAllowedPackage(target);
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                sendStatus("DUMP target package is not installed: " + target);
                return;
            }
        }

        int dispatched = 0;
        for (Bundle data : dumpTasks) {
            String packageName = data.getString(IpcProtocol.KEY_PACKAGE, "");
            AgentRecord agent = agents.get(packageName);

            if (agent == null || !agent.ready) {
                sendStatus("DUMP skipped; running Agent is not ready: "
                        + packageName);
                continue;
            }

            String baseTaskId = data.getString(IpcProtocol.KEY_TASK_ID, "dump");
            String taskId = baseTaskId + "_" + System.currentTimeMillis();
            data.putString(IpcProtocol.KEY_TASK_ID, taskId);

            try {
                Message taskMessage = Message.obtain(
                        null,
                        IpcProtocol.MSG_AGENT_SUBMIT_TASK
                );
                taskMessage.setData(new Bundle(data));
                taskMessage.replyTo = serviceMessenger;

                standaloneDumpTasks.put(taskId, packageName);
                agent.messenger.send(taskMessage);
                dispatched++;

                Log.i(TAG, "Standalone DUMP dispatched id=" + taskId
                        + " package=" + packageName);
                sendStatus("ClickableObjects dump started: " + packageName);

                handler.postDelayed(() -> {
                    if (standaloneDumpTasks.remove(taskId) != null) {
                        Log.e(TAG, "Standalone DUMP timed out: " + taskId);
                        sendStatus("ClickableObjects dump timed out: "
                                + packageName);
                    }
                }, 135000L);
            } catch (RemoteException e) {
                standaloneDumpTasks.remove(taskId);
                Log.e(TAG, "Failed to dispatch standalone DUMP: "
                        + packageName, e);
                sendStatus("ClickableObjects dump dispatch failed: "
                        + packageName);
            }
        }

        sendStatus("Standalone ClickableObjects DUMP dispatched: "
                + dispatched + "/" + dumpTasks.size()
                + " (running apps only)");
    }

    private void finishTask(String taskId, boolean stopApp) {
        DisplaySlot slot = activeTasks.get(taskId);

        if (slot == null || slot.state == DisplaySlot.State.STOPPING) {
            return;
        }

        String packageName = slot.packageName;

        // 停止処理を開始した時点でAgentを切り離す。
        // force-stopによるBinder deathを二重終了として扱わない。
        AgentRecord agent = agents.remove(packageName);
        unlinkAgentDeathRecipient(agent);

        slot.state = DisplaySlot.State.STOPPING;

        Log.i(TAG,
                "Finishing task id=" + taskId
                        + " package=" + packageName
                        + " display=" + slot.displayId
        );

        if (!stopApp) {
            sendStatus("Task failed: " + taskId);
        }

        new Thread(() -> {
            // 成功・失敗・タイムアウト・Agent異常終了のすべてで停止する。
            // 途中で起動したアプリやバックグラウンドServiceも残さない。
            try {
                RootShell.Result result = RootShell.exec(
                        "am force-stop " + packageName,
                        10000
                );

                if (!result.isSuccess()) {
                    Log.e(TAG, "force-stop failed for " + packageName
                            + ": " + result.output);
                } else {
                    Log.i(TAG, "App force-stopped: " + packageName);
                }
            } catch (Exception e) {
                Log.e(TAG, "force-stop exception for " + packageName, e);
            }

            handler.post(() -> {
                // 途中で別タスクに変わっていないか確認
                if (activeTasks.get(taskId) != slot) {
                    return;
                }

                AgentRecord remainingAgent = agents.remove(packageName);
                unlinkAgentDeathRecipient(remainingAgent);
                pendingTasks.remove(taskId);
                activeTasks.remove(taskId);

                slot.release();

                Log.i(TAG,
                        "Display released id=" + slot.displayId
                                + " task=" + taskId
                );

                sendStatus("Task finished: " + taskId);
                if (taskQueue.isEmpty() && activeTasks.isEmpty()) {
                    catalogRunActive = false;
                    sendStatus("Task catalog completed");
                }

                scheduleNextTasks();
            });
        }, "Finish-" + taskId).start();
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

    private void inspectVirtualDisplays() {
        inspectVirtualDisplays(null);
    }

    /**
     * 現在のoverlay displayを再検出する。
     * onCompleteはdisplay slotの更新後にHandler(main thread)上で呼び出す。
     */
    private void inspectVirtualDisplays(Runnable onComplete) {
        final int generation = ++displayInspectionGeneration;

        new Thread(() -> {
            try {
                RootShell.Result display = RootShell.exec(
                        "dumpsys display",
                        10000
                );
                List<Integer> displayIds = parseOverlayDisplayIds(display.output);
                Log.i(TAG, "Overlay Display IDs (generation="
                        + generation + "): " + displayIds);

                handler.post(() -> {
                    // 後から開始した検出がある場合、古い結果は破棄する。
                    if (generation != displayInspectionGeneration) {
                        Log.i(TAG, "Ignoring stale display inspection: "
                                + generation);
                        return;
                    }

                    initializeDisplaySlots(displayIds);

                    if (onComplete != null) {
                        onComplete.run();
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Display inspection failed", e);
                handler.post(() -> {
                    if (generation == displayInspectionGeneration
                            && onComplete != null) {
                        taskQueue.clear();
                        catalogRunActive = false;
                        sendStatus("Display inspection failed: " + e);
                    }
                });
            }
        }, "InspectVirtualDisplays-" + generation).start();
    }

    private List<Integer> parseOverlayDisplayIds(String dump) {
        List<Integer> ids = new ArrayList<>();

        Pattern pattern = Pattern.compile(
                "displayId=(\\d+), uniqueId='overlay:\\d+'"
        );

        Matcher matcher = pattern.matcher(dump);

        while (matcher.find()) {
            int id = Integer.parseInt(matcher.group(1));

            if (!ids.contains(id)) {
                ids.add(id);
            }
        }

        return ids;
    }

    private void initializeDisplaySlots(List<Integer> displayIds) {
        displaySlots.clear();

        for (int displayId : displayIds) {
            displaySlots.add(new DisplaySlot(displayId));
        }

        Log.i(TAG, "Display slots initialized: " + displaySlots.size());

        for (DisplaySlot slot : displaySlots) {
            Log.i(TAG, "Display slot: id=" + slot.displayId
                    + " busy=" + slot.isBusy());
        }
    } 
    private DisplaySlot getFreeDisplaySlot() {
        for (DisplaySlot slot : displaySlots) {
            if (slot.isFree()) {
                return slot;
            }
        }
        return null;
    }   
    private static final class QueuedTask {
        final String packageName;
        final String taskId;
        final Bundle data;

        QueuedTask(Bundle source) {
            data = new Bundle(source);
            packageName = data.getString(
                    IpcProtocol.KEY_PACKAGE, ""
            );
            taskId = data.getString(
                    IpcProtocol.KEY_TASK_ID, ""
            );
        }
    }

    private boolean catalogRunActive = false;

    @Override
    public int onStartCommand(
            Intent intent,
            int flags,
            int startId
    ) {
        if (intent == null) {
            return START_NOT_STICKY;
        }

        final boolean dumpClickables =
                IpcProtocol.ACTION_DUMP_CLICKABLES.equals(intent.getAction());
        if (!dumpClickables
                && !IpcProtocol.ACTION_RUN_TASKS.equals(intent.getAction())) {
            return START_NOT_STICKY;
        }

        // DUMPは既に起動中のUnityプロセスへ直接送信する。
        // Display再検出・アプリ起動・通常タスク終了処理は一切通さない。
        if (dumpClickables) {
            dispatchStandaloneDumps(
                    intent.getStringExtra(IpcProtocol.KEY_PACKAGE));
            return START_NOT_STICKY;
        }

        if (catalogRunActive) {
            sendStatus("Task catalog is already running");
            return START_NOT_STICKY;
        }

        // 実行中の手動タスクなどがある状態でslotを作り直すと、
        // 使用中Displayとの対応が崩れるため、カタログ開始を拒否する。
        if (!activeTasks.isEmpty() || !taskQueue.isEmpty()) {
            sendStatus("Cannot start task catalog while tasks are active or queued");
            return START_NOT_STICKY;
        }

        List<Bundle> tasks = TaskCatalog.createTasks();

        if (tasks.isEmpty()) {
            sendStatus("Task catalog is empty");
            return START_NOT_STICKY;
        }

        catalogRunActive = true;

        int added = 0;

        for (Bundle data : tasks) {
            if (enqueueTask(data)) {
                added++;
            }
        }

        sendStatus("Task catalog submitted: "
                + added + "/" + tasks.size());

        if (added == 0) {
            catalogRunActive = false;
            return START_NOT_STICKY;
        }

        // catalog開始時点のoverlay display構成を取り直してから割り当てる。
        inspectVirtualDisplays(() -> {
            if (displaySlots.isEmpty()) {
                taskQueue.clear();
                catalogRunActive = false;
                sendStatus("No overlay display found; task catalog cancelled");
                return;
            }
            scheduleNextTasks();
        });

        return START_NOT_STICKY;
    }

    private boolean enqueueTask(Bundle data) {
        QueuedTask task = new QueuedTask(data);

        if (task.packageName.isEmpty()
                || task.taskId.isEmpty()) {
            sendStatus("Invalid task definition");
            return false;
        }

        if (!task.packageName.matches("[A-Za-z0-9_.]+")) {
            sendStatus("Invalid package name: " + task.packageName);
            return false;
        }

        if (activeTasks.containsKey(task.taskId)
                || pendingTasks.containsKey(task.taskId)
                || containsQueuedTask(task.taskId)) {
            sendStatus("Duplicate taskId: " + task.taskId);
            return false;
        }

        taskQueue.add(task);

        Log.i(TAG,
                "Task queued id=" + task.taskId
                        + " package=" + task.packageName
        );

        return true;
    }

}