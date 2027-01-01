package io.github.xiaoqi7671.patchmodule;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private SharedPreferences mPrefs;
    private TextView mStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mPrefs = getSharedPreferences(PatchConfig.PREFS_GROUP, MODE_PRIVATE);
        PatchBridge.install(getApplicationContext());
        PatchBridge.setStateChangedListener(() -> runOnUiThread(this::refreshStatus));
        setContentView(buildContent());
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        PatchBridge.setStateChangedListener(null);
        super.onDestroy();
    }

    private View buildContent() {
        float density = getResources().getDisplayMetrics().density;
        int padding = Math.round(20f * density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(padding, padding, padding, padding);

        TextView title = new TextView(this);
        title.setText("补丁模块");
        title.setTextSize(24f);
        title.setTextColor(Color.BLACK);
        root.addView(title);

        TextView intro = new TextView(this);
        intro.setText("系统层小问题修复。开关变更会同步到 system_server 并触发热重载，无需重启设备。");
        intro.setTextSize(14f);
        intro.setTextColor(Color.DKGRAY);
        intro.setPadding(0, Math.round(6f * density), 0, Math.round(16f * density));
        root.addView(intro);

        for (SystemPatch patch : PatchRegistry.all()) {
            root.addView(buildPatchRow(patch, density));
        }

        TextView logPath = new TextView(this);
        logPath.setTextSize(13f);
        logPath.setTextColor(Color.DKGRAY);
        logPath.setPadding(0, Math.round(16f * density), 0, 0);
        logPath.setText("Hook 日志目录：/data/system/PatchModule/\n"
                + "日志文件：patchmodule.log（目录不可写时会回退，实际路径见 LSPosed 日志）");
        root.addView(logPath);

        mStatus = new TextView(this);
        mStatus.setTextSize(13f);
        mStatus.setTextColor(Color.DKGRAY);
        mStatus.setPadding(0, Math.round(10f * density), 0, 0);
        root.addView(mStatus);

        return root;
    }

    private View buildPatchRow(SystemPatch patch, float density) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(0, Math.round(12f * density), 0, Math.round(12f * density));

        Switch toggle = new Switch(this);
        toggle.setText(patch.description());
        toggle.setTextSize(15f);
        toggle.setTextColor(Color.BLACK);
        toggle.setChecked(PatchConfig.isEnabled(this, patch.id()));
        toggle.setOnCheckedChangeListener((button, isChecked) -> {
            mPrefs.edit().putBoolean(PatchConfig.keyFor(patch.id()), isChecked).apply();
            PatchBridge.onPatchToggleChanged(patch.id(), isChecked);
            refreshStatus();
        });
        container.addView(toggle);
        return container;
    }

    private void refreshStatus() {
        if (mStatus == null) return;
        if (PatchBridge.isServiceConnected()) {
            mStatus.setText("LSPosed 服务：已连接（开关即时生效，并请求热重载）");
        } else {
            mStatus.setText("LSPosed 服务：未连接（请确认已通过 LSPosed 管理器打开并启用模块）");
        }
    }
}
