package io.github.xiaoqi7671.patchmodule;

import android.content.Context;

/**
 * 补丁开关配置的公共约定。模块 App 与 system_server 中的 Hook 侧使用同一组名与键名。
 */
public final class PatchConfig {
    /** 本地 SharedPreferences 文件名，同时也是 libxposed RemotePreferences 的 group。 */
    public static final String PREFS_GROUP = "PatchModule";

    private PatchConfig() {
    }

    public static String keyFor(String patchId) {
        return "patch_" + patchId;
    }

    public static boolean isEnabled(Context context, String patchId) {
        return context.getSharedPreferences(PREFS_GROUP, Context.MODE_PRIVATE)
                .getBoolean(keyFor(patchId), true);
    }
}
