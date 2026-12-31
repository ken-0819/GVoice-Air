package com.gvoice.air.service;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.gvoice.air.core.LogStore;
import com.gvoice.air.core.MuseVoiceGuard;
import com.gvoice.air.core.OemProfileRegistry;
import com.gvoice.air.core.OriginOsGuard;
import com.gvoice.air.core.OriginOsGuard.Panel;
import com.gvoice.air.core.Prefs;
import com.gvoice.air.core.Prefs.RuleType;
import com.gvoice.air.core.RootBridge;
import com.gvoice.air.core.ShizukuBridge;
import com.gvoice.air.engine.AiTargetCatalog;
import com.gvoice.air.engine.AssistantSetupHelper;
import com.gvoice.air.engine.GoogleTriggerEngine;
import com.gvoice.air.engine.RootPowerKeyWatcher;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 实体音量键「原生放行 + 达时长触发」状态机 + 官方语音助手拦截替换引擎（v1.7.0）：
 *
 * 核心设计原则：
 * 1. 点按（短按）音量上/下键全程 return false 100% 原生放行给系统！
 *    彻底解决「开启长按音量下键后点按无法降音量」问题，完整保留各品牌精细音量步进、媒体/铃声/通话自动音量流与零延迟手势；
 * 2. 严格对称（ACTION_DOWN / REPEAT / ACTION_UP 返回值完全一致），彻底杜绝音量条被拖住或卡死；
 * 3. 长按达到设定判定时长（如 480ms）后才触发目标 AI，并在触发瞬间与松手时静默恢复按住前的原始音量（不额外弹窗）；
 * 4. 连上无障碍瞬间同步拉起前台保活服务，断开时通知无障碍自动守护立即尝试拉回。
 */
public class VolumeKeyAccessibilityService extends AccessibilityService {
    private static volatile boolean running = false;
    private static volatile VolumeKeyAccessibilityService instance = null;
    private static volatile long captureUntilMs = 0L;
    private static volatile String lastCapturedPkg = "";
    private static volatile String lastCapturedClass = "";
    private static volatile Runnable captureCallback = null;
    private volatile boolean museInspecting;
    private static volatile long lastAnyVolumeKeyAtMs = 0L;
    private static volatile boolean anyVolumeKeyHeld = false;
    private static volatile long lastGlobalActionsOrShotAtMs = 0L;
    private static volatile long lastGlobalInterceptAtMs = 0L;

