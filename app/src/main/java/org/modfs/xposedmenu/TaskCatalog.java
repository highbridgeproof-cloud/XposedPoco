package org.modfs.xposedmenu;

import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;

public final class TaskCatalog {

    private TaskCatalog() {}

    public static boolean containsPackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }

        for (Bundle task : createTasks()) {
            if (packageName.equals(
                    task.getString(IpcProtocol.KEY_PACKAGE, "")
            )) {
                return true;
            }
        }

        return false;
    }

    public static List<Bundle> createTasks() {
        List<Bundle> tasks = new ArrayList<>();

        tasks.add(createTask(
                "poikatsu_001",
                "com.shogunstudios.poikatsuhakkosusumukun",
                300000,
                "{\n" +
                "  \"steps\": [\n" +
                "    {\"type\": \"WAIT\", \"durationMs\": 1000},\n" +
                "    {\n" +
                "      \"type\": \"PRIORITY_CLICK\",\n" +
                "      \"rescanIntervalMs\": 500,\n" +
                "      \"maxActions\": 30,\n" +
                "      \"maxEmptyScans\": 5,\n" +
                "      \"rules\": [\n" +
                "        {\"priority\": 100, \"componentType\": \"Button\", \"pathContains\": \"CloseButton\"},\n" +
                "        {\"priority\": 90, \"componentType\": \"Button\", \"pathContains\": \"RewardButton\"},\n" +
                "        {\"priority\": 80, \"componentType\": \"Button\", \"name\": \"NextSceneButton\"}\n" +
                "      ],\n" +
                "      \"stopConditions\": [\n" +
                "        {\"type\": \"OBJECT_EXISTS\", \"pathContains\": \"ResultDialog\"}\n" +
                "      ]\n" +
                "    }\n" +
                "  ]\n" +
                "}"
        ));

        tasks.add(createTask(
                "poikatsu_002",
                "com.shogunstudios.poikatsukinokonoko",
                300000,
                "{\n" +
                "  \"steps\": [\n" +
                "    {\"type\": \"WAIT\", \"durationMs\": 1000},\n" +
                "    {\n" +
                "      \"type\": \"PRIORITY_CLICK\",\n" +
                "      \"rescanIntervalMs\": 500,\n" +
                "      \"maxActions\": 20,\n" +
                "      \"maxEmptyScans\": 5,\n" +
                "      \"rules\": [\n" +
                "        {\"priority\": 100, \"componentType\": \"Button\", \"pathContains\": \"CloseButton\"},\n" +
                "        {\"priority\": 80, \"componentType\": \"Button\", \"name\": \"NextSceneButton\"}\n" +
                "      ],\n" +
                "      \"stopConditions\": []\n" +
                "    }\n" +
                "  ]\n" +
                "}"
        ));

        return tasks;
    }

    private static Bundle createTask(
            String taskId,
            String packageName,
            int timeoutMs,
            String taskJson
    ) {
        Bundle data = new Bundle();
        data.putString(IpcProtocol.KEY_TASK_ID, taskId);
        data.putString(IpcProtocol.KEY_PACKAGE, packageName);
        data.putInt(IpcProtocol.KEY_TIMEOUT_MS, timeoutMs);
        data.putString(IpcProtocol.KEY_TASK_JSON, taskJson);
        return data;
    }
}
