# 补丁模块（PatchModule）

一个基于 **LSPosed / libxposed API 102** 的系统层小修复模块，专门用来兜住老系统、ROM 定制或模块冲突导致的系统服务小问题。当前作用域仅注入 `system_server`，首个补丁用于修复 Android 15 / HyperOS 上前台服务通知崩溃 `SecurityException: Invalid FGS notification`。

> 本项目是针对性补丁集合，不是通用系统优化模块。当前补丁只在 Android 15（SDK 35）、HyperOS / MIUI 部分机型的 `services.jar` 上验证；其他系统版本可能无效，遇到问题请提 Issue 并附上日志。

## AI 辅助声明

本项目的部分代码、文档或修复由豆包工作（Doubao Work）中的 AI 模型辅助完成，并经维护者审核后提交。AI 辅助内容可能存在错误、遗漏或与特定设备、系统版本不兼容；使用前请自行审查代码、备份数据并在可恢复的环境中测试。因使用本项目造成的任何数据丢失、设备异常或其他损失，由使用者自行承担。

## 功能

- **补丁开关**：在模块界面单独启用/关闭每个补丁，配置通过 `RemotePreferences` 实时同步到 `system_server`。
- **热重载**：切换开关或更新模块后可请求热重载；补丁目标未变时原子替换 Hook，不产生空窗。
- **隐藏入口**：不声明桌面 `LAUNCHER`，桌面不显示图标，只能从 LSPosed 管理器的“模块设置”进入。
- **持久化日志**：Hook 初始化、安装结果、热重载、补丁命中和崩溃探针都会写入文件日志，同时镜像到 logcat（tag：`PatchModule`）。

## 当前补丁

| 补丁 | ID | 作用 |
| --- | --- | --- |
| 设备所有者空指针修复 | `owners-device-owner-component` | Hook `DevicePolicyManagerService#isUidDeviceOwnerLocked(int)`，直接读取 `mOwners.mData.mDeviceOwner.admin` 计算设备所有者包名，绕过运行期返回 `null` 的 `Owners#getDeviceOwnerComponent()`，避免通知流程里的 NPE 被包装成 `Invalid FGS notification` 崩溃。 |
| FGS 通知崩溃探针 | `notification-fix-crash-probe` | 诊断用：Hook `NotificationManagerService#fixNotification(...)`，把系统吞掉的原始异常完整写入日志后再原样重抛，不改变系统行为。 |

## 使用

1. 安装 Release APK，在 LSPosed 管理器中启用“补丁模块”。
2. 作用域只勾选 **系统框架（system_server）**。
3. 重启系统，或按 LSPosed 提示重载模块。
4. 在 LSPosed 中进入本模块设置页，按需开关补丁。

### 查看日志

日志优先写入：

```text
/data/system/PatchModule/patchmodule.log
```

如果该路径不可写，会依次回退到 `/data/misc/PatchModule/patchmodule.log`、`/data/local/tmp/PatchModule/patchmodule.log`。可通过 root / Termux 查看：

```bash
su -c 'cat /data/system/PatchModule/patchmodule.log'
```

也可以过滤 logcat：

```bash
adb logcat -s PatchModule
```

## 构建

项目使用 GitHub Actions 构建，推送到 `main` 会自动触发 `.github/workflows/build.yml`，产出 debug 与 release APK。Release 签名依赖仓库 Secrets 中的 `RELEASE_KEYSTORE_B64`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`；未配置签名时只产出 debug APK。

本地构建：

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

要求 JDK 21、Android SDK 37，模块依赖 `io.github.libxposed:api:102.0.0` 与 `service:102.0.0`。

## 项目结构

```text
app/src/main/
├── java/io/github/xiaoqi7671/patchmodule/
│   ├── PatchModuleEntry.java        # 模块入口：system_server 启动与热重载
│   ├── PatchRegistry.java           # 补丁登记表
│   ├── SystemPatch.java             # 补丁接口
│   ├── PatchConfig.java             # 开关配置
│   ├── PatchBridge.java             # 与 LSPosed 服务通信、开关同步和热重载
│   ├── ModuleLog.java               # 文件日志
│   ├── MainActivity.java            # 模块设置页面
│   └── patches/                     # 具体补丁实现
└── resources/META-INF/xposed/       # module.prop / scope.list / java_init.list
```

新增补丁时实现 `SystemPatch` 并在 `PatchRegistry` 中登记即可。

## 许可证

本项目仅采用 **GPL-3.0-only** 许可证，完整条款见 [LICENSE](LICENSE)。
