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
        ModuleLog.init("onSystemServerStarting");
        init(param.getClassLoader(), null);
    }

    @Override
    public boolean onHotReloading(XposedModuleInterface.HotReloadingParam param) {
        ModuleLog.i("收到热重载请求 onHotReloading，保存 system_server ClassLoader="
                + mHostClassLoader + "，注销旧配置监听");
        // 保存宿主（system_server）ClassLoader 给新一代代码使用，它不属于模块 ClassLoader。
        param.setSavedInstanceState(mHostClassLoader);
        unregisterPrefsListener();
        return true;
    }

    @Override
    public void onHotReloaded(XposedModuleInterface.HotReloadedParam param) {
        ModuleLog.init("onHotReloaded");
        ClassLoader classLoader = param.getSavedInstanceState() instanceof ClassLoader
                ? (ClassLoader) param.getSavedInstanceState()
                : mHostClassLoader;
        List<XposedInterface.HookHandle> oldHandles = param.getOldHookHandles();
        StringBuilder ids = new StringBuilder();
        for (XposedInterface.HookHandle handle : oldHandles) {
            try {
                if (ids.length() > 0) ids.append(", ");
                ids.append(handle.getId());
            } catch (Throwable t) {
                ids.append("<id-error:").append(t).append(">");
            }
        }
        ModuleLog.i("热重载 onHotReloaded: process=" + param.getProcessName()
                + " savedLoader=" + (classLoader != null)
                + " oldHandles(" + oldHandles.size() + ")=" + ids);
        init(classLoader, oldHandles);
    }

    private void init(ClassLoader classLoader, List<XposedInterface.HookHandle> oldHandles) {
        mHostClassLoader = classLoader;
        mPatches = PatchRegistry.all();
        ModuleLog.i("开始初始化补丁: hostClassLoader=" + classLoader
                + " 模式=" + (oldHandles == null ? "首次加载" : "热重载接续")
                + " 补丁数量=" + mPatches.size());

        SharedPreferences prefs = null;
        try {
            prefs = getRemotePreferences(PatchConfig.PREFS_GROUP);
            ModuleLog.i("RemotePreferences 已获取: group=" + PatchConfig.PREFS_GROUP + " prefs=" + prefs);
        } catch (Throwable t) {
            ModuleLog.e("无法读取远程配置，使用默认值（全部启用）", t);
            log(Log.WARN, TAG, "无法读取远程配置，使用默认值（全部启用）", t);
        }
        mRemotePrefs = prefs;

        for (SystemPatch patch : mPatches) {
            boolean enabled = prefs == null
                    || prefs.getBoolean(PatchConfig.keyFor(patch.id()), true);
            ModuleLog.i("补丁[" + patch.id() + "] 配置值=" + enabled
                    + " (key=" + PatchConfig.keyFor(patch.id()) + ")");
            try {
                // 先记录期望状态；此时 mModule 为空，仅更新开关标记。
                patch.setEnabled(enabled);
                if (oldHandles == null) {
                    patch.attach(this, classLoader);
                } else {
                    XposedInterface.HookHandle oldHandle = findByHookId(oldHandles, patch.id());
                    ModuleLog.i("补丁[" + patch.id() + "] 热重载旧 handle="
                            + (oldHandle == null ? "null" : safeHandleId(oldHandle)));
                    patch.restore(this, classLoader, oldHandle);
                }
                ModuleLog.i("补丁状态[" + patch.id() + "]: "
                        + (patch.isEnabled() ? "已启用" : "已关闭")
                        + (enabled ? "" : "（未安装 Hook）")
                        + " - " + patch.description());
            } catch (Throwable t) {
                ModuleLog.e("补丁初始化失败[" + patch.id() + "]", t);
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
                            ModuleLog.i("补丁开关更新[" + patch.id() + "]: "
                                    + (enabled ? "已启用" : "已关闭"));
                            log(Log.INFO, TAG, "补丁开关更新[" + patch.id() + "]: "
                                    + (enabled ? "已启用" : "已关闭"));
                        } catch (Throwable t) {
                            ModuleLog.e("切换补丁失败[" + patch.id() + "]", t);
                            log(Log.ERROR, TAG, "切换补丁失败[" + patch.id() + "]", t);
                        }
                    }
                }
            };
            prefs.registerOnSharedPreferenceChangeListener(mPrefsListener);
            ModuleLog.i("已注册远程配置监听");
            log(Log.INFO, TAG, "已注册远程配置监听");
        } else {
            ModuleLog.w("未注册远程配置监听（prefs 为空）");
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

    private static String safeHandleId(XposedInterface.HookHandle handle) {
        try {
            return String.valueOf(handle.getId());
        } catch (Throwable t) {
            return "<error:" + t + ">";
        }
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
