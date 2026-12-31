import com.gvoice.air.core.OriginOsGuard;
import com.gvoice.air.core.OriginOsGuard.Panel;

// 无需 Android SDK。在项目根目录运行：
// javac -encoding UTF-8 -d build/tests src/com/gvoice/air/core/OriginOsGuard.java tests/OriginOsGuardTest.java
// java -cp build/tests OriginOsGuardTest
public final class OriginOsGuardTest {
    private static void check(boolean value, String scenario) {
        if (!value) throw new AssertionError(scenario);
    }

    public static void main(String[] args) {
        check(OriginOsGuard.needsPanelCheck("OriginOS", "OriginOS 7.0", 36), "explicit version");
        check(OriginOsGuard.needsPanelCheck("OriginOS", "OriginOS", 37), "version unavailable");
        check(!OriginOsGuard.needsPanelCheck("OriginOS", "OriginOS 6", 37), "older OriginOS");
        check(!OriginOsGuard.needsPanelCheck("FuntouchOS", "FuntouchOS", 37), "other ROM");

        String pkg = "com.vivo.ai.copilot";
        check(OriginOsGuard.isSystemComponent("com.vivo.upslide"), "control center");
        check(OriginOsGuard.isSystemComponent("com.vivo.aiengine"), "AI framework");
        check(!OriginOsGuard.isSystemComponent(pkg), "assistant package");
        check(OriginOsGuard.matchesRoot(pkg, 8, pkg, 8), "current window");
        check(!OriginOsGuard.matchesRoot(pkg, 8, pkg, 9), "stale window");
        check(!OriginOsGuard.matchesRoot(pkg, 8, "com.android.settings", 8), "unrelated foreground");

        for (String window : new String[]{"VoicePanelSettings", "VoiceWakeupEnrollment",
                "CopilotPanelWindowAnimation", "com.vivo.ai.copilot.MainActivity"}) {
            check(OriginOsGuard.classifyWindow(window, false) == Panel.IGNORE, window);
        }
        for (String window : new String[]{"", pkg, "蓝心小V", "android.widget.FrameLayout"}) {
            check(OriginOsGuard.classifyWindow(window, false) == Panel.CHECK_CONTENT, window);
        }
        check(OriginOsGuard.classifyWindow("CopilotPanelWindow", false) == Panel.VOICE, "wake panel");
        check(OriginOsGuard.classifyWindow("VoicePanelCircleSearch", true) == Panel.CIRCLE, "circle priority");
        check(!OriginOsGuard.isCirclePrompt("小v圈搜"), "home shortcut");
        check(OriginOsGuard.isCirclePrompt("请画圈搜索"), "circle gesture");
        check(!OriginOsGuard.isListeningPrompt("我在听音乐"), "ordinary text");
        check(OriginOsGuard.isListeningPrompt("我在听"), "listening");
        check(OriginOsGuard.isListeningPrompt("正在聆听…"), "listening with ellipsis");
        check(OriginOsGuard.isListeningControl(pkg + ":id/siv_icon_voice_wave", null, null), "live voice wave");
        check(OriginOsGuard.isListeningControl(pkg + ":id/siv_edit", "我在听", null), "listening input");
        check(OriginOsGuard.isListeningControl(pkg + ":id/siv_edit", null, "正在聆听…"), "input description");
        check(!OriginOsGuard.isListeningControl(pkg + ":id/siv_edit", "我在听音乐", null), "typed text");
        check(!OriginOsGuard.isListeningControl(pkg + ":id/siv_icon_voice", null, null), "idle microphone");
        check(!OriginOsGuard.isListeningControl("other.app:id/siv_icon_voice_wave", null, null), "other app");
        System.out.println("OriginOsGuardTest passed");
    }
}
