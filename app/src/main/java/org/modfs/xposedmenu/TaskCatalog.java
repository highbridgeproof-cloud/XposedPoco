
package org.modfs.xposedmenu;

import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;

public final class TaskCatalog {

    private TaskCatalog() {}

    public static List<Bundle> createTasks() {
        List<Bundle> tasks = new ArrayList<>();

        // Task 1
        tasks.add(createTask(
                "poikatsu_001",
                "com.shogunstudios.poikatsuhakkosusumukun",
                300000,
                new int[]{
                        0, 1, 0, 1, 0
                },
                new String[]{
                        "", "Button", "", "Button", ""
                },
                new String[]{
                        "",
                        "Canvas/SafeArea/NextSceneButton",
                        "",
                        "Canvas/SafeArea/DailyBonusUI/DailyBonusDialog/Bg/CloseButton",
                        ""
                },
                new int[]{
                        1000, 0, 2000, 0, 1000
                }
        ));

        // Task 2
        tasks.add(createTask(
                "poikatsu_002",
                "com.shogunstudios.poikatsukinokonoko",
                300000,
                new int[]{
                        0, 1, 0
                },
                new String[]{
                        "", "Button", ""
                },
                new String[]{
                        "",
                        "Canvas/SafeArea/NextSceneButton",
                        ""
                },
                new int[]{
                        1000, 0, 1000
                }
        ));

        return tasks;
    }

    private static Bundle createTask(
            String taskId,
            String packageName,
            int timeoutMs,
            int[] types,
            String[] componentTypes,
            String[] targets,
            int[] durationsMs
    ) {
        Bundle data = new Bundle();

        data.putString(IpcProtocol.KEY_TASK_ID, taskId);
        data.putString(IpcProtocol.KEY_PACKAGE, packageName);
        data.putInt(IpcProtocol.KEY_TIMEOUT_MS, timeoutMs);
        data.putIntArray(IpcProtocol.KEY_TYPES, types);
        data.putStringArray(
                IpcProtocol.KEY_COMPONENT_TYPES, componentTypes
        );
        data.putStringArray(IpcProtocol.KEY_TARGETS, targets);
        data.putIntArray(
                IpcProtocol.KEY_DURATIONS_MS, durationsMs
        );

        return data;
    }
}
