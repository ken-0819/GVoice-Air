package com.gvoice.air.service;

import android.app.ActivityManager.RunningTaskInfo;
import android.app.AppOpsManager;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.view.Display;
import com.gvoice.air.core.Prefs;
import com.gvoice.air.core.ShizukuBridge;
import com.gvoice.air.engine.AssistantSetupHelper;
import java.lang.reflect.Method;
import java.util.List;
import rikka.shizuku.SystemServiceHelper;

/** 一次应用内通话的返回路径。只切换已有任务，不重开原应用，也不模拟返回键或桌面手势。 */
public final class AppVoiceReturn {
    private final VolumeKeyAccessibilityService service;
    private final String target;
    private final String host;
    private final int uid;
    private final int mode;
    private final Object tasks;
    private final Object ops;
    private final Method getTasks;
    private final Method setFocus;
    private final Method isActive;
    private final int micOp;
    private final long created = SystemClock.elapsedRealtime();
    private int originId;
    private ComponentName origin;
    private int callId;
    private long promptStarted;
    private boolean restored;

    static Object bind(String name, Class<?> api) throws ReflectiveOperationException {
        IBinder remote = SystemServiceHelper.getSystemService(name);
        if (remote == null) throw new IllegalStateException(name);
        return Class.forName(api.getName() + "$Stub").getMethod("asInterface", IBinder.class)
                .invoke(null, ShizukuBridge.wrapBinder(remote));
    }

    private AppVoiceReturn(VolumeKeyAccessibilityService service, String target, int mode) throws Exception {
        this.service = service;
        this.target = target;
        this.mode = mode;
        host = Prefs.TARGET_CHATGPT_APP_VOICE.equals(target)
                ? AssistantSetupHelper.PKG_CHATGPT : AssistantSetupHelper.PKG_GOOGLE;
        uid = service.getPackageManager().getPackageUid(host, 0);
        Class<?> taskApi = Class.forName("android.app.IActivityTaskManager");
        tasks = bind("activity_task", taskApi);
        getTasks = taskApi.getMethod("getTasks", int.class, boolean.class, boolean.class, int.class);
        setFocus = taskApi.getMethod("setFocusedTask", int.class);
        Class<?> opApi = Class.forName("com.android.internal.app.IAppOpsService");
        ops = bind("appops", opApi);
        isActive = opApi.getMethod("isOperationActive", int.class, int.class, String.class);
        micOp = AppOpsManager.class.getField("OP_RECORD_AUDIO").getInt(null);
    }

    /** 只查询主屏最上方的一至两个任务，丢弃 Intent 附加数据。 */
    private List<RunningTaskInfo> top(int count) throws ReflectiveOperationException {
        return top(count, Display.DEFAULT_DISPLAY);
    }

    @SuppressWarnings("unchecked")
    private List<RunningTaskInfo> top(int count, int display) throws ReflectiveOperationException {
        return (List<RunningTaskInfo>) getTasks.invoke(tasks, count, false, false, display);
    }

    private boolean onOrigin() throws ReflectiveOperationException {
        List<RunningTaskInfo> list = top(1);
        return !list.isEmpty() && isOrigin(list.get(0));
    }

    private boolean onVoiceDisplay(int display) {
        try {
            if (display <= 0 || !ready() || !onOrigin()) return false;
            List<RunningTaskInfo> list = top(1, display);
            if (list.isEmpty()) return callId == 0;
            RunningTaskInfo task = list.get(0);
            if (!valid(task) || !host.equals(task.topActivity.getPackageName())
                    || !(host + ".MainActivity").equals(task.topActivity.getClassName())
                    || task.taskId == originId || (callId != 0 && task.taskId != callId)) return false;
            callId = task.taskId;
            return true;
        } catch (Exception | LinkageError ignored) {
            return false;
        }
    }

    private static boolean valid(RunningTaskInfo task) throws ReflectiveOperationException {
        return task != null && task.taskId > 0 && task.isRunning && task.topActivity != null
                && TaskInfo.class.getField("userId").getInt(task) == 0;
    }

    public static AppVoiceReturn capture(Context ctx, String target, StringBuilder trace) {
        if (Build.VERSION.SDK_INT < 33 || !Prefs.isAppVoiceTarget(target)
                || Looper.myLooper() == Looper.getMainLooper()) return null;
        int mode = Prefs.getAppVoiceMode(ctx);
        VolumeKeyAccessibilityService service = VolumeKeyAccessibilityService.connectedInstance();
        if (mode == Prefs.CALL_FOREGROUND || service == null || !AppVoiceSession.canStart(service)) return null;
        if (!ShizukuBridge.isGranted() || !android.os.Process.myUserHandle().equals(UserHandle.getUserHandleForUid(0))) {
            trace.append("后台通话需主用户授权 Shizuku; ");
            return null;
        }
        try {
            AppVoiceReturn route = new AppVoiceReturn(service, target, mode);
            if (route.micActive()) {
                trace.append("目标已在使用麦克风; ");
                return null;
            }
            List<RunningTaskInfo> list = route.top(1);
            if (list.isEmpty() || !valid(list.get(0))) return null;
            RunningTaskInfo top = list.get(0);
            String pkg = top.topActivity.getPackageName();
            if (AppVoiceSession.isHost(target, pkg) || "com.android.systemui".equals(pkg)
                    || "com.gvoice.air.QuickTriggerActivity".equals(top.topActivity.getClassName())) return null;
            route.originId = top.taskId;
            route.origin = top.topActivity;
            return route;
        } catch (Exception | LinkageError e) {
            trace.append("无法记录原任务 ").append(e.getClass().getSimpleName()).append("; ");
            return null;
        }
    }

