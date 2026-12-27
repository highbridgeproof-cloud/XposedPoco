#pragma once

#include <string>
#include <vector>

namespace XposedPoco {

struct ClickableObject {
    std::string name;
    std::string path;
    bool visible = false;
    std::vector<std::string> componentTypes;
};

// Unity メインスレッド上で呼び出す。DUMP と自動化で共通利用する。
bool CollectClickableObjects(
    std::vector<ClickableObject>& objects,
    std::string& error
);
    // Unity のメインスレッド上で呼び出すこと。
    // アクティブシーンの全ルート GameObject と子孫をダンプする。
    // rootName は既存呼び出しとの互換性のため残している（検索には使わない）。
    std::string DumpGameObjectTree(const char* rootName);
    std::string DumpClickableObjects();
    std::string ClickGameObject(const std::string& target);
    std::string ClickComponent(const std::string& componentType,
                               const std::string& target);
    std::string SetBoost(const std::string& target);
}