package com.gvoice.air.service;

import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.gvoice.air.core.AppVoiceControls;
import com.gvoice.air.core.Prefs;
import com.gvoice.air.engine.AssistantSetupHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 仅在刚接通的 ChatGPT 通话内操作一次「附件 → 共享屏幕」。不操作系统授权页。 */
final class ChatVoiceShare {
    private static final String CHAT = AssistantSetupHelper.PKG_CHATGPT;
    private final VolumeKeyAccessibilityService service;
    private final BooleanSupplier stillInCall;
    private int callWindow = -1;
    private String status = "等待通话栏";

    ChatVoiceShare(VolumeKeyAccessibilityService service, BooleanSupplier stillInCall) {
        this.service = service;
        this.stillInCall = stillInCall;
    }

    static boolean enabled(VolumeKeyAccessibilityService service) {
        return Build.VERSION.SDK_INT >= 34 && service != null && Prefs.requestChatGptScreenShare(service)
                && Prefs.TARGET_CHATGPT_APP_VOICE.equals(Prefs.getInterceptReplaceTarget(service));
    }

    private boolean ready() {
        return enabled(service) && service == VolumeKeyAccessibilityService.connectedInstance()
                && !Thread.currentThread().isInterrupted() && AppVoiceSession.canStart(service)
                && stillInCall.getAsBoolean();
    }

    boolean request(StringBuilder trace) throws InterruptedException {
        if (!ready()) return false;
        try {
            service.setVoiceDisplayInspection(true);
            if (!waitForButton(false, 1050L)) return false;
            status = "等待附件菜单";
            return waitForButton(true, 1650L);
        } catch (RuntimeException e) {
            status = e.getClass().getSimpleName();
            return false;
        } finally {
            service.setVoiceDisplayInspection(false);
            trace.append("共享入口=").append(status).append("; ");
        }
    }

    private boolean waitForButton(boolean menu, long timeout) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (ready() && SystemClock.elapsedRealtime() < deadline) {
            AccessibilityNodeInfo root = root(menu);
            if (root != null) {
                ArrayList<AccessibilityNodeInfo> nodes = new ArrayList<>();
                nodes.add(root);
                try {
                    if (!CHAT.contentEquals(root.getPackageName())) return false;
                    int window = root.getWindowId();
                    if (window < 0 || (menu && window == callWindow)) return false;
                    AccessibilityNodeInfo label = find(nodes, window, menu);
                    if (label != null) {
                        if (!menu) callWindow = window;
                        return SystemClock.elapsedRealtime() < deadline && press(label, nodes, window, menu);
                    }
                } finally {
                    for (AccessibilityNodeInfo n : nodes) n.recycle();
                }
            }
            Thread.sleep(75L);
        }
        return false;
    }

    // 只接受主屏本次通话新打开的唯一应用弹窗，避免把系统确认页留在临时副屏。
    private AccessibilityNodeInfo root(boolean menu) {
        SparseArray<List<AccessibilityWindowInfo>> all = service.getWindowsOnAllDisplays();
        if (all == null) return null;
        try {
            List<AccessibilityWindowInfo> list = all.get(Display.DEFAULT_DISPLAY);
            if (list == null) return null;
            AccessibilityWindowInfo chosen = null;
            boolean hasCall = false;
            for (AccessibilityWindowInfo w : list) {
                if (w.getDisplayId() != Display.DEFAULT_DISPLAY) return null;
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    if (w.isFocused()) return null;
                    continue;
                }
                if (menu && w.getId() == callWindow) {
                    hasCall = true;
                    continue;
                }
                if (chosen != null) return null;
                chosen = w;
            }
            if (chosen == null || (menu && !hasCall)) return null;
            return chosen.getRoot();
        } finally {
            for (int i = 0; i < all.size(); i++) {
                for (AccessibilityWindowInfo w : all.valueAt(i)) w.recycle();
            }
        }
    }

    private static boolean matches(AccessibilityNodeInfo node, boolean menu) {
        if (!menu) return AppVoiceControls.isAttachment(node.getContentDescription());
        return AppVoiceControls.isScreenShare(node.getContentDescription())
                || AppVoiceControls.isScreenShare(node.getText());
    }

    private AccessibilityNodeInfo find(ArrayList<AccessibilityNodeInfo> nodes, int window, boolean menu) {
        AppVoiceControls controls = new AppVoiceControls(true);
        AccessibilityNodeInfo label = null;
        boolean option = false;
        int limit = menu ? 120 : 480;
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo n = nodes.get(i);
            if (n.getWindowId() != window || !CHAT.contentEquals(n.getPackageName())
                    || n.isPassword() || n.isEditable()) continue;
            if (n.isVisibleToUser()) {
                if (menu) {
                    option |= AppVoiceControls.isAttachmentOption(n.getContentDescription())
                            || AppVoiceControls.isAttachmentOption(n.getText());
                } else {
                    controls.observe(n.getContentDescription());
                }
                if (matches(n, menu)) {
                    if (label != null) return null;
                    label = n;
                }
            }
            int count = n.getChildCount();
            if (count > limit - nodes.size()) return null;
            for (int j = 0; j < count; j++) {
                AccessibilityNodeInfo child = n.getChild(j);
                if (child != null) nodes.add(child);
            }
        }
        boolean context = menu ? option : controls.action() == AppVoiceControls.Action.IN_CALL;
        status = (menu ? "菜单" : "通话栏") + " 匹配=" + (label != null) + " 标记=" + context;
        return context ? label : null;
    }

    private static boolean eligible(AccessibilityNodeInfo n, int window) {
        return n.getWindowId() == window && CHAT.contentEquals(n.getPackageName()) && n.isVisibleToUser()
                && n.isEnabled() && !n.isEditable() && !n.isPassword();
    }

    private boolean press(AccessibilityNodeInfo label, ArrayList<AccessibilityNodeInfo> nodes,
                          int window, boolean menu) {
        AccessibilityNodeInfo button = label;
        for (int i = 0; i < 6 && !button.isClickable(); i++) {
            button = button.getParent();
            if (button == null) return false;
            nodes.add(button);
            if (!eligible(button, window)) return false;
        }
        if (!button.refresh() || !eligible(button, window) || !button.isClickable()
                || !label.refresh() || !eligible(label, window) || !matches(label, menu)) return false;
        Rect area = new Rect(), hit = new Rect(), icon = new Rect();
        nodes.get(0).getBoundsInScreen(area);
        button.getBoundsInScreen(hit);
        label.getBoundsInScreen(icon);
        if (icon.isEmpty() || !hit.contains(icon.centerX(), icon.centerY())
                || !area.contains(icon.centerX(), icon.centerY())) return false;
        if (!menu && (icon.centerY() <= area.centerY() || icon.centerX() >= area.centerX()
                || hit.width() >= area.width() / 2)) return false;
        AccessibilityNodeInfo current = root(menu);
        if (current == null) return false;
        nodes.add(current);
        if (current.getWindowId() != window || !CHAT.contentEquals(current.getPackageName()) || !ready()) return false;
        boolean ok = button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        status = ok ? (menu ? "已请求" : "附件已打开") : "按钮未受理";
        return ok;
    }
}