    private boolean ready() {
        return service == VolumeKeyAccessibilityService.connectedInstance()
                && AppVoiceSession.canStart(service) && !Thread.currentThread().isInterrupted()
                && ShizukuBridge.isGranted();
    }

    private boolean micActive() throws ReflectiveOperationException {
        return Boolean.TRUE.equals(isActive.invoke(ops, micOp, uid, host));
    }

    private boolean isOrigin(RunningTaskInfo task) throws ReflectiveOperationException {
        return valid(task) && task.taskId == originId && origin.equals(task.topActivity);
    }

    public enum Start { UNSUPPORTED, CONNECTED, CANCELLED, UNCONFIRMED, SHARE_REQUESTED, SHARE_UNAVAILABLE }

    private boolean isCall(RunningTaskInfo task) throws ReflectiveOperationException {
        return valid(task) && task.taskId == callId && host.equals(task.topActivity.getPackageName())
                && (host + ".MainActivity").equals(task.topActivity.getClassName());
    }

    private boolean projectionPrompt(List<RunningTaskInfo> list) throws ReflectiveOperationException {
        if (list.isEmpty()) return false;
        RunningTaskInfo task = list.get(0);
        return valid(task) && (task.taskId == callId || (list.size() == 2 && isCall(list.get(1))))
                && "com.android.systemui".equals(task.topActivity.getPackageName())
                && "com.android.systemui.mediaprojection.permission.MediaProjectionPermissionActivity"
                .equals(task.topActivity.getClassName());
    }

    /** 只在 ChatGPT 声明支持嵌入且已有麦克风权限时启动。副屏上不操作授权或登录。 */
    public Start startInBackground(StringBuilder trace) {
        if (!Prefs.TARGET_CHATGPT_APP_VOICE.equals(target)) return Start.UNSUPPORTED;
        boolean askShare = ChatVoiceShare.enabled(service);
        try {
            try (ChatVoiceDisplay session = new ChatVoiceDisplay(service)) {
                if (!session.supported()) return Start.UNSUPPORTED;
                if (!ready() || !onOrigin() || micActive()) return Start.CANCELLED;
                int id = session.create(trace);
                if (id <= 0) return Start.CANCELLED;
                if (!ready() || !onOrigin() || !session.launch(id)) return Start.CANCELLED;
                trace.append("副屏启动=").append(SystemClock.elapsedRealtime() - created).append("ms; ");
                AppVoiceSession voice = new AppVoiceSession(target);
                AppVoiceSession.Result result = voice.awaitOnDisplay(id, () -> onVoiceDisplay(id));
                trace.append("副屏控件=").append(result).append(" @")
                        .append(SystemClock.elapsedRealtime() - created).append("ms; ");
                if (result != AppVoiceSession.Result.IN_CALL || !voice.startedHere() || callId <= 0) {
                    return result == AppVoiceSession.Result.CANCELLED ? Start.CANCELLED : Start.UNCONFIRMED;
                }
                long until = Math.min(created + 8500L, SystemClock.elapsedRealtime() + 3200L);
                while (onVoiceDisplay(id) && !micActive() && SystemClock.elapsedRealtime() < until) {
                    Thread.sleep(55L);
                }
                if (!onVoiceDisplay(id) || !micActive()) return Start.UNCONFIRMED;
                trace.append("麦克风=").append(SystemClock.elapsedRealtime() - created).append("ms; ");
                // 首次音频路由切换时可能只有很短的一次录音占用。
                Thread.sleep(230L);
                if (!onVoiceDisplay(id) || !micActive()) return Start.UNCONFIRMED;
            }
            // 不把尚未处理的系统确认页从副屏搬到主屏。释放副屏可能使它被系统关闭。
            Thread.sleep(180L);
            if (!ready() || !micActive() || !onOrigin()) return Start.UNCONFIRMED;
            if (askShare && ChatVoiceShare.enabled(service)) return requestOnMainDisplay(trace);
            returnedToOrigin();
            return Start.CONNECTED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception | LinkageError e) {
            Throwable reason = e.getCause() == null ? e : e.getCause();
            trace.append("副屏异常 ").append(reason.getClass().getSimpleName()).append("; ");
        }
        return Start.CANCELLED;
    }

    private void returnedToOrigin() {
        origin = null;
        if (mode == Prefs.CALL_BUBBLE) service.voiceBubble.show(this, true);
    }

    private boolean activeCallOnMain() {
        try {
            List<RunningTaskInfo> list = top(2);
            return list.size() == 2 && isCall(list.get(0)) && isOrigin(list.get(1))
                    && ready() && micActive();
        } catch (Exception | LinkageError ignored) {
            return false;
        }
    }

