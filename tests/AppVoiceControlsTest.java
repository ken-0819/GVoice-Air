import com.gvoice.air.core.AppVoiceControls;
import com.gvoice.air.core.AppVoiceControls.Action;
import com.gvoice.air.core.AppVoiceControls.Panel;

/** 无需 Android SDK，直接用 javac 编译本文件和 AppVoiceControls.java。 */
public final class AppVoiceControlsTest {
    private static int checks;
    private static final String GOOGLE = "com.google.android.googlequicksearchbox:id/";
    private static final String ROOT = GOOGLE + "assistant_robin_floaty_root_container";
    private static final String SHARE = GOOGLE + "assistant_robin_screen_share_live_chip";
    private static final String LIVE = GOOGLE + "assistant_robin_input_voice_chat_button";

    private static void overlay(Panel panel, Action expected, String... nodes) {
        AppVoiceControls controls = new AppVoiceControls(false, panel);
        for (int i = 0; i < nodes.length; i += 2) controls.observe(nodes[i], nodes[i + 1]);
        if (controls.action() != expected) throw new AssertionError(panel + " " + java.util.Arrays.toString(nodes));
        checks++;
    }

    private static void check(boolean chatGpt, Action expected, String... labels) {
        AppVoiceControls controls = new AppVoiceControls(chatGpt);
        for (String label : labels) controls.observe(label);
        if (controls.action() != expected) {
            throw new AssertionError(java.util.Arrays.toString(labels) + " -> " + controls.action());
        }
        checks++;
    }

    public static void main(String[] args) {
        check(true, Action.START, "导航菜单", "开始语音对话", "附件", "语音输入");
        check(true, Action.START, "Start voice conversation", "Open navigation menu");
        check(false, Action.START, "添加附件", "麦克风", "打开 Gemini Live");
        check(false, Action.START, "Open Gemini Live", "Add attachments");
        check(true, Action.IN_CALL, "关闭麦克风", "结束");
        check(true, Action.IN_CALL, "End call", "Unmute microphone");
        check(false, Action.IN_CALL, "结束 Live 模式", "打开/关闭麦克风");
        check(false, Action.IN_CALL, "Toggle microphone", "End Live mode");
        check(true, Action.IN_CALL, "开始语音对话", "导航菜单", "结束", "开启麦克风");
        check(false, Action.IN_CALL, "添加附件", "打开 Gemini Live", "打开/关闭麦克风", "结束 Live 模式");
        check(true, Action.WAIT, "开始语音对话");
        check(false, Action.WAIT, "打开 Gemini Live");
        check(true, Action.WAIT, "导航菜单", "开始语音对话", "开始语音对话");
        check(false, Action.WAIT, "添加附件", "Open Live", "打开 Gemini Live");
        check(true, Action.WAIT, "导航菜单", "开始语音对话", "结束");
        check(false, Action.WAIT, "添加附件", "打开 Gemini Live", "打开/关闭麦克风");
        check(true, Action.WAIT, "导航菜单", "打开 Gemini Live", "语音输入", "听写", "共享屏幕", "打开视频");
        check(false, Action.WAIT, "添加附件", "开始语音对话", "麦克风", "相机", "屏幕共享");
        check(true, Action.WAIT, "导航菜单", "点击开始语音对话", "开始语音对话吗？", "Start voice conversation now");
        check(false, Action.WAIT, "添加附件", "如何打开 Gemini Live", "Live", "Voice Search");
        check(true, Action.WAIT, "结束 Live 模式", "打开/关闭麦克风");
        check(false, Action.WAIT, "结束", "关闭麦克风");
        check(true, Action.WAIT, null, "");
        check(false, Action.WAIT, null, "");
        overlay(Panel.LIVE, Action.WAIT, null, ROOT, "添加附件", null, "麦克风", GOOGLE + "assistant_robin_mic_button");
        overlay(Panel.LIVE, Action.START, null, ROOT, "添加附件", null, "麦克风", null,
                "与 Live 功能共享屏幕", SHARE, "打开 Gemini Live", LIVE);
        overlay(Panel.SHARE, Action.START, null, ROOT, "添加附件", null, "麦克风", null,
                "与 Live 功能共享屏幕", SHARE, "打开 Gemini Live", LIVE);
        overlay(Panel.SHARE, Action.START, null, ROOT, "Add attachments", null, "Share screen with Live", SHARE);
        overlay(Panel.SHARE, Action.WAIT, null, ROOT, "添加附件", null, "打开 Gemini Live", LIVE);
        overlay(Panel.LIVE, Action.WAIT, null, ROOT, "添加附件", null, "与 Live 功能共享屏幕", SHARE);
        overlay(Panel.LIVE, Action.WAIT, "添加附件", null, "打开 Gemini Live", LIVE);
        overlay(Panel.LIVE, Action.WAIT, null, ROOT, "添加附件", null, "打开 Gemini Live", SHARE);
        overlay(Panel.SHARE, Action.WAIT, null, ROOT, "添加附件", null, "与 Live 功能共享屏幕", LIVE);
        overlay(Panel.SHARE, Action.WAIT, null, ROOT, "添加附件", null, "共享屏幕", SHARE);
        overlay(Panel.SHARE, Action.WAIT, null, ROOT, "添加附件", null, "与 Live 功能共享屏幕", null);
        overlay(Panel.SHARE, Action.WAIT, null, ROOT, "添加附件", null, "与 Live 功能共享屏幕", SHARE,
                "与 Live 功能共享屏幕", SHARE);
        overlay(Panel.LIVE, Action.IN_CALL, null, GOOGLE + "assistant_lr_floaty_live_content_wrapper",
                "麦克风", null, "结束 Live 模式", null);
        overlay(Panel.SHARE, Action.WAIT, null, ROOT, "添加附件", null, "整个屏幕", null, "立即开始", SHARE);
        overlay(Panel.APP, Action.WAIT, null, ROOT, "添加附件", null, "与 Live 功能共享屏幕", SHARE);
        for (String label : new String[]{"附件", "Attachments", "Attachment", "添加附件", "Add attachments"}) {
            if (!AppVoiceControls.isAttachment(label) || AppVoiceControls.isScreenShare(label))
                throw new AssertionError(label);
            checks++;
        }
        for (String label : new String[]{"共享屏幕", "分享屏幕", "屏幕共享", "Share screen", "Share your screen"}) {
            if (!AppVoiceControls.isScreenShare(label) || AppVoiceControls.isAttachment(label))
                throw new AssertionError(label);
            checks++;
        }
        for (String label : new String[]{null, "", "立即开始", "Start now", "整个屏幕", "单个应用", "取消",
                "开始录制", "打开相机", "停止共享屏幕", "共享屏幕不可用", "附件中的内容", "Share screen with Live"}) {
            if (AppVoiceControls.isScreenShare(label) || AppVoiceControls.isAttachment(label))
                throw new AssertionError(label);
            checks++;
        }
        System.out.println("AppVoiceControls: " + checks + " passed");
    }
}
