package io.github.xiaoqi7671.patchmodule.patches;

import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.xiaoqi7671.patchmodule.ModuleLog;
import io.github.xiaoqi7671.patchmodule.SystemPatch;

/**
 * 修复 HyperOS 等系统中
 * {@code Owners#getDeviceOwnerComponent()} 在 {@code mDeviceOwner.admin} 非空时却返回 null，
 * 导致 {@code DevicePolicyManagerService#isUidDeviceOwnerLocked()} 对 null 调用
 * {@code getPackageName()} 崩溃，进而让前台服务通知抛出
 * {@code SecurityException: Invalid FGS notification} 的问题。
 *
 * <p>原始字节码语义就是返回 {@code mData.mDeviceOwner.admin}（无 owner 时返回 null），
 * 补丁以最高优先级直接读取该字段返回，不改变设备所有者的识别结果。</p>
 */
public final class DeviceOwnerComponentPatch implements SystemPatch {
    private static final String TAG = "PatchModule";
    private static final String ID = "owners-device-owner-component";
    private static final long LOG_INTERVAL_MS = 5_000L;

    private static final AtomicLong LAST_MISMATCH_LOG_AT = new AtomicLong(0L);
    private static final AtomicInteger CALL_LOG_COUNT = new AtomicInteger(0);
    private static volatile Field mDataField;
    private static volatile Field mDeviceOwnerField;
    private static volatile Field adminField;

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
        return "修复 Owners#getDeviceOwnerComponent() 运行期返回 null 导致的前台服务通知崩溃";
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
                ModuleLog.i("补丁[" + ID + "] 热重载：已卸载旧 Hook");
            } catch (Throwable t) {
                ModuleLog.e("补丁[" + ID + "] 热重载：卸载旧 Hook 失败", t);
                module.log(Log.WARN, TAG, "卸载上一代补丁 Hook 失败[" + ID + "]", t);
            }
            mHandle = null;
            return;
        }
        try {
            // 热重载：用新代码的 Hooker 原子替换上一代 Hook，避免重复 Hook 或空窗。
            mHandle = oldHandle.replaceHook(createHooker());
            ModuleLog.i("补丁[" + ID + "] 热重载：已原子替换旧 Hook handle=" + mHandle);
        } catch (Throwable t) {
            ModuleLog.e("补丁[" + ID + "] 热重载：替换旧 Hook 失败，改为重新安装", t);
            module.log(Log.WARN, TAG, "原子替换旧 Hook 失败，改为重新安装[" + ID + "]", t);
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
            Class<?> ownersClass = Class.forName(
                    "com.android.server.devicepolicy.Owners", false, mClassLoader);
            Method method = ownersClass.getDeclaredMethod("getDeviceOwnerComponent");
            method.setAccessible(true);
            mHandle = mModule.hook(method)
                    .setId(ID)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(createHooker());
            ModuleLog.i("补丁[" + ID + "] Hook 安装成功: " + method.toGenericString()
                    + " handle=" + mHandle);
        } catch (Throwable t) {
            ModuleLog.e("补丁[" + ID + "] Hook 安装失败", t);
            mModule.log(Log.ERROR, TAG, "安装补丁失败[" + ID + "]: " + t, t);
            throw new IllegalStateException("install " + ID + " failed", t);
        }
    }

    private void unhook() {
        XposedInterface.HookHandle handle = mHandle;
        mHandle = null;
        if (handle == null) return;
        try {
            handle.unhook();
            ModuleLog.i("补丁[" + ID + "] 已卸载 Hook");
        } catch (Throwable t) {
            ModuleLog.e("补丁[" + ID + "] 卸载 Hook 失败", t);
            if (mModule != null) {
                mModule.log(Log.WARN, TAG, "卸载补丁 Hook 失败[" + ID + "]", t);
            }
        }
    }

    private XposedInterface.Hooker createHooker() {
        final XposedModule module = mModule;
        return chain -> {
            if (!mEnabled) return chain.proceed();

            Object owners = chain.getThisObject();
            if (owners == null) return chain.proceed();

            Object admin;
            try {
                admin = readAdmin(owners);
            } catch (Throwable t) {
                logThrottled(module, Log.WARN,
                        "读取 mDeviceOwner.admin 失败，回退原实现: " + t, t);
                return chain.proceed();
            }

            Object original = null;
            boolean originalThrew = false;
            if (admin != null) {
                try {
                    original = chain.proceed();
                } catch (Throwable t) {
                    originalThrew = true;
                    ModuleLog.w("补丁[" + ID + "] 原 getDeviceOwnerComponent() 调用异常，已按 admin 返回", t);
                    logThrottled(module, Log.WARN,
                            "原 getDeviceOwnerComponent() 调用异常，已按 admin 返回: " + t, t);
                }
                if (!originalThrew && original == null) {
                    ModuleLog.w("补丁[" + ID + "] 检测到 getDeviceOwnerComponent() 返回 null 但 mDeviceOwner.admin 非空，已按 admin 修正");
                    logThrottled(module, Log.WARN,
                            "检测到 getDeviceOwnerComponent() 返回 null 但 mDeviceOwner.admin 非空，已按 admin 修正",
                            null);
                }
            }
            int callNo = CALL_LOG_COUNT.incrementAndGet();
            if (callNo <= 5) {
                ModuleLog.i("补丁[" + ID + "] 第" + callNo + "次调用: admin=" + admin
                        + " original=" + (originalThrew ? "<threw>" : original));
            }
            // 与原始字节码一致：mDeviceOwner 为空或 admin 为空时返回 null，否则返回 admin。
            return admin;
        };
    }

    private static Object readAdmin(Object owners) throws Exception {
        Field dataField = mDataField;
        if (dataField == null) {
            dataField = findField(owners.getClass(), "mData");
            mDataField = dataField;
        }
        Object data = dataField.get(owners);
        if (data == null) return null;

        Field ownerField = mDeviceOwnerField;
        if (ownerField == null) {
            ownerField = findField(data.getClass(), "mDeviceOwner");
            mDeviceOwnerField = ownerField;
        }
        Object ownerInfo = ownerField.get(data);
        if (ownerInfo == null) return null;

        Field field = adminField;
        if (field == null) {
            field = findField(ownerInfo.getClass(), "admin");
            adminField = field;
        }
        return field.get(ownerInfo);
    }

    private static Field findField(Class<?> clazz, String name) throws NoSuchFieldException {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " not found in " + clazz.getName());
    }

    private static void logThrottled(XposedModule module, int priority, String message, Throwable t) {
        if (module == null) return;
        long now = SystemClock.uptimeMillis();
        long last = LAST_MISMATCH_LOG_AT.get();
        if (now - last < LOG_INTERVAL_MS) return;
        if (!LAST_MISMATCH_LOG_AT.compareAndSet(last, now)) return;
        if (t != null) {
            module.log(priority, TAG, message, t);
        } else {
            module.log(priority, TAG, message);
        }
    }
}
