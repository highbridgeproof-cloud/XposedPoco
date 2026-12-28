#include <jni.h>

#include "automation_runner.hpp"
#include "include/log.h"

#include <string>
#include <utility>
#include <vector>

namespace {

std::string JStringToString(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }

    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }

    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);

    return result;
}

std::string GetStringArrayElement(
        JNIEnv* env,
        jobjectArray array,
        jsize index
) {
    auto value = static_cast<jstring>(
            env->GetObjectArrayElement(array, index)
    );

    std::string result = JStringToString(env, value);

    if (value != nullptr) {
        env->DeleteLocalRef(value);
    }

    return result;
}

jobject JsonGetArray(JNIEnv* env, jobject object, const char* key) {
    jclass cls = env->GetObjectClass(object);
    jmethodID method = env->GetMethodID(
            cls, "getJSONArray", "(Ljava/lang/String;)Lorg/json/JSONArray;");
    jstring name = env->NewStringUTF(key);
    jobject result = method ? env->CallObjectMethod(object, method, name) : nullptr;
    env->DeleteLocalRef(name);
    env->DeleteLocalRef(cls);
    return result;
}

jstring JsonOptString(JNIEnv* env, jobject object, const char* key) {
    jclass cls = env->GetObjectClass(object);
    jmethodID method = env->GetMethodID(
            cls, "optString",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    jstring name = env->NewStringUTF(key);
    jstring fallback = env->NewStringUTF("");
    auto result = method
            ? static_cast<jstring>(env->CallObjectMethod(object, method, name, fallback))
            : nullptr;
    env->DeleteLocalRef(name);
    env->DeleteLocalRef(fallback);
    env->DeleteLocalRef(cls);
    return result;
}

jint JsonOptInt(JNIEnv* env, jobject object, const char* key, jint fallback) {
    jclass cls = env->GetObjectClass(object);
    jmethodID method = env->GetMethodID(cls, "optInt", "(Ljava/lang/String;I)I");
    jstring name = env->NewStringUTF(key);
    jint result = method ? env->CallIntMethod(object, method, name, fallback) : fallback;
    env->DeleteLocalRef(name);
    env->DeleteLocalRef(cls);
    return result;
}

jobject JsonArrayGetObject(JNIEnv* env, jobject array, jsize index) {
    jclass cls = env->GetObjectClass(array);
    jmethodID method = env->GetMethodID(
            cls, "getJSONObject", "(I)Lorg/json/JSONObject;");
    jobject result = method ? env->CallObjectMethod(array, method, index) : nullptr;
    env->DeleteLocalRef(cls);
    return result;
}

jsize JsonArrayLength(JNIEnv* env, jobject array) {
    jclass cls = env->GetObjectClass(array);
    jmethodID method = env->GetMethodID(cls, "length", "()I");
    jint result = method ? env->CallIntMethod(array, method) : 0;
    env->DeleteLocalRef(cls);
    return result;
}

bool ClearJsonException(JNIEnv* env, const char* context) {
    if (!env->ExceptionCheck()) {
        return false;
    }
    env->ExceptionDescribe();
    env->ExceptionClear();
    LOGE("JNI JSON parse failed: %s", context);
    return true;
}

} // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_modfs_xposedmenu_NativeAutomation_nativeSubmitTask(
        JNIEnv* env,
        jclass,
        jstring taskId,
        jint timeoutMs,
        jintArray types,
        jobjectArray componentTypes,
        jobjectArray targets,
        jintArray durationsMs
) {
    if (taskId == nullptr
            || types == nullptr
            || componentTypes == nullptr
            || targets == nullptr
            || durationsMs == nullptr) {
        return JNI_FALSE;
    }

    const jsize count = env->GetArrayLength(types);

    if (count <= 0
            || env->GetArrayLength(componentTypes) != count
            || env->GetArrayLength(targets) != count
            || env->GetArrayLength(durationsMs) != count) {
        LOGE("JNI task rejected: array length mismatch");
        return JNI_FALSE;
    }

    std::vector<jint> nativeTypes(count);
    std::vector<jint> nativeDurations(count);

    env->GetIntArrayRegion(
            types,
            0,
            count,
            nativeTypes.data()
    );

    env->GetIntArrayRegion(
            durationsMs,
            0,
            count,
            nativeDurations.data()
    );

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("JNI task rejected: failed to read arrays");
        return JNI_FALSE;
    }

    XposedPoco::AutomationTask task;

    task.id = JStringToString(env, taskId);
    task.timeoutMs = timeoutMs > 0
            ? static_cast<std::uint32_t>(timeoutMs)
            : 300000;

    for (jsize i = 0; i < count; ++i) {
        XposedPoco::AutomationStep step;

        if (nativeTypes[i] == 0) {
            step.type =
                    XposedPoco::AutomationStep::Type::Wait;

            step.durationMs = nativeDurations[i] > 0
                    ? static_cast<std::uint32_t>(nativeDurations[i])
                    : 0;

        } else if (nativeTypes[i] == 1) {
            step.type =
                    XposedPoco::AutomationStep::Type::ClickComponent;

            step.componentType =
                    GetStringArrayElement(env, componentTypes, i);

            step.target =
                    GetStringArrayElement(env, targets, i);

        } else {
            LOGE(
                    "JNI task rejected: unknown step type=%d",
                    nativeTypes[i]
            );
            return JNI_FALSE;
        }

        task.steps.emplace_back(std::move(step));
    }

    const std::string id = task.id;

    const bool accepted =
            XposedPoco::SubmitAutomationTask(std::move(task));

    LOGI(
            "JNI SubmitAutomationTask id=%s accepted=%d",
            id.c_str(),
            static_cast<int>(accepted)
    );

    return accepted ? JNI_TRUE : JNI_FALSE;
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_modfs_xposedmenu_NativeAutomation_nativePollResult(
        JNIEnv* env,
        jclass
) {
    XposedPoco::AutomationResult result;

    if (!XposedPoco::TryPopAutomationResult(result)) {
        return nullptr;
    }

    jclass stringClass = env->FindClass("java/lang/String");

    if (stringClass == nullptr) {
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        return nullptr;
    }

    jobjectArray array = env->NewObjectArray(
            4,
            stringClass,
            nullptr
    );

    env->DeleteLocalRef(stringClass);

    if (array == nullptr) {
        return nullptr;
    }

    const std::string status =
            std::to_string(static_cast<int>(result.status));

    const std::string stepIndex =
            std::to_string(result.stepIndex);

    const std::string values[] = {
            result.taskId,
            status,
            stepIndex,
            result.error
    };

    for (jsize i = 0; i < 4; ++i) {
        jstring value = env->NewStringUTF(values[i].c_str());

        if (value == nullptr) {
            env->DeleteLocalRef(array);
            return nullptr;
        }

        env->SetObjectArrayElement(array, i, value);
        env->DeleteLocalRef(value);
    }

    return array;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_modfs_xposedmenu_NativeAutomation_nativeSubmitTaskJson(
        JNIEnv* env,
        jclass,
        jstring taskId,
        jint timeoutMs,
        jstring taskJson
) {
    if (taskId == nullptr || taskJson == nullptr) {
        return JNI_FALSE;
    }

    jclass jsonClass = env->FindClass("org/json/JSONObject");
    if (jsonClass == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return JNI_FALSE;
    }
    jmethodID constructor = env->GetMethodID(
            jsonClass, "<init>", "(Ljava/lang/String;)V");
    jstring jsonText = taskJson;
    jobject root = constructor
            ? env->NewObject(jsonClass, constructor, jsonText)
            : nullptr;
    if (ClearJsonException(env, "construct JSONObject") || root == nullptr) {
        env->DeleteLocalRef(jsonClass);
        return JNI_FALSE;
    }

    jobject steps = JsonGetArray(env, root, "steps");
    if (ClearJsonException(env, "read steps") || steps == nullptr) {
        env->DeleteLocalRef(root);
        env->DeleteLocalRef(jsonClass);
        return JNI_FALSE;
    }

    XposedPoco::AutomationTask task;
    task.id = JStringToString(env, taskId);
    task.timeoutMs = timeoutMs > 0
            ? static_cast<std::uint32_t>(timeoutMs)
            : 300000;

    const jsize stepCount = JsonArrayLength(env, steps);
    for (jsize i = 0; i < stepCount; ++i) {
        jobject stepObject = JsonArrayGetObject(env, steps, i);
        if (ClearJsonException(env, "read step object") || stepObject == nullptr) {
            task.steps.clear();
            break;
        }

        jstring typeValue = JsonOptString(env, stepObject, "type");
        const std::string type = JStringToString(env, typeValue);
        if (typeValue) env->DeleteLocalRef(typeValue);

        XposedPoco::AutomationStep step;
        if (type == "WAIT") {
            step.type = XposedPoco::AutomationStep::Type::Wait;
            const jint duration = JsonOptInt(env, stepObject, "durationMs", 0);
            step.durationMs = duration > 0 ? static_cast<std::uint32_t>(duration) : 0;

        } else if (type == "CLICK_COMPONENT") {
            step.type = XposedPoco::AutomationStep::Type::ClickComponent;
            jstring component = JsonOptString(env, stepObject, "componentType");
            jstring target = JsonOptString(env, stepObject, "target");
            step.componentType = JStringToString(env, component);
            step.target = JStringToString(env, target);
            if (component) env->DeleteLocalRef(component);
            if (target) env->DeleteLocalRef(target);

        } else if (type == "DUMP_CLICKABLES") {
            step.type = XposedPoco::AutomationStep::Type::DumpClickables;

        } else if (type == "PRIORITY_CLICK") {
            step.type = XposedPoco::AutomationStep::Type::PriorityClick;
            auto& config = step.priorityClick;
            const jint interval = JsonOptInt(env, stepObject, "rescanIntervalMs", 500);
            const jint maxActions = JsonOptInt(env, stepObject, "maxActions", 30);
            const jint maxEmpty = JsonOptInt(env, stepObject, "maxEmptyScans", 5);
            config.rescanIntervalMs = interval > 0 ? static_cast<std::uint32_t>(interval) : 0;
            config.maxActions = maxActions > 0 ? static_cast<std::uint32_t>(maxActions) : 0;
            config.maxEmptyScans = maxEmpty > 0 ? static_cast<std::uint32_t>(maxEmpty) : 0;

            jobject rules = JsonGetArray(env, stepObject, "rules");
            if (ClearJsonException(env, "read priority rules") || rules == nullptr) {
                env->DeleteLocalRef(stepObject);
                task.steps.clear();
                break;
            }
            const jsize ruleCount = JsonArrayLength(env, rules);
            for (jsize r = 0; r < ruleCount; ++r) {
                jobject ruleObject = JsonArrayGetObject(env, rules, r);
                if (ClearJsonException(env, "read priority rule") || ruleObject == nullptr) {
                    break;
                }
                XposedPoco::ClickRule rule;
                rule.priority = JsonOptInt(env, ruleObject, "priority", 0);
                jstring component = JsonOptString(env, ruleObject, "componentType");
                jstring name = JsonOptString(env, ruleObject, "name");
                jstring path = JsonOptString(env, ruleObject, "pathContains");
                rule.componentType = JStringToString(env, component);
                rule.name = JStringToString(env, name);
                rule.pathContains = JStringToString(env, path);
                if (component) env->DeleteLocalRef(component);
                if (name) env->DeleteLocalRef(name);
                if (path) env->DeleteLocalRef(path);
                config.rules.emplace_back(std::move(rule));
                env->DeleteLocalRef(ruleObject);
            }
            env->DeleteLocalRef(rules);

            jobject stops = JsonGetArray(env, stepObject, "stopConditions");
            if (!ClearJsonException(env, "read stop conditions") && stops != nullptr) {
                const jsize stopCount = JsonArrayLength(env, stops);
                for (jsize c = 0; c < stopCount; ++c) {
                    jobject conditionObject = JsonArrayGetObject(env, stops, c);
                    if (ClearJsonException(env, "read stop condition") || conditionObject == nullptr) {
                        break;
                    }
                    XposedPoco::StopCondition condition;
                    jstring conditionType = JsonOptString(env, conditionObject, "type");
                    const std::string conditionName = JStringToString(env, conditionType);
                    if (conditionName == "OBJECT_NOT_EXISTS") {
                        condition.type = XposedPoco::StopCondition::Type::ObjectNotExists;
                    } else if (conditionName == "OBJECT_EXISTS") {
                        condition.type = XposedPoco::StopCondition::Type::ObjectExists;
                    } else {
                        if (conditionType) env->DeleteLocalRef(conditionType);
                        env->DeleteLocalRef(conditionObject);
                        continue;
                    }
                    jstring name = JsonOptString(env, conditionObject, "name");
                    jstring path = JsonOptString(env, conditionObject, "pathContains");
                    condition.name = JStringToString(env, name);
                    condition.pathContains = JStringToString(env, path);
                    if (conditionType) env->DeleteLocalRef(conditionType);
                    if (name) env->DeleteLocalRef(name);
                    if (path) env->DeleteLocalRef(path);
                    config.stopConditions.emplace_back(std::move(condition));
                    env->DeleteLocalRef(conditionObject);
                }
                env->DeleteLocalRef(stops);
            }
        } else {
            LOGE("JNI JSON task rejected: unknown step type=%s", type.c_str());
            env->DeleteLocalRef(stepObject);
            task.steps.clear();
            break;
        }

        task.steps.emplace_back(std::move(step));
        env->DeleteLocalRef(stepObject);
    }

    env->DeleteLocalRef(steps);
    env->DeleteLocalRef(root);
    env->DeleteLocalRef(jsonClass);

    if (ClearJsonException(env, "finish task parsing") || task.steps.empty()) {
        return JNI_FALSE;
    }

    const std::string id = task.id;
    const bool accepted = XposedPoco::SubmitAutomationTask(std::move(task));
    LOGI("JNI SubmitAutomationTaskJson id=%s accepted=%d",
         id.c_str(), static_cast<int>(accepted));
    return accepted ? JNI_TRUE : JNI_FALSE;
}


extern "C"
JNIEXPORT jint JNICALL
Java_org_modfs_xposedmenu_NativeAutomation_nativeGetInitializationState(
        JNIEnv*,
        jclass
) {
    return static_cast<jint>(XposedPoco::GetNativeBnmState());
}
