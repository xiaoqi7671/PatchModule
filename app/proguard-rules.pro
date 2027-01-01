# 保留 LSPosed 入口类及补丁实现，避免 R8 裁掉反射/入口
-keep class io.github.xiaoqi7671.patchmodule.PatchModuleEntry { *; }
-keep class io.github.xiaoqi7671.patchmodule.patches.** { *; }
-keep class io.github.xiaoqi7671.patchmodule.PatchRegistry { *; }
-keep interface io.github.xiaoqi7671.patchmodule.SystemPatch { *; }
