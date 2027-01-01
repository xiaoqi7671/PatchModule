package io.github.xiaoqi7671.patchmodule.patches;

import android.content.ComponentName;
import android.util.Log;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.xiaoqi7671.patchmodule.ModuleLog;
import io.github.xiaoqi7671.patchmodule.SystemPatch;

/**
 * 修复 {@code DevicePolicyManagerService#isUidDeviceOwnerLocked(int)} 在
 * {@code Owners#getDeviceOwnerComponent()} 于崩溃现场返回 null 时，对 null 调用
 * {@code getPackageName()} 抛出 NullPointerException，进而让前台服务通知抛出
 * {@code SecurityException: Invalid FGS notification} 的问题。
 *
 * <p>之前直接 Hook getter {@code Owners#getDeviceOwnerComponent()} 的方案在真机崩溃路径中
 * 没有触发，说明该调用被其他 Hook 短路或内联绕过。现在把 Hook 安装到崩溃堆栈内真实出现的
 * {@code isUidDeviceOwnerLocked} 上，不再调用可能返回 null 的 getter，而是直接读取
 * {@code mOwners.mData.mDeviceOwner.admin} 并按原字节码逻辑比对 uid 的包名列表。</p>
 */
public final class DeviceOwnerComponentPatch implements SystemPatch {
    private static final String TAG = "PatchModule";
    private static final String ID = "owners-device-owner-component";

    private static final AtomicInteger CALL_LOG_COUNT = new AtomicInteger(0);
    private static volatile Field mOwnersField;
    private static volatile Field mInjectorField;
    private static volatile Field mDataField;
    private static volatile Field mDeviceOwnerField;
    private static volatile Field adminField;
    private static volatile Method getIPackageManagerMethod;
    private static volatile Method getPackagesForUidMethod;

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
        return "修复 isUidDeviceOwnerLocked 对 null 设备所有者调用 getPackageName 导致的 FGS 通知崩溃";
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

        Method target = null;
        if (mEnabled) {
            try {
                target = resolveTargetMethod();
            } catch (Throwable t) {
                ModuleLog.e("补丁[" + ID + "] 热重载：解析新目标方法失败", t);
            }
        }

        boolean sameTarget = false;
        try {
            Executable oldExecutable = oldHandle.getExecutable();
            sameTarget = target != null && oldExecutable != null
                    && oldExecutable.equals(target);
        } catch (Throwable ignored) {
        }

        if (!mEnabled) {
            unhookOld(oldHandle);
            mHandle = null;
            return;
        }

        if (sameTarget) {
            try {
                // 同一个目标方法：原子替换 Hooker，避免重复安装或空窗。
                mHandle = oldHandle.replaceHook(createHooker());
                ModuleLog.i("补丁[" + ID + "] 热重载：已原子替换旧 Hook handle=" + mHandle);
                return;
            } catch (Throwable t) {
                ModuleLog.e("补丁[" + ID + "] 热重载：替换旧 Hook 失败，改为重新安装", t);
            }
        } else {
            ModuleLog.i("补丁[" + ID + "] 热重载：旧 Hook 目标("
                    + safeExecutableString(oldHandle) + ")与新目标(" + target
                    + ")不同，卸载旧 Hook 后重新安装");
        }

