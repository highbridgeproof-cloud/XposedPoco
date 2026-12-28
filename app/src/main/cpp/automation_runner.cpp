
#include "automation_runner.hpp"

#include "poco_tree.hpp"
#include "include/log.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <limits>
#include <deque>
#include <mutex>
#include <optional>
#include <utility>

namespace XposedPoco {
namespace {

using Clock = std::chrono::steady_clock;

struct RunningTask {
    AutomationTask task;
    std::size_t stepIndex = 0;

    Clock::time_point deadline;

    // Wait 中でなければ nullopt
    std::optional<Clock::time_point> waitUntil;
    std::size_t priorityStepIndex = std::numeric_limits<std::size_t>::max();
    std::uint32_t priorityActions = 0;
    std::uint32_t priorityEmptyScans = 0;
    Clock::time_point priorityNextScan{};
};

std::atomic<int> g_nativeBnmState{0};

std::mutex g_mutex;

std::deque<AutomationTask> g_queue;
std::optional<RunningTask> g_running;

// Controller 側が取得する結果キュー
std::deque<AutomationResult> g_results;

void PushResultLocked(
    const std::string& taskId,
    AutomationStatus status,
    std::size_t stepIndex,
    const std::string& error
) {
    AutomationResult result;
    result.taskId = taskId;
    result.status = status;
    result.stepIndex = stepIndex;
    result.error = error;

    g_results.emplace_back(std::move(result));

    const char* statusName = "Failed";

    switch (status) {
        case AutomationStatus::Completed:
            statusName = "Completed";
            break;

        case AutomationStatus::Failed:
            statusName = "Failed";
            break;

        case AutomationStatus::Cancelled:
            statusName = "Cancelled";
            break;
    }

    LOGI(
        "AUTOMATION result queued id=%s status=%s step=%zu",
        taskId.c_str(),
        statusName,
        stepIndex
    );
}

bool IsSuccessfulClickResult(const std::string& result) {
    // ClickComponent の成功レスポンスは {"ok":true,...}
    return result.find("\"ok\":true") != std::string::npos;
}

bool HasComponentType(const ClickableObject& object, const std::string& requested) {
    if (requested.empty()) return true;
    for (const auto& type : object.componentTypes) {
        if (type == requested) return true;
        const auto dot = type.find_last_of('.');
        if (dot != std::string::npos && type.substr(dot + 1) == requested) return true;
    }
    return false;
}

bool MatchesRule(const ClickableObject& object, const ClickRule& rule) {
    if (!rule.name.empty() && object.name != rule.name) return false;
    if (!rule.pathContains.empty() &&
        object.path.find(rule.pathContains) == std::string::npos) return false;
    if (!HasComponentType(object, rule.componentType)) return false;
    return !rule.name.empty() || !rule.pathContains.empty();
}

bool MatchesStopCondition(const ClickableObject& object, const StopCondition& condition) {
    if (!condition.name.empty() && object.name != condition.name) return false;
    if (!condition.pathContains.empty() &&
        object.path.find(condition.pathContains) == std::string::npos) return false;
    return !condition.name.empty() || !condition.pathContains.empty();
}

void FailRunningTaskLocked(const std::string& reason) {
    if (!g_running.has_value()) {
        return;
    }

    const std::string taskId = g_running->task.id;
    const std::size_t stepIndex = g_running->stepIndex;

    LOGE(
        "AUTOMATION task failed id=%s step=%zu reason=%s",
        taskId.c_str(),
        stepIndex,
        reason.c_str()
    );

    PushResultLocked(
        taskId,
        AutomationStatus::Failed,
        stepIndex,
        reason
    );

    g_running.reset();
}

} // namespace

void SetNativeBnmState(int state) {
    g_nativeBnmState.store(state, std::memory_order_release);
}

int GetNativeBnmState() {
    return g_nativeBnmState.load(std::memory_order_acquire);
}

bool SubmitAutomationTask(AutomationTask task) {
    if (task.id.empty()) {
        LOGE("AUTOMATION rejected: task id is empty");
        return false;
    }

    if (task.steps.empty()) {
        LOGE(
            "AUTOMATION rejected: task has no steps id=%s",
            task.id.c_str()
        );
        return false;
    }

    if (task.timeoutMs == 0) {
        task.timeoutMs = 300000;
    }

    for (const auto& step : task.steps) {
        if (step.type == AutomationStep::Type::ClickComponent) {
            if (step.componentType.empty() || step.target.empty()) {
                LOGE(
                    "AUTOMATION rejected: invalid click step id=%s",
                    task.id.c_str()
                );
                return false;
            }
        } else if (step.type == AutomationStep::Type::PriorityClick) {
            const auto& config = step.priorityClick;
            if (config.rules.empty() || config.rescanIntervalMs == 0 ||
                config.maxActions == 0 || config.maxEmptyScans == 0) {
                LOGE("AUTOMATION rejected: invalid priority config id=%s", task.id.c_str());
                return false;
            }
            for (const auto& rule : config.rules) {
                if (rule.componentType.empty() ||
                    (rule.name.empty() && rule.pathContains.empty())) {
                    LOGE("AUTOMATION rejected: invalid priority rule id=%s", task.id.c_str());
                    return false;
                }
            }
            for (const auto& condition : config.stopConditions) {
                if (condition.name.empty() && condition.pathContains.empty()) {
                    LOGE("AUTOMATION rejected: invalid stop condition id=%s", task.id.c_str());
                    return false;
                }
            }
        }
    }

    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_queue.emplace_back(std::move(task));
    }

