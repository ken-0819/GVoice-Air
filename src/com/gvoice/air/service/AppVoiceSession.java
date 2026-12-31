package com.gvoice.air.service;

import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Rect;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.gvoice.air.core.AppVoiceControls;
import com.gvoice.air.core.AppVoiceControls.Panel;
import com.gvoice.air.core.Prefs;
import com.gvoice.air.engine.AssistantSetupHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 只在本次语音请求期间检查目标窗口，不注册常驻扫描或手势。 */
public final class AppVoiceSession {
    public enum Result { IN_CALL, MANUAL, UNCONFIRMED, CANCELLED, NO_OVERLAY, SHARE_REQUESTED }

    private static final int MAX_NODES = 480;
    private final String target;
    private final VolumeKeyAccessibilityService service;
    private Panel panel = Panel.APP;
    private int previousWindow = -1;
    private String status = "等待浮层";
    private boolean entered;
    private boolean attempted;
    private long deadline;
    private int displayId;
    private BooleanSupplier displayReady;

    public AppVoiceSession(String target) {
        this.target = target;
        this.service = VolumeKeyAccessibilityService.connectedInstance();
    }

    public boolean startedHere() {
        return attempted;
    }

    public boolean requestChatShare(StringBuilder trace) {
        if (!attempted || displayId != 0 || !Prefs.TARGET_CHATGPT_APP_VOICE.equals(target)
                || !ChatVoiceShare.enabled(service)) return false;
        try {
            return new ChatVoiceShare(service, this::activeHostWindow).request(trace);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean activeHostWindow() {
        AccessibilityNodeInfo root = null;
        try {
            root = service.getRootInActiveWindow();
            return root != null && isHost(target, root.getPackageName());
        } catch (IllegalStateException | SecurityException ignored) {
            return false;
        } finally {
            if (root != null) root.recycle();
        }
    }

    public String overlayStatus() {
        return status;
    }

    Result awaitOnDisplay(int id, BooleanSupplier allowed) {
        if (id <= 0 || allowed == null || service == null
                || !Prefs.TARGET_CHATGPT_APP_VOICE.equals(target)) return Result.CANCELLED;
        displayId = id;
        displayReady = allowed;
        return awaitCall();
    }

    /** 先记录原窗口。用户手动离开、锁屏或取消系统授权时，不能再打开第二个入口。 */
    public Result openGeminiOverlay(boolean share, java.util.function.BooleanSupplier launch) {
        if (service == null || !Prefs.TARGET_GEMINI_LIVE.equals(target)) return Result.NO_OVERLAY;
        panel = share ? Panel.SHARE : Panel.LIVE;
        AccessibilityNodeInfo before = service.getRootInActiveWindow();
        if (before != null) {
            previousWindow = before.getWindowId();
            before.recycle();
        }
        service.setGeminiInspection(true);
        try {
            if (!canStart(service) || service != VolumeKeyAccessibilityService.connectedInstance()) {
                return Result.CANCELLED;
            }
            if (!launch.getAsBoolean()) return Result.NO_OVERLAY;
            return awaitCall();
        } finally {
            service.setGeminiInspection(false);
        }
    }

    public static boolean canStart(Context context) {
        try {
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            KeyguardManager lock = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            return power != null && power.isInteractive() && lock != null
                    && !lock.isKeyguardLocked() && !lock.isDeviceLocked();
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean isHost(String target, CharSequence owner) {
        if (owner == null) return false;
        if (Prefs.TARGET_CHATGPT_APP_VOICE.equals(target)) {
            return AssistantSetupHelper.PKG_CHATGPT.contentEquals(owner);
        }
        // Gemini 由独立应用启动，Live 界面通常由 Google 应用承载。
        return Prefs.TARGET_GEMINI_LIVE.equals(target) && (AssistantSetupHelper.PKG_GOOGLE.contentEquals(owner)
                || AssistantSetupHelper.PKG_GEMINI.contentEquals(owner));
    }

    public Result awaitCall() {
        if (service == null) return Result.MANUAL;
        long started = SystemClock.elapsedRealtime();
        deadline = started + (panel == Panel.LIVE ? 11000L : 4500L);
        try {
            while (SystemClock.elapsedRealtime() < deadline) {
                if (!ready()) return Result.CANCELLED;
                Result result = inspect();
                if (result != null) return result;
                if (panel != Panel.APP && !entered && SystemClock.elapsedRealtime() - started >= 2200L) {
                    return Result.NO_OVERLAY;
                }
                Thread.sleep(displayId > 0 ? 65L : 160L);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.CANCELLED;
        } catch (IllegalStateException | SecurityException ignored) {
            // 窗口或服务在扫描期间被撤销，不能再点击。
            return Result.CANCELLED;
        }
        return attempted ? Result.UNCONFIRMED : Result.MANUAL;
    }

    private boolean ready() {
        return service == VolumeKeyAccessibilityService.connectedInstance() && canStart(service)
                && !Thread.currentThread().isInterrupted() && SystemClock.elapsedRealtime() < deadline
                && (displayReady == null || displayReady.getAsBoolean());
    }

    // 副屏上只允许本次启动的单个应用窗口。不得回退到主屏，也不读取其他屏幕的控件。
    private AccessibilityNodeInfo targetRoot() {
        if (displayId == 0) return service.getRootInActiveWindow();
        SparseArray<List<AccessibilityWindowInfo>> all = service.getWindowsOnAllDisplays();
        if (all == null) return null;
        try {
            List<AccessibilityWindowInfo> windows = all.get(displayId);
            if (windows == null) return null;
            AccessibilityWindowInfo app = null;
            for (AccessibilityWindowInfo w : windows) {
                if (w.getDisplayId() != displayId) return null;
                if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    if (app != null) return null;
                    app = w;
                } else if (w.isFocused()) return null;
            }
            return app == null ? null : app.getRoot();
        } finally {
            for (int i = 0; i < all.size(); i++) {
                for (AccessibilityWindowInfo w : all.valueAt(i)) w.recycle();
            }
        }
    }

    /** null 表示界面还在加载。只检查控件描述，不读取输入框或消息正文。 */
    private Result inspect() {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return null;
        ArrayList<AccessibilityNodeInfo> nodes = new ArrayList<>();
        nodes.add(root);
        try {
            CharSequence owner = root.getPackageName();
            int window = root.getWindowId();
            boolean host = panel == Panel.APP ? isHost(target, owner)
                    : owner != null && AssistantSetupHelper.PKG_GOOGLE.contentEquals(owner);
            if (!host) {
                if (displayId > 0 || entered || (panel != Panel.APP && previousWindow >= 0 && window != previousWindow)) {
                    return Result.CANCELLED;
                }
                return null;
            }
            if (window < 0) return null;
            entered = true;
            AppVoiceControls controls = new AppVoiceControls(Prefs.TARGET_CHATGPT_APP_VOICE.equals(target), panel);
            int ids = 0;
            AccessibilityNodeInfo start = null;
            AccessibilityNodeInfo anchor = null;
            for (int i = 0; i < nodes.size(); i++) {
                AccessibilityNodeInfo node = nodes.get(i);
                if (node.getWindowId() != window || !owner.equals(node.getPackageName())
                        || node.isEditable() || node.isPassword()) continue;
                if (node.isVisibleToUser()) {
                    String id = panel == Panel.APP ? null : node.getViewIdResourceName();
                    if (id != null) ids++;
                    AppVoiceControls.Role role = controls.observe(node.getContentDescription(), id);
                    if (role == AppVoiceControls.Role.START) start = node;
                    if (role == AppVoiceControls.Role.ANCHOR) anchor = node;
                }
                int count = node.getChildCount();
                if (count > MAX_NODES - nodes.size()) return null;
                for (int j = 0; j < count; j++) {
                    AccessibilityNodeInfo child = node.getChild(j);
                    if (child != null) nodes.add(child);
                }
            }
            AppVoiceControls.Action action = controls.action();
            if (panel != Panel.APP) {
                status = controls.overlayStatus() + " 节点=" + nodes.size() + " 标识=" + ids;
            }
            if (action == AppVoiceControls.Action.IN_CALL) return Result.IN_CALL;
            if (attempted || action != AppVoiceControls.Action.START || start == null || anchor == null) return null;
            // Compose 图标的描述与点击动作可能分布在不同层。只向上寻找同窗口的按钮。
            AccessibilityNodeInfo button = start;
            for (int depth = 0; depth <= 6; depth++) {
                if (!eligible(button, owner, window)) return null;
                if (button.isClickable()) {
                    if (!start.refresh() || !eligible(start, owner, window)
                            || !controls.isStart(start.getContentDescription(),
                                    panel == Panel.APP ? null : start.getViewIdResourceName()) || !button.refresh()
                            || !eligible(button, owner, window) || !button.isClickable()
                            || !inToolbar(root, anchor, start, button)) return null;
                    AccessibilityNodeInfo current = targetRoot();
                    if (current == null) return Result.CANCELLED;
                    nodes.add(current);
                    if (!ready() || current.getWindowId() != window
                            || !owner.equals(current.getPackageName())) return Result.CANCELLED;
                    if (panel == Panel.SHARE && (!Prefs.requestGeminiScreenShare(service)
                            || !target.equals(Prefs.getInterceptReplaceTarget(service)))) return Result.CANCELLED;
                    attempted = true;
                    if (!button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        status += " 点击未受理";
                        return Result.MANUAL;
                    }
                    // 只请求 Google 自己的共享流程，系统授权页和范围选择不参与扫描。
                    if (panel == Panel.SHARE) return Result.SHARE_REQUESTED;
                    deadline = SystemClock.elapsedRealtime() + 3000L;
                    return null;
                }
                button = button.getParent();
                if (button == null) return null;
                nodes.add(button);
            }
            return null;
        } finally {
            for (AccessibilityNodeInfo node : nodes) node.recycle();
        }
    }

    // 图标和导航菜单（ChatGPT）或添加附件（Gemini）必须在同一行，不能误点消息列表。
    private boolean inToolbar(AccessibilityNodeInfo root, AccessibilityNodeInfo anchor,
                                     AccessibilityNodeInfo start, AccessibilityNodeInfo button) {
        Rect window = new Rect(), bar = new Rect(), icon = new Rect(), hit = new Rect();
        root.getBoundsInScreen(window);
        anchor.getBoundsInScreen(bar);
        start.getBoundsInScreen(icon);
        button.getBoundsInScreen(hit);
        if (panel == Panel.SHARE) {
            return !icon.isEmpty() && !bar.isEmpty() && icon.bottom <= bar.top
                    && bar.top - icon.bottom <= window.height() / 4
                    && window.contains(icon.centerX(), icon.centerY()) && hit.contains(icon.centerX(), icon.centerY())
                    && hit.width() <= window.width() && hit.height() <= window.height() / 5;
        }
        return !icon.isEmpty() && !bar.isEmpty() && icon.top < bar.bottom && bar.top < icon.bottom
                && window.contains(icon.centerX(), icon.centerY()) && hit.contains(icon.centerX(), icon.centerY())
                && hit.width() <= window.width() / 2 && hit.height() <= window.height() / 3;
    }

    private static boolean eligible(AccessibilityNodeInfo node, CharSequence owner, int window) {
        return node.getWindowId() == window && owner.equals(node.getPackageName()) && node.isVisibleToUser()
                && node.isEnabled() && !node.isEditable() && !node.isPassword();
    }
}
