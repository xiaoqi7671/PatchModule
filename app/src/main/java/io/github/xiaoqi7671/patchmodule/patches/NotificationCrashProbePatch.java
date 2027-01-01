package io.github.xiaoqi7671.patchmodule.patches;

import android.app.Notification;
import android.os.Bundle;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.xiaoqi7671.patchmodule.ModuleLog;
import io.github.xiaoqi7671.patchmodule.SystemPatch;

/**
 * 诊断补丁：hook {@code NotificationManagerService#fixNotification(...)}。
 *
 * <p>HyperOS / Android 15 的 {@code enqueueNotificationInternal()} 在 try 中调用
 * {@code fixNotification()}；一旦其中抛出任意 Exception，catch 块对 FGS 通知会直接
 * 包装成 {@code SecurityException("Invalid FGS notification")} 抛出，并且不会把原始异常
 * 打进日志。本探针在 fixNotification 调用外层捕获原始 Throwable，先完整写入
 * PatchModule 文件日志，再原样重新抛出，不改变系统行为。</p>
 */
public final class NotificationCrashProbePatch implements SystemPatch {
    private static final String TAG = "PatchModule";
    public static final String ID = "notification-fix-crash-probe";

    private volatile boolean mEnabled;
    private XposedModule mModule;
    private ClassLoader mClassLoader;
    private XposedInterface.HookHandle mHandle;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "诊断：记录 NotificationManagerService#fixNotification 被吞掉的原始异常";
    }

    @Override
    public boolean isEnabled() {
        return mEnabled;
    }

    @Override
    public synchronized void setEnabled(boolean enabled) {
        if (mEnabled == enabled) return;
        mEnabled = enabled;
        if (mModule == null) return;
        if (enabled) {
            installHook();
        } else {
            unhook();
        }
    }

    @Override
    public synchronized void attach(XposedModule module, ClassLoader classLoader) {
        mModule = module;
        mClassLoader = classLoader;
        if (mEnabled) installHook();
    }

    @Override
    public synchronized void restore(XposedModule module, ClassLoader classLoader,
                                    XposedInterface.HookHandle oldHandle) {
        mModule = module;
        mClassLoader = classLoader;
        if (oldHandle == null) {
            if (mEnabled) installHook();
            return;
        }
        if (!mEnabled) {
            try {
                oldHandle.unhook();
                ModuleLog.i("探针[" + ID + "] 热重载：已卸载旧 Hook");
            } catch (Throwable t) {
                ModuleLog.e("探针[" + ID + "] 热重载：卸载旧 Hook 失败", t);
            }
            mHandle = null;
            return;
        }
        try {
            mHandle = oldHandle.replaceHook(createHooker());
            ModuleLog.i("探针[" + ID + "] 热重载：已原子替换旧 Hook");
        } catch (Throwable t) {
            ModuleLog.e("探针[" + ID + "] 热重载：替换旧 Hook 失败，改为重新安装", t);
            try {
                oldHandle.unhook();
            } catch (Throwable ignored) {
            }
            mHandle = null;
            installHook();
        }
    }

    private void installHook() {
        if (mHandle != null) return;
        try {
            Class<?> nms = Class.forName(
                    "com.android.server.notification.NotificationManagerService",
                    false, mClassLoader);
            Method target = null;
            StringBuilder names = new StringBuilder();
            for (Method m : nms.getDeclaredMethods()) {
                if ("fixNotification".equals(m.getName())) {
                    if (target == null) target = m;
                    if (names.length() > 0) names.append(", ");
                    names.append(m.toGenericString());
                }
            }
            if (target == null) {
                ModuleLog.e("探针[" + ID + "] 安装失败：未找到 fixNotification 方法");
                return;
            }
            target.setAccessible(true);
            mHandle = mModule.hook(target)
                    .setId(ID)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(createHooker());
            ModuleLog.i("探针[" + ID + "] 安装成功: " + target.toGenericString()
                    + " handle=" + mHandle);
            if (names.indexOf(",") > 0) {
                ModuleLog.w("探针[" + ID + "] 发现多个 fixNotification 重载: " + names);
            }
        } catch (Throwable t) {
            ModuleLog.e("探针[" + ID + "] 安装异常", t);
            if (mModule != null) mModule.log(Log.ERROR, TAG, "安装探针失败[" + ID + "]", t);
        }
    }

    private void unhook() {
        XposedInterface.HookHandle handle = mHandle;
        mHandle = null;
        if (handle == null) return;
        try {
            handle.unhook();
            ModuleLog.i("探针[" + ID + "] 已卸载");
        } catch (Throwable t) {
            ModuleLog.e("探针[" + ID + "] 卸载失败", t);
            if (mModule != null) mModule.log(Log.WARN, TAG, "卸载探针失败[" + ID + "]", t);
        }
    }

    private XposedInterface.Hooker createHooker() {
        return chain -> {
            if (!mEnabled) return chain.proceed();
            try {
                return chain.proceed();
            } catch (Throwable t) {
                try {
                    dumpFailure(chain.getArgs(), t);
                } catch (Throwable logFailure) {
                    ModuleLog.e("探针[" + ID + "] 写异常日志本身失败", logFailure);
                }
                throw t;
            }
        };
    }

    private static void dumpFailure(List<Object> args, Throwable t) {
        StringBuilder sb = new StringBuilder();
        sb.append("【崩溃探针】fixNotification 抛出异常（将被系统包装为 Invalid FGS notification）\n");
        sb.append("异常: ").append(t.getClass().getName()).append(": ").append(t.getMessage()).append('\n');
        try {
            if (args != null) {
                sb.append("参数个数: ").append(args.size()).append('\n');
                for (int i = 0; i < args.size(); i++) {
                    Object arg = args.get(i);
                    sb.append("arg[").append(i).append("] (").append(typeName(arg)).append("): ");
                    if (arg instanceof Notification) {
                        describeNotification(sb, (Notification) arg);
                    } else {
                        sb.append(limit(String.valueOf(arg), 1000));
                    }
                    sb.append('\n');
                }
            }
        } catch (Throwable describeFailure) {
            sb.append("参数描述失败: ").append(describeFailure).append('\n');
        }
        sb.append("原始堆栈:\n").append(ModuleLog.stackTraceOf(t));
        ModuleLog.e(sb.toString());
    }

    private static void describeNotification(StringBuilder sb, Notification n) {
        try {
            sb.append(limit(String.valueOf(n), 2000));
            sb.append(" | flags=").append(n.flags);
            sb.append(" | fullScreenIntent=").append(n.fullScreenIntent != null);
            sb.append(" | contentView=").append(n.contentView != null);
            sb.append(" | bigContentView=").append(n.bigContentView != null);
            sb.append(" | headsUpContentView=").append(n.headsUpContentView != null);
            sb.append(" | publicVersion=").append(n.publicVersion != null);
            Bundle extras = n.extras;
            if (extras == null) {
                sb.append(" | extras=null");
            } else {
                Set<String> keys = extras.keySet();
                sb.append(" | extras.keys=").append(keys);
            }
        } catch (Throwable t) {
            sb.append("<describeNotification failed: ").append(t).append('>');
        }
    }

    private static String typeName(Object o) {
        return o == null ? "null" : o.getClass().getName();
    }

    private static String limit(String s, int max) {
        if (s == null) return "null";
        return s.length() <= max ? s : s.substring(0, max) + "...(truncated " + s.length() + ")";
    }
}