    LOGI("AUTOMATION task queued");
    return true;
}

void CancelAutomationTasks() {
    std::lock_guard<std::mutex> lock(g_mutex);

    // 待機中のタスクもキャンセル結果として通知
    while (!g_queue.empty()) {
        const std::string taskId = g_queue.front().id;

        PushResultLocked(
            taskId,
            AutomationStatus::Cancelled,
            0,
            "cancelled before execution"
        );

        g_queue.pop_front();
    }

    // 実行中タスク
    if (g_running.has_value()) {
        const std::string taskId = g_running->task.id;
        const std::size_t stepIndex = g_running->stepIndex;

        PushResultLocked(
            taskId,
            AutomationStatus::Cancelled,
            stepIndex,
            "cancelled"
        );

        g_running.reset();
    }

    LOGI("AUTOMATION tasks cancelled");
}

void TickAutomationRunner() {
    AutomationStep step;
    std::string taskId;
    std::size_t stepIndex = 0;

    bool shouldExecute = false;

    const auto now = Clock::now();

    {
        std::lock_guard<std::mutex> lock(g_mutex);

        // 実行中タスクがなければ次のタスクを開始
        if (!g_running.has_value()) {
            if (g_queue.empty()) {
                return;
            }

            AutomationTask task = std::move(g_queue.front());
            g_queue.pop_front();

            RunningTask running;
            running.task = std::move(task);
            running.deadline =
                now + std::chrono::milliseconds(
                    running.task.timeoutMs
                );

            LOGI(
                "AUTOMATION task started id=%s steps=%zu",
                running.task.id.c_str(),
                running.task.steps.size()
            );

            g_running = std::move(running);
        }

        auto& running = *g_running;

        // タスク全体のタイムアウト
        if (now >= running.deadline) {
            FailRunningTaskLocked("task timeout");
            return;
        }

        // Wait ステップの待機中
        if (running.waitUntil.has_value()) {
            if (now < *running.waitUntil) {
                return;
            }

            running.waitUntil.reset();
            ++running.stepIndex;
        }

        // 全ステップ完了
        if (running.stepIndex >= running.task.steps.size()) {
            const std::string completedTaskId = running.task.id;
            const std::size_t completedSteps =
                running.task.steps.size();

            LOGI(
                "AUTOMATION task completed id=%s",
                completedTaskId.c_str()
            );

            PushResultLocked(
                completedTaskId,
                AutomationStatus::Completed,
                completedSteps,
                ""
            );

            g_running.reset();
            return;
        }

        step = running.task.steps[running.stepIndex];
        taskId = running.task.id;
        stepIndex = running.stepIndex;
        shouldExecute = true;
    }

    if (!shouldExecute) {
        return;
    }

    // Wait ステップ
    if (step.type == AutomationStep::Type::Wait) {
        std::lock_guard<std::mutex> lock(g_mutex);

        if (!g_running.has_value() ||
            g_running->task.id != taskId ||
            g_running->stepIndex != stepIndex) {
            return;
        }

        g_running->waitUntil =
            Clock::now() +
            std::chrono::milliseconds(step.durationMs);

        LOGI(
            "AUTOMATION wait id=%s step=%zu duration=%u",
            taskId.c_str(),
            stepIndex,
            step.durationMs
        );

        return;
    }

    // ClickableObject を1件ずつ独立したJSONとしてlogcatへ出力する。
    if (step.type == AutomationStep::Type::DumpClickables) {
        std::vector<ClickableObject> objects;
        std::string collectError;

        if (!CollectClickableObjects(objects, collectError)) {
            LOGI("CLICKABLE_DUMP_BEGIN id=%s count=0", taskId.c_str());
            LOGE("CLICKABLE_DUMP_ERROR id=%s error=%s",
                 taskId.c_str(), collectError.c_str());
            LOGI("CLICKABLE_DUMP_END id=%s count=0", taskId.c_str());
        } else {
            auto escapeJson = [](const std::string& value) {
                std::string escaped;
                escaped.reserve(value.size() + 8);
                static constexpr char hex[] = "0123456789abcdef";
                for (unsigned char c : value) {
                    switch (c) {
                        case '"':  escaped += "\\\""; break;
                        case '\\\\': escaped += "\\\\\\\\"; break;
                        case '\\b': escaped += "\\\\b"; break;
                        case '\\f': escaped += "\\\\f"; break;
                        case '\\n': escaped += "\\\\n"; break;
                        case '\\r': escaped += "\\\\r"; break;
                        case '\\t': escaped += "\\\\t"; break;
                        default:
                            if (c < 0x20) {
                                escaped += "\\\\u00";
                                escaped += hex[(c >> 4) & 0x0f];
                                escaped += hex[c & 0x0f];
                            } else {
                                escaped += static_cast<char>(c);
                            }
                    }
                }
                return escaped;
            };

            LOGI("CLICKABLE_DUMP_BEGIN id=%s count=%zu",
                 taskId.c_str(), objects.size());

            for (std::size_t i = 0; i < objects.size(); ++i) {
                const auto& object = objects[i];
                std::string json =
                    "{\\"name\\":\\"" + escapeJson(object.name) +
                    "\\",\\"path\\":\\"" + escapeJson(object.path) +
                    "\\",\\"active\\":true,\\"visible\\":" +
                    std::string(object.visible ? "true" : "false") +
                    ",\\"clickable\\":true,\\"componentTypes\\":[";

                for (std::size_t j = 0; j < object.componentTypes.size(); ++j) {
                    if (j != 0) json += ',';
                    json += "\\\"" + escapeJson(object.componentTypes[j]) + "\\"";
                }
                json += "]}";

                LOGI("CLICKABLE_DUMP_OBJECT id=%s index=%zu data=%s",
                     taskId.c_str(), i, json.c_str());
            }

            LOGI("CLICKABLE_DUMP_END id=%s count=%zu",
                 taskId.c_str(), objects.size());
        }

        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_running && g_running->task.id == taskId &&
            g_running->stepIndex == stepIndex) {
            ++g_running->stepIndex;
        }
        return;
    }

    // PriorityClick は毎回最新のクリック可能オブジェクトを再取得する。
    if (step.type == AutomationStep::Type::PriorityClick) {
        const auto scanNow = Clock::now();
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            if (!g_running || g_running->task.id != taskId ||
                g_running->stepIndex != stepIndex) return;
            auto& running = *g_running;
            if (running.priorityStepIndex != stepIndex) {
                running.priorityStepIndex = stepIndex;
                running.priorityActions = 0;
                running.priorityEmptyScans = 0;
                running.priorityNextScan = scanNow;
            }
            if (scanNow < running.priorityNextScan) return;
        }

        std::vector<ClickableObject> objects;
        std::string collectError;
        if (!CollectClickableObjects(objects, collectError)) {
            std::lock_guard<std::mutex> lock(g_mutex);
            if (g_running && g_running->task.id == taskId &&
                g_running->stepIndex == stepIndex) {
                FailRunningTaskLocked("clickable scan failed: " + collectError);
            }
            return;
        }

        bool stop = false;
        for (const auto& condition : step.priorityClick.stopConditions) {
            const bool exists = std::any_of(objects.begin(), objects.end(),
                [&](const ClickableObject& object) {
                    return MatchesStopCondition(object, condition);
                });
            if ((condition.type == StopCondition::Type::ObjectExists && exists) ||
                (condition.type == StopCondition::Type::ObjectNotExists && !exists)) {
                stop = true;
                LOGI("AUTOMATION priority stop condition met id=%s step=%zu",
                     taskId.c_str(), stepIndex);
                break;
            }
        }

        std::string selectedType;
        std::string selectedPath;
        if (!stop) {
            auto rules = step.priorityClick.rules;
            std::stable_sort(rules.begin(), rules.end(),
                [](const ClickRule& lhs, const ClickRule& rhs) {
                    return lhs.priority > rhs.priority;
                });
            for (const auto& rule : rules) {
                for (const auto& object : objects) {
                    if (MatchesRule(object, rule)) {
                        selectedType = rule.componentType;
                        selectedPath = object.path;
                        break;
                    }
                }
                if (!selectedPath.empty()) break;
            }
        }

        bool clickSucceeded = false;
        if (!stop && !selectedPath.empty()) {
            LOGI("AUTOMATION priority click id=%s step=%zu type=%s path=%s",
                 taskId.c_str(), stepIndex, selectedType.c_str(), selectedPath.c_str());
            const auto clickResult = ClickComponent(selectedType, selectedPath);
            clickSucceeded = IsSuccessfulClickResult(clickResult);
            if (!clickSucceeded) {
                LOGW("AUTOMATION priority click retry id=%s result=%s",
                     taskId.c_str(), clickResult.c_str());
            }
        }

        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_running || g_running->task.id != taskId ||
            g_running->stepIndex != stepIndex) return;
        auto& running = *g_running;

        if (stop || (clickSucceeded &&
            running.priorityActions + 1 >= step.priorityClick.maxActions)) {
            ++running.stepIndex;
            running.priorityStepIndex = std::numeric_limits<std::size_t>::max();
            return;
        }

        if (clickSucceeded) {
            ++running.priorityActions;
            running.priorityEmptyScans = 0;
        } else {
            ++running.priorityEmptyScans;
        }

        if (running.priorityEmptyScans >= step.priorityClick.maxEmptyScans) {
            LOGI("AUTOMATION priority ended after empty scans id=%s step=%zu",
                 taskId.c_str(), stepIndex);
            ++running.stepIndex;
            running.priorityStepIndex = std::numeric_limits<std::size_t>::max();
            return;
        }

        running.priorityNextScan = Clock::now() +
            std::chrono::milliseconds(step.priorityClick.rescanIntervalMs);
        return;
    }

    // ClickComponent ステップ
    if (step.type == AutomationStep::Type::ClickComponent) {
        LOGI(
            "AUTOMATION click id=%s step=%zu type=%s target=%s",
            taskId.c_str(),
            stepIndex,
            step.componentType.c_str(),
            step.target.c_str()
        );

        // Unity API / BNM API はロックの外で実行
        const std::string result =
            ClickComponent(step.componentType, step.target);

        std::lock_guard<std::mutex> lock(g_mutex);

        // 実行中タスクが変更されていないことを確認
        if (!g_running.has_value() ||
            g_running->task.id != taskId ||
            g_running->stepIndex != stepIndex) {
            return;
        }

        if (!IsSuccessfulClickResult(result)) {
            FailRunningTaskLocked(result);
            return;
        }

        ++g_running->stepIndex;
        return;
    }
}

bool TryPopAutomationResult(AutomationResult& result) {
    std::lock_guard<std::mutex> lock(g_mutex);

    if (g_results.empty()) {
        return false;
    }

    result = std::move(g_results.front());
    g_results.pop_front();

    return true;
}

} // namespace XposedPoco
