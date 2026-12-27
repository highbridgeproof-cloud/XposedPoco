package org.modfs.xposedmenu;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {
    private Messenger serviceMessenger;
    private boolean bound = false;

    private EditText packageInput;
    private EditText taskIdInput;
    private EditText targetInput;
    private EditText targetInput2;
    private TextView statusView;

    private final Messenger uiMessenger = new Messenger(
            new Handler(Looper.getMainLooper(), msg -> {
                handleServiceMessage(msg);
                return true;
            })
    );

    private final ServiceConnection serviceConnection =
            new ServiceConnection() {
                @Override
                public void onServiceConnected(
                        ComponentName name,
                        android.os.IBinder binder
                ) {
                    serviceMessenger = new Messenger(binder);
                    bound = true;

                    Message register = Message.obtain(
                            null,
                            IpcProtocol.MSG_UI_REGISTER
                    );
                    register.replyTo = uiMessenger;
                    sendToService(register);

                    appendStatus("Controller Service connected");
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    serviceMessenger = null;
                    bound = false;
                    appendStatus("Controller Service disconnected");
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        buildUi();

        Intent intent = new Intent(
                this,
                TaskControllerService.class
        );

        bindService(
                intent,
                serviceConnection,
                Context.BIND_AUTO_CREATE
        );
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);

        packageInput = createInput(
                "Target package name",
                "com.shogunstudios.poikatsuhakkosusumukun"
        );

        Button allowButton = new Button(this);
        allowButton.setText("Add allowed package");
        allowButton.setOnClickListener(v -> setAllowedPackage());

        taskIdInput = createInput(
                "Task ID",
                "controller_test_001"
        );

        targetInput = createInput(
                "Button target path",
                "Canvas/SafeArea/NextSceneButton"
        );

        targetInput2 = createInput(
                "Second Button target path",
                "Canvas/SafeArea/DailyBonusUI/DailyBonusDialog/Bg/CloseButton"
        );

        Button submitButton = new Button(this);
        submitButton.setText("Send test task");
        submitButton.setOnClickListener(v -> submitTestTask());

        statusView = new TextView(this);
        statusView.setText("Waiting for Controller Service...");
        statusView.setTextIsSelectable(true);

        ScrollView scrollView = new ScrollView(this);
        scrollView.addView(statusView);

        root.addView(packageInput);
        root.addView(
                allowButton,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                )
        );

        root.addView(taskIdInput);
        root.addView(targetInput);
        root.addView(targetInput2);

        root.addView(
                submitButton,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                )
        );

        root.addView(
                scrollView,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        0,
                        1
                )
        );

        setContentView(root);
    }

    private EditText createInput(String hint, String initialValue) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setText(initialValue);
        return input;
    }

    private void setAllowedPackage() {
        String packageName =
                packageInput.getText().toString().trim();

        if (packageName.isEmpty()) {
            appendStatus("Package name is empty");
            return;
        }

        Message message = Message.obtain(
                null,
                IpcProtocol.MSG_SET_ALLOWED_PACKAGE
        );

        message.getData().putString(
                IpcProtocol.KEY_PACKAGE,
                packageName
        );

        sendToService(message);
    }

    private void submitTestTask() {
        String packageName =
                packageInput.getText().toString().trim();

        String taskId =
                taskIdInput.getText().toString().trim();

        String target1 =
                targetInput.getText().toString().trim();

        String target2 =
                targetInput2.getText().toString().trim();

        if (packageName.isEmpty()
                || taskId.isEmpty()
                || target1.isEmpty()
                || target2.isEmpty()) {
                appendStatus("Package, task ID and targets are required");
                return;
        }

        /*
        * Step 0: Wait 1000ms
        * Step 1: Click Button 1
        * Step 2: Wait 2000ms
        * Step 3: Click Button 2
        * Step 4: Wait 1000ms
        */

        int[] types = {
                0, // Wait
                1, // ClickComponent
                0, // Wait
                1, // ClickComponent
                0  // Wait
        };

        String[] componentTypes = {
                "",
                "Button",
                "",
                "Button",
                ""
        };

        String[] targets = {
                "",
                target1,
                "",
                target2,
                ""
        };

        int[] durationsMs = {
                10000,
                0,
                3000,
                0,
                1000
        };

        Message message = Message.obtain(
                null,
                IpcProtocol.MSG_SUBMIT_TASK
        );

        Bundle data = new Bundle();

        data.putString(
                IpcProtocol.KEY_PACKAGE,
                packageName
        );

        data.putString(
                IpcProtocol.KEY_TASK_ID,
                taskId
        );

        data.putInt(
                IpcProtocol.KEY_TIMEOUT_MS,
                60000
        );

        data.putIntArray(
                IpcProtocol.KEY_TYPES,
                types
        );

        data.putStringArray(
                IpcProtocol.KEY_COMPONENT_TYPES,
                componentTypes
        );

        data.putStringArray(
                IpcProtocol.KEY_TARGETS,
                targets
        );

        data.putIntArray(
                IpcProtocol.KEY_DURATIONS_MS,
                durationsMs
        );

        message.setData(data);

        sendToService(message);

        appendStatus("Submitting 5-step task: " + taskId);
        }

    private void handleServiceMessage(Message msg) {
        if (msg.what == IpcProtocol.MSG_UI_STATUS) {
            String text = msg.getData().getString(
                    IpcProtocol.KEY_TEXT,
                    ""
            );

            appendStatus(text);

        } else if (msg.what == IpcProtocol.MSG_UI_RESULT) {
            Bundle data = msg.getData();

            String taskId = data.getString(
                    IpcProtocol.KEY_TASK_ID,
                    ""
            );

            int status = data.getInt(
                    IpcProtocol.KEY_STATUS,
                    -1
            );

            int stepIndex = data.getInt(
                    IpcProtocol.KEY_STEP_INDEX,
                    0
            );

            String error = data.getString(
                    IpcProtocol.KEY_ERROR,
                    ""
            );

            appendStatus(
                    "RESULT id=" + taskId
                            + " status=" + status
                            + " step=" + stepIndex
                            + " error=" + error
            );
        }
    }

    private void sendToService(Message message) {
        if (!bound || serviceMessenger == null) {
            appendStatus("Controller Service is not connected");
            return;
        }

        try {
            serviceMessenger.send(message);
        } catch (RemoteException e) {
            appendStatus("Service communication error: " + e);
        }
    }

    private void appendStatus(String text) {
        if (statusView == null) {
            return;
        }

        statusView.append("\n" + text);
    }

    @Override
    protected void onDestroy() {
        if (bound && serviceMessenger != null) {
            Message unregister = Message.obtain(
                    null,
                    IpcProtocol.MSG_UI_UNREGISTER
            );

            unregister.replyTo = uiMessenger;
            sendToService(unregister);
        }

        if (bound) {
            unbindService(serviceConnection);
            bound = false;
        }

        super.onDestroy();
    }
}