
#include "automation_runner.hpp"

#include "poco_tree.hpp"
#include "include/log.h"

#include <chrono>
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

    Clock::time_point startedAt;
    Clock::time_point deadline;

    // Wait 中でなければ nullopt
    std::optional<Clock::time_point> waitUntil;
};

std::mutex g_mutex;
std::deque<AutomationTask> g_queue;
std::optional<RunningTask> g_running;

bool IsSuccessfulClickResult(const std::string& result) {
    // ClickComponent の成功レスポンスは {"ok":true,...}
    return result.find("\"ok\":true") != std::string::npos;
}

void LogTaskFailure(
    const std::string& taskId,
    std::size_t stepIndex,
    const std::string& reason
) {
    LOGE(
        "AUTOMATION task failed id=%s step=%zu reason=%s",
        taskId.c_str(),
        stepIndex,
        reason.c_str()
    );
}

} // namespace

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

    g_queue.clear();
    g_running.reset();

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
            running.startedAt = now;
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
            LogTaskFailure(
                running.task.id,
                running.stepIndex,
                "task timeout"
            );

            g_running.reset();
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
            LOGI(
                "AUTOMATION task completed id=%s",
                running.task.id.c_str()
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

    // Unity API / BNM API を呼ぶ処理はロックの外で実行する。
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

    if (step.type == AutomationStep::Type::ClickComponent) {
        LOGI(
            "AUTOMATION click id=%s step=%zu type=%s target=%s",
            taskId.c_str(),
            stepIndex,
            step.componentType.c_str(),
            step.target.c_str()
        );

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
            LogTaskFailure(taskId, stepIndex, result);
            g_running.reset();
            return;
        }

        ++g_running->stepIndex;
        return;
    }
}

} // namespace XposedPoco