        unhookOld(oldHandle);
        mHandle = null;
        installHook();
    }

    private void unhookOld(XposedInterface.HookHandle oldHandle) {
        try {
            oldHandle.unhook();
            ModuleLog.i("补丁[" + ID + "] 热重载：已卸载旧 Hook");
        } catch (Throwable t) {
            ModuleLog.e("补丁[" + ID + "] 热重载：卸载旧 Hook 失败", t);
            if (mModule != null) {
                mModule.log(Log.WARN, TAG, "卸载上一代补丁 Hook 失败[" + ID + "]", t);
            }
        }
    }

    private Method resolveTargetMethod() throws Exception {
        Class<?> dpmClass = Class.forName(
                "com.android.server.devicepolicy.DevicePolicyManagerService",
                false, mClassLoader);
        Method method = dpmClass.getDeclaredMethod("isUidDeviceOwnerLocked", int.class);
        method.setAccessible(true);
        return method;
    }

    private void installHook() {
        if (mHandle != null) return;
        try {
            Method method = resolveTargetMethod();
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
        final ClassLoader classLoader = mClassLoader;
        return chain -> {
            if (!mEnabled) return chain.proceed();

            int uid;
            try {
                uid = (Integer) chain.getArg(0);
            } catch (Throwable t) {
                ModuleLog.e("补丁[" + ID + "] 读取 uid 参数失败，回退原实现", t);
                return chain.proceed();
            }

            try {
                Object dpm = chain.getThisObject();
                ComponentName admin = readDeviceOwnerComponent(dpm);
                String ownerPkg = admin == null ? null : admin.getPackageName();
                boolean result = false;
                if (ownerPkg != null) {
                    String[] pkgs = getPackagesForUid(dpm, uid, classLoader);
                    if (pkgs != null) {
                        for (String pkg : pkgs) {
                            if (ownerPkg.equals(pkg)) {
                                result = true;
                                break;
                            }
                        }
                    }
                }
                int callNo = CALL_LOG_COUNT.incrementAndGet();
                if (callNo <= 5) {
                    ModuleLog.i("补丁[" + ID + "] 第" + callNo + "次调用: uid=" + uid
                            + " admin=" + admin + " ownerPkg=" + ownerPkg + " result=" + result);
                }
                return result;
            } catch (Throwable t) {
                ModuleLog.e("补丁[" + ID + "] 直接计算设备所有者失败，回退原实现", t);
                if (module != null) {
                    module.log(Log.WARN, TAG,
                            "直接计算设备所有者失败，回退原实现[" + ID + "]", t);
                }
                try {
                    return chain.proceed();
                } catch (NullPointerException e) {
                    ModuleLog.e("补丁[" + ID + "] 原实现仍抛出 NPE，返回 false 避免崩溃", e);
                    return false;
                }
            }
        };
    }

    private static ComponentName readDeviceOwnerComponent(Object dpm) throws Exception {
        Field ownersField = mOwnersField;
        if (ownersField == null) {
            ownersField = findField(dpm.getClass(), "mOwners");
            mOwnersField = ownersField;
        }
        Object owners = ownersField.get(dpm);
        if (owners == null) return null;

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
        Object admin = field.get(ownerInfo);
        return admin instanceof ComponentName ? (ComponentName) admin : null;
    }

    private static String[] getPackagesForUid(Object dpm, int uid, ClassLoader classLoader)
            throws Exception {
        Field injectorField = mInjectorField;
        if (injectorField == null) {
            injectorField = findField(dpm.getClass(), "mInjector");
            mInjectorField = injectorField;
        }
        Object injector = injectorField.get(dpm);
        if (injector == null) return null;

        Method getIpm = getIPackageManagerMethod;
        if (getIpm == null) {
            getIpm = injector.getClass().getMethod("getIPackageManager");
            getIpm.setAccessible(true);
            getIPackageManagerMethod = getIpm;
        }
        Object ipm = getIpm.invoke(injector);

        Method getPackages = getPackagesForUidMethod;
        if (getPackages == null) {
            Class<?> ipmClass = Class.forName(
                    "android.content.pm.IPackageManager", false, classLoader);
            getPackages = ipmClass.getMethod("getPackagesForUid", int.class);
            getPackages.setAccessible(true);
            getPackagesForUidMethod = getPackages;
        }
        return (String[]) getPackages.invoke(ipm, uid);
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

    private static String safeExecutableString(XposedInterface.HookHandle handle) {
        try {
            return String.valueOf(handle.getExecutable());
        } catch (Throwable t) {
            return "<error:" + t + ">";
        }
    }
}
