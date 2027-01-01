package io.github.xiaoqi7671.patchmodule;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

public final class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView view = new TextView(this);
        view.setText(buildText());
        view.setTextSize(16f);
        view.setLineSpacing(0f, 1.25f);
        int padding = Math.round(24f * getResources().getDisplayMetrics().density);
        view.setPadding(padding, padding, padding, padding);
        view.setGravity(Gravity.START);
        setContentView(view);
    }

    private String buildText() {
        StringBuilder sb = new StringBuilder();
        sb.append("补丁模块\n\n");
        sb.append("用于集中修复系统层小问题的 LSPosed 模块。\n\n");
        sb.append("已内置补丁：\n");
        for (SystemPatch patch : PatchRegistry.all()) {
            sb.append("• ").append(patch.description()).append('\n');
        }
        sb.append("\n启用方式：\n");
        sb.append("在 LSPosed 中启用本模块，作用域勾选「系统」，然后重启设备。\n\n");
        sb.append("说明：\n");
        sb.append("以后遇到适合在系统层兜底修复的小问题，统一往这里加补丁。");
        return sb.toString();
    }
}
