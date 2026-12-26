package org.modfs.xposedmenu;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Process;
import android.util.Log;
import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public class Inject extends XposedModule {

    private static final String[] TARGET_PACKAGES = {
            "com.shogunstudios.poikatsuhakkosusumukun",
            "com.shogunstudios.poikatsukinokonoko"
    };

   
    private String extractNativeLibrary(PackageLoadedParam param)
            throws Exception {

        ApplicationInfo moduleInfo = getModuleApplicationInfo();
        ApplicationInfo targetInfo = param.getApplicationInfo();

        File cacheDir = new File(targetInfo.dataDir, "cache");

        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw new IOException("Failed to create cache directory");
        }

        File soFile = new File(cacheDir, "libxposedmenu.so");
        File tempFile = new File(cacheDir, "libxposedmenu.so.tmp");

        try (ZipFile apk = new ZipFile(moduleInfo.sourceDir)) {

            ZipEntry selectedEntry = null;

            // 現在のプロセスの bitness に合う ABI を探す
            boolean process64Bit = Process.is64Bit();

            for (String abi : Build.SUPPORTED_ABIS) {
                boolean abi64Bit =
                        abi.equals("arm64-v8a")
                        || abi.equals("x86_64");

                if (abi64Bit != process64Bit) {
                    continue;
                }

                String entryName =
                        "lib/" + abi + "/libxposedmenu.so";

                ZipEntry entry = apk.getEntry(entryName);

                if (entry != null) {
                    selectedEntry = entry;
                    Log.i("XposedMenu", "Selected ABI: " + abi);
                    break;
                }
            }

            if (selectedEntry == null) {
                throw new FileNotFoundException(
                        "libxposedmenu.so not found for process ABI"
                );
            }

            try (
                InputStream in = apk.getInputStream(selectedEntry);
                FileOutputStream out = new FileOutputStream(tempFile)
            ) {
                byte[] buffer = new byte[8192];
                int length;

                while ((length = in.read(buffer)) != -1) {
                    out.write(buffer, 0, length);
                }
            }

            if (soFile.exists() && !soFile.delete()) {
                throw new IOException("Failed to replace old library");
            }

            if (!tempFile.renameTo(soFile)) {
                throw new IOException("Failed to rename temporary library");
            }

            if (!soFile.setWritable(false, false)) {
                throw new IOException(
                        "Failed to remove write permission: " + soFile
                );
            }

            soFile.setReadable(true, true);
            soFile.setExecutable(true, true);

            return soFile.getAbsolutePath();
        }
    }

    public Inject() {
        super();
    }

    // 【修正1】コンストラクタの引数を base だけに変更
    public Inject(@NonNull XposedModuleInterface base, @NonNull XposedModuleInterface.ModuleLoadedParam param) {
        super(); // libxposedの親クラスはbaseのみを要求します
    }

    // ターゲットアプリのプロセスが起動すると自動的に呼ばれます
    @Override
    public void onPackageLoaded(@NonNull PackageLoadedParam param) {
        super.onPackageLoaded(param);



        // 1. 動的に現在ロードされたパッケージ名を取得
        String currentApp = param.getPackageName();
        if ("org.modfs.xposedmenu".equals(currentApp)) {
            return;
        }     
        if (!Arrays.asList(TARGET_PACKAGES).contains(currentApp)) {
            return;
        }    

        // 2. プロセス名も取得して、WebView などのシステムコンポーネントプロセスであれば完全に除外（スルー）する
        String processName = android.os.Build.VERSION.SDK_INT >= 28 ? android.app.Application.getProcessName() : "";
        
        if (currentApp.contains("webview") || processName.contains("webview") || processName.contains("privileged")) {
            return; // WebView やシステム権限プロセスなら即座に処理をスキップ
        }

        // 3. 多重ロードの防止（パッケージごとに管理するか、簡易的にフラグチェック）
        
        try {
            String pathname = extractNativeLibrary(param);

            ClassLoader targetClassLoader = param.getDefaultClassLoader();

            if (targetClassLoader == null) {
                log(Log.WARN, "XposedMenu",
                        "Could not retrieve target ClassLoader for " + currentApp);
                return;
            }

            System.load(pathname);

            log(Log.INFO, "XposedMenu",
                    "Successfully loaded libxposedmenu.so: " + pathname);

            installApplicationAttachHook(currentApp);

            log(Log.INFO, "XposedMenu", "Successfully injected libxposedmenu.so into " + currentApp);

        } catch (Throwable t) {
            log(Log.ERROR, "XposedMenu", "Failed to inject menu into " + currentApp + ": " + t.getMessage());
            t.printStackTrace();
        }
        
    }

    private static final AtomicBoolean agentHookInstalled =
            new AtomicBoolean(false);

    private void installApplicationAttachHook(String packageName) {
        if (!agentHookInstalled.compareAndSet(false, true)) {
            return;
        }

        try {
            Method attach = Application.class.getDeclaredMethod(
                    "attach",
                    Context.class
            );

            hook(attach).intercept(chain -> {

                log(
                        Log.INFO,
                        "XposedPoco",
                        "Application.attach BEFORE proceed"
                );

                Object result = chain.proceed();

                log(
                        Log.INFO,
                        "XposedPoco",
                        "Application.attach AFTER proceed"
                );

                Application application =
                        (Application) chain.getThisObject();
                installUnityFocusHook(application, packageName);        

                log(
                        Log.INFO,
                        "XposedPoco",
                        "Application instance="
                                + application.getClass().getName()
                );

                try {
                    AgentConnection.start(application);

                    log(
                            Log.INFO,
                            "XposedPoco",
                            "AgentConnection.start returned"
                    );

                } catch (Throwable t) {
                    log(
                            Log.ERROR,
                            "XposedPoco",
                            "AgentConnection.start failed: " + t
                    );
                }

                return result;
            });

            log(
                    Log.INFO,
                    "XposedPoco",
                    "Application.attach hook installed for " + packageName
            );

        } catch (Throwable t) {
            agentHookInstalled.set(false);

            log(
                    Log.ERROR,
                    "XposedPoco",
                    "Failed to install Application.attach hook: " + t
            );
        }
    }

    private static final AtomicBoolean unityFocusHookInstalled =
        new AtomicBoolean(false);

    private void installUnityFocusHook(
            Application application,
            String packageName) {

        if (!unityFocusHookInstalled.compareAndSet(false, true)) {
            return;
        }

        try {
            ClassLoader classLoader = application.getClassLoader();

            Class<?> unityPlayerClass = Class.forName(
                    "com.unity3d.player.UnityPlayer",
                    false,
                    classLoader
            );

            Method focusMethod = unityPlayerClass.getDeclaredMethod(
                    "windowFocusChanged",
                    boolean.class
            );

            hook(focusMethod).intercept(chain -> {

                boolean hasFocus = (boolean) chain.getArg(0);

                if (!hasFocus) {
                    log(
                            Log.WARN,
                            "XposedPoco",
                            "Unity focus LOST -> forcing TRUE: "
                                    + packageName
                    );

                    return chain.proceed(new Object[]{true});
                }

                return chain.proceed();
            });

            log(
                    Log.INFO,
                    "XposedPoco",
                    "UnityPlayer.windowFocusChanged hook installed: "
                            + packageName
            );

        } catch (Throwable t) {

            unityFocusHookInstalled.set(false);

            log(
                    Log.ERROR,
                    "XposedPoco",
                    "Failed to install Unity focus hook: "
                            + packageName + " " + t
            );
        }
    }

}