    private static final long COMBO_WINDOW_MS = 280L;
    private static final long INTERCEPT_COOLDOWN_MS = 1400L;
    private static final long WINDOW_SCAN_MIN_INTERVAL_MS = 110L;
    private static final long[] COPILOT_RETRY_DELAYS_MS = {160L, 320L, 600L, 1100L};
    private static final long SCREEN_OFF_SUPPRESS_MS = 1600L;
    private static final long CIRCUIT_WINDOW_MS = 10_000L;
    private static final long CIRCUIT_MUTE_MS = 25_000L;
    private static final int CIRCUIT_MAX_HITS = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gvoice-intercept");
        t.setDaemon(true);
        return t;
    });

    final VoiceCallBubble voiceBubble = new VoiceCallBubble(this, handler, bgExec);
    private boolean inspectingGemini;
    private boolean inspectingVoiceDisplay;
    private volatile String foregroundPkg = "";
    private volatile long lastInterceptAtMs = 0L;
    private volatile long lastWindowScanAtMs = 0L;
    private volatile long lastScreenOffAtMs = 0L;
    private volatile long lastScreenOnAtMs = 0L;
    private volatile long lastLockedAtMs = 0L;
    private volatile boolean wasKeyguardLocked = false;
    private volatile int lastInterceptedWinId = -1;
    private volatile String lastInterceptedWinPkg = "";
    private boolean screenReceiverRegistered = false;
    private Runnable pendingInterceptLaunchTask = null;
    private CopilotRecheck pendingCopilotRecheck;
    private final MuseVoiceGuard.LockedWindows lockedMuseWindows = new MuseVoiceGuard.LockedWindows();
    private boolean pendingTrailingWindowScan = false;
    private int pendingChangedWindowId = -1;
    private final Runnable trailingWindowScanTask = () -> {
        pendingTrailingWindowScan = false;
        if (running && !keepSystemAssistant(pendingChangedWindowId)) {
            handleInteractiveWindowsScan(false, pendingChangedWindowId);
        }
    };
    private final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            long now = SystemClock.uptimeMillis();
            if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                voiceBubble.hide();
                lastScreenOffAtMs = now;
                lastLockedAtMs = now;
                wasKeyguardLocked = true;
                cancelCopilotRecheck();
                cancelTrailingWindowScan();
                cancelPendingInterceptLaunch();
            } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                lastScreenOnAtMs = now;
            } else if (Intent.ACTION_USER_PRESENT.equals(act)) {
                wasKeyguardLocked = false;
                lastLockedAtMs = 0L;
            }
        }
    };
    private String circuitPkg = "";
    private long circuitWindowStartMs = 0L;
    private int circuitHitCount = 0;
    private String circuitMutedPkg = "";
    private long circuitMutedUntilMs = 0L;
    private final List<Runnable> pendingVolumeRestores = new ArrayList<>();

    private final class KeySlot {
        final int keyCode;
        final String longPrefKey;
        final String doublePrefKey;
        final String longLabel;
        final String doubleLabel;

        boolean held = false;
        boolean consumedThisPress = false; // 严格保证 DOWN / REPEAT / UP 返回值完全对称
        boolean longFired = false;
        long downAtMs = 0L;
        long lastShortUpAtMs = 0L;

        int prePressMusicVol = -1;
        int prePressRingVol = -1;
        int prePressNotifVol = -1;
        int preDoubleMusicVol = -1;
        int preDoubleRingVol = -1;
        int preDoubleNotifVol = -1;

        final Runnable longTask = new Runnable() {
            @Override
            public void run() {
                if (!held || comboConsumed) return;
                String target = Prefs.getSlotTarget(VolumeKeyAccessibilityService.this, longPrefKey);
                if (Prefs.TARGET_NONE.equals(target)) return;
                lastShortUpAtMs = 0L;
                longFired = true;
                scheduleVolumeRestoreSafetyNet(prePressMusicVol, prePressRingVol, prePressNotifVol);
                fireTarget(target, longLabel);
            }
        };

        KeySlot(int keyCode, String longPrefKey, String doublePrefKey,
                String longLabel, String doubleLabel) {
            this.keyCode = keyCode;
            this.longPrefKey = longPrefKey;
            this.doublePrefKey = doublePrefKey;
            this.longLabel = longLabel;
            this.doubleLabel = doubleLabel;
        }

        void cancelPendingTimers() {
            handler.removeCallbacks(longTask);
        }
    }

    private final KeySlot upSlot = new KeySlot(
            KeyEvent.KEYCODE_VOLUME_UP,
            Prefs.SLOT_LONG_UP, Prefs.SLOT_DOUBLE_UP,
            "长按音量+", "双击音量+");

    private final KeySlot downSlot = new KeySlot(
            KeyEvent.KEYCODE_VOLUME_DOWN,
            Prefs.SLOT_LONG_DOWN, Prefs.SLOT_DOUBLE_DOWN,
            "长按音量-", "双击音量-");

    private boolean comboConsumed = false;
    private int preComboMusicVol = -1;
    private int preComboRingVol = -1;
    private int preComboNotifVol = -1;

    public static boolean isRunning() {
        return running;
    }

    static VolumeKeyAccessibilityService connectedInstance() {
        return running ? instance : null;
    }

    void setGeminiInspection(boolean enabled) {
        handler.post(() -> {
            if (instance != this || !running) return;
            inspectingGemini = enabled;
            applyDynamicServiceInfo();
        });
    }

    void setVoiceDisplayInspection(boolean enabled) {
        handler.post(() -> {
            if (instance != this || !running) return;
            inspectingVoiceDisplay = enabled;
            applyDynamicServiceInfo();
        });
    }

    public static boolean isAnyVolumeKeyActiveOrRecent(long windowMs) {
        if (anyVolumeKeyHeld) return true;
        long last = lastAnyVolumeKeyAtMs;
        return last > 0L && (SystemClock.uptimeMillis() - last) <= windowMs;
    }

    public static boolean wasRecentlyIntercepted(long windowMs) {
        long last = lastGlobalInterceptAtMs;
        return last > 0L && (SystemClock.uptimeMillis() - last) <= windowMs;
    }

    public static void markExternalAssistantInterceptNow() {
        long now = SystemClock.uptimeMillis();
        lastGlobalInterceptAtMs = now;
        VolumeKeyAccessibilityService inst = instance;
        if (inst != null) {
            inst.lastInterceptAtMs = now;
        }
    }

    public static boolean wasGlobalActionsOrScreenshotRecent(long windowMs) {
        long last = lastGlobalActionsOrShotAtMs;
        return last > 0L && (SystemClock.uptimeMillis() - last) <= windowMs;
    }

    /**
     * 动态同步无障碍事件与按键过滤标志：
     * - 未启用音量键手势时卸除 FLAG_REQUEST_FILTER_KEY_EVENTS（避免返回键/手势经过无障碍事件管线）；
     * - 未启用浮层扫描或拦截时卸除 TYPE_WINDOWS_CHANGED 与 FLAG_RETRIEVE_INTERACTIVE_WINDOWS，
     *   彻底消除 HyperOS 2 / Android 15 侧滑返回卡屏或返回键失灵风险。
     */
    public static void syncServiceInfoIfRunning(Context ctx) {
        VolumeKeyAccessibilityService inst = instance;
        if (running && inst != null) {
            inst.handler.post(inst::applyDynamicServiceInfo);
        }
    }

    /** 仅在验证 Muse 语音请求期间需要获取控件的资源 ID。 */
    public static void setMuseVoiceInspection(boolean enabled) {
        VolumeKeyAccessibilityService service = instance;
        if (service == null) return;
        service.museInspecting = enabled;
        service.handler.post(service::applyDynamicServiceInfo);
    }

    public static void startCaptureWindow(long durationMs, Runnable onCaptured) {
        captureUntilMs = SystemClock.uptimeMillis() + Math.max(3000L, durationMs);
        lastCapturedPkg = "";
        lastCapturedClass = "";
        captureCallback = onCaptured;
        VolumeKeyAccessibilityService inst = instance;
        if (inst != null) {
            inst.handler.post(inst::applyDynamicServiceInfo);
            inst.handler.postDelayed(inst::applyDynamicServiceInfo, Math.max(3000L, durationMs) + 300L);
        }
        LogStore.info("已开启官方助手窗口捕捉模式（15秒内请长按电源键唤起官方助手）");
    }

    public static boolean isCapturing() {
        return SystemClock.uptimeMillis() < captureUntilMs;
    }

    public static String getLastCapturedPkg() {
        return lastCapturedPkg;
    }

    public static String getLastCapturedClass() {
        return lastCapturedClass;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = true;
        instance = this;
        try {
            LogStore.init(this);
            KeepAliveService.resetCircuitBreaker();
            if (Prefs.isKeepAliveServiceEnabled(this)) {
                KeepAliveService.startSafe(this);
            }
            KeepAliveService.notifyStateChanged();
            RootPowerKeyWatcher.syncState(this);
            registerScreenStateReceiverSafe();
            applyDynamicServiceInfo();
            OemProfileRegistry.OemProfile oem = OemProfileRegistry.detect(this);
            LogStore.ok("无障碍服务已连接 · 自动识别 " + oem.romName + "（官方助手: " + oem.officialAssistantName + "）");
        } catch (Throwable ignored) {}
    }

    private void registerScreenStateReceiverSafe() {
        if (screenReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenStateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenStateReceiver, f);
            }
            screenReceiverRegistered = true;
            try {
                KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                wasKeyguardLocked = (km != null && km.isKeyguardLocked());
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private void unregisterScreenStateReceiverSafe() {
        if (!screenReceiverRegistered) return;
        screenReceiverRegistered = false;
        try {
            unregisterReceiver(screenStateReceiver);
        } catch (Throwable ignored) {}
    }

    private void cancelPendingInterceptLaunch() {
        Runnable r = pendingInterceptLaunchTask;
        pendingInterceptLaunchTask = null;
        if (r != null) {
            handler.removeCallbacks(r);
        }
    }

    private void scheduleInterceptLaunch(final Runnable task, long delayMs) {
        cancelPendingInterceptLaunch();
        Runnable wrapped = () -> {
            pendingInterceptLaunchTask = null;
            if (!running || keepSystemAssistant(-1) || isScreenOffOrJustLocked()) {
                return;
            }
            task.run();
        };
        pendingInterceptLaunchTask = wrapped;
        handler.postDelayed(wrapped, Math.max(0L, delayMs));
    }

    /** 锁屏能响应助理按键不代表 Muse 能在锁屏上通话。状态不明时保留系统助手。 */
    public static boolean canStartMuseVoice(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            return pm != null && pm.isInteractive() && km != null
                    && !km.isKeyguardLocked() && !km.isDeviceLocked();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean keepSystemAssistant(int windowId) {
        if (!Prefs.TARGET_MUSE_VOICE.equals(Prefs.getInterceptReplaceTarget(this))) return false;
        boolean locked = !canStartMuseVoice(this);
        if (locked) {
            cancelCopilotRecheck();
            cancelTrailingWindowScan();
            cancelPendingInterceptLaunch();
        }
        return lockedMuseWindows.skip(windowId, locked);
    }

    /**
     * 熄屏/锁屏瞬间防误唤保护：
     * 短按电源键熄屏时，国产助手残留窗口或锁屏过渡事件会触发 TYPE_WINDOWS_CHANGED，
     * 必须在非亮屏交互态、刚收到 ACTION_SCREEN_OFF 或刚从解锁切入锁屏的过渡窗口内彻底禁止拦截唤起。
     */
    private boolean isScreenOffOrJustLocked() {
        long now = SystemClock.uptimeMillis();
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                if (lastScreenOffAtMs < lastScreenOnAtMs || lastScreenOffAtMs == 0L) {
                    lastScreenOffAtMs = now;
                }
                return true;
            }
        } catch (Throwable ignored) {}

        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null) {
                boolean locked = km.isKeyguardLocked();
                if (locked && !wasKeyguardLocked) {
                    lastLockedAtMs = now;
                } else if (!locked) {
                    lastLockedAtMs = 0L;
                }
                wasKeyguardLocked = locked;
            }
        } catch (Throwable ignored) {}

        long offAt = lastScreenOffAtMs;
        if (offAt > 0L && offAt >= lastScreenOnAtMs && (now - offAt) < SCREEN_OFF_SUPPRESS_MS) {
            return true;
        }
        long lockAt = lastLockedAtMs;
        if (lockAt > 0L && (now - lockAt) < SCREEN_OFF_SUPPRESS_MS) {
            return true;
        }
        return false;
    }

    private boolean hasAnyBoundVolumeSlot() {
        return !Prefs.TARGET_NONE.equals(Prefs.getSlotTarget(this, Prefs.SLOT_COMBO_BOTH))
                || !Prefs.TARGET_NONE.equals(Prefs.getSlotTarget(this, Prefs.SLOT_LONG_UP))
                || !Prefs.TARGET_NONE.equals(Prefs.getSlotTarget(this, Prefs.SLOT_LONG_DOWN))
                || !Prefs.TARGET_NONE.equals(Prefs.getSlotTarget(this, Prefs.SLOT_DOUBLE_UP))
                || !Prefs.TARGET_NONE.equals(Prefs.getSlotTarget(this, Prefs.SLOT_DOUBLE_DOWN));
    }

    private void applyDynamicServiceInfo() {
        if (!running) return;
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) return;

            boolean needKeyFilter = Prefs.isVolumeTriggerEnabled(this) && hasAnyBoundVolumeSlot();
            boolean voiceOn = Prefs.isInterceptOfficialEnabled(this);
            boolean circleOn = Prefs.isInterceptCircleToGoogleEnabled(this)
                    && Prefs.isGoogleTarget(Prefs.getInterceptReplaceTarget(this));
            boolean needOverlayScan = isCapturing()
                    || (Prefs.isInterceptOverlayScanEnabled(this) && (voiceOn || circleOn));

            int desiredEvents = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            if (needOverlayScan) {
                desiredEvents |= AccessibilityEvent.TYPE_WINDOWS_CHANGED;
            }
            int desiredFlags = AccessibilityServiceInfo.DEFAULT;
            if (museInspecting) desiredFlags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            if (needKeyFilter) {
                desiredFlags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            }
            if (needOverlayScan || inspectingVoiceDisplay) {
                desiredFlags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            }
            if (inspectingGemini) {
                desiredFlags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            }

            if (info.eventTypes != desiredEvents || info.flags != desiredFlags || info.notificationTimeout != 25L) {
                info.eventTypes = desiredEvents;
                info.flags = desiredFlags;
                info.notificationTimeout = 25L;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        running = false;
        inspectingGemini = false;
        inspectingVoiceDisplay = false;
        voiceBubble.hide();
        if (instance == this) instance = null;
        museInspecting = false;
        cancelTrailingWindowScan();
        cancelPendingInterceptLaunch();
        unregisterScreenStateReceiverSafe();
        cancelAllPending();
        try {
            boolean stillListed = AssistantSetupHelper.isListedInSecureSettings(this);
            LogStore.warn(stillListed
                    ? "无障碍服务已解绑（系统列表仍勾选，多为后台清理或覆盖安装待重连）"
                    : "无障碍服务已断开（已被系统移出列表，无障碍守护将尝试自动拉回）");
            KeepAliveService.notifyA11yDisconnected(this);
        } catch (Throwable ignored) {}
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        running = false;
        voiceBubble.hide();
        if (instance == this) instance = null;
        museInspecting = false;
        cancelTrailingWindowScan();
        cancelPendingInterceptLaunch();
        unregisterScreenStateReceiverSafe();
        cancelAllPending();
        handler.removeCallbacksAndMessages(null);
        try {
            bgExec.shutdownNow();
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            handleAccessibilityEventInternal(event);
        } catch (Throwable ignored) {}
    }

    private long recorderGraceUntilMs;

    private void protectRecorderStart() {
        recorderGraceUntilMs = SystemClock.uptimeMillis() + 1500L;
        cancelCopilotRecheck();
        cancelPendingInterceptLaunch();
        cancelTrailingWindowScan();
    }

    private boolean skipAssistantIntercept(String pkg, String window) {
        return SystemClock.uptimeMillis() < recorderGraceUntilMs || RecorderGuard.matches(pkg, window)
                || "com.android.systemui".equals(pkg);
    }

    private void handleAccessibilityEventInternal(AccessibilityEvent event) {
        if (event == null) return;
        int evType = event.getEventType();
        if (RecorderGuard.matches(event.getPackageName(), event.getClassName())) {
            if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || evType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                protectRecorderStart();
            }
            return;
        }

        // 浮层语音窗口变化（语音唤醒“小V/小爱/小布/YOYO/小艺”时常以悬浮语音窗弹出，不触发全屏 WindowStateChanged）
        if (evType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            boolean pureRemoval = false;
            int changedId = event.getWindowId();
            int lockWindowId = changedId;
            if (Build.VERSION.SDK_INT >= 28) {
                int ch = event.getWindowChanges();
                if ((ch & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0) {
                    lockedMuseWindows.removed(changedId);
                    lockWindowId = -1;
                    if (pendingCopilotRecheck != null && changedId == pendingCopilotRecheck.id) {
                        cancelCopilotRecheck();
                    }
                }
                pureRemoval = (ch != 0) && ((ch & ~AccessibilityEvent.WINDOWS_CHANGE_REMOVED) == 0);
                if (pureRemoval && changedId >= 0 && changedId == lastInterceptedWinId
                        && OemProfileRegistry.detectCached(this).checkOriginOsPanel) {
                    lastInterceptedWinId = -1;
                    lastInterceptedWinPkg = "";
                }
                // 失焦或层级变化也会带窗口 ID，不能当作新弹出的非焦点语音条。
                if ((ch & (AccessibilityEvent.WINDOWS_CHANGE_ADDED | AccessibilityEvent.WINDOWS_CHANGE_BOUNDS)) == 0) {
                    changedId = -1;
                }
            }
            // 仅焦点变化也能标记锁屏面板，但不能用作新唤醒的依据。
            if (keepSystemAssistant(lockWindowId)) return;
            handleInteractiveWindowsScan(pureRemoval, changedId);
            return;
        }

        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null || pkgCs.length() == 0) return;
        final String pkg = pkgCs.toString();
        final String cls = event.getClassName() != null ? event.getClassName().toString() : "";
        final String clsLow = cls.toLowerCase(Locale.ROOT);
        foregroundPkg = pkg;

        // 系统截屏或关机菜单出现时，立即取消挂起的按键定时（使用内存缓存 OemProfile，零 Binder IPC）
        OemProfileRegistry.OemProfile oem = OemProfileRegistry.detectCached(this);
        if (clsLow.contains("globalactions") || (pkg.contains("screenshot") && !isLikelyDomesticCircleWindow(oem.romFamily, pkg, clsLow, null))) {
            lastGlobalActionsOrShotAtMs = SystemClock.uptimeMillis();
            cancelAllPending();
            upSlot.lastShortUpAtMs = 0L;
            downSlot.lastShortUpAtMs = 0L;
            return;
        }
        if (clsLow.contains("screenshot") && !isLikelyDomesticCircleWindow(oem.romFamily, pkg, clsLow, null)) {
            lastGlobalActionsOrShotAtMs = SystemClock.uptimeMillis();
            cancelAllPending();
            upSlot.lastShortUpAtMs = 0L;
            downSlot.lastShortUpAtMs = 0L;
            return;
        }

        if (oem.checkOriginOsPanel) {
            if (OriginOsGuard.isSystemComponent(pkg)) return;
            if (oem.officialAssistantPkgs.contains(pkg)) {
                handleOriginOsPanel(pkg, cls, event.getWindowId(), null, true, null);
                return;
            }
        }

        // 捕捉模式：记录官方助手或国产圈选弹窗包名
        if (isCapturing()) {
            if (Prefs.canAddPackage(this, pkg)) {
                recordCapturedPackage(pkg, cls);
            }
            return;
        }

        // 1. 优先判断：当默认 AI 为 Google 时，国产手机圈选/识屏自动换为谷歌圈选 (CTS)
        //    严格前置过滤包名：普通应用零 getRootInActiveWindow() IPC，彻底杜绝 HyperOS 2 / Android 15 主线程阻塞与返回键失效！
        if (Prefs.isInterceptCircleToGoogleEnabled(this)
                && Prefs.isGoogleTarget(Prefs.getInterceptReplaceTarget(this))
                && isCandidateCirclePackage(oem, pkg)) {
            AccessibilityNodeInfo activeRoot = null;
            boolean needNodeInspect = isSharedOemAiCirclePkg(pkg) && !isLikelyDomesticCircleWindow(oem.romFamily, pkg, clsLow, null);
            try {
                if (needNodeInspect) {
                    activeRoot = getRootInActiveWindow();
                    if (oem.checkOriginOsPanel && activeRoot != null && !OriginOsGuard.matchesRoot(
                            pkg, event.getWindowId(), activeRoot.getPackageName(), activeRoot.getWindowId())) {
                        recycleQuietly(activeRoot);
                        activeRoot = null;
                    }
                }
                if (oem.allCircleInterceptPackages(this).contains(pkg)
                        || isLikelyDomesticCircleWindow(oem.romFamily, pkg, clsLow, activeRoot)) {
                    // 已识别的圈选窗口即使被用户停用，也不能回落到同包的语音规则。
                    interceptMatchedCircle(pkg, clsLow, "窗口触发");
                    return;
                }
            } finally {
                recycleQuietly(activeRoot);
            }
        }

        // 2. 语音唤醒 / 官方助手拦截替换
        tryInterceptDomesticAssistant(pkg, clsLow, "窗口触发");
    }

    private boolean isCandidateCirclePackage(OemProfileRegistry.OemProfile oem, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (getPackageName().equals(pkg) || isSystemSettingsPackage(pkg)) return false;
        if (AssistantSetupHelper.PKG_GOOGLE.equals(pkg) || AssistantSetupHelper.PKG_GEMINI.equals(pkg)) return false;
        if (oem.allCircleInterceptPackages(this).contains(pkg)) return true;
        String low = pkg.toLowerCase(Locale.ROOT);
        return isDedicatedCirclePkg(low) || isSharedOemAiCirclePkg(low);
    }

    private static boolean isDedicatedCirclePkg(String pkgLow) {
        return pkgLow.equals("com.vivo.contentcatcher")
                || pkgLow.equals("com.vivo.ai.vision")
                || pkgLow.equals("com.vivo.ai.circle")
                || pkgLow.equals("com.miui.contentextension")
                || pkgLow.equals("com.xiaomi.aiasst.vision")
                || pkgLow.equals("com.coloros.directui")
                || pkgLow.equals("com.oplus.directui")
                || pkgLow.equals("com.heytap.directui")
                || pkgLow.equals("com.huawei.hitouch")
                || pkgLow.equals("com.hihonor.hitouch")
                || pkgLow.equals("com.hihonor.magictext")
                || pkgLow.equals("com.meizu.aicy.vision")
                || pkgLow.equals("com.meizu.contentextension");
    }

    private static boolean isSharedOemAiCirclePkg(String pkg) {
        if (pkg == null) return false;
        String pkgLow = pkg.toLowerCase(Locale.ROOT);
        return pkgLow.startsWith("com.vivo.ai.")
                || pkgLow.equals("com.vivo.agent")
                || pkgLow.equals("com.vivo.assistant")
                || pkgLow.equals("com.vivo.smartshot")
                || pkgLow.equals("com.miui.voiceassist")
                || pkgLow.startsWith("com.xiaomi.aiasst.")
                || pkgLow.equals("com.heytap.speechassist")
                || pkgLow.equals("com.oplus.speechassist")
                || pkgLow.equals("com.coloros.speechassist")
                || pkgLow.startsWith("com.hihonor.")
                || pkgLow.startsWith("com.huawei.");
    }

    private void cancelTrailingWindowScan() {
        pendingTrailingWindowScan = false;
        pendingChangedWindowId = -1;
        handler.removeCallbacks(trailingWindowScanTask);
    }

    private void handleInteractiveWindowsScan(boolean pureRemoval, int changedWindowId) {
        boolean capturing = isCapturing();
        if (!capturing && isScreenOffOrJustLocked()) {
            cancelTrailingWindowScan();
            return;
        }

        long now = SystemClock.uptimeMillis();
        long elapsed = now - lastWindowScanAtMs;
        if (elapsed < WINDOW_SCAN_MIN_INTERVAL_MS) {
            // Leading + Trailing 防漏扫：冷却期内新到达的浮层事件不直接丢弃，挂一次合并尾随补扫，
            // 彻底消除「边缘流光先触发 -> 50ms 后语音底栏滑出被节流丢弃 -> 干等 500ms 动画播完才拦截」问题。
            if (changedWindowId >= 0) pendingChangedWindowId = changedWindowId;
            if (!pureRemoval && !pendingTrailingWindowScan) {
                pendingTrailingWindowScan = true;
                long delay = Math.max(16L, WINDOW_SCAN_MIN_INTERVAL_MS - elapsed);
                handler.postDelayed(trailingWindowScanTask, delay);
            }
            return;
        }
        cancelTrailingWindowScan();
        lastWindowScanAtMs = now;

        boolean voiceInterceptOn = Prefs.isInterceptOfficialEnabled(this) && Prefs.isInterceptOverlayScanEnabled(this);
        boolean circleInterceptOn = Prefs.isInterceptCircleToGoogleEnabled(this)
                && Prefs.isGoogleTarget(Prefs.getInterceptReplaceTarget(this))
                && Prefs.isInterceptOverlayScanEnabled(this);
        if (!capturing && !voiceInterceptOn && !circleInterceptOn) return;
        boolean inCooldown = !capturing && (now - lastInterceptAtMs < INTERCEPT_COOLDOWN_MS);
        if (inCooldown && lastInterceptedWinId < 0) return;

        List<AccessibilityWindowInfo> windows;
        try {
            windows = getWindows();
        } catch (Throwable ignored) {
            return;
        }
        if (windows == null || windows.isEmpty()) {
            lastInterceptedWinId = -1;
            lastInterceptedWinPkg = "";
            return;
        }

        // A global BACK affects the active dialog even if a different overlay matches first.
        for (AccessibilityWindowInfo w : windows) {
            if (w != null && (w.isActive() || w.isFocused()) && RecorderGuard.matches(null, w.getTitle())) {
                protectRecorderStart();
                return;
            }
        }
        int trackedWinId = lastInterceptedWinId;
        boolean trackedWinStillPresent = false;
        if (trackedWinId >= 0) {
            for (AccessibilityWindowInfo w : windows) {
                if (w != null && w.getId() == trackedWinId) {
                    trackedWinStillPresent = true;
                    break;
                }
            }
            if (!trackedWinStillPresent) {
                lastInterceptedWinId = -1;
                lastInterceptedWinPkg = "";
                trackedWinId = -1;
            }
        }
        if (pureRemoval || inCooldown) return;

        OemProfileRegistry.OemProfile oem = OemProfileRegistry.detectCached(this);
        Set<String> voiceTargets = oem.allInterceptPackages(this);
        Set<String> circleTargets = oem.allCircleInterceptPackages(this);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = Math.max(1, dm.widthPixels);
        int screenH = Math.max(1, dm.heightPixels);
        Rect winBounds = new Rect();

        for (AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            // 前置跳过输入法、无障碍叠层、分屏条，绝不触发无意义的 win.getRoot() IPC
            int wType = win.getType();
            if (wType == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                    || wType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                    || wType == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) {
                continue;
            }
            // 同一个已拦截窗口实例尚未退出 WindowManager 时绝不重复拦截（彻底杜绝未 force-stop 时熄屏/切窗幽灵重唤）
            int winId = win.getId();
            if (!capturing && trackedWinId >= 0 && winId == trackedWinId) {
                continue;
            }
            // 前置过滤 0x0 隐藏窗、极小像素条与左右侧细长手势返回边缘窗（保留底部刚滑出的语音条，实现首帧抢拦）
            winBounds.setEmpty();
            try {
                win.getBoundsInScreen(winBounds);
                if (winBounds.width() <= 0 || winBounds.height() < 16) {
                    continue;
                }
                if (winBounds.width() < 48 && winBounds.height() < 48) {
                    continue;
                }
                if (winBounds.width() < 48 && winBounds.height() > screenH * 0.2f) {
                    continue;
                }
            } catch (Throwable ignored) {}

            String winTitle = win.getTitle() != null ? win.getTitle().toString().toLowerCase(Locale.ROOT) : "";
            if (!capturing && isSystemGestureOrBarTitle(winTitle)) {
                continue;
            }

            AccessibilityNodeInfo root = null;
            try {
                root = win.getRoot();
                CharSequence pCs = root == null ? null : root.getPackageName();
                if (pCs == null || pCs.length() == 0) {
                    // 首帧可能只有窗口 ID。仅对刚出现的前台系统面板等待归属，不能据此拦截。
                    if (oem.checkOriginOsPanel && (capturing || voiceInterceptOn)
                            && winId == changedWindowId && isUntitledSystemPanel(win)
                            && winBounds.intersect(0, 0, screenW, screenH)
                            && isPanelSized(winBounds, screenW, screenH)) {
                        copilotRecheckFor(winId).schedule();
                    }
                    continue;
                }
                String winPkg = pCs.toString();
                if (RecorderGuard.matches(winPkg, winTitle)) {
                    if (win.isActive() || win.isFocused()) { protectRecorderStart(); return; }
                    continue;
                }
                if (getPackageName().equals(winPkg) || isSystemSettingsPackage(winPkg)) continue;
                if (oem.checkOriginOsPanel && OriginOsGuard.isSystemComponent(winPkg)) continue;

                if (oem.checkOriginOsPanel && oem.officialAssistantPkgs.contains(winPkg)) {
                    // 不要把切换其他应用时扫到的后台小 V 残窗当成新唤醒。非焦点底栏可凭自身窗口事件命中。
                    boolean foreground = win.isActive() || win.isFocused();
                    if (!foreground && (winId < 0 || winId != changedWindowId || !root.isVisibleToUser())) continue;
                    if (!winBounds.intersect(0, 0, screenW, screenH) || winBounds.height() < 16) continue;
                    boolean circleSized = isPanelSized(winBounds, screenW, screenH);
                    CopilotRecheck copilot = (capturing || voiceInterceptOn)
                            && OriginOsGuard.COPILOT.equals(winPkg) && circleSized
                            && isUntitledSystemPanel(win) ? copilotRecheckFor(winId) : null;
                    if (handleOriginOsPanel(winPkg, winTitle, winId, root, circleSized, copilot)) return;
                    continue;
                }

                if (capturing) {
                    if (Prefs.canAddPackage(this, winPkg)
                            && (voiceTargets.contains(winPkg)
                            || circleTargets.contains(winPkg)
                            || wType == AccessibilityWindowInfo.TYPE_SYSTEM
                            || win.isActive()
                            || isLikelyOfficialAssistantWindow(oem, winPkg, winTitle)
                            || isLikelyDomesticCircleWindow(oem.romFamily, winPkg, winTitle, root))) {
                        recordCapturedPackage(winPkg, winTitle.isEmpty() ? "overlay" : winTitle);
                        return;
                    }
                    continue;
                }

                // 优先检测国产圈选浮层 -> 自动切谷歌圈选（要求浮层具备真实可见面积，防止 HyperOS 隐藏传送门窗误触）
                if (circleInterceptOn
                        && winBounds.width() >= screenW * 0.25f
                        && winBounds.height() >= screenH * 0.12f
                        && (circleTargets.contains(winPkg)
                        || isLikelyDomesticCircleWindow(oem.romFamily, winPkg, winTitle, root))) {
                    if (interceptMatchedCircle(winPkg, winTitle, "圈选浮层")) {
                        lastInterceptedWinId = winId;
                        lastInterceptedWinPkg = winPkg;
                        return;
                    }
                    continue;
                }

                if (voiceInterceptOn
                        && (voiceTargets.contains(winPkg)
                        || isLikelyOfficialAssistantWindow(oem, winPkg, winTitle))) {
                    if (tryInterceptDomesticAssistant(winPkg, winTitle, "语音浮层")) {
                        lastInterceptedWinId = winId;
                        lastInterceptedWinPkg = winPkg;
                        return;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                recycleQuietly(root);
            }
        }
    }

    private static boolean isPanelSized(Rect bounds, int width, int height) {
        return bounds.width() >= width * 0.25f && bounds.height() >= height * 0.12f;
    }

    private static boolean isUntitledSystemPanel(AccessibilityWindowInfo win) {
        CharSequence title = win.getTitle();
        return win.getId() >= 0 && win.getType() == AccessibilityWindowInfo.TYPE_SYSTEM
                && win.isActive() && win.isFocused() && (title == null || title.length() == 0);
    }

    // OriginOS 7 的 CopilotPanelWindow 在无障碍侧没有标题，输入框可能在前 32 个节点之外。
    // 只在已核验归属的窗口内按完整 ID 查询。
    private static boolean hasListeningControl(AccessibilityNodeInfo root, String viewId) {
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
        if (nodes == null) return false;
        try {
            for (AccessibilityNodeInfo n : nodes) {
                if (n != null && n.isVisibleToUser()
                        && OriginOsGuard.matchesRoot(OriginOsGuard.COPILOT, root.getWindowId(),
                                n.getPackageName(), n.getWindowId())
                        && OriginOsGuard.isListeningControl(viewId, n.getText(), n.getContentDescription())) {
                    return true;
                }
            }
            return false;
        } finally {
            for (AccessibilityNodeInfo n : nodes) recycleQuietly(n);
        }
    }

    private CopilotRecheck copilotRecheckFor(int id) {
        CopilotRecheck check = pendingCopilotRecheck;
        return check != null && check.id == id && check.sameCapture() ? check : new CopilotRecheck(id);
    }

    private void cancelCopilotRecheck() {
        if (pendingCopilotRecheck != null) {
            handler.removeCallbacks(pendingCopilotRecheck);
            pendingCopilotRecheck = null;
        }
    }

    // 窗口先出现、聆听控件后渲染时不一定再发窗口事件。只复查同一个前台窗口。
    private final class CopilotRecheck implements Runnable {
        final int id;
        final boolean capturing = isCapturing();
        final long captureEnd = captureUntilMs;
        int attempt;

        CopilotRecheck(int id) { this.id = id; }

        boolean sameCapture() {
            return capturing == isCapturing() && captureEnd == captureUntilMs;
        }

        void schedule() {
            if (this == pendingCopilotRecheck || attempt >= COPILOT_RETRY_DELAYS_MS.length) return;
            cancelCopilotRecheck();
            pendingCopilotRecheck = this;
            handler.postDelayed(this, COPILOT_RETRY_DELAYS_MS[attempt++]);
        }

        @Override public void run() {
            if (pendingCopilotRecheck != this) return;
            pendingCopilotRecheck = null;
            if (!running || !sameCapture() || keepSystemAssistant(id) || isScreenOffOrJustLocked()) return;
            try {
                for (AccessibilityWindowInfo win : getWindows()) {
                    if (win == null || win.getId() != id || !isUntitledSystemPanel(win)) continue;
                    DisplayMetrics dm = getResources().getDisplayMetrics();
                    Rect bounds = new Rect();
                    win.getBoundsInScreen(bounds);
                    if (!bounds.intersect(0, 0, dm.widthPixels, dm.heightPixels)
                            || !isPanelSized(bounds, dm.widthPixels, dm.heightPixels)) return;
                    AccessibilityNodeInfo root = win.getRoot();
                    try {
                        if (root == null || root.getPackageName() == null || root.getPackageName().length() == 0) {
                            schedule();
                            return;
                        }
                        handleOriginOsPanel(OriginOsGuard.COPILOT, "", id, root, true, this);
                    } finally {
                        recycleQuietly(root);
                    }
                    return;
                }
            } catch (RuntimeException ignored) {
                // 窗口可能已在查询期间退出。
            }
        }
    }

    /**
     * 小 V 的设置、桌面卡片和语音/圈搜面板共用包名。捕捉、窗口事件、浮层扫描均先核对面板，
     * 避免旧自定义名单绕过判断。未识别时不退窗、不抢麦、不计入熔断。
     */
    private boolean handleOriginOsPanel(String pkg, String window, int id,
                                        AccessibilityNodeInfo overlayRoot, boolean circleSized, CopilotRecheck copilot) {
        boolean overlay = overlayRoot != null;
        boolean capturing = isCapturing();
        if (!capturing) {
            if (skipAssistantIntercept(pkg, window) || keepSystemAssistant(id) || isScreenOffOrJustLocked()) return false;
            if (id >= 0 && id == lastInterceptedWinId && pkg.equals(lastInterceptedWinPkg)) return false;
            if (SystemClock.uptimeMillis() - lastInterceptAtMs < INTERCEPT_COOLDOWN_MS) return false;
            if (overlay && !Prefs.isInterceptOverlayScanEnabled(this)) return false;
        }
        boolean voiceOn = capturing || Prefs.isInterceptOfficialEnabled(this);
        boolean circleOn = circleSized && (capturing || (Prefs.isInterceptCircleToGoogleEnabled(this)
                && Prefs.isGoogleTarget(Prefs.getInterceptReplaceTarget(this))));
        if (!voiceOn && !circleOn) return false;

        String name = window.toLowerCase(Locale.ROOT);
        Panel panel = OriginOsGuard.classifyWindow(name, isLikelyDomesticCircleWindow("OriginOS", pkg, name, null));
        if (panel == Panel.IGNORE) return false;
        AccessibilityNodeInfo root = overlay ? overlayRoot : getRootInActiveWindow();
        try {
            // 迟到的窗口事件可能对应已经退出的面板，即使类名吻合也必须验证窗口归属。
            if (root == null || !OriginOsGuard.matchesRoot(pkg, id, root.getPackageName(), root.getWindowId())) {
                return false;
            }
            if (copilot != null && !root.isVisibleToUser()) {
                if (voiceOn) copilot.schedule();
                return false;
            }
            if (panel == Panel.CHECK_CONTENT) {
                // 控件 ID 不可用时，额外节点只核对输入框的聆听提示，不匹配普通对话文本。
                int visited = 0;
                for (AccessibilityNodeInfo n : collectVisibleNodes(root, copilot == null ? 32 : 64)) {
                    boolean extra = ++visited > 32;
                    if (extra && !n.isEditable()) continue;
                    if (copilot != null && !OriginOsGuard.matchesRoot(pkg, id, n.getPackageName(), n.getWindowId())) {
                        continue;
                    }
                    if (!extra && OriginOsGuard.isCirclePrompt(buildNodeMetaLower(n))) {
                        panel = Panel.CIRCLE;
                        break;
                    }
                    if (OriginOsGuard.isListeningPrompt(n.getText())
                            || OriginOsGuard.isListeningPrompt(n.getContentDescription())) panel = Panel.VOICE;
                }
            }
            if (panel == Panel.CHECK_CONTENT && copilot != null && voiceOn
                    && (capturing || !RuleType.VOICE.isDisabled(this, pkg))) {
                if (hasListeningControl(root, OriginOsGuard.VOICE_WAVE)
                        || hasListeningControl(root, OriginOsGuard.VOICE_INPUT)) {
                    panel = Panel.VOICE;
                } else copilot.schedule();
            }
            if (panel != Panel.CHECK_CONTENT && pendingCopilotRecheck != null
                    && pendingCopilotRecheck.id == id) cancelCopilotRecheck();
            if (!(panel == Panel.CIRCLE && circleOn) && !(panel == Panel.VOICE && voiceOn)) return false;
            if (capturing) {
                recordCapturedPackage(pkg, window);
                return true;
            }
            boolean intercepted = panel == Panel.CIRCLE
                    ? interceptMatchedCircle(pkg, name, overlay ? "圈选浮层" : "窗口触发")
                    : tryInterceptDomesticAssistant(pkg, name, overlay ? "语音浮层" : "窗口触发");
            if (intercepted && id >= 0 && Prefs.isInterceptOverlayScanEnabled(this)) {
                lastInterceptedWinId = id;
                lastInterceptedWinPkg = pkg;
            }
            return intercepted;
        } finally {
            if (!overlay) recycleQuietly(root);
        }
    }

    private static boolean isSystemGestureOrBarTitle(String titleLow) {
        if (titleLow == null || titleLow.isEmpty()) return false;
        return titleLow.contains("statusbar") || titleLow.contains("navigationbar")
                || titleLow.contains("edgeback") || titleLow.contains("edge_back")
                || titleLow.contains("gesture") || titleLow.contains("inputmethod");
    }

    private static void recycleQuietly(AccessibilityNodeInfo node) {
        if (node == null) return;
        try {
            node.recycle();
        } catch (Throwable ignored) {}
    }

    private boolean isInterceptCircuitMuted(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return pkg.equals(circuitMutedPkg) && SystemClock.uptimeMillis() < circuitMutedUntilMs;
    }

    private boolean recordAndCheckCircuitBreaker(String pkg) {
        long now = SystemClock.uptimeMillis();
        if (pkg == null) return false;
        if (!pkg.equals(circuitPkg) || (now - circuitWindowStartMs) > CIRCUIT_WINDOW_MS) {
            circuitPkg = pkg;
            circuitWindowStartMs = now;
            circuitHitCount = 1;
            return false;
        }
        circuitHitCount++;
        if (circuitHitCount > CIRCUIT_MAX_HITS) {
            circuitMutedPkg = pkg;
            circuitMutedUntilMs = now + CIRCUIT_MUTE_MS;
            LogStore.warn("拦截熔断保护：[" + pkg + "] 在 10 秒内连续触发多次，已静默暂停该包拦截 25 秒以防卡屏");
            return true;
        }
        return false;
    }

    private boolean interceptMatchedCircle(String pkg, String clsLow, String triggerSource) {
        if (skipAssistantIntercept(pkg, clsLow) || clsLow.contains("recordservice")) return false;
        if (RuleType.CIRCLE.isDisabled(this, pkg)) return false;
        if (!Prefs.isInterceptCircleToGoogleEnabled(this)) return false;
        if (!Prefs.isGoogleTarget(Prefs.getInterceptReplaceTarget(this))) return false;
        if (isScreenOffOrJustLocked()) return false;
        if (getPackageName().equals(pkg) || isSystemSettingsPackage(pkg)) return false;
        if (AssistantSetupHelper.PKG_GOOGLE.equals(pkg) || AssistantSetupHelper.PKG_GEMINI.equals(pkg)) return false;

        long now = SystemClock.uptimeMillis();
        if (now - lastInterceptAtMs < INTERCEPT_COOLDOWN_MS) return false;
        if (isInterceptCircuitMuted(pkg)) return false;

        OemProfileRegistry.OemProfile oem = OemProfileRegistry.detectCached(this);
        if (recordAndCheckCircuitBreaker(pkg)) return false;

        lastInterceptAtMs = now;
        lastGlobalInterceptAtMs = now;
        cancelTrailingWindowScan();
        LogStore.ok("拦截国产圈选 [" + pkg + "] (" + triggerSource + ") -> 切换谷歌圈选");

        // 1. 先退出国产圈选遮罩层，避免谷歌圈选截到国产遮罩
        try {
            performGlobalAction(GLOBAL_ACTION_BACK);
        } catch (Throwable ignored) {}

        // 2. 安全范围内可 force-stop 独立识屏进程以瞬间消除残影（严禁强杀 smartshot/aiengine）
        boolean forceStopped = false;
        if (Prefs.isInterceptForceStopWithShizuku(this) && isSafeToForceStopCirclePkg(pkg)) {
            if (Prefs.isRootModeEnabled(this) && RootBridge.isGrantedCached()) {
                forceStopped = true;
                try { bgExec.execute(() -> RootBridge.execRoot("am force-stop " + pkg, 1500)); } catch (Throwable ignored) {}
            } else if (ShizukuBridge.isGranted()) {
                forceStopped = true;
                try { bgExec.execute(() -> ShizukuBridge.execShell("am force-stop " + pkg, 1500)); } catch (Throwable ignored) {}
            }
        }

        // 3. 留出退场动画缓冲，保证底层画面完全露出后再唤起谷歌圈选 (CTS)
        long launchDelayMs = forceStopped ? 120L : 180L;
        scheduleInterceptLaunch(() -> GoogleTriggerEngine.triggerTargetAsync(
                VolumeKeyAccessibilityService.this,
                Prefs.TARGET_CTS,
                "圈选替换" + oem.officialCircleName,
                true,
                null), launchDelayMs);
        return true;
    }

    private static boolean isSafeToForceStopCirclePkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return !pkg.equals("com.vivo.aiengine")
                && !pkg.equals("com.vivo.smartshot")
                && !pkg.equals("com.android.systemui");
    }

    private boolean isLikelyDomesticCircleWindow(String romFamily, String pkg, String clsLow,
                                                 AccessibilityNodeInfo rootNode) {
        if (pkg == null || pkg.isEmpty()) return false;
        String pkgLow = pkg.toLowerCase(Locale.ROOT);
        String c = clsLow == null ? "" : clsLow;

        // 排除录屏、长截屏、普通截图编辑，绝不误拦截正常截屏
        if (c.contains("screenrecord") || c.contains("scrollshot") || c.contains("longshot")
                || c.contains("recordservice") || c.contains("录屏") || c.contains("长截屏")) {
            return false;
        }

        // 专属国产识屏/圈搜包名直接命中
        if (isDedicatedCirclePkg(pkgLow)) {
            return true;
        }

        // 共享 AI / 截屏包名（如 OriginOS 小V圈搜 2.0、HyperOS 超级小爱圈屏、ColorOS 小布识屏）：
        // 必须命中圈搜类名/标题或窗口内明确的圈搜提示文案，避免误触普通语音助手或普通截屏
        if (!isSharedOemAiCirclePkg(pkgLow)) return false;

        if (c.contains("circle") || c.contains("quansou") || c.contains("screensearch")
                || c.contains("screen_search") || c.contains("vision") || c.contains("hitouch")
                || c.contains("directui") || c.contains("contentextension") || c.contains("contentcatcher")
                || c.contains("ocr") || c.contains("圈搜") || c.contains("圈选")
                || c.contains("画圈") || c.contains("识屏") || c.contains("搜屏幕")) {
            return true;
        }

        if (rootNode != null) {
            List<AccessibilityNodeInfo> sample = collectVisibleNodes(rootNode, 48);
            for (AccessibilityNodeInfo n : sample) {
                String meta = buildNodeMetaLower(n);
                if (meta.isEmpty()) continue;
                if (meta.contains("小v圈搜") || meta.contains("圈一圈") || meta.contains("画圈搜索")
                        || meta.contains("圈选搜索") || meta.contains("圈屏") || meta.contains("涂抹搜索")
                        || meta.contains("小布识屏") || meta.contains("智慧识屏") || meta.contains("超级小爱识屏")
                        || meta.contains("蓝心识屏") || meta.contains("circle_search") || meta.contains("quansou")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void recordCapturedPackage(String pkg, String cls) {
        cancelCopilotRecheck();
        lastCapturedPkg = pkg;
        lastCapturedClass = cls == null ? "" : cls;
        captureUntilMs = 0L;
        applyDynamicServiceInfo();
        LogStore.ok("捕捉到候选窗口: " + pkg + (lastCapturedClass.isEmpty() ? "" : (" / " + lastCapturedClass)));
        Runnable cb = captureCallback;
        if (cb != null) handler.post(cb);
    }

    private boolean tryInterceptDomesticAssistant(String pkg, String clsLow, String triggerSource) {
        if (skipAssistantIntercept(pkg, clsLow)) return false;
        // 官方助手拦截替换（绝不拦截自身与系统设置页，熄屏/锁屏瞬间绝不误唤）
        if (!Prefs.isInterceptOfficialEnabled(this)) return false;
        if (isScreenOffOrJustLocked()) return false;
        if (getPackageName().equals(pkg) || isSystemSettingsPackage(pkg)) return false;

        long now = SystemClock.uptimeMillis();
        if (now - lastInterceptAtMs < INTERCEPT_COOLDOWN_MS) return false;
        if (isInterceptCircuitMuted(pkg)) return false;

        OemProfileRegistry.OemProfile oem = OemProfileRegistry.detectCached(this);
        Set<String> targets = oem.allInterceptPackages(this);
        boolean matched = targets.contains(pkg) || isLikelyOfficialAssistantWindow(oem, pkg, clsLow);
        if (!matched || RuleType.VOICE.isDisabled(this, pkg)) return false;
        String replaceTargetId = Prefs.getInterceptReplaceTarget(this);
        if (Prefs.TARGET_MUSE_VOICE.equals(replaceTargetId) && !canStartMuseVoice(this)) return false;
        if (recordAndCheckCircuitBreaker(pkg)) return false;

        AiTargetCatalog.AiItem replaceItem = AiTargetCatalog.find(replaceTargetId);
        if (Prefs.isAppVoiceTarget(replaceTargetId)
                && (!AppVoiceSession.canStart(this) || AppVoiceSession.isHost(replaceTargetId, pkg))) {
            return false;
        }
        if (replaceItem.candidatePackages != null && replaceItem.candidatePackages.contains(pkg)) {
            return false;
        }

        lastInterceptAtMs = now;
        lastGlobalInterceptAtMs = now;
        cancelTrailingWindowScan();

        // 1. 先退掉国产助手语音窗口
        try {
            performGlobalAction(GLOBAL_ACTION_BACK);
        } catch (Throwable ignored) {}

        // 2. 极短独占音频焦点脉冲（35ms）：立即抢断国产助手占麦并在转接前主动归还，绝不与目标 AI 抢麦
        releaseDomesticAssistantMic();

        // 3. 若用户显式开启了强力释麦，则后台 force-stop 国产助手
        boolean forceStopped = false;
        if (Prefs.isInterceptForceStopWithShizuku(this)) {
            if (Prefs.isRootModeEnabled(this) && RootBridge.isGrantedCached()) {
                forceStopped = true;
                try { bgExec.execute(() -> RootBridge.execRoot("am force-stop " + pkg, 1500)); } catch (Throwable ignored) {}
            } else if (ShizukuBridge.isGranted()) {
                forceStopped = true;
                try { bgExec.execute(() -> ShizukuBridge.execShell("am force-stop " + pkg, 1500)); } catch (Throwable ignored) {}
            }
        }

        // Google 语音走 VIS 系统级直调，无需长等待退场动画；第三方 AI 保留短暂退场缓冲避免窗体压盖
        boolean isFastVis = Prefs.TARGET_GOOGLE_VOICE.equals(replaceTargetId);
        long launchDelayMs = isFastVis
                ? (forceStopped ? 45L : 55L)
                : (forceStopped ? 75L : 110L);

        LogStore.ok("拦截国产语音助手 [" + pkg + "] (" + triggerSource
                + " · " + launchDelayMs + "ms" + (forceStopped ? "+强杀" : "") + ") -> 转接 " + replaceItem.shortName);

        scheduleInterceptLaunch(() -> GoogleTriggerEngine.triggerTargetAsync(
                VolumeKeyAccessibilityService.this,
                replaceTargetId,
                "语音拦截" + oem.officialAssistantName,
                true,
                null), launchDelayMs);
        return true;
    }

    private void releaseDomesticAssistantMic() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(focusChange -> {})
                        .build();
                am.requestAudioFocus(req);
                handler.postDelayed(() -> {
                    try { am.abandonAudioFocusRequest(req); } catch (Throwable ignored) {}
                }, 35L);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onInterrupt() {
        cancelAllPending();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        try {
            return handleKeyEventInternal(event);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean handleKeyEventInternal(KeyEvent event) {
        if (event == null) return false;
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }
        int rawAction = event.getAction();
        if (rawAction == KeyEvent.ACTION_DOWN) {
            anyVolumeKeyHeld = true;
            lastAnyVolumeKeyAtMs = SystemClock.uptimeMillis();
        } else if (rawAction == KeyEvent.ACTION_UP) {
            anyVolumeKeyHeld = false;
            lastAnyVolumeKeyAtMs = SystemClock.uptimeMillis();
        }
        if (!Prefs.isVolumeTriggerEnabled(this)) {
            return false;
        }

        final KeySlot slot = (code == KeyEvent.KEYCODE_VOLUME_UP) ? upSlot : downSlot;
        final KeySlot other = (code == KeyEvent.KEYCODE_VOLUME_UP) ? downSlot : upSlot;
        final int action = event.getAction();
        final long now = SystemClock.uptimeMillis();

        if (action == KeyEvent.ACTION_DOWN) {
            // 重复帧严格沿用首帧决定，保证 DOWN / REPEAT / UP 绝对对称
            if (event.getRepeatCount() > 0) {
                return slot.consumedThisPress;
            }

            // 场景冲突避让检查（通话 / 息屏 / 锁屏 / 相机 / 媒体播放）-> 100% 放行
            if (detectConflictReason() != null) {
                slot.held = false;
                slot.consumedThisPress = false;
                return false;
            }

            final String comboTarget = Prefs.getSlotTarget(this, Prefs.SLOT_COMBO_BOTH);
            final String longTarget = Prefs.getSlotTarget(this, slot.longPrefKey);
            final String doubleTarget = Prefs.getSlotTarget(this, slot.doublePrefKey);

            final boolean hasCombo = !Prefs.TARGET_NONE.equals(comboTarget);
            final boolean hasLong = !Prefs.TARGET_NONE.equals(longTarget);
            final boolean hasDouble = !Prefs.TARGET_NONE.equals(doubleTarget);

            if (!hasCombo && !hasLong && !hasDouble) {
                slot.held = false;
                slot.consumedThisPress = false;
                return false;
            }

            // 用户开始新一轮按键时，取消上一次未完成的延迟还原任务，绝不干扰正常手动调音量
            cancelPendingVolumeRestores();

            int curMusic = getStreamVolSafe(AudioManager.STREAM_MUSIC);
            int curRing = getStreamVolSafe(AudioManager.STREAM_RING);
            int curNotif = getStreamVolSafe(AudioManager.STREAM_NOTIFICATION);

            if (!slot.held && !other.held) {
                comboConsumed = false;
                preComboMusicVol = curMusic;
                preComboRingVol = curRing;
                preComboNotifVol = curNotif;
            }

            slot.held = true;
            slot.downAtMs = now;
            slot.longFired = false;
            slot.prePressMusicVol = curMusic;
            slot.prePressRingVol = curRing;
            slot.prePressNotifVol = curNotif;

            // 1) 优先检测「同时按 音量+ 与 音量-」：仅对称接管第 2 颗键，并用全步进精准还原第 1 颗的音量变动
            if (hasCombo && other.held && (now - other.downAtMs) <= COMBO_WINDOW_MS) {
                comboConsumed = true;
                slot.consumedThisPress = true;
                cancelAllPending();
                upSlot.lastShortUpAtMs = 0L;
                downSlot.lastShortUpAtMs = 0L;
                scheduleVolumeRestoreSafetyNet(preComboMusicVol, preComboRingVol, preComboNotifVol);
                fireTarget(comboTarget, "音量±同按");
                return true;
            }

            // 2) 根据「允许音量键正常调节音量」开关决定按键放行或完全拦截：
            //    - 开启（默认）：首帧 100% 原生放行（return false），短按正常调音量，唤起 AI 后精准还原原音量；
            //    - 关闭：首帧/重复/松手严格对称拦截（return true），已绑定手势的对应按键彻底不调音量、不弹音量条！
            boolean allowAdjust = Prefs.isVolumeKeyAdjustEnabled(this);
            slot.consumedThisPress = !allowAdjust;
            if (hasLong) {
                handler.removeCallbacks(slot.longTask);
                handler.postDelayed(slot.longTask, Prefs.getLongPressMs(this));
            }
            return slot.consumedThisPress;
        }

        if (action == KeyEvent.ACTION_UP) {
            final boolean wasConsumed = slot.consumedThisPress;
            slot.held = false;
            slot.consumedThisPress = false;
            handler.removeCallbacks(slot.longTask);

            if (comboConsumed) {
                scheduleVolumeRestoreSafetyNet(preComboMusicVol, preComboRingVol, preComboNotifVol);
                if (!upSlot.held && !downSlot.held) {
                    comboConsumed = false;
                }
                return wasConsumed;
            }

            // 截屏等系统组合键取消事件 -> 清理不误触
            int flags = event.getFlags();
            if ((flags & KeyEvent.FLAG_CANCELED) != 0 || (flags & KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0) {
                slot.cancelPendingTimers();
                slot.lastShortUpAtMs = 0L;
                slot.longFired = false;
                return wasConsumed;
            }

            if (slot.longFired) {
                // 长按触发后松手，再次执行多拍异步还原，消除松手前连发按键造成的音量偏移
                scheduleVolumeRestoreSafetyNet(slot.prePressMusicVol, slot.prePressRingVol, slot.prePressNotifVol);
                slot.longFired = false;
                return wasConsumed;
            }

            // 普通短按松手：因为已全程 return false 原生放行给系统，点按音量已原生生效；仅在开启双击时做双击检测
            String doubleTarget = Prefs.getSlotTarget(this, slot.doublePrefKey);
            if (!Prefs.TARGET_NONE.equals(doubleTarget)) {
                int doubleWindow = Prefs.getDoubleTapMs(this);
                if (slot.lastShortUpAtMs > 0L && (now - slot.lastShortUpAtMs) <= doubleWindow) {
                    slot.lastShortUpAtMs = 0L;
                    scheduleVolumeRestoreSafetyNet(slot.preDoubleMusicVol, slot.preDoubleRingVol, slot.preDoubleNotifVol);
                    fireTarget(doubleTarget, slot.doubleLabel);
                } else {
                    slot.lastShortUpAtMs = now;
                    slot.preDoubleMusicVol = slot.prePressMusicVol;
                    slot.preDoubleRingVol = slot.prePressRingVol;
                    slot.preDoubleNotifVol = slot.prePressNotifVol;
                }
            }
            return wasConsumed;
        }

        return false;
    }

    private void cancelPendingVolumeRestores() {
        for (Runnable r : pendingVolumeRestores) {
            handler.removeCallbacks(r);
        }
        pendingVolumeRestores.clear();
    }

    private void scheduleVolumeRestoreSafetyNet(final int targetMusicVol, final int targetRingVol, final int targetNotifVol) {
        cancelPendingVolumeRestores();
        restoreVolumesSilently(targetMusicVol, targetRingVol, targetNotifVol, false);
        long[] delays = new long[]{90L, 220L, 420L};
        for (int i = 0; i < delays.length; i++) {
            final boolean allowShellFallback = (i == 1);
            Runnable task = () -> restoreVolumesSilently(targetMusicVol, targetRingVol, targetNotifVol, allowShellFallback);
            pendingVolumeRestores.add(task);
            handler.postDelayed(task, delays[i]);
        }
    }

    private int getStreamVolSafe(int stream) {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            return am != null ? am.getStreamVolume(stream) : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /**
     * 静默精准还原按下前音量（兼容 AOSP 15 级与 OriginOS / HyperOS / ColorOS 150 级精细音量）：
     * - 彻底移除旧版 delta<=3 限制（150 级音量单按一次步进即为 10，旧限制导致国产机完全不还原）；
     * - 若高版本 ROM 拦截后台 setStreamVolume，则在已授权 Shizuku/Root 时自动走 cmd media_session volume 兜底还原。
     */
    private void restoreVolumesSilently(int targetMusicVol, int targetRingVol, int targetNotifVol, boolean allowShellFallback) {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (targetMusicVol >= 0) {
                int maxMusic = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                if (targetMusicVol <= maxMusic && cur != targetMusicVol) {
                    try {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, targetMusicVol, 0);
                    } catch (Throwable ignored) {}
                    if (allowShellFallback && am.getStreamVolume(AudioManager.STREAM_MUSIC) != targetMusicVol) {
                        restoreVolumeViaPrivilegedShell(AudioManager.STREAM_MUSIC, targetMusicVol);
                    }
                }
            }
            // 仅在正常响铃模式下还原铃声与通知音量，严禁干扰静音/震动或勿扰状态
            if (am.getRingerMode() == AudioManager.RINGER_MODE_NORMAL) {
                if (targetRingVol >= 0) {
                    int maxRing = am.getStreamMaxVolume(AudioManager.STREAM_RING);
                    int curRing = am.getStreamVolume(AudioManager.STREAM_RING);
                    if (targetRingVol <= maxRing && curRing != targetRingVol) {
                        try {
                            am.setStreamVolume(AudioManager.STREAM_RING, targetRingVol, 0);
                        } catch (Throwable ignored) {}
                    }
                }
                if (targetNotifVol >= 0) {
                    int maxNotif = am.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION);
                    int curNotif = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION);
                    if (targetNotifVol <= maxNotif && curNotif != targetNotifVol) {
                        try {
                            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, targetNotifVol, 0);
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void restoreVolumeViaPrivilegedShell(int stream, int targetVol) {
        final String cmd = "cmd media_session volume --stream " + stream + " --set " + targetVol + " 2>/dev/null || true";
        if (Prefs.isRootModeEnabled(this) && RootBridge.isGrantedCached()) {
            try { bgExec.execute(() -> RootBridge.execRoot(cmd, 1500)); } catch (Throwable ignored) {}
        } else if (ShizukuBridge.isGranted()) {
            try { bgExec.execute(() -> ShizukuBridge.execShell(cmd, 1500)); } catch (Throwable ignored) {}
        }
    }

    private boolean isSystemSettingsPackage(String pkg) {
        if (pkg == null) return false;
        String low = pkg.toLowerCase(Locale.ROOT);
        return low.equals("com.android.settings")
                || low.equals("com.vivo.settings")
                || low.equals("com.miui.securitycenter")
                || low.equals("com.coloros.settings");
    }

    private boolean isLikelyOfficialAssistantWindow(OemProfileRegistry.OemProfile oem, String pkg, String clsLow) {
        if (oem.checkOriginOsPanel) return false; // 禁止用 ai.* / voicewakeup 关键词绕过面板核验
        String romFamily = oem.romFamily;
        if ("OriginOS".equals(romFamily) || "FuntouchOS".equals(romFamily)) {
            if ((pkg.startsWith("com.vivo.ai.") || pkg.contains("voicewakeup"))
                    && (clsLow.contains("agent") || clsLow.contains("voice") || clsLow.contains("copilot") || clsLow.contains("assist") || pkg.contains("voicewakeup"))) {
                return true;
            }
        }
        if ("HyperOS".equals(romFamily) && (pkg.contains("voiceassist") || pkg.contains("aiasst") || pkg.contains("voicetrigger"))) {
            return true;
        }
        if ("ColorOS".equals(romFamily) && (pkg.contains("speechassist") || pkg.contains("breeno"))) {
            return true;
        }
        if (("HarmonyOS".equals(romFamily) || "MagicOS".equals(romFamily))
                && (pkg.contains("vassistant") || pkg.contains("magicvoice") || pkg.contains("voiceassistant") || pkg.contains("yoyo") || pkg.contains("voicewakeup"))) {
            return true;
        }
        if ("OneUI".equals(romFamily) && pkg.contains("bixby")) {
            return true;
        }
        if (("Flyme".equals(romFamily) || "MyOS".equals(romFamily) || "ZUI".equals(romFamily) || "HiOS".equals(romFamily))
                && (pkg.contains("voiceassistant") || pkg.contains("aivoiceassistant") || pkg.contains("motoassistant"))) {
            return true;
        }
        return false;
    }

    private String detectConflictReason() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int mode = am.getMode();
                if (mode == AudioManager.MODE_RINGTONE
                        || mode == AudioManager.MODE_IN_CALL
                        || mode == AudioManager.MODE_IN_COMMUNICATION) {
                    return "通话/来电中";
                }
                if (Prefs.isGuardMediaPlaying(this) && am.isMusicActive()) {
                    return "媒体播放中";
                }
            }
        } catch (Throwable ignored) {}

        if (Prefs.isGuardScreenOff(this)) {
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isInteractive()) {
                    return "息屏状态";
                }
            } catch (Throwable ignored) {}
        }

        if (Prefs.isGuardLockscreen(this)) {
            try {
                KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null && km.isKeyguardLocked()) {
                    return "锁屏界面";
                }
            } catch (Throwable ignored) {}
        }

        if (Prefs.isGuardCamera(this) && isCameraPackage(foregroundPkg)) {
            return "相机拍照中";
        }
        return null;
    }

    private boolean isCameraPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String low = pkg.toLowerCase(Locale.ROOT);
        return low.contains("camera")
                || low.equals("com.vivo.cam")
                || low.equals("com.oplus.camera")
                || low.equals("com.oneplus.camera")
                || low.equals("com.hihonor.camera")
                || low.equals("com.huawei.camera")
                || low.equals("com.sec.android.app.camera")
                || low.equals("com.android.camera2")
                || low.equals("com.google.android.googlecamera")
                || low.equals("com.meizu.media.camera")
                || low.equals("com.sonyericsson.android.camera")
                || low.equals("com.sonymobile.photopro")
                || low.equals("com.motorola.camera3")
                || low.equals("com.asus.camera")
                || low.equals("com.nothing.camera")
                || low.equals("com.transsion.camera");
    }

    /**
     * 在触发线程上检查当前前台窗口。VIS 接受请求、普通聊天页和点击成功均不代表已接通。
     * 调用方只在一次请求的有限时间内检查，并在点击后立即关闭后续点击。
     */
    public static MuseVoiceGuard.State inspectMuseVoice(boolean allowClick) {
        VolumeKeyAccessibilityService service = instance;
        if (!running || service == null) return MuseVoiceGuard.State.UNAVAILABLE;
        AccessibilityNodeInfo root = null;
        try {
            if (!canStartMuseVoice(service)) return MuseVoiceGuard.State.UNAVAILABLE;
            root = service.getRootInActiveWindow();
            String pkg = AssistantSetupHelper.PKG_MUSE;
            if (root == null || root.getPackageName() == null || !pkg.contentEquals(root.getPackageName())) {
                return MuseVoiceGuard.State.OUTSIDE;
            }
            int id = root.getWindowId();
            if (id < 0) return MuseVoiceGuard.State.PAGE;
            AccessibilityNodeInfo button = null;
            boolean connecting = false;
            boolean end = false;
            boolean mute = false;
            for (AccessibilityNodeInfo n : collectVisibleNodes(root, 240)) {
                if (n.getWindowId() != id || n.getPackageName() == null || !pkg.contentEquals(n.getPackageName())) continue;
                String viewId = MuseVoiceGuard.id(n.getViewIdResourceName());
                if ("hatch-voice-call-connected".equals(viewId)) return MuseVoiceGuard.State.CONNECTED;
                if (MuseVoiceGuard.isCallControl(viewId)) connecting = true;
                if (!n.isClickable() || !n.isEnabled()) continue;
                CharSequence label = n.getContentDescription();
                if (viewId.isEmpty()) {
                    end |= MuseVoiceGuard.isEndButton(label);
                    mute |= MuseVoiceGuard.isMuteButton(label);
                }
                if (allowClick && MuseVoiceGuard.isStartButton(viewId, label)) {
                    if (button == null || !viewId.isEmpty()) button = n;
                }
            }
            // 同一个小窗初始为语音输入，只有切换到通话后才同时出现静音和结束通话。
            if (end && mute) return MuseVoiceGuard.State.OVERLAY_CALL;
            if (connecting || end || mute) return MuseVoiceGuard.State.CONNECTING;
            if (button != null && running && service == instance) {
                Rect bounds = new Rect();
                button.getBoundsInScreen(bounds);
                DisplayMetrics dm = service.getResources().getDisplayMetrics();
                if (bounds.intersect(0, 0, dm.widthPixels, dm.heightPixels)
                        && bounds.width() < dm.widthPixels * 0.72f && bounds.height() < dm.heightPixels * 0.28f
                        && button.refresh() && button.isVisibleToUser() && button.isEnabled() && button.isClickable()
                        && button.getWindowId() == id && button.getPackageName() != null
                        && pkg.contentEquals(button.getPackageName())
                        && MuseVoiceGuard.isStartButton(MuseVoiceGuard.id(button.getViewIdResourceName()),
                                button.getContentDescription())
                        && canStartMuseVoice(service)
                        && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return MuseVoiceGuard.State.CLICKED;
                }
            }
            return MuseVoiceGuard.State.PAGE;
        } catch (RuntimeException ignored) {
            return MuseVoiceGuard.State.OUTSIDE;
        } finally {
            recycleQuietly(root);
        }
    }

    private static List<AccessibilityNodeInfo> collectVisibleNodes(AccessibilityNodeInfo root, int limit) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        while (!q.isEmpty() && out.size() < limit) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            if (cur.isVisibleToUser()) {
                out.add(cur);
            }
            int childCount = cur.getChildCount();
            for (int i = 0; i < childCount && out.size() + q.size() < limit * 2; i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
        }
        return out;
    }

    private static String buildNodeMetaLower(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        CharSequence desc = n.getContentDescription();
        if (desc != null && desc.length() > 0 && desc.length() <= 48) {
            sb.append(desc).append(' ');
        }
        CharSequence text = n.getText();
        if (text != null && text.length() > 0 && text.length() <= 24) {
            sb.append(text).append(' ');
        }
        String rid = n.getViewIdResourceName();
        if (rid != null && !rid.isEmpty()) {
            int idx = rid.indexOf(":id/");
            sb.append(idx >= 0 ? rid.substring(idx + 4) : rid);
        }
        return sb.toString().trim().toLowerCase(Locale.ROOT);
    }

    private void fireTarget(String targetId, String source) {
        GoogleTriggerEngine.triggerTargetAsync(this, targetId, source, true, null);
    }

    private void cancelAllPending() {
        cancelCopilotRecheck();
        upSlot.cancelPendingTimers();
        downSlot.cancelPendingTimers();
    }
}
