package kr.stairbot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 접근성 서비스: 떠 있는 조작 패널 + 위치 마커 + 자동 터치(dispatchGesture) + 봇 루프.
 */
public class BotService extends AccessibilityService {

    static volatile BotService instance;

    private static final int M_ANCHOR = 0, M_NEXT = 1, M_CLIMB = 2, M_TURN = 3;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread gestureThread;
    private Handler gestureHandler;
    private Context ui;
    private float density;

    // 패널
    private LinearLayout panel, body;
    private WindowManager.LayoutParams panelLp;
    private TextView titleTv, statusTv, speedTv;
    private Button startBtn, dirBtn, calibBtn, testBtn;
    private SeekBar speedBar;
    private boolean panelShown, minimized, settingBar;
    /** 패널이 화면에서 차지하는 영역 → 인식에서 제외 */
    private volatile float[] panelRect;

    // 마커
    private Marker[] markers;
    private boolean calibrating;

    // 디버그 표시
    private DebugView debugView;
    private final Runnable removeDebugTask = this::removeDebug;

    // 봇 상태
    private volatile boolean running;
    private volatile Thread botThread;
    /** 0 = 자동, LEFT(-1) = 왼쪽, RIGHT(1) = 오른쪽 — 캐릭터가 바라보는 방향 */
    private volatile int facing = 0;
    private volatile int intervalMs = Prefs.D_INTERVAL;
    private volatile int steps;

