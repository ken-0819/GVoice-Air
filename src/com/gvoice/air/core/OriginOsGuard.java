package com.gvoice.air.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** OriginOS 的控制中心、系统 AI 服务和小 V 语音面板会分别产生窗口事件。 */
public final class OriginOsGuard {
    private static final Pattern VERSION = Pattern.compile("(?i)origin\\s*os\\s*v?(\\d+)");
    public static final String COPILOT = "com.vivo.ai.copilot";
    public static final String VOICE_WAVE = COPILOT + ":id/siv_icon_voice_wave";
    public static final String VOICE_INPUT = COPILOT + ":id/siv_edit";

    public enum Panel { IGNORE, CHECK_CONTENT, VOICE, CIRCLE }

    private OriginOsGuard() {}

    public static boolean needsPanelCheck(String family, String name, int sdk) {
        if (!"OriginOS".equals(family)) return false;
        Matcher version = VERSION.matcher(name);
        // 部分机型只返回 "OriginOS"，不要把有明确版本号的旧系统切到新规则。
        return version.find() ? "7".equals(version.group(1)) : sdk >= 37;
    }

    public static boolean isSystemComponent(String pkg) {
        return "com.vivo.upslide".equalsIgnoreCase(pkg)
                || "com.vivo.aiengine".equalsIgnoreCase(pkg);
    }

    public static boolean matchesRoot(String pkg, int id, CharSequence rootPkg, int rootId) {
        return rootPkg != null && pkg.contentEquals(rootPkg) && (id < 0 || id == rootId);
    }

    public static Panel classifyWindow(String window, boolean circleWindow) {
        String s = window.toLowerCase(Locale.ROOT);
        if (s.contains("setting") || s.contains("enroll") || s.contains("training")
                || s.contains("appwidget") || s.contains("launcher") || s.contains("mainactivity")
                || s.contains("guide") || s.contains("animation") || s.contains("设置")
                || s.contains("录入") || s.contains("训练")) return Panel.IGNORE;
        if (circleWindow) return Panel.CIRCLE;

        // 包名前缀 com.vivo.ai.copilot 和语音助手应用名本身都不能作为唤醒证据。
        if (s.contains("copilotpanelwindow") || s.contains("voiceinteractionsession")
                || s.contains("voicepanel") || s.contains("voiceassistantactivity")
                || s.contains("voicewakeupactivity") || s.contains("voicefloatwindow")
                || s.contains("语音面板") || s.contains("语音悬浮窗")) return Panel.VOICE;
        return Panel.CHECK_CONTENT;
    }

    public static boolean isCirclePrompt(String meta) {
        // 首页卡片上的「小V圈搜」入口不代表已进入圈选模式。
        return meta.contains("画圈搜索") || meta.contains("涂抹搜索") || meta.contains("圈一圈")
                || meta.contains("circle_search") || meta.contains("quansou");
    }

    public static boolean isListeningPrompt(CharSequence text) {
        if (text == null || text.length() > 16) return false;
        String s = text.toString().trim();
        return s.equals("我在听") || s.equals("我在听…") || s.equals("我在听...")
                || s.equals("正在聆听") || s.equals("正在聆听…") || s.equals("正在聆听...")
                || s.equals("聆听中") || s.equals("请说") || s.equals("请讲");
    }

    /** 小 V 停止聆听后仍保留输入框和普通语音按钮，二者都不是唤醒证据。 */
    public static boolean isListeningControl(String viewId, CharSequence text, CharSequence description) {
        return VOICE_WAVE.equals(viewId) || (VOICE_INPUT.equals(viewId)
                && (isListeningPrompt(text) || isListeningPrompt(description)));
    }
}
