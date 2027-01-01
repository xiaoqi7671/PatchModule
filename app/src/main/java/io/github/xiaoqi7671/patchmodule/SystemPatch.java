package io.github.xiaoqi7671.patchmodule;

import io.github.libxposed.api.XposedModule;

/**
 * 一个独立的系统层小修复。新增补丁时实现此接口并注册到 {@link PatchRegistry}。
 */
public interface SystemPatch {
    String id();

    String description();

    void install(XposedModule module, ClassLoader classLoader);
}
