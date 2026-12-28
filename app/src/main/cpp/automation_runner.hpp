
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace XposedPoco {

struct ClickRule {
    int priority = 0;
    std::string componentType;
    std::string name;
    std::string pathContains;
};

struct StopCondition {
    enum class Type {
        ObjectExists,
        ObjectNotExists
    };

    Type type = Type::ObjectExists;
    std::string name;
    std::string pathContains;
};

struct PriorityClickConfig {
    std::uint32_t rescanIntervalMs = 500;
    std::uint32_t maxActions = 30;
    std::uint32_t maxEmptyScans = 5;
    std::vector<ClickRule> rules;
    std::vector<StopCondition> stopConditions;
};

struct AutomationStep {
    enum class Type {
        ClickComponent,
        Wait,
        PriorityClick,
        DumpClickables
    };

    Type type = Type::Wait;

    // ClickComponent 用
    std::string componentType;
    std::string target;

    // Wait 用
    std::uint32_t durationMs = 0;

    // PriorityClick 用
    PriorityClickConfig priorityClick;
};

struct AutomationTask {
    std::string id;
    std::uint32_t timeoutMs = 300000;
    std::vector<AutomationStep> steps;
};

enum class AutomationStatus {
    Completed,
    Failed,
    Cancelled
};

struct AutomationResult {
    std::string taskId;
    AutomationStatus status = AutomationStatus::Failed;

    // Completed: 完了したステップ数
    // Failed / Cancelled: 対象となったステップ番号
    std::size_t stepIndex = 0;

    // Completed / Cancelled は通常空文字列
    std::string error;
};

// BNM 初期化状態: 0=初期化中, 1=利用可能, -1=失敗
void SetNativeBnmState(int state);
int GetNativeBnmState();

// Controller / JNI 側から呼び出す。
// Unity メインスレッド以外から呼び出してよい。
bool SubmitAutomationTask(AutomationTask task);

// 実行中・待機中のタスクをキャンセルする。
void CancelAutomationTasks();

// Unity のメインスレッドから毎フレーム呼び出す。
void TickAutomationRunner();

// 完了・失敗・キャンセル結果を1件取得する。
// 結果がなければ false。
bool TryPopAutomationResult(AutomationResult& result);

} // namespace XposedPoco
