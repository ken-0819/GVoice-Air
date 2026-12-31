package com.gvoice.air.core;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** 仅识别 Muse 语音通话控件，普通听写按钮和聊天内容均不能作为通话入口。 */
public final class MuseVoiceGuard {
    private MuseVoiceGuard() {}

    public enum State { UNAVAILABLE, OUTSIDE, PAGE, CLICKED, CONNECTING, CONNECTED, OVERLAY_CALL }

    /** 锁屏时已由系统助手接手的窗口，解锁后也不应再转接。仅保存窗口编号。 */
    public static final class LockedWindows {
        private final Set<Integer> ids = new LinkedHashSet<>();

        public boolean skip(int id, boolean locked) {
            if (locked && id >= 0) {
                ids.add(id);
                // 仅监听窗口状态时可能收不到移除事件。
                if (ids.size() > 64) ids.remove(ids.iterator().next());
            }
            return locked || ids.contains(id);
        }

        public void removed(int id) {
            ids.remove(id);
        }
    }

    public static String id(String raw) {
        if (raw == null) return "";
        String prefix = "com.facebook.aura:id/";
        return raw.startsWith(prefix) ? raw.substring(prefix.length()) : raw;
    }

    public static boolean isStartButton(String id, CharSequence description) {
        String label = label(description);
        if (isEndButton(label) || isMuteButton(label)) return false;
        if ("hatch-voice-call-button".equals(id)) return true;
        if (!id.isEmpty()) return false;
        return label.equals("发起语音通话") || label.equals("开始语音通话") || label.equals("语音通话")
                || label.equals("与 muse 通话") || label.equals("语音对话")
                || label.equals("start voice call") || label.equals("start a voice call")
                || label.equals("voice call") || label.equals("talk to muse") || label.equals("call muse");
    }

    private static String label(CharSequence description) {
        return description == null || description.length() > 36 ? ""
                : description.toString().trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isEndButton(CharSequence description) {
        String s = label(description);
        return s.equals("结束通话") || s.equals("结束语音通话") || s.equals("挂断")
                || s.equals("end call") || s.equals("end voice call") || s.equals("hang up");
    }

    public static boolean isMuteButton(CharSequence description) {
        String s = label(description);
        return s.equals("静音") || s.equals("取消静音") || s.equals("mute") || s.equals("unmute")
                || s.equals("mute microphone") || s.equals("unmute microphone");
    }

    public static boolean isCallControl(String id) {
        return "hatch-voice-end-call-button".equals(id) || "hatch-floating-call-controls".equals(id)
                || "hatch-voice-mute-button".equals(id) || "hatch-voice-call-connecting".equals(id);
    }
}
