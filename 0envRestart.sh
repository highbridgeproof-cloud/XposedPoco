#!/bin/bash
#source ./1env.sh で実行することでいまの環境にも変数が残る。
#bash: $'\r': command not foundというエラーが出たらCRLF改行が混ざっていることが原因なので、以下を実行。
#sed -i 's/\r$//' 1env.sh

USE_JAVA=21
export HOME="/workspaces/${GITHUB_REPOSITORY##*/}"
export JAVA_HOME="/usr/lib/jvm/java-${USE_JAVA}-openjdk-amd64"
export ANDROID_HOME="/home/codespace/android-sdk"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

cat << EOF > /home/codespace/.bashrc
export HOME=$HOME
export ANDROID_HOME=$ANDROID_HOME
export JAVA_HOME=$JAVA_HOME
export PATH=\$ANDROID_HOME/cmdline-tools/latest/bin:\$ANDROID_HOME/platform-tools:\$PATH
EOF

sudo apt-get update && sudo apt-get install -y openjdk-${USE_JAVA}-jdk
mkdir -p /home/codespace/android-sdk/cmdline-tools
wget https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip commandlinetools-linux-11076708_latest.zip -d /home/codespace/android-sdk/cmdline-tools
rm commandlinetools-linux-11076708_latest.zip
mv /home/codespace/android-sdk/cmdline-tools/cmdline-tools /home/codespace/android-sdk/cmdline-tools/latest
yes | sdkmanager "platform-tools" "platforms;android-37.0" "build-tools;37.0.0" "ndk;25.2.9519653"
mv /home/codespace/android-sdk/platforms/android-37.0 /home/codespace/android-sdk/platforms/android-37
sed -i 's/android-37.0/android-37/g' /home/codespace/android-sdk/platforms/android-37/package.xml

chmod +x ./gradlew

cat << EOF > 1cmp.sh
#!/bin/bash
./gradlew assembleDebug
EOF
chmod +x ./1cmp.sh

cat << EOF > 2dl.sh
#!/bin/bash
(cd app/build/outputs/apk/debug/ && python3 -m http.server 8080)
EOF
chmod +x ./2dl.sh

git submodule update --init --recursive
cd app/src/main/cpp/libraries/BNM-Android
patch -p1 < /workspaces/XposedPoco/patch/BNM.patch
cd