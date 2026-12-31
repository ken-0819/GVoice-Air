package com.gvoice.air.core;

/** 匹配同一窗口内的控件描述。Gemini 浮层还要求专用资源 ID，不读聊天或听写正文。 */
public final class AppVoiceControls {
    public enum Panel { APP, LIVE, SHARE }
    public enum Action { WAIT, START, IN_CALL }
    public enum Role { OTHER, ANCHOR, START }

    private final boolean chatGpt;
    private final Panel panel;
    private static final String GOOGLE = "com.google.android.googlequicksearchbox:id/";
    private boolean floaty;
    private boolean livePanel;
    private int starts;
    private boolean composer;
    private boolean end;
    private boolean mic;

    public AppVoiceControls(boolean chatGpt) {
        this(chatGpt, Panel.APP);
    }

    public AppVoiceControls(boolean chatGpt, Panel panel) {
        this.chatGpt = chatGpt;
        this.panel = panel;
    }

    public boolean isStart(CharSequence description, String id) {
        if (panel == Panel.SHARE) {
            return !chatGpt && (GOOGLE + "assistant_robin_screen_share_live_chip").equals(id)
                    && matches(description, "与 Live 功能共享屏幕", "与 Live 共享屏幕", "Share screen with Live");
        }
        if (panel == Panel.LIVE && (chatGpt || !(GOOGLE + "assistant_robin_input_voice_chat_button").equals(id))) {
            return false;
        }
        return chatGpt
                ? matches(description, "开始语音对话", "Start voice conversation")
                : matches(description, "打开 Gemini Live", "Open Gemini Live", "Open Live");
    }

    public Role observe(CharSequence description) {
        return observe(description, null);
    }

    public Role observe(CharSequence description, String id) {
        if (panel != Panel.APP) {
            floaty |= (GOOGLE + "assistant_robin_floaty_root_container").equals(id)
                    || (GOOGLE + "assistant_robin_floaty_popup_container").equals(id);
            livePanel |= (GOOGLE + "assistant_lr_floaty_live_content_wrapper").equals(id)
                    || (GOOGLE + "assistant_lr_floaty_live_compose_view").equals(id);
            if ((GOOGLE + "gemini_floaty_input_plus_btn").equals(id)) {
                composer = true;
                return Role.ANCHOR;
            }
        }
        if (description == null || description.length() == 0 || description.length() > 48) return Role.OTHER;
        if (isStart(description, id)) {
            starts++;
            return Role.START;
        }
        boolean anchor = chatGpt
                ? matches(description, "导航菜单", "Navigation menu", "Open navigation menu", "Open sidebar")
                : matches(description, "添加附件", "Add attachment", "Add attachments", "Add files");
        if (anchor) {
            composer = true;
            return Role.ANCHOR;
        }
        if (chatGpt) {
            end |= matches(description, "结束", "结束语音对话", "End", "End voice conversation", "End call");
            mic |= matches(description, "关闭麦克风", "打开麦克风", "开启麦克风", "Mute microphone",
                    "Unmute microphone", "Turn off microphone", "Turn on microphone");
        } else {
            end |= matches(description, "结束 Live 模式", "结束 Live", "End Live mode", "End Live");
            mic |= matches(description, "打开/关闭麦克风", "Toggle microphone", "Turn microphone on or off",
                    "Mute microphone", "Unmute microphone");
            if (panel != Panel.APP) mic |= matches(description, "麦克风", "Microphone");
        }
        return Role.OTHER;
    }

    public Action action() {
        if (end && mic && (panel == Panel.APP || livePanel)) return Action.IN_CALL;
        // 浮层待机时「麦克风」和「打开 Gemini Live」并列。前者会启动听写，不能代替通话。
        if (!end && composer && starts == 1 && (panel == Panel.APP ? !mic : floaty && !livePanel)) {
            return Action.START;
        }
        return Action.WAIT;
    }

    public String overlayStatus() {
        return "浮层=" + floaty + " 附件=" + composer + " 入口=" + starts
                + " 通话=" + livePanel + " 结束=" + end + " 麦克风=" + mic;
    }

    public static boolean isAttachment(CharSequence label) {
        return matches(label, "附件", "添加附件", "Attachments", "Attachment", "Add attachment", "Add attachments");
    }

    public static boolean isScreenShare(CharSequence label) {
        return matches(label, "共享屏幕", "分享屏幕", "屏幕共享", "共享我的屏幕", "分享我的屏幕",
                "Share screen", "Share my screen", "Share your screen");
    }

    public static boolean isAttachmentOption(CharSequence label) {
        return matches(label, "相机", "拍照", "照片", "图库", "相册", "文件", "选择照片", "拍摄照片",
                "Camera", "Photos", "Files", "Take photo", "Choose photos");
    }

    private static boolean matches(CharSequence description, String... labels) {
        if (description == null || description.length() > 48) return false;
        for (String label : labels) {
            if (label.equalsIgnoreCase(description.toString())) return true;
        }
        return false;
    }
}