    // ───────────────────────── 서비스 생명주기 ─────────────────────────

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ui = new ContextThemeWrapper(this, android.R.style.Theme_Material);
        density = getResources().getDisplayMetrics().density;
        gestureThread = new HandlerThread("gesture");
        gestureThread.start();
        gestureHandler = new Handler(gestureThread.getLooper());
        intervalMs = Prefs.clamp(Prefs.getInt(this, Prefs.INTERVAL, Prefs.D_INTERVAL), Prefs.MIN_INTERVAL, Prefs.MAX_INTERVAL);
        if (CaptureService.running) showPanel();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        running = false;
        calibrating = false;
        Thread t = botThread;
        if (t != null) t.interrupt();
        if (wm != null) {
            hideMarkers();
            removeDebug();
            hidePanel();
        }
        if (gestureThread != null) {
            gestureThread.quitSafely();
            gestureThread = null;
        }
        instance = null;
    }

    /** CaptureService가 켜지거나 꺼질 때 호출 */
    static void onCaptureState(final boolean on) {
        final BotService s = instance;
        if (s == null) return;
        s.main.post(() -> {
            if (on) {
                s.showPanel();
                s.setStatus("준비 완료. 무한의 계단을 켜고 📍위치설정 → 🔍인식테스트 → ▶시작");
            } else {
                s.stopBot("화면 캡처가 꺼져서 멈췄어요");
                s.hideMarkers();
                s.removeDebug();
                s.hidePanel();
                Toast.makeText(s, "계단봇: 화면 캡처가 꺼졌어요", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** MainActivity에서 설정 저장 시 호출 */
    void reloadSettings() {
        setInterval(Prefs.getInt(this, Prefs.INTERVAL, Prefs.D_INTERVAL));
    }

    // ───────────────────────── 공통 UI 도우미 ─────────────────────────

    private int dp(float v) {
        return Math.round(v * density);
    }

    private WindowManager.LayoutParams overlayLp(int w, int h, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        return lp;
    }

    private Button btn(String text, View.OnClickListener l) {
        Button b = new Button(ui);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(8), dp(7), dp(8), dp(7));
        b.setStateListAnimator(null);
        setBg(b, 0xFF3A3F4B);
        b.setOnClickListener(l);
        return b;
    }

    private void setBg(View v, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(8));
        v.setBackground(g);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(ui);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LinearLayout.LayoutParams weighted(int leftMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.leftMargin = dp(leftMarginDp);
        return p;
    }

    private LinearLayout.LayoutParams wrap(int leftMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = dp(leftMarginDp);
        return p;
    }

    private LinearLayout.LayoutParams fullWidth(int topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topMarginDp);
        return p;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void setStatus(String s) {
        if (statusTv != null) statusTv.setText(s);
    }

    private void postStatus(final String s) {
        main.post(() -> setStatus(s));
    }

    // ───────────────────────── 조작 패널 ─────────────────────────

    private void buildPanel() {
        panel = new LinearLayout(ui);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEE1E2128);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x55FFFFFF);
        panel.setBackground(bg);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));

        // 제목 줄 (끌어서 이동)
        LinearLayout top = row();
        titleTv = new TextView(ui);
        titleTv.setText("🪜 계단봇  ⠿");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(15);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setPadding(0, dp(4), 0, dp(4));
        titleTv.setOnTouchListener(new DragListener());
        top.addView(titleTv, weighted(0));
        top.addView(btn("—", v -> toggleMin()), wrap(4));
        top.addView(btn("✕", v -> closeAll()), wrap(4));
        panel.addView(top);

        body = new LinearLayout(ui);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout r1 = row();
        startBtn = btn("▶ 시작", v -> {
            if (running) stopBot("정지했어요 · " + steps + "칸");
            else startBot();
        });
        startBtn.setTextSize(15);
        dirBtn = btn("", v -> cycleDir());
        r1.addView(startBtn, weighted(0));
        r1.addView(dirBtn, weighted(6));
        body.addView(r1, fullWidth(6));

        speedTv = new TextView(ui);
        speedTv.setTextColor(0xFFDDE3EE);
        speedTv.setTextSize(12);
        body.addView(speedTv, fullWidth(8));

        LinearLayout r2 = row();
        r2.addView(btn("🐢", v -> setInterval(intervalMs + 10)), wrap(0));
        speedBar = new SeekBar(ui);
        speedBar.setMax(Prefs.MAX_INTERVAL - Prefs.MIN_INTERVAL);
        speedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && !settingBar) setInterval(Prefs.MAX_INTERVAL - progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
            }
        });
        r2.addView(speedBar, weighted(2));
        r2.addView(btn("🐇", v -> setInterval(intervalMs - 10)), wrap(2));
        body.addView(r2, fullWidth(2));

        LinearLayout r3 = row();
        calibBtn = btn("📍 위치설정", v -> toggleCalib());
        testBtn = btn("🔍 인식테스트", v -> runTest());
        r3.addView(calibBtn, weighted(0));
        r3.addView(testBtn, weighted(6));
        body.addView(r3, fullWidth(6));

        statusTv = new TextView(ui);
        statusTv.setTextColor(0xFFB8C0CC);
        statusTv.setTextSize(12);
        statusTv.setMaxLines(6);
        body.addView(statusTv, fullWidth(8));

        panel.addView(body);
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updatePanelRect());
    }

    private void updatePanelRect() {
        if (!panelShown || panel == null) {
            panelRect = null;
            return;
        }
        int[] loc = new int[2];
        panel.getLocationOnScreen(loc);
        float pad = dp(6);
        panelRect = new float[]{loc[0] - pad, loc[1] - pad,
                loc[0] + panel.getWidth() + pad, loc[1] + panel.getHeight() + pad};
    }

    private void showPanel() {
        if (wm == null) return;
        if (panel == null) buildPanel();
        if (!panelShown) {
            panelLp = overlayLp(dp(250), ViewGroup.LayoutParams.WRAP_CONTENT, true);
            panelLp.x = Prefs.getInt(this, "panelX", dp(8));
            panelLp.y = Prefs.getInt(this, "panelY", dp(60));
            try {
                wm.addView(panel, panelLp);
                panelShown = true;
                panel.postDelayed(this::updatePanelRect, 200);
            } catch (Exception e) {
                toast("패널을 띄우지 못했어요: " + e.getMessage());
            }
        }
        refreshUi();
    }

    private void hidePanel() {
        if (panelShown) {
            try {
                wm.removeView(panel);
            } catch (Exception ignored) {
            }
            panelShown = false;
            panelRect = null;
        }
    }

    private void refreshUi() {
        if (panel == null) return;
        startBtn.setText(running ? "■ 정지" : "▶ 시작");
        setBg(startBtn, running ? 0xFFD84343 : 0xFF2E9E5B);
        dirBtn.setText(dirLabel());
        calibBtn.setText(calibrating ? "✔ 위치저장" : "📍 위치설정");
        setBg(calibBtn, calibrating ? 0xFFB8860B : 0xFF3A3F4B);
        settingBar = true;
        speedBar.setProgress(Prefs.MAX_INTERVAL - intervalMs);
        settingBar = false;
        speedTv.setText(String.format(java.util.Locale.KOREA,
                "속도: %dms 간격 (누르는 속도 초당 %.1f칸)", intervalMs, 1000f / intervalMs));
        body.setVisibility(minimized ? View.GONE : View.VISIBLE);
        titleTv.setText(running ? "🪜 계단봇 ● " + steps : "🪜 계단봇  ⠿");
    }

    private String dirLabel() {
        int f = facing;
        return f == 0 ? "방향: 자동" : f == StairDetector.LEFT ? "방향: ←" : "방향: →";
    }

    private void cycleDir() {
        if (running) {
            toast("실행 중에는 바꿀 수 없어요");
            return;
        }
        int f = facing;
        facing = f == 0 ? StairDetector.LEFT : f == StairDetector.LEFT ? StairDetector.RIGHT : 0;
        setStatus("캐릭터가 지금 바라보는 방향을 골라주세요.\n자동 = 첫 계단 방향을 보고 있다고 가정 (게임 시작 직후용)");
        refreshUi();
    }

    private void setInterval(int v) {
        intervalMs = Prefs.clamp(v, Prefs.MIN_INTERVAL, Prefs.MAX_INTERVAL);
        Prefs.putInt(this, Prefs.INTERVAL, intervalMs);
        refreshUi();
    }

    private void toggleMin() {
        minimized = !minimized;
        refreshUi();
    }

    private void closeAll() {
        stopBot("정지");
        if (calibrating) toggleCalib();
        CaptureService.stopNow();
    }

    private final class DragListener implements View.OnTouchListener {
        private float downX, downY;
        private int startX, startY;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = panelLp.x;
                    startY = panelLp.y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    panelLp.x = startX + Math.round(e.getRawX() - downX);
                    panelLp.y = startY + Math.round(e.getRawY() - downY);
                    try {
                        wm.updateViewLayout(panel, panelLp);
                    } catch (Exception ignored) {
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    Prefs.putInt(BotService.this, "panelX", panelLp.x);
                    Prefs.putInt(BotService.this, "panelY", panelLp.y);
                    panel.postDelayed(BotService.this::updatePanelRect, 150);
                    return true;
                default:
                    return false;
            }
        }
    }

    // ───────────────────────── 위치 마커 ─────────────────────────

    private void ensureMarkers() {
        if (markers != null) return;
        DisplayMetrics m = Util.realMetrics(this);
        float w = m.widthPixels, h = m.heightPixels;
        markers = new Marker[4];
        markers[M_ANCHOR] = new Marker("a", "발판", 0xFFFFD600, w * 0.50f, h * 0.62f);
        markers[M_NEXT] = new Marker("n", "다음계단", 0xFF00E5FF, w * 0.60f, h * 0.62f - w * 0.07f);
        markers[M_CLIMB] = new Marker("c", "오르기", 0xFF00E676, w * 0.80f, h * 0.88f);
        markers[M_TURN] = new Marker("t", "방향전환", 0xFFFF4081, w * 0.20f, h * 0.88f);
    }

    private void showMarkers() {
        ensureMarkers();
        for (Marker mk : markers) mk.show();
    }

    private void hideMarkers() {
        if (markers == null) return;
        for (Marker mk : markers) mk.hide();
    }

    private void toggleCalib() {
        if (!calibrating) {
            if (running) {
                toast("먼저 정지해 주세요");
                return;
            }
            calibrating = true;
            removeDebug();
            showMarkers();
            setStatus("마커를 끌어서 맞춰주세요 (십자 중심 기준)\n"
                    + "노랑 발판 = 캐릭터가 서 있는 계단 (발 아래 보이는 부분)\n"
                    + "하늘 다음계단 = 바로 위 계단의 같은 부분\n"
                    + "초록 = 오르기 버튼 · 분홍 = 방향전환 버튼");
        } else {
            calibrating = false;
            hideMarkers();
            setStatus("위치 저장 완료! 🔍인식테스트로 확인해 보세요");
        }
        refreshUi();
    }

    private final class Marker {
        final String key;
        final View view;
        final WindowManager.LayoutParams lp;
        final int size;
        float cx, cy;
        int offX, offY;
        boolean shown;

        Marker(String key, String label, int color, float defX, float defY) {
            this.key = key;
            this.size = dp(64);
            this.cx = Prefs.getFloat(BotService.this, key + "x", defX);
            this.cy = Prefs.getFloat(BotService.this, key + "y", defY);
            this.view = new MarkerView(ui, color, label, density);
            this.lp = overlayLp(size, size, true);
            view.setOnTouchListener(new View.OnTouchListener() {
                float downX, downY;
                int sx, sy;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = e.getRawX();
                            downY = e.getRawY();
                            sx = lp.x;
                            sy = lp.y;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            lp.x = sx + Math.round(e.getRawX() - downX);
                            lp.y = sy + Math.round(e.getRawY() - downY);
                            update();
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            cx = lp.x + offX + size / 2f;
                            cy = lp.y + offY + size / 2f;
                            Prefs.putFloat(BotService.this, Marker.this.key + "x", cx);
                            Prefs.putFloat(BotService.this, Marker.this.key + "y", cy);
                            return true;
                        default:
                            return false;
                    }
                }
            });
        }

        void applyPos() {
            lp.x = Math.round(cx - size / 2f) - offX;
            lp.y = Math.round(cy - size / 2f) - offY;
        }

        void update() {
            if (!shown) return;
            try {
                wm.updateViewLayout(view, lp);
            } catch (Exception ignored) {
            }
        }

        void show() {
            if (shown) return;
            offX = 0;
            offY = 0;
            applyPos();
            try {
                wm.addView(view, lp);
                shown = true;
            } catch (Exception e) {
                return;
            }
            // 창 좌표와 실제 화면 좌표가 어긋나는 기기 보정
            view.post(() -> {
                if (!shown) return;
                int[] loc = new int[2];
                view.getLocationOnScreen(loc);
                offX = loc[0] - lp.x;
                offY = loc[1] - lp.y;
                if (offX != 0 || offY != 0) {
                    applyPos();
                    update();
                }
            });
        }

        void hide() {
            if (!shown) return;
            try {
                wm.removeView(view);
            } catch (Exception ignored) {
            }
            shown = false;
        }
    }

    private static final class MarkerView extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rr = new RectF();
        private final String label;
        private final float d;

        MarkerView(Context c, int color, String label, float density) {
            super(c);
            this.label = label;
            this.d = density;
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2.5f * d);
            ring.setColor(color);
            shadow.setStyle(Paint.Style.STROKE);
            shadow.setStrokeWidth(5f * d);
            shadow.setColor(0x99000000);
            line.setStrokeWidth(1.5f * d);
            line.setColor(color);
            fill.setColor(color);
            text.setColor(Color.BLACK);
            text.setTextSize(10 * d);
            text.setTextAlign(Paint.Align.CENTER);
            text.setFakeBoldText(true);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = 11 * d, arm = 18 * d;
            c.drawCircle(cx, cy, r, shadow);
            c.drawCircle(cx, cy, r, ring);
            c.drawLine(cx - arm, cy, cx - 3 * d, cy, line);
            c.drawLine(cx + 3 * d, cy, cx + arm, cy, line);
            c.drawLine(cx, cy + 3 * d, cx, cy + arm, line);
            c.drawLine(cx, cy - 3 * d, cx, cy - arm, line);
            c.drawCircle(cx, cy, 1.5f * d, fill);
            float tw = text.measureText(label) + 8 * d;
            rr.set(cx - tw / 2f, 0, cx + tw / 2f, 13 * d);
            c.drawRoundRect(rr, 6 * d, 6 * d, fill);
            c.drawText(label, cx, 10 * d, text);
        }
    }

    // ───────────────────────── 인식 테스트 / 디버그 표시 ─────────────────────────

    private StairDetector makeDetector() {
        ensureMarkers();
        Marker a = markers[M_ANCHOR], n = markers[M_NEXT];
        float dx = Math.abs(n.cx - a.cx), dy = a.cy - n.cy;
        if (dx < 4 || dy < 4) {
            setStatus("⚠ 하늘색 '다음계단' 마커를 노란 '발판' 마커의 왼쪽 위 또는 오른쪽 위 계단에 놓아주세요");
            return null;
        }
        return new StairDetector(a.cx, a.cy, dx, dy,
                Prefs.getInt(this, Prefs.MAX_DIST, Prefs.D_MAX_DIST),
                Prefs.getInt(this, Prefs.MIN_GAP, Prefs.D_MIN_GAP));
    }

    private void runTest() {
        if (!CaptureService.running) {
            toast("먼저 계단봇 앱에서 '화면 캡처 시작'을 눌러주세요");
            return;
        }
        if (running) {
            toast("실행 중에는 테스트할 수 없어요");
            return;
        }
        final StairDetector det = makeDetector();
        if (det == null) return;
        updatePanelRect();
        det.setExclude(panelRect);
        hideMarkers();   // 마커가 캡처 화면에 찍히지 않도록 잠깐 숨김
        removeDebug();
        setStatus("인식 중…");
        final long notBefore = SystemClock.uptimeMillis() + 200;
        CaptureService.wantFrames = true;
        new Thread(() -> {
            StairDetector.Result r = null;
            try {
                r = CaptureService.withFrame(notBefore, 1500, f -> det.trace(f, 12));
            } catch (InterruptedException ignored) {
            } finally {
                if (!running) CaptureService.wantFrames = false;
            }
            final StairDetector.Result res = r;
            main.post(() -> {
                if (res == null) {
                    setStatus("화면을 못 받았어요. 앱에서 화면 캡처를 다시 시작해 보세요.");
                    if (calibrating) showMarkers();
                    return;
                }
                showDebug(det, res);
                StringBuilder sb = new StringBuilder();
                if (res.count == 0) {
                    sb.append("❌ 계단 인식 실패: ").append(res.stop)
                            .append("\n빨간 원 = 확인한 자리. 마커 위치를 다시 맞춰보세요.");
                } else {
                    sb.append("✅ ").append(res.count).append("칸 인식: ").append(res.arrows());
                    if (res.best[0] >= 0) {
                        sb.append("\n첫 칸 오차 ").append(res.best[0]).append(" / 반대쪽 ")
                                .append(res.other[0] >= StairDetector.OUT ? "화면밖" : String.valueOf(res.other[0]));
                    }
                    if (!"OK".equals(res.stop)) sb.append("\n멈춘 이유: ").append(res.stop);
                    sb.append("\n초록 점이 실제 계단 위에 찍혔는지 보세요.");
                }
                setStatus(sb.toString());
            });
        }, "StairTest").start();
    }

    private void showDebug(StairDetector det, StairDetector.Result r) {
        removeDebug();
        debugView = new DebugView(ui, det.anchorX(), det.anchorY(), r, density);
        try {
            wm.addView(debugView, overlayLp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, false));
        } catch (Exception e) {
            debugView = null;
            return;
        }
        main.postDelayed(removeDebugTask, 3000);
    }

    private void removeDebug() {
        main.removeCallbacks(removeDebugTask);
        if (debugView != null) {
            try {
                wm.removeView(debugView);
            } catch (Exception ignored) {
            }
            debugView = null;
            if (calibrating && !running) showMarkers();
        }
    }

    private static final class DebugView extends View {
        private final float ax, ay, d;
        private final StairDetector.Result r;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] loc = new int[2];

        DebugView(Context c, float ax, float ay, StairDetector.Result r, float density) {
            super(c);
            this.ax = ax;
            this.ay = ay;
            this.r = r;
            this.d = density;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3 * d);
            t.setColor(Color.WHITE);
            t.setTextSize(13 * d);
            t.setFakeBoldText(true);
            t.setTextAlign(Paint.Align.CENTER);
            t.setShadowLayer(3 * d, 0, 0, Color.BLACK);
        }

        @Override
        protected void onDraw(Canvas c) {
            getLocationOnScreen(loc);
            float ox = -loc[0], oy = -loc[1];
            p.setColor(0xFFFFD600);
            c.drawCircle(ax + ox, ay + oy, 11 * d, p);
            for (int i = 0; i < r.count; i++) {
                p.setColor(r.guessed[i] ? 0xFF40C4FF : 0xFF00E676);
                c.drawCircle(r.xs[i] + ox, r.ys[i] + oy, 9 * d, p);
                c.drawText(String.valueOf(i + 1), r.xs[i] + ox, r.ys[i] + oy - 13 * d, t);
            }
            if (r.failLX >= 0) {
                p.setColor(0xFFFF1744);
                c.drawCircle(r.failLX + ox, r.failLY + oy, 9 * d, p);
                c.drawCircle(r.failRX + ox, r.failRY + oy, 9 * d, p);
            }
        }
    }

    // ───────────────────────── 봇 실행 ─────────────────────────

    private void startBot() {
        if (!CaptureService.running) {
            toast("먼저 계단봇 앱에서 '화면 캡처 시작'을 눌러주세요");
            Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        }
        if (calibrating) toggleCalib();
        removeDebug();
        hideMarkers();
        final StairDetector det = makeDetector();
        if (det == null) return;
        final float cX = markers[M_CLIMB].cx, cY = markers[M_CLIMB].cy;
        final float tX = markers[M_TURN].cx, tY = markers[M_TURN].cy;
        final int tapDur = Prefs.clamp(Prefs.getInt(this, Prefs.TAP_DUR, Prefs.D_TAP_DUR), 5, 200);
        final int batch = Prefs.clamp(Prefs.getInt(this, Prefs.BATCH, Prefs.D_BATCH), 1, 10);
        final int settle = Prefs.clamp(Prefs.getInt(this, Prefs.SETTLE, Prefs.D_SETTLE), 0, 1000);
        final int target = Math.max(0, Prefs.getInt(this, Prefs.TARGET, Prefs.D_TARGET));
        final int failStop = Prefs.clamp(Prefs.getInt(this, Prefs.FAIL_STOP, Prefs.D_FAIL_STOP), 300, 10000);

        steps = 0;
        running = true;
        CaptureService.wantFrames = true;
        setStatus("시작! (정지하려면 ■ 정지)");
        refreshUi();
        Thread t = new Thread(() -> botLoop(det, cX, cY, tX, tY, tapDur, batch, settle, target, failStop), "StairBot");
        botThread = t;
        t.start();
    }

    private void stopBot(String msg) {
        running = false;
        CaptureService.wantFrames = false;
        Thread t = botThread;
        botThread = null;
        if (t != null) t.interrupt();
        setStatus(msg);
        refreshUi();
    }

    /** 봇 스레드가 스스로 끝났을 때 (목표 달성 / 인식 실패) */
    private void finishFromThread(final Thread self, final String msg, final boolean resetDir) {
        main.post(() -> {
            if (botThread != self) return;  // 그 사이 사용자가 정지/재시작함
            if (resetDir) facing = 0;
            stopBot(msg);
        });
    }

    private void botLoop(StairDetector det, float cX, float cY, float tX, float tY,
                         int tapDur, int batch, int settle, int target, int failStop) {
        final Thread self = Thread.currentThread();
        final StepPlanner planner = new StepPlanner();
        final int look = Math.max(10, batch + 6);
        int fac = facing;
        long lastOk = SystemClock.uptimeMillis();
        long notBefore = lastOk + 200;   // 마커/디버그가 사라진 뒤의 화면부터
        String endMsg = null;
        boolean resetDir = false;
        long lastUi = 0;
        int rejected = 0;
        try {
            while (running) {
                det.setExclude(panelRect);
                StairDetector.Result r = CaptureService.withFrame(notBefore, 600,
                        f -> det.trace(f, look, planner.prior(), planner.priorCount()));
                int[] plan = planner.take(r, batch);
                long now = SystemClock.uptimeMillis();
                if (plan.length == 0) {
                    if (now - lastOk > failStop) {
                        endMsg = "계단을 못 찾아서 멈췄어요 (게임오버?) · " + steps + "칸"
                                + (r != null && r.stop.length() > 0 ? "\n" + r.stop : "");
                        resetDir = true;
                        break;
                    }
                    notBefore = now + 30;
                    continue;
                }
                if (r.measured > 0) lastOk = now;

                for (int i = 0; i < plan.length && running; i++) {
                    int side = plan[i];
                    if (fac == 0) fac = side;          // 자동: 첫 계단 쪽을 보고 있다고 가정
                    boolean turn = side != fac;
                    fac = side;
                    facing = fac;
                    long t0 = SystemClock.uptimeMillis();
                    boolean accepted = turn ? tap(tX, tY, tapDur) : tap(cX, cY, tapDur);
                    if (!accepted && ++rejected >= 3) {
                        endMsg = "자동 터치가 거부됐어요. 접근성 권한(계단봇)을 껐다 켜 보세요.";
                        break;
                    }
                    steps++;
                    if (target > 0 && steps >= target) {
                        endMsg = "🎉 목표 " + target + "칸 달성!";
                        break;
                    }
                    long wait = intervalMs - (SystemClock.uptimeMillis() - t0);
                    if (wait > 0) Thread.sleep(wait);
                }
                if (endMsg != null) break;
                notBefore = SystemClock.uptimeMillis() + settle;

                long n2 = SystemClock.uptimeMillis();
                if (n2 - lastUi > 250) {
                    lastUi = n2;
                    final String s = "실행 중 · " + steps + "칸 · 바라보는 방향 " + (fac == StairDetector.LEFT ? "←" : "→");
                    main.post(() -> {
                        setStatus(s);
                        refreshUi();
                    });
                }
            }
        } catch (InterruptedException ignored) {
            return;  // 사용자가 정지
        }
        if (endMsg != null) finishFromThread(self, endMsg, resetDir);
    }

    /** 화면 좌표 (x, y)를 durMs 동안 누른다. 완료될 때까지 기다림. @return 시스템이 터치를 받아들였는지 */
    private boolean tap(float x, float y, int durMs) throws InterruptedException {
        Handler h = gestureHandler;
        if (h == null) return false;
        Path path = new Path();
        path.moveTo(Math.max(0, x), Math.max(0, y));
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, durMs))
                .build();
        final CountDownLatch latch = new CountDownLatch(1);
        boolean accepted = dispatchGesture(g, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription d) {
                latch.countDown();
            }

            @Override
            public void onCancelled(GestureDescription d) {
                latch.countDown();
            }
        }, h);
        if (!accepted) return false;
        latch.await(durMs + 400L, TimeUnit.MILLISECONDS);
        return true;
    }
}
