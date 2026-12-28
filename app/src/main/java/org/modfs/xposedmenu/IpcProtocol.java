package org.modfs.xposedmenu;

public final class IpcProtocol {
    private IpcProtocol() {}

    // Controller UI -> Controller Service
    public static final int MSG_UI_REGISTER = 1;
    public static final int MSG_UI_UNREGISTER = 2;
    public static final int MSG_SET_ALLOWED_PACKAGE = 3;
    public static final int MSG_SUBMIT_TASK = 4;

    // Agent -> Controller Service
    public static final int MSG_AGENT_REGISTER = 10;
    public static final int MSG_AGENT_RESULT = 11;
    public static final int MSG_AGENT_STATUS = 12;
    public static final int MSG_AGENT_READY = 13;
    public static final int MSG_AGENT_INIT_FAILED = 14;

    // Controller Service -> Agent
    public static final int MSG_AGENT_REGISTERED = 20;
    public static final int MSG_AGENT_SUBMIT_TASK = 21;

    // Controller Service -> Controller UI
    public static final int MSG_UI_STATUS = 30;
    public static final int MSG_UI_RESULT = 31;

    public static final String KEY_PACKAGE = "package";
    public static final String KEY_PROCESS = "process";
    public static final String KEY_TASK_ID = "taskId";
    public static final String KEY_TIMEOUT_MS = "timeoutMs";
    public static final String KEY_TYPES = "types";
    public static final String KEY_COMPONENT_TYPES = "componentTypes";
    public static final String KEY_TARGETS = "targets";
    public static final String KEY_DURATIONS_MS = "durationsMs";
    public static final String KEY_TASK_JSON = "taskJson";

    public static final String KEY_STATUS = "status";
    public static final String KEY_STEP_INDEX = "stepIndex";
    public static final String KEY_ERROR = "error";
    public static final String KEY_TEXT = "text";

    public static final String ACTION_RUN_TASKS = "org.modfs.xposedmenu.action.RUN_TASKS";
    public static final String ACTION_DUMP_CLICKABLES =
            "org.modfs.xposedmenu.action.DUMP_CLICKABLES";
}