    /** 只在共享开关打开时短暂显示已接通的原通话。只核对系统页的组件，不操作授权。 */
    private Start requestOnMainDisplay(StringBuilder trace) throws ReflectiveOperationException, InterruptedException {
        if (!ready() || !onOrigin() || !micActive()) return Start.UNCONFIRMED;
        setFocus.invoke(tasks, callId);
        long until = SystemClock.elapsedRealtime() + 1300L;
        while (ready() && SystemClock.elapsedRealtime() < until) {
            List<RunningTaskInfo> list = top(1);
            if (!list.isEmpty() && isCall(list.get(0))) break;
            if (list.isEmpty() || !isOrigin(list.get(0))) return Start.UNCONFIRMED;
            Thread.sleep(50L);
        }
        if (!activeCallOnMain()) {
            if (ready() && onOrigin() && micActive()) returnedToOrigin();
            trace.append("主屏未确认本次通话; ");
            return Start.SHARE_UNAVAILABLE;
        }
        trace.append("主屏通话=").append(SystemClock.elapsedRealtime() - created).append("ms; ");
        ChatVoiceShare share = new ChatVoiceShare(service, this::activeCallOnMain);
        if (!share.request(trace)) return Start.SHARE_UNAVAILABLE;
        until = SystemClock.elapsedRealtime() + 1600L;
        while (ready() && SystemClock.elapsedRealtime() < until) {
            List<RunningTaskInfo> list = top(2);
            if (projectionPrompt(list)) {
                promptStarted = SystemClock.elapsedRealtime();
                trace.append("主屏已检测到系统确认页; ");
                service.voiceBubble.followShare(this);
                return Start.SHARE_REQUESTED;
            }
            if (list.isEmpty() || !isCall(list.get(0))) break;
            Thread.sleep(55L);
        }
        trace.append("主屏未检测到确认页，不重复请求; ");
        return Start.SHARE_UNAVAILABLE;
    }

    /** 仅在本人完成或取消本次确认后恢复原任务。选择其他应用或离开时立即停止。 */
    boolean waitForShareDecision() {
        try {
            long elapsed = SystemClock.elapsedRealtime() - promptStarted;
            if (promptStarted == 0 || origin == null || !ready() || elapsed >= 120000L || !micActive()) return false;
            List<RunningTaskInfo> list = top(2);
            if (list.isEmpty() || !valid(list.get(0))) return false;
            RunningTaskInfo first = list.get(0);
            if (projectionPrompt(list)) return !restored;
            if (isOrigin(first)) {
                returnedToOrigin();
                return false;
            }
            if (!restored && isCall(first)
                    && list.size() == 2 && isOrigin(list.get(1)) && ready()) {
                setFocus.invoke(tasks, originId);
                restored = true;
                return true;
            }
        } catch (Exception | LinkageError ignored) {}
        return false;
    }

    public boolean resumeAfterCall(StringBuilder trace) {
        try {
            // 界面可能早于录音启动。只在本次请求、用户未切走且目标已使用麦克风时返回。
            long end = Math.min(created + 9000L, SystemClock.elapsedRealtime() + 2200L);
            while (ready() && SystemClock.elapsedRealtime() < end) {
                List<RunningTaskInfo> list = top(2);
                if (list.size() < 2 || !isOrigin(list.get(1)) || !valid(list.get(0))
                        || !host.equals(list.get(0).topActivity.getPackageName())) {
                    trace.append("任务已变化，取消自动返回; ");
                    return false;
                }
                if (micActive() && ready()) {
                    callId = list.get(0).taskId;
                    setFocus.invoke(tasks, originId);
                    for (int i = 0; i < 7 && ready(); i++) {
                        Thread.sleep(90L);
                        List<RunningTaskInfo> now = top(1);
                        if (!now.isEmpty() && isOrigin(now.get(0)) && ready() && micActive()) {
                            origin = null;
                            if (mode == Prefs.CALL_BUBBLE) {
                                service.voiceBubble.show(this, Prefs.TARGET_CHATGPT_APP_VOICE.equals(target));
                            }
                            return true;
                        }
                    }
                    trace.append("未确认原任务或麦克风状态; ");
                    return false;
                }
                Thread.sleep(100L);
            }
            trace.append("未确认麦克风，保留当前界面; ");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception | LinkageError e) {
            trace.append("未能返回原应用 ").append(e.getClass().getSimpleName()).append("; ");
        }
        return false;
    }

    // 只允许回到这次仍在进行的通话。任务消失时不发送启动 Intent，也不会重新打开麦克风。
    boolean inBackground(boolean bringForward) {
        try {
            if (!ready() || !micActive()) return false;
            List<RunningTaskInfo> list = top(1);
            if (list.isEmpty() || !valid(list.get(0)) || list.get(0).taskId == callId) return false;
            if (bringForward && ready()) setFocus.invoke(tasks, callId);
            return true;
        } catch (Exception | LinkageError e) {
            return false;
        }
    }
}
