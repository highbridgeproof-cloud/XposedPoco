package org.modfs.xposedmenu;

public final class NativeAutomation {
    private NativeAutomation() {}

    static native boolean nativeSubmitTask(
            String taskId,
            int timeoutMs,
            int[] types,
            String[] componentTypes,
            String[] targets,
            int[] durationsMs
    );

    static native boolean nativeSubmitTaskJson(
            String taskId,
            int timeoutMs,
            String taskJson
    );

    // [taskId, status, stepIndex, error]
    // 結果がなければ null
    static native String[] nativePollResult();

    static native int nativeGetInitializationState();
}