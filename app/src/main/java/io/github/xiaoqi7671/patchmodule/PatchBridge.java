package io.github.xiaoqi7671.patchmodule;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.Log;

import java.util.List;

import io.github.libxposed.service.HookedTarget;
import io.github.libxposed.service.HotReloadResult;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 模块 App 侧的 LSPosed 服务桥接：
 * 1. 把界面上的开关写入 RemotePreferences（Hook 进程通过监听器即时生效）；
 * 2. 写入后再请求一次目标进程热重载，让新配置/新代码无需重启系统即可生效。
 */
public final class PatchBridge {
    private static final String TAG = "PatchModule";

    private static Context sAppContext;
    private static XposedService sService;
    private static boolean sListenerRegistered;
    private static Runnable sStateChangedListener;

    private PatchBridge() {
    }

    public static synchronized void install(Context context) {
        if (sAppContext == null) {
            sAppContext = context.getApplicationContext();
        }
        if (!sListenerRegistered) {
            sListenerRegistered = true;
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(XposedService service) {
                    synchronized (PatchBridge.class) {
                        sService = service;
                    }
                    boolean synced = syncAll();
                    Log.i(TAG, "LSPosed 服务已连接，远程配置同步=" + synced);
                    notifyStateChanged();
                }

                @Override
                public void onServiceDied(XposedService service) {
                    synchronized (PatchBridge.class) {
                        if (sService == service) sService = null;
                    }
                    Log.w(TAG, "LSPosed 服务已断开");
                    notifyStateChanged();
                }
            });
        }
    }

    public static synchronized void setStateChangedListener(Runnable listener) {
        sStateChangedListener = listener;
    }

    private static void notifyStateChanged() {
        Runnable listener = sStateChangedListener;
        if (listener != null) listener.run();
    }

    public static synchronized boolean isServiceConnected() {
        return sService != null;
    }

    /**
     * 开关变化后调用：同步远程配置并请求热重载。
     */
    public static void onPatchToggleChanged(String patchId, boolean enabled) {
        Log.i(TAG, "开关变化[" + patchId + "]=" + enabled);
        syncAll();
        requestHotReload("toggle:" + patchId);
    }

    /**
     * 将本地配置全量写入 RemotePreferences。Hook 侧监听变更后可立即启用/卸载对应 Hook。
     */
    public static synchronized boolean syncAll() {
        XposedService service = sService;
        Context context = sAppContext;
        if (service == null || context == null) return false;
        try {
            SharedPreferences remote = service.getRemotePreferences(PatchConfig.PREFS_GROUP);
            SharedPreferences.Editor editor = remote.edit();
            for (SystemPatch patch : PatchRegistry.all()) {
                editor.putBoolean(
                        PatchConfig.keyFor(patch.id()),
                        PatchConfig.isEnabled(context, patch.id()));
            }
            // 同步提交，确保紧接着的热重载能读到最新配置。
            if (!editor.commit()) {
                Log.w(TAG, "远程配置提交返回 false");
            }
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "同步远程配置失败", t);
            return false;
        }
    }

    /**
     * 对当前所有被本模块 Hook 的目标进程请求热重载（本模块作用域为 system_server）。
     */
    public static void requestHotReload(String reason) {
        XposedService service;
        synchronized (PatchBridge.class) {
            service = sService;
        }
        if (service == null) {
            Log.w(TAG, "请求热重载失败（" + reason + "）：LSPosed 服务未连接");
            return;
        }
        try {
            if (service.getApiVersion() < XposedService.API_102) {
                Log.w(TAG, "请求热重载失败（" + reason + "）：框架不支持 API 102");
                return;
            }
            List<HookedTarget> targets = service.getRunningTargets();
            for (HookedTarget target : targets) {
                if (target.getState() == HookedTarget.State.RELOADING) continue;
                try {
                    service.hotReloadModule(target, null, (proc, result) -> {
                        if (result.status() == HotReloadResult.Status.SUCCEEDED) {
                            Log.i(TAG, "热重载成功[" + proc.getProcessName() + "] reason=" + reason);
                        } else {
                            Log.w(TAG, "热重载未成功[" + proc.getProcessName() + "] status="
                                    + result.status() + " msg=" + result.message());
                        }
                    });
                } catch (Throwable t) {
                    Log.e(TAG, "请求热重载异常[" + target.getProcessName() + "]", t);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "获取运行中目标失败", t);
        }
    }
}
