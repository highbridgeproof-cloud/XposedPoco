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