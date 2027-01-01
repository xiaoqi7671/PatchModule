package io.github.xiaoqi7671.patchmodule;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.github.xiaoqi7671.patchmodule.patches.DeviceOwnerComponentPatch;
import io.github.xiaoqi7671.patchmodule.patches.NotificationCrashProbePatch;

/**
 * 所有系统补丁的统一登记处。
 */
public final class PatchRegistry {
    private PatchRegistry() {
    }

    public static List<SystemPatch> all() {
        return Collections.unmodifiableList(Arrays.asList(
                new DeviceOwnerComponentPatch(),
                new NotificationCrashProbePatch()
        ));
    }
}
