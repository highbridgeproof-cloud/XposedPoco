
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace XposedPoco {

struct AutomationStep {
    enum class Type {
        ClickComponent,
        Wait
    };

    Type type = Type::Wait;

    // ClickComponent 用
    std::string componentType;
    std::string target;

    // Wait 用
    std::uint32_t durationMs = 0;
};

struct AutomationTask {
    std::string id;
    std::uint32_t timeoutMs = 300000;
    std::vector<AutomationStep> steps;
};

// Controller / JNI 側から呼び出す。
// Unity メインスレッド以外から呼び出してよい。
bool SubmitAutomationTask(AutomationTask task);

// 実行中・待機中のタスクをキャンセルする。
void CancelAutomationTasks();

// Unity のメインスレッドから毎フレーム呼び出す。
void TickAutomationRunner();

} // namespace XposedPoco
