package io.github.xiaoqi7671.patchmodule;

import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 模块自身的文件日志。
 *
 * <p>Hook 侧运行在 system_server，优先写入 {@code /data/system/PatchModule/patchmodule.log}；
 * 若该目录不可写则依次回退到 {@code /data/misc/PatchModule} 与
 * {@code /data/local/tmp/PatchModule}。日志同时镜像到 logcat 的 {@code PatchModule} tag，
 * 方便在 LSPosed / logcat 中快速确认写入路径。</p>
 */
public final class ModuleLog {
    private static final String TAG = "PatchModule";
    private static final String FILE_NAME = "patchmodule.log";
    private static final long MAX_BYTES = 2L * 1024L * 1024L;
    private static final String[] CANDIDATE_DIRS = new String[]{
            "/data/system/PatchModule",
            "/data/misc/PatchModule",
            "/data/local/tmp/PatchModule"
    };

    private static final Object LOCK = new Object();
    private static final SimpleDateFormat TIME_FORMAT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA);

    private static boolean sInitialized;
    private static File sLogFile;
    private static FileOutputStream sOut;
    private static int sCandidateIndex = -1;
    private static String sInitFailure;

    private ModuleLog() {
    }

    /** 当前生效的日志文件路径；不可写时返回失败说明。 */
    public static String getLogPath() {
        synchronized (LOCK) {
            if (sLogFile != null) return sLogFile.getAbsolutePath();
            if (sInitFailure != null) return "不可写(" + sInitFailure + ")";
            return CANDIDATE_DIRS[0] + "/" + FILE_NAME;
        }
    }

    public static void init(String trigger) {
        synchronized (LOCK) {
            sInitialized = true;
            ensureOpenLocked();
            StringBuilder sb = new StringBuilder();
            sb.append("===== PatchModule 日志初始化 =====\n");
            sb.append("触发: ").append(trigger).append('\n');
            sb.append("时间: ").append(TIME_FORMAT.format(new Date())).append('\n');
            sb.append("进程: ").append(safeProcessName()).append(" uid=").append(Process.myUid())
                    .append(" pid=").append(Process.myPid()).append('\n');
            sb.append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    .append(" Android ").append(Build.VERSION.RELEASE)
                    .append(" SDK=").append(Build.VERSION.SDK_INT).append('\n');
            sb.append("ROM: ").append(Build.DISPLAY).append(" incremental=")
                    .append(Build.VERSION.INCREMENTAL).append('\n');
            sb.append("日志路径: ").append(getLogPathLocked()).append('\n');
            if (sInitFailure != null) {
                sb.append("写文件失败原因: ").append(sInitFailure).append('\n');
            }
            writeRawLocked(sb.toString());
        }
    }

    public static void i(String message) {
        write("I", message, null);
    }

    public static void w(String message) {
        write("W", message, null);
    }

    public static void w(String message, Throwable t) {
        write("W", message, t);
    }

    public static void e(String message) {
        write("E", message, null);
    }

    public static void e(String message, Throwable t) {
        write("E", message, t);
    }

    private static void write(String level, String message, Throwable t) {
        StringBuilder line = new StringBuilder();
        synchronized (LOCK) {
            if (!sInitialized) init("auto");
            line.append('[').append(level).append("] ").append(message);
            if (t != null) {
                line.append('\n').append(stackTraceOf(t));
            }
            line.append('\n');
            writeRawLocked(line.toString());
        }
        // 同时输出到 logcat，便于立即确认；不把完整堆栈重复塞进 logcat。
        if ("E".equals(level)) {
            if (t != null) Log.e(TAG, message, t);
            else Log.e(TAG, message);
        } else if ("W".equals(level)) {
            if (t != null) Log.w(TAG, message, t);
            else Log.w(TAG, message);
        } else {
            Log.i(TAG, message);
        }
    }

    private static void writeRawLocked(String text) {
        if (!ensureOpenLocked()) return;
        try {
            if (sLogFile != null && sLogFile.length() >= MAX_BYTES) {
                rotateLocked();
            }
            if (sOut == null) return;
            sOut.write(timeStamped(text).getBytes(StandardCharsets.UTF_8));
            sOut.flush();
        } catch (Throwable t) {
            // 写失败则降级到下一个候选目录，避免 hook 路径因日志异常受影响。
            sInitFailure = "write failed: " + t;
            closeLocked();
            if (!openNextCandidateLocked()) {
                Log.e(TAG, "文件日志写入失败: " + t);
            }
        }
    }

    private static String timeStamped(String text) {
        // 逐行补充时间戳，堆栈行也带时间前缀，方便和 logcat 对齐。
        String ts = TIME_FORMAT.format(new Date());
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(text.length() + lines.length * 24);
        for (String line : lines) {
            if (line.isEmpty()) continue;
            if (line.startsWith("===== ") || line.startsWith("[")) {
                out.append(ts).append(' ').append(line).append('\n');
            } else {
                out.append(ts).append("    ").append(line).append('\n');
            }
        }
        return out.toString();
    }

    private static boolean ensureOpenLocked() {
        if (sOut != null) return true;
        if (sLogFile != null) {
            try {
                sOut = new FileOutputStream(sLogFile, true);
                return true;
            } catch (Throwable t) {
                sInitFailure = t.toString();
                sLogFile = null;
            }
        }
        return openNextCandidateLocked();
    }

    private static boolean openNextCandidateLocked() {
        int start = sCandidateIndex + 1;
        for (int i = start; i < CANDIDATE_DIRS.length; i++) {
            sCandidateIndex = i;
            File dir = new File(CANDIDATE_DIRS[i]);
            try {
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IllegalStateException("mkdirs failed");
                }
                dir.setReadable(true, false);
                dir.setExecutable(true, false);
                File file = new File(dir, FILE_NAME);
                FileOutputStream out = new FileOutputStream(file, true);
                file.setReadable(true, false);
                sLogFile = file;
                sOut = out;
                sInitFailure = null;
                Log.i(TAG, "文件日志已启用: " + file.getAbsolutePath());
                return true;
            } catch (Throwable t) {
                sInitFailure = dir.getAbsolutePath() + ": " + t;
                Log.w(TAG, "日志目录不可写: " + sInitFailure);
            }
        }
        return false;
    }

    private static void rotateLocked() {
        closeLocked();
        if (sLogFile == null) return;
        try {
            File last = new File(sLogFile.getParentFile(), FILE_NAME + ".last");
            if (last.exists()) last.delete();
            sLogFile.renameTo(last);
        } catch (Throwable ignored) {
        }
        try {
            sOut = new FileOutputStream(sLogFile, false);
            sLogFile.setReadable(true, false);
        } catch (Throwable t) {
            sInitFailure = "rotate open failed: " + t;
        }
    }

    private static void closeLocked() {
        try {
            if (sOut != null) sOut.close();
        } catch (Throwable ignored) {
        }
        sOut = null;
    }

    private static String getLogPathLocked() {
        if (sLogFile != null) return sLogFile.getAbsolutePath();
        if (sInitFailure != null) return "（当前不可写: " + sInitFailure + "）";
        return CANDIDATE_DIRS[0] + "/" + FILE_NAME;
    }

    private static String safeProcessName() {
        try {
            return Build.VERSION.SDK_INT >= 28
                    ? android.app.Application.getProcessName()
                    : "unknown";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    public static String stackTraceOf(Throwable t) {
        if (t == null) return "";
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            t.printStackTrace(pw);
            pw.flush();
            return sw.toString();
        } catch (Throwable ignored) {
            return String.valueOf(t);
        }
    }
}
