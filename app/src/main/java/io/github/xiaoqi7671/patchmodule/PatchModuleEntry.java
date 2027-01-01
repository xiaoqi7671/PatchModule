package io.github.xiaoqi7671.patchmodule;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 补丁模块入口：仅注入 system_server，统一安装 {@link PatchRegistry} 中登记的补丁。
 */
public final class PatchModuleEntry extends XposedModule {
    private static final String TAG = "PatchModule";

    @Override
    public void onSystemServerStarting(XposedModuleInterface.SystemServerStartingParam param) {
        ClassLoader classLoader = param.getClassLoader();
        log(Log.INFO, TAG, "补丁模块启动，开始安装系统补丁");
        for (SystemPatch patch : PatchRegistry.all()) {
            try {
                patch.install(this, classLoader);
                log(Log.INFO, TAG, "补丁已安装[" + patch.id() + "]: " + patch.description());
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "补丁安装失败[" + patch.id() + "]", t);
            }
        }
    }
}
