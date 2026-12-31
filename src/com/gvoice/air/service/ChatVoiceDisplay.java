package com.gvoice.air.service;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;
import com.gvoice.air.core.ShizukuBridge;
import com.gvoice.air.engine.AssistantSetupHelper;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;
import rikka.shizuku.Shizuku;

/** 一次性承载 ChatGPT 自己的启动界面。无主屏镜像、录屏、图像读取或输入注入。 */
final class ChatVoiceDisplay implements AutoCloseable {
    private static final String CHAT = AssistantSetupHelper.PKG_CHATGPT;
    private static final ComponentName MAIN = new ComponentName(CHAT, CHAT + ".MainActivity");
    private static final int ALLOW_EMBEDDED = 0x80000000; // ActivityInfo.FLAG_ALLOW_EMBEDDED
    private final VolumeKeyAccessibilityService service;
    private SurfaceTexture sink;
    private Surface surface;
    private Display display;
    private Object manager;
    private Object token;
    private Method release;

    ChatVoiceDisplay(VolumeKeyAccessibilityService service) {
        this.service = service;
    }

    boolean supported() {
        PackageManager pm = service.getPackageManager();
        if (Build.VERSION.SDK_INT < 34 || Shizuku.getUid() != 2000
                || !pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)
                || pm.checkPermission(android.Manifest.permission.RECORD_AUDIO, CHAT)
                != PackageManager.PERMISSION_GRANTED) return false;
        try {
            ActivityInfo info = pm.getActivityInfo(MAIN, 0);
            return info.exported && info.enabled && (info.flags & ALLOW_EMBEDDED) != 0;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static int flag(Class<?> type, String name) throws ReflectiveOperationException {
        return type.getField(name).getInt(null);
    }

    int create(StringBuilder trace) throws ReflectiveOperationException {
        DisplayManager displays = service.getSystemService(DisplayManager.class);
        WindowManager windows = service.getSystemService(WindowManager.class);
        if (displays == null || windows == null) return -1;
        // Android 只允许受信任的副屏拥有独立焦点。仅使用已授权的 ADB 会话，
        // 不修改全局多屏策略、不请求安全内容、镜像或录屏。缺少任一标志则不启动。
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_TRUSTED")
                | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_OWN_FOCUS")
                | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED");
        int focus = flag(Display.class, "FLAG_OWN_FOCUS") | flag(Display.class, "FLAG_STEAL_TOP_FOCUS_DISABLED");
        Rect bounds = windows.getMaximumWindowMetrics().getBounds();
        int width = bounds.width(), height = bounds.height();
        int dpi = service.getResources().getDisplayMetrics().densityDpi;
        if (width <= 0 || height <= 0 || (long) width * height > 9000000L || dpi <= 0) return -1;
        service.setVoiceDisplayInspection(true);
        sink = new SurfaceTexture(false);
        sink.setDefaultBufferSize(width, height);
        surface = new Surface(sink);
        String pkg = "android.hardware.display.";
        Class<?> api = Class.forName(pkg + "IDisplayManager");
        Class<?> config = Class.forName(pkg + "VirtualDisplayConfig");
        Class<?> builder = Class.forName(pkg + "VirtualDisplayConfig$Builder");
        Class<?> callback = Class.forName(pkg + "IVirtualDisplayCallback");
        Constructor<?> wrapper = Class.forName(pkg + "DisplayManagerGlobal$VirtualDisplayCallback")
                .getDeclaredConstructor(VirtualDisplay.Callback.class, Executor.class);
        wrapper.setAccessible(true);
        token = wrapper.newInstance(null, null);
        Object spec = builder.getConstructor(String.class, int.class, int.class, int.class)
                .newInstance("GVoice ChatGPT Voice", width, height, dpi);
        builder.getMethod("setFlags", int.class).invoke(spec, flags);
        builder.getMethod("setSurface", Surface.class).invoke(spec, surface);
        manager = AppVoiceReturn.bind("display", api);
        release = api.getMethod("releaseVirtualDisplay", callback);
        int id = (int) api.getMethod("createVirtualDisplay", config, callback,
                Class.forName("android.media.projection.IMediaProjection"), String.class)
                .invoke(manager, builder.getMethod("build").invoke(spec), token, null, "com.android.shell");
        if (id <= 0) return -1;
        display = displays.getDisplay(id);
        boolean isolated = display != null && (display.getFlags() & focus) == focus;
        trace.append("独立焦点=").append(isolated).append("; ");
        return isolated ? id : -1;
    }

    boolean launch(int id) {
        if (id <= 0 || display == null || !display.isValid()
                || display.getDisplayId() != id || !ShizukuBridge.isGranted()) return false;
        ShizukuBridge.ExecResult result = ShizukuBridge.execShell(
                "am start --user 0 --display " + id + " -n com.openai.chatgpt/.MainActivity"
                        + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10010000", 2200);
        String reply = result.stdout + " " + result.stderr;
        return result.ok && !reply.contains("Error") && !reply.contains("Exception")
                && !reply.contains("Permission Denial");
    }

    @Override public void close() {
        try {
            if (release != null && token != null) release.invoke(manager, token);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        } finally {
            if (surface != null) surface.release();
            if (sink != null) sink.release();
            service.setVoiceDisplayInspection(false);
        }
    }
}
