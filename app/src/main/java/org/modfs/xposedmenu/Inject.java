package org.modfs.xposedmenu;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public class Inject extends XposedModule {

    private static final String[] TARGET_PACKAGES = {
            "com.shogunstudios.poikatsuhakkosusumukun",
            "com.shogunstudios.poikatsukinokonoko"
    };

    private static final AtomicBoolean applicationHookInstalled =
            new AtomicBoolean(false);
    private static final AtomicBoolean unityLifecycleCallbackRegistered =
            new AtomicBoolean(false);
    private static final AtomicBoolean nativeInjectionStarted =
            new AtomicBoolean(false);
    private static final AtomicBoolean nonUnityResumeLogged =
            new AtomicBoolean(false);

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
            boolean process64Bit = Process.is64Bit();

            for (String abi : Build.SUPPORTED_ABIS) {
                boolean abi64Bit =
                        abi.equals("arm64-v8a") || abi.equals("x86_64");
                if (abi64Bit != process64Bit) continue;

                String entryName = "lib/" + abi + "/libxposedmenu.so";
                ZipEntry entry = apk.getEntry(entryName);
                if (entry != null) {
                    selectedEntry = entry;
                    log(Log.INFO, "XposedMenu", "Selected ABI: " + abi);
                    break;
                }
            }

            if (selectedEntry == null) {
                throw new FileNotFoundException(
                        "libxposedmenu.so not found for process ABI");
            }

            try (InputStream in = apk.getInputStream(selectedEntry);
                 FileOutputStream out = new FileOutputStream(tempFile)) {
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
                throw new IOException("Failed to remove write permission: " + soFile);
            }

            soFile.setReadable(true, true);
            soFile.setExecutable(true, true);
            return soFile.getAbsolutePath();
        }
    }

    public Inject() {
        super();
    }

    public Inject(
            @NonNull XposedModuleInterface base,
            @NonNull XposedModuleInterface.ModuleLoadedParam param) {
        super();
    }

    @Override
    public void onPackageLoaded(@NonNull PackageLoadedParam param) {
        super.onPackageLoaded(param);

        String currentApp = param.getPackageName();
        if (!Arrays.asList(TARGET_PACKAGES).contains(currentApp)) {
            return;
        }

        String processName = Build.VERSION.SDK_INT >= 28
                ? Application.getProcessName() : "";

        if (processName != null
                && (processName.contains("webview")
                || processName.contains("privileged"))) {
            log(Log.INFO, "XposedPoco",
                    "Skipping non-target process: package=" + currentApp
                            + " process=" + processName);
            return;
        }

        try {
            String nativeLibraryPath = extractNativeLibrary(param);
            ClassLoader targetClassLoader = param.getDefaultClassLoader();

            if (targetClassLoader == null) {
                log(Log.WARN, "XposedMenu",
                        "Could not retrieve target ClassLoader for " + currentApp);
                return;
            }

            // ここではネイティブライブラリをロードしない。
            // Application.attach後にUnity Activityを検出してからロードする。
            installApplicationAttachHook(currentApp, nativeLibraryPath);
            log(Log.INFO, "XposedPoco",
                    "Deferred native injection until Unity Activity resumes: "
                            + currentApp + " process=" + processName);

        } catch (Throwable t) {
            log(Log.ERROR, "XposedMenu",
                    "Failed to prepare injection for " + currentApp + ": " + t);
            t.printStackTrace();
        }
    }

    private void installApplicationAttachHook(
            String packageName,
            String nativeLibraryPath) {

        if (!applicationHookInstalled.compareAndSet(false, true)) {
            return;
        }

        try {
            Method attach = Application.class.getDeclaredMethod(
                    "attach", Context.class);

            hook(attach).intercept(chain -> {
                Object result = chain.proceed();
                Application application =
                        (Application) chain.getThisObject();

                registerUnityLifecycleCallback(
                        application, packageName, nativeLibraryPath);
                return result;
            });

            log(Log.INFO, "XposedPoco",
                    "Application.attach hook installed for " + packageName);

        } catch (Throwable t) {
            applicationHookInstalled.set(false);
            log(Log.ERROR, "XposedPoco",
                    "Failed to install Application.attach hook: " + t);
        }
    }

    private void registerUnityLifecycleCallback(
            Application application,
            String packageName,
            String nativeLibraryPath) {

        if (!unityLifecycleCallbackRegistered.compareAndSet(false, true)) {
            return;
        }

        application.registerActivityLifecycleCallbacks(
                new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityResumed(@NonNull Activity activity) {
                        if (nativeInjectionStarted.get()) return;

                        if (!isUnityActivity(application, activity)) {
                            if (nonUnityResumeLogged.compareAndSet(false, true)) {
                                log(Log.INFO, "XposedPoco",
                                        "Resumed Activity is not Unity; native init skipped: "
                                                + activity.getClass().getName());
                            }
                            return;
                        }

                        if (!nativeInjectionStarted.compareAndSet(false, true)) {
                            return;
                        }

                        log(Log.INFO, "XposedPoco",
                                "Unity Activity confirmed: "
                                        + activity.getClass().getName()
                                        + " package=" + packageName
                                        + " -> loading native runtime");

                        try {
                            System.load(nativeLibraryPath);
                            log(Log.INFO, "XposedPoco",
                                    "Successfully loaded libxposedmenu.so: "
                                            + nativeLibraryPath);

                            installUnityFocusHook(application, packageName);
                            AgentConnection.start(application);

                            log(Log.INFO, "XposedPoco",
                                    "Unity Agent startup requested: " + packageName);
                        } catch (Throwable t) {
                            nativeInjectionStarted.set(false);
                            log(Log.ERROR, "XposedPoco",
                                    "Unity native injection failed: " + packageName
                                            + " " + t);
                        }
                    }

                    @Override public void onActivityCreated(
                            @NonNull Activity activity, Bundle state) {}
                    @Override public void onActivityStarted(@NonNull Activity activity) {}
                    @Override public void onActivityPaused(@NonNull Activity activity) {}
                    @Override public void onActivityStopped(@NonNull Activity activity) {}
                    @Override public void onActivitySaveInstanceState(
                            @NonNull Activity activity, @NonNull Bundle state) {}
                    @Override public void onActivityDestroyed(@NonNull Activity activity) {}
                });

        log(Log.INFO, "XposedPoco",
                "Unity Activity lifecycle detection registered: " + packageName);
    }

    private boolean isUnityActivity(
            Application application,
            Activity activity) {

        ClassLoader classLoader = activity.getClassLoader();
        final Class<?> unityPlayerClass;

        try {
            unityPlayerClass = Class.forName(
                    "com.unity3d.player.UnityPlayer",
                    false,
                    classLoader);
        } catch (Throwable ignored) {
            return false;
        }

        // UnityPlayer.currentActivity が現在のActivityを指していることを優先条件にする。
        try {
            Field currentActivity = unityPlayerClass.getDeclaredField("currentActivity");
            currentActivity.setAccessible(true);
            Object current = currentActivity.get(null);
            if (current == activity) {
                return true;
            }
            if (current != null) {
                return false;
            }
        } catch (NoSuchFieldException ignored) {
            // Unityのバージョン差を考慮してActivity側のUnityPlayerフィールドも調べる。
        } catch (Throwable t) {
            log(Log.WARN, "XposedPoco",
                    "Could not inspect UnityPlayer.currentActivity: " + t);
        }

        // currentActivityが公開されないUnityでは、Activityの継承関係と
        // mUnityPlayer等のフィールドからUnity Activityであることを確認する。
        for (Class<?> type = activity.getClass();
             type != null && type != Activity.class;
             type = type.getSuperclass()) {

            if ("com.unity3d.player.UnityPlayerActivity".equals(type.getName())) {
                return true;
            }

            for (Field field : type.getDeclaredFields()) {
                try {
                    if (unityPlayerClass.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        if (field.get(activity) != null) {
                            return true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        return false;
    }

    private void installUnityFocusHook(
            Application application,
            String packageName) {

        try {
            ClassLoader classLoader = application.getClassLoader();
            Class<?> unityPlayerClass = Class.forName(
                    "com.unity3d.player.UnityPlayer",
                    false,
                    classLoader);

            Method focusMethod = unityPlayerClass.getDeclaredMethod(
                    "windowFocusChanged", boolean.class);

            hook(focusMethod).intercept(chain -> {
                boolean hasFocus = (boolean) chain.getArg(0);
                if (!hasFocus) {
                    log(Log.WARN, "XposedPoco",
                            "Unity focus LOST -> forcing TRUE: " + packageName);
                    return chain.proceed(new Object[]{true});
                }
                return chain.proceed();
            });

            log(Log.INFO, "XposedPoco",
                    "UnityPlayer.windowFocusChanged hook installed: " + packageName);

        } catch (Throwable t) {
            log(Log.ERROR, "XposedPoco",
                    "Failed to install Unity focus hook: " + packageName + " " + t);
        }
    }
}
