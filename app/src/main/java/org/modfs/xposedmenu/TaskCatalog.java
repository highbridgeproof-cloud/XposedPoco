package org.modfs.xposedmenu;

import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * ソース内で実行タスクを定義するカタログ。
 *
 * JSON文字列を直接編集せず、waitMs()/priorityClick()/rule()などの
 * helperを組み合わせてタスクを記述する。
 */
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

        tasks.add(task(
                "poikatsu_001",
                "com.shogunstudios.poikatsuhakkosusumukun",
                300000,
                waitMs(1000),
                priorityClick(
                        500,  // rescanIntervalMs
                        30,   // maxActions
                        5,    // maxEmptyScans
                        rule(100).component("Button").path("CloseButton").build(),
                        rule(90).component("Button").path("RewardButton").build(),
                        rule(80).component("Button").name("NextSceneButton").build()
                ).stopWhen(
                        objectExists().path("ResultDialog").build()
                )
        ));

        tasks.add(task(
                "poikatsu_002",
                "com.shogunstudios.poikatsukinokonoko",
                300000,
                waitMs(1000),
                priorityClick(
                        500,
                        20,
                        5,
                        rule(100).component("Button").path("CloseButton").build(),
                        rule(80).component("Button").name("NextSceneButton").build()
                )
        ));

        return tasks;
    }

    /**
     * DUMP専用タスク。
     * packageName指定時は、そのパッケージを対象にする。
     * 未指定時は従来の標準2アプリを対象にする。
     */
    public static List<Bundle> createDumpTasks(String packageName) {
        List<Bundle> tasks = new ArrayList<>();

        if (packageName != null && !packageName.trim().isEmpty()) {
            String target = packageName.trim();
            if (!target.matches("[A-Za-z0-9_.]+")) {
                return tasks;
            }

            tasks.add(task(
                    "dump_" + Integer.toHexString(target.hashCode()),
                    target,
                    120000,
                    dumpClickables()
            ));
            return tasks;
        }

        addDumpTask(tasks,
                "com.shogunstudios.poikatsuhakkosusumukun", "dump_hakkosusumukun");
        addDumpTask(tasks,
                "com.shogunstudios.poikatsukinokonoko", "dump_kinokonoko");
        return tasks;
    }

    private static void addDumpTask(
            List<Bundle> tasks,
            String targetPackage,
            String taskId
    ) {
        tasks.add(task(
                taskId,
                targetPackage,
                120000,
                dumpClickables()
        ));
    }

    // ---------------------------------------------------------------------
    // Task definition
    // ---------------------------------------------------------------------

    private static Bundle task(
            String taskId,
            String packageName,
            int timeoutMs,
            Step... steps
    ) {
        JSONArray stepArray = new JSONArray();
        for (Step step : steps) {
            stepArray.put(step.toJson());
        }

        JSONObject root = jsonObject("steps", stepArray);

        Bundle data = new Bundle();
        data.putString(IpcProtocol.KEY_TASK_ID, taskId);
        data.putString(IpcProtocol.KEY_PACKAGE, packageName);
        data.putInt(IpcProtocol.KEY_TIMEOUT_MS, timeoutMs);
        data.putString(IpcProtocol.KEY_TASK_JSON, root.toString());
        return data;
    }

    private interface Step {
        JSONObject toJson();
    }

    private static Step waitMs(int durationMs) {
        return () -> jsonObject(
                "type", "WAIT",
                "durationMs", durationMs
        );
    }

    private static Step dumpClickables() {
        return () -> jsonObject("type", "DUMP_CLICKABLES");
    }

    private static Step clickComponent(String componentType, String target) {
        return () -> jsonObject(
                "type", "CLICK_COMPONENT",
                "componentType", componentType,
                "target", target
        );
    }

    private static PriorityClickBuilder priorityClick(
            int rescanIntervalMs,
            int maxActions,
            int maxEmptyScans,
            ClickRule... rules
    ) {
        return new PriorityClickBuilder(
                rescanIntervalMs,
                maxActions,
                maxEmptyScans,
                rules
        );
    }

    private static final class PriorityClickBuilder implements Step {
        private final int rescanIntervalMs;
        private final int maxActions;
        private final int maxEmptyScans;
        private final ClickRule[] rules;
        private final List<StopRule> stopConditions = new ArrayList<>();

        PriorityClickBuilder(
                int rescanIntervalMs,
                int maxActions,
                int maxEmptyScans,
                ClickRule... rules
        ) {
            this.rescanIntervalMs = rescanIntervalMs;
            this.maxActions = maxActions;
            this.maxEmptyScans = maxEmptyScans;
            this.rules = rules;
        }

        PriorityClickBuilder stopWhen(StopRule... conditions) {
            if (conditions != null) {
                for (StopRule condition : conditions) {
                    if (condition != null) {
                        stopConditions.add(condition);
                    }
                }
            }
            return this;
        }

        @Override
        public JSONObject toJson() {
            JSONArray ruleArray = new JSONArray();
            for (ClickRule rule : rules) {
                if (rule != null) {
                    ruleArray.put(rule.toJson());
                }
            }

            JSONArray stopArray = new JSONArray();
            for (StopRule condition : stopConditions) {
                stopArray.put(condition.toJson());
            }

            return jsonObject(
                    "type", "PRIORITY_CLICK",
                    "rescanIntervalMs", rescanIntervalMs,
                    "maxActions", maxActions,
                    "maxEmptyScans", maxEmptyScans,
                    "rules", ruleArray,
                    "stopConditions", stopArray
            );
        }
    }

    // ---------------------------------------------------------------------
    // Priority click rules
    // ---------------------------------------------------------------------

    private static ClickRuleBuilder rule(int priority) {
        return new ClickRuleBuilder(priority);
    }

    private static final class ClickRule {
        final int priority;
        final String componentType;
        final String name;
        final String pathContains;

        ClickRule(
                int priority,
                String componentType,
                String name,
                String pathContains
        ) {
            this.priority = priority;
            this.componentType = componentType;
            this.name = name;
            this.pathContains = pathContains;
        }

        JSONObject toJson() {
            JSONObject json = jsonObject("priority", priority);
            putIfNotEmpty(json, "componentType", componentType);
            putIfNotEmpty(json, "name", name);
            putIfNotEmpty(json, "pathContains", pathContains);
            return json;
        }
    }

    private static final class ClickRuleBuilder {
        private final int priority;
        private String componentType = "";
        private String name = "";
        private String pathContains = "";

        ClickRuleBuilder(int priority) {
            this.priority = priority;
        }

        ClickRuleBuilder component(String value) {
            componentType = value;
            return this;
        }

        ClickRuleBuilder name(String value) {
            name = value;
            return this;
        }

        ClickRuleBuilder path(String value) {
            pathContains = value;
            return this;
        }

        ClickRule build() {
            return new ClickRule(
                    priority,
                    componentType,
                    name,
                    pathContains
            );
        }
    }

    // ---------------------------------------------------------------------
    // Priority click stop conditions
    // ---------------------------------------------------------------------

    private static StopConditionBuilder objectExists() {
        return new StopConditionBuilder("OBJECT_EXISTS");
    }

    private static StopConditionBuilder objectNotExists() {
        return new StopConditionBuilder("OBJECT_NOT_EXISTS");
    }

    private static final class StopRule {
        final String type;
        final String name;
        final String pathContains;

        StopRule(String type, String name, String pathContains) {
            this.type = type;
            this.name = name;
            this.pathContains = pathContains;
        }

        JSONObject toJson() {
            JSONObject json = jsonObject("type", type);
            putIfNotEmpty(json, "name", name);
            putIfNotEmpty(json, "pathContains", pathContains);
            return json;
        }
    }

    private static final class StopConditionBuilder {
        private final String type;
        private String name = "";
        private String pathContains = "";

        StopConditionBuilder(String type) {
            this.type = type;
        }

        StopConditionBuilder name(String value) {
            name = value;
            return this;
        }

        StopConditionBuilder path(String value) {
            pathContains = value;
            return this;
        }

        StopRule build() {
            return new StopRule(type, name, pathContains);
        }
    }

    // ---------------------------------------------------------------------
    // JSON helpers
    // ---------------------------------------------------------------------

    private static JSONObject jsonObject(Object... pairs) {
        JSONObject json = new JSONObject();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            try {
                json.put(String.valueOf(pairs[i]), pairs[i + 1]);
            } catch (JSONException e) {
                throw new IllegalStateException("Failed to build task JSON", e);
            }
        }
        return json;
    }

    private static void putIfNotEmpty(
            JSONObject json,
            String key,
            String value
    ) {
        if (value == null || value.isEmpty()) {
            return;
        }
        try {
            json.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException("Failed to build task JSON", e);
        }
    }
}
