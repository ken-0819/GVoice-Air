package com.gvoice.air.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.gvoice.air.core.LogStore;
import com.gvoice.air.core.OemProfileRegistry.OemProfile;
import com.gvoice.air.core.Prefs;
import com.gvoice.air.core.Prefs.RuleType;
import java.util.Set;
import java.util.TreeSet;

/** 捕捉结果和手动管理共用同一套增删操作。 */
public final class InterceptRulesDialog {
    private final Activity activity;
    private final GlassUiKit.ThemeState theme;
    private final OemProfile profile;
    private final RuleType type;
    private final Runnable onChanged;
    private LinearLayout list;

    public InterceptRulesDialog(Activity activity, GlassUiKit.ThemeState theme, OemProfile profile,
                                RuleType type, Runnable onChanged) {
        this.activity = activity;
        this.theme = theme;
        this.profile = profile;
        this.type = type;
        this.onChanged = onChanged;
    }

    private int dp(int value) {
        return GlassUiKit.dp(activity, value);
    }

    public void show() {
        ScrollView scroll = new ScrollView(activity);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(22), dp(4), dp(18), dp(8));
        scroll.addView(list);
        refreshList();
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(type.label + "规则")
                .setView(scroll)
                .setNeutralButton("手动添加", null)
                .setPositiveButton("完成", null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> showAddDialog());
    }

    private void refreshList() {
        list.removeAllViews();
        Set<String> active = type.activePackages(activity, profile);
        Set<String> custom = new TreeSet<>(active);
        custom.removeAll(type.builtIn(profile));
        addLabel("自定义规则 · " + custom.size(), true);
        if (custom.isEmpty()) addLabel("可手动输入包名，或在捕捉窗口后添加。", false);
        for (String pkg : custom) addRow(pkg, false, true);
        if (!type.builtIn(profile).isEmpty()) {
            addLabel("内置规则", true);
            for (String pkg : type.builtIn(profile)) addRow(pkg, true, active.contains(pkg));
        }
    }

    private void addLabel(String text, boolean heading) {
        TextView label = new TextView(activity);
        label.setText(text);
        label.setTextColor(heading ? theme.accent : theme.textSecondary);
        label.setTextSize(13);
        if (heading) label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(0, dp(heading ? 14 : 4), 0, dp(6));
        list.addView(label);
    }

    private void addRow(String pkg, boolean builtIn, boolean active) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(3), 0, dp(3));
        TextView name = new TextView(activity);
        name.setText(active ? pkg : pkg + "\n已停用");
        name.setTextColor(active ? theme.textPrimary : theme.textSecondary);
        name.setTextSize(14);
        name.setTextIsSelectable(true);
        name.setPadding(0, 0, dp(10), 0);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String action = !active ? "恢复" : builtIn ? "停用" : "删除";
        TextView button = new TextView(activity);
        button.setText(action);
        button.setContentDescription(action + " " + pkg);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(dp(60));
        button.setMinHeight(dp(44));
        button.setTextSize(13);
        button.setTextColor(!active ? theme.accent : builtIn ? theme.textSecondary : theme.err);
        button.setBackground(GlassUiKit.makeSecondaryButtonBg(activity, theme, 12f));
        button.setOnClickListener(v -> {
            if (active) confirmRemoval(pkg);
            else change(pkg, true);
        });
        row.addView(button);
        list.addView(row);
    }

    private void showAddDialog() {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("com.example.assistant");
        input.setTextSize(15);
        FrameLayout box = new FrameLayout(activity);
        box.setPadding(dp(20), dp(6), dp(20), 0);
        box.addView(input);
        AlertDialog add = new AlertDialog.Builder(activity)
                .setTitle("添加" + type.label + "规则")
                .setMessage("请输入完整的应用包名。打开该应用时可能触发" + type.label + "。")
                .setView(box)
                .setPositiveButton("添加", null)
                .setNegativeButton("取消", null)
                .show();
        add.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String pkg = input.getText().toString().trim();
            if (type.activePackages(activity, profile).contains(pkg)) {
                input.setError("该规则已存在");
            } else if (!type.builtIn(profile).contains(pkg) && !type.canAddCustom(activity, pkg)) {
                input.setError(Prefs.canAddPackage(activity, pkg) ? "Google 和 Gemini 不能作为圈选替换来源"
                        : "请检查包名。系统界面、桌面和输入法等组件不能添加");
            } else {
                change(pkg, true);
                add.dismiss();
            }
        });
    }

    public String captureAction(String pkg, boolean active) {
        boolean builtIn = type.builtIn(profile).contains(pkg);
        if (active) return (builtIn ? "停用" : "删除") + type.label + "规则";
        return (builtIn ? "恢复" : "加入") + type.label;
    }

    public void toggleCaptured(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        if (type.activePackages(activity, profile).contains(pkg)) confirmRemoval(pkg);
        else if (type.builtIn(profile).contains(pkg) || type.canAddCustom(activity, pkg)) change(pkg, true);
        else Toast.makeText(activity, "此应用不能作为" + type.label + "来源", Toast.LENGTH_SHORT).show();
    }

    private void confirmRemoval(String pkg) {
        boolean builtIn = type.builtIn(profile).contains(pkg);
        String action = builtIn ? "停用" : "删除";
        String hint = builtIn ? "可在内置规则中恢复。" : "可重新捕捉或手动添加。";
        new AlertDialog.Builder(activity)
                .setTitle(action + type.label + "规则？")
                .setMessage(pkg + "\n\n只影响此包的" + type.label + "，不会卸载应用。" + hint)
                .setPositiveButton(action, (d, which) -> change(pkg, false))
                .setNegativeButton("取消", null)
                .show();
    }

    private void change(String pkg, boolean enabled) {
        boolean builtIn = type.builtIn(profile).contains(pkg);
        boolean changed = type.setEnabled(activity, profile, pkg, enabled);
        if (changed) {
            String action = enabled ? (builtIn ? "恢复" : "添加") : (builtIn ? "停用" : "删除");
            String message = "已" + action + type.label + "规则";
            LogStore.info(message + " [" + pkg + "]");
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
        }
        if (list != null) refreshList();
        onChanged.run();
    }
}
