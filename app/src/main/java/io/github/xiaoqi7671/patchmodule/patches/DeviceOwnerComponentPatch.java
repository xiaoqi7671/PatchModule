package io.github.xiaoqi7671.patchmodule.patches;

import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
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
    private static volatile Field mDataField;
    private static volatile Field mDeviceOwnerField;
    private static volatile Field adminField;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "修复 Owners#getDeviceOwnerComponent() 运行期返回 null 导致的前台服务通知崩溃";
    }

    @Override
    public void install(XposedModule module, ClassLoader classLoader) {
        try {
            Class<?> ownersClass = Class.forName(
                    "com.android.server.devicepolicy.Owners", false, classLoader);
            Method method = ownersClass.getDeclaredMethod("getDeviceOwnerComponent");
            method.setAccessible(true);
            module.hook(method)
                    .setId(ID)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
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

                        if (admin != null) {
                            Object original = null;
                            boolean originalThrew = false;
                            try {
                                original = chain.proceed();
                            } catch (Throwable t) {
                                originalThrew = true;
                                logThrottled(module, Log.WARN,
                                        "原 getDeviceOwnerComponent() 调用异常，已按 admin 返回: " + t, t);
                            }
                            if (!originalThrew && original == null) {
                                logThrottled(module, Log.WARN,
                                        "检测到 getDeviceOwnerComponent() 返回 null 但 mDeviceOwner.admin 非空，已按 admin 修正",
                                        null);
                            }
                        }
                        // 与原始字节码一致：mDeviceOwner 为空或 admin 为空时返回 null，否则返回 admin。
                        return admin;
                    });
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "安装补丁失败[" + ID + "]: " + t, t);
            throw new IllegalStateException("install " + ID + " failed", t);
        }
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
