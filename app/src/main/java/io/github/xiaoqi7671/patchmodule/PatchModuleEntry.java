package io.github.xiaoqi7671.patchmodule;

import android.content.SharedPreferences;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 补丁模块入口：仅注入 system_server，统一安装 {@link PatchRegistry} 中登记的补丁。
 * 支持通过 RemotePreferences 即时开关补丁，并支持 LSPosed 热重载。
 */
public final class PatchModuleEntry extends XposedModule {
    private static final String TAG = "PatchModule";

    private SharedPreferences mRemotePrefs;
    private SharedPreferences.OnSharedPreferenceChangeListener mPrefsListener;
    private List<SystemPatch> mPatches = new ArrayList<>();
    private ClassLoader mHostClassLoader;

    @Override
    public void onSystemServerStarting(XposedModuleInterface.SystemServerStartingParam param) {
        init(param.getClassLoader(), null);
    }

    @Override
    public boolean onHotReloading(XposedModuleInterface.HotReloadingParam param) {
        // 保存宿主（system_server）ClassLoader 给新一代代码使用，它不属于模块 ClassLoader。
        param.setSavedInstanceState(mHostClassLoader);
        unregisterPrefsListener();
        return true;
    }

    @Override
    public void onHotReloaded(XposedModuleInterface.HotReloadedParam param) {
        ClassLoader classLoader = param.getSavedInstanceState() instanceof ClassLoader
                ? (ClassLoader) param.getSavedInstanceState()
                : mHostClassLoader;
        init(classLoader, param.getOldHookHandles());
    }

    private void init(ClassLoader classLoader, List<XposedInterface.HookHandle> oldHandles) {
        mHostClassLoader = classLoader;
        mPatches = PatchRegistry.all();

        SharedPreferences prefs = null;
        try {
            prefs = getRemotePreferences(PatchConfig.PREFS_GROUP);
        } catch (Throwable t) {
            log(Log.WARN, TAG, "无法读取远程配置，使用默认值（全部启用）", t);
        }
        mRemotePrefs = prefs;

        for (SystemPatch patch : mPatches) {
            boolean enabled = prefs == null
                    || prefs.getBoolean(PatchConfig.keyFor(patch.id()), true);
            try {
                // 先记录期望状态；此时 mModule 为空，仅更新开关标记。
                patch.setEnabled(enabled);
                if (oldHandles == null) {
                    patch.attach(this, classLoader);
                } else {
                    XposedInterface.HookHandle oldHandle = findByHookId(oldHandles, patch.id());
                    patch.restore(this, classLoader, oldHandle);
                }
                log(Log.INFO, TAG, "补丁状态[" + patch.id() + "]: "
                        + (patch.isEnabled() ? "已启用" : "已关闭") + " - " + patch.description());
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "补丁初始化失败[" + patch.id() + "]", t);
            }
        }

        if (prefs != null) {
            mPrefsListener = (sharedPreferences, key) -> {
                if (key == null) return;
                for (SystemPatch patch : mPatches) {
                    if (PatchConfig.keyFor(patch.id()).equals(key)) {
                        boolean enabled = sharedPreferences.getBoolean(key, true);
                        try {
                            patch.setEnabled(enabled);
                            log(Log.INFO, TAG, "补丁开关更新[" + patch.id() + "]: "
                                    + (enabled ? "已启用" : "已关闭"));
                        } catch (Throwable t) {
                            log(Log.ERROR, TAG, "切换补丁失败[" + patch.id() + "]", t);
                        }
                    }
                }
            };
            prefs.registerOnSharedPreferenceChangeListener(mPrefsListener);
            log(Log.INFO, TAG, "已注册远程配置监听");
        }
    }

    private void unregisterPrefsListener() {
        if (mRemotePrefs != null && mPrefsListener != null) {
            try {
                mRemotePrefs.unregisterOnSharedPreferenceChangeListener(mPrefsListener);
            } catch (Throwable ignored) {
            }
        }
        mPrefsListener = null;
    }

    private static XposedInterface.HookHandle findByHookId(
            List<XposedInterface.HookHandle> handles, String id) {
        if (handles == null) return null;
        for (XposedInterface.HookHandle handle : handles) {
            try {
                if (id.equals(handle.getId())) return handle;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
