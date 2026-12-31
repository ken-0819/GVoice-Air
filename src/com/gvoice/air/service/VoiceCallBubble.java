package com.gvoice.air.service;

import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.Toast;
import com.gvoice.air.core.LogStore;
import com.gvoice.air.ui.VectorIcons;
import java.util.concurrent.Executor;

/** 通话已经转到后台时才显示。只接收球内手势，不获取焦点，不读取其他应用的界面。 */
final class VoiceCallBubble {
    private final VolumeKeyAccessibilityService service;
    private final Handler main;
    private final Executor worker;
    private ImageView button;
    private WindowManager window;
    private WindowManager.LayoutParams layout;
    private AppVoiceReturn current;
    private int startX, startY;
    private float downX, downY;
    private boolean dragging;
    private final Runnable refresh = this::checkCall;

    VoiceCallBubble(VolumeKeyAccessibilityService service, Handler main, Executor worker) {
        this.service = service;
        this.main = main;
        this.worker = worker;
    }

    void followShare(AppVoiceReturn call) {
        main.postDelayed(() -> {
            if (service != VolumeKeyAccessibilityService.connectedInstance()) return;
            worker.execute(() -> {
                if (call.waitForShareDecision()) followShare(call);
            });
        }, 230L);
    }

    void show(AppVoiceReturn call, boolean chatGpt) {
        main.post(() -> {
            if (service != VolumeKeyAccessibilityService.connectedInstance()
                    || !AppVoiceSession.canStart(service)) return;
            hide();
            current = call;
            try {
                window = service.getSystemService(WindowManager.class);
                button = new ImageView(service);
                button.setContentDescription((chatGpt ? "ChatGPT" : "Gemini Live") + "，点按返回通话，长按隐藏");
                button.setImageDrawable(VectorIcons.of(service, chatGpt ? VectorIcons.Icon.WAVEFORM
                        : VectorIcons.Icon.SPARKLE, Color.WHITE, 25f));
                button.setScaleType(ImageView.ScaleType.CENTER);
                GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        chatGpt ? new int[]{0xff167d72, 0xff073e41} : new int[]{0xff4173ed, 0xff6638bc});
                bg.setShape(GradientDrawable.OVAL);
                bg.setStroke(dp(1), 0x99ffffff);
                button.setBackground(bg);
                button.setOnClickListener(v -> {
                    hide();
                    worker.execute(() -> {
                        if (!call.inBackground(true)) main.post(() ->
                                Toast.makeText(service, "请从通话通知返回", Toast.LENGTH_SHORT).show());
                    });
                });
                button.setOnLongClickListener(v -> {
                    hide();
                    Toast.makeText(service, "悬浮球已隐藏，通话请在原应用中结束", Toast.LENGTH_SHORT).show();
                    return true;
                });
                int slop = ViewConfiguration.get(service).getScaledTouchSlop();
                button.setOnTouchListener((v, e) -> {
                    if (current != call) return true;
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = e.getRawX();
                            downY = e.getRawY();
                            startX = layout.x;
                            startY = layout.y;
                            dragging = false;
                            break;
                        case MotionEvent.ACTION_MOVE:
                            int dx = Math.round(e.getRawX() - downX);
                            int dy = Math.round(e.getRawY() - downY);
                            if (!dragging && Math.hypot(dx, dy) > slop) {
                                dragging = true;
                                v.cancelLongPress();
                                v.setPressed(false);
                            }
                            if (dragging) move(startX + dx, startY + dy);
                            break;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            if (dragging) {
                                v.cancelLongPress();
                                v.setPressed(false);
                                return true;
                            }
                            break;
                    }
                    return dragging;
                });
                layout = new WindowManager.LayoutParams(dp(48), dp(48),
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                layout.setTitle("GVoiceCallBubble");
                layout.gravity = Gravity.TOP | Gravity.LEFT;
                DisplayMetrics screen = service.getResources().getDisplayMetrics();
                layout.x = screen.widthPixels - layout.width - dp(10);
                layout.y = screen.heightPixels / 4;
                window.addView(button, layout);
                main.postDelayed(refresh, 1100L);
            } catch (RuntimeException e) {
                hide();
                LogStore.warn("通话已在后台，悬浮球不可用");
            }
        });
    }

    private int dp(int value) {
        return Math.round(value * service.getResources().getDisplayMetrics().density);
    }

    private void move(int x, int y) {
        DisplayMetrics screen = service.getResources().getDisplayMetrics();
        layout.x = Math.max(0, Math.min(x, screen.widthPixels - layout.width));
        layout.y = Math.max(0, Math.min(y, screen.heightPixels - layout.height - dp(48)));
        try {
            window.updateViewLayout(button, layout);
        } catch (RuntimeException e) {
            hide();
        }
    }

    private void checkCall() {
        AppVoiceReturn call = current;
        if (call == null) return;
        worker.execute(() -> {
            boolean active = call.inBackground(false);
            main.post(() -> {
                if (current != call) return;
                if (active) main.postDelayed(refresh, 2000L);
                else hide();
            });
        });
    }

    void hide() {
        main.removeCallbacks(refresh);
        current = null;
        if (button != null && window != null) {
            try { window.removeViewImmediate(button); } catch (RuntimeException ignored) {}
        }
        window = null;
        button = null;
        layout = null;
    }
}
