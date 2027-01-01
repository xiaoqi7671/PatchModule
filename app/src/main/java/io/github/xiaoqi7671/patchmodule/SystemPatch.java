package io.github.xiaoqi7671.patchmodule;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 一个独立的系统层小修复。新增补丁时实现此接口并注册到 {@link PatchRegistry}。
 */
public interface SystemPatch {
    String id();

    String description();

    /**
     * 按开关状态安装/卸载补丁。
     */
    void attach(XposedModule module, ClassLoader classLoader);

    /**
     * 热重载后接续上一代 Hook：启用的补丁原子替换旧 Hook，关闭的补丁卸载旧 Hook。
     *
     * @param oldHandle 上一代同 id 的 HookHandle，可能为 null
     */
    void restore(XposedModule module, ClassLoader classLoader, XposedInterface.HookHandle oldHandle);

    void setEnabled(boolean enabled);

    boolean isEnabled();
}
