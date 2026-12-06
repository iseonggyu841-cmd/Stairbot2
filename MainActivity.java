package kr.stairbot;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 7;
    private static final int REQ_NOTI = 8;

    private TextView a11yStatus, notiStatus, capStatus;
    private float density;

    private static final String[][] FIELDS = {
            // key, 라벨, 설명
            {Prefs.INTERVAL, "탭 간격 ms (속도)", "작을수록 빠름. 패널 슬라이더와 같은 값 (30~400)"},
            {Prefs.BATCH, "한 번에 누를 칸 수", "화면을 한 번 볼 때마다 연속으로 누를 칸 수 (1~10)"},
            {Prefs.SETTLE, "화면 안정 대기 ms", "누른 뒤 화면 이동이 끝날 때까지 기다리는 시간. 오인식이 잦으면 늘리기"},
            {Prefs.TAP_DUR, "버튼 누름 시간 ms", "게임이 터치를 가끔 무시하면 늘리기 (기본 25)"},
            {Prefs.MAX_DIST, "인식 허용 오차", "클수록 관대함. 계단을 못 찾으면 올리고, 엉뚱한 곳을 찍으면 내리기"},
            {Prefs.MIN_GAP, "좌/우 구분 최소 차이", "왼쪽·오른쪽 후보가 이만큼은 달라야 확정"},
            {Prefs.FAIL_STOP, "인식 실패 시 정지 ms", "이 시간 동안 계단을 못 찾으면 자동 정지 (게임오버 감지)"},
            {Prefs.TARGET, "목표 칸 수 (0=무제한)", "이만큼 오르면 자동 정지"},
            {Prefs.SCALE, "캡처 해상도 %", "25~100. 낮을수록 가벼움. 다음 '화면 캡처 시작'부터 적용"},
    };
    private static final int[] DEFAULTS = {
            Prefs.D_INTERVAL, Prefs.D_BATCH, Prefs.D_SETTLE, Prefs.D_TAP_DUR, Prefs.D_MAX_DIST,
            Prefs.D_MIN_GAP, Prefs.D_FAIL_STOP, Prefs.D_TARGET, Prefs.D_SCALE
    };
    private final EditText[] edits = new EditText[FIELDS.length];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFFF5F6F8);
        sv.setClipToPadding(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(32));
        sv.addView(root);

        TextView title = text("🪜 무한의 계단 자동 오르기", 22, 0xFF111418);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        root.addView(text("화면에서 계단 위치를 읽어 '오르기 / 방향전환' 버튼을 자동으로 눌러요.", 14, 0xFF555B66), mt(4));

        // 1. 접근성
        LinearLayout c1 = card(root, "1. 접근성 권한 켜기 (자동 터치용)");
        a11yStatus = text("", 14, 0xFF333333);
        c1.addView(a11yStatus);
        c1.addView(button("접근성 설정 열기", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))), mt(8));
        c1.addView(text("설치된 앱(또는 다운로드한 앱) → 계단봇 → 사용 켜기.\n"
                + "스위치가 회색으로 잠겨 있으면 아래 버튼 → 오른쪽 위 ⋮ → '제한된 설정 허용' 후 다시 켜세요.", 13, 0xFF666C77), mt(8));
        c1.addView(button("앱 정보 열기 (제한된 설정 허용)", v -> {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
            startActivity(i);
        }), mt(6));

        // 2. 알림
        LinearLayout c2 = card(root, "2. 알림 허용 (선택)");
        notiStatus = text("", 14, 0xFF333333);
        c2.addView(notiStatus);
        c2.addView(button("알림 허용하기", v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);
        }), mt(8));

        // 3. 화면 캡처
        LinearLayout c3 = card(root, "3. 화면 캡처 시작 (계단 인식용)");
        capStatus = text("", 14, 0xFF333333);
        c3.addView(capStatus);
        c3.addView(button("▶ 화면 캡처 시작", v -> requestCapture()), mt(8));
        c3.addView(button("■ 캡처 중지", v -> {
            CaptureService.stopNow();
            v.postDelayed(this::refresh, 300);
        }), mt(6));
        c3.addView(text("'전체 화면 공유' 창이 뜨면 시작을 누르세요. 화면 내용은 휴대폰 밖으로 전송되지 않아요.", 13, 0xFF666C77), mt(8));

        // 4. 사용법
        LinearLayout c4 = card(root, "4. 게임에서 쓰는 법");
        c4.addView(text(
                "① 무한의 계단을 켜고 게임을 시작해 캐릭터가 첫 계단에 선 화면에서 멈춰요.\n"
                        + "② 떠 있는 패널의 📍위치설정 → 마커 4개를 끌어서 맞추기\n"
                        + "   · 노랑 '발판': 캐릭터가 서 있는 계단 (발 아래로 보이는 부분)\n"
                        + "   · 하늘 '다음계단': 바로 위 계단(왼쪽 위든 오른쪽 위든)의 같은 부분\n"
                        + "   · 초록 '오르기' / 분홍 '방향전환': 게임 버튼 위\n"
                        + "③ ✔위치저장 → 🔍인식테스트: 초록 점이 계단 위에 줄지어 찍히면 성공\n"
                        + "④ '방향' 버튼: 자동(게임 시작 직후) 또는 캐릭터가 지금 보는 방향(← / →)\n"
                        + "⑤ ▶시작. 🐢/🐇 또는 슬라이더로 속도 조절 (실행 중에도 됨)\n"
                        + "⑥ 패널은 제목을 끌어서 계단·버튼을 가리지 않는 위쪽 구석에 두세요.",
                14, 0xFF333333));

        // 고급 설정
        LinearLayout c5 = card(root, "고급 설정");
        for (int i = 0; i < FIELDS.length; i++) {
            TextView label = text(FIELDS[i][1], 14, 0xFF222222);
            label.setTypeface(Typeface.DEFAULT_BOLD);
            c5.addView(label, mt(i == 0 ? 0 : 10));
            c5.addView(text(FIELDS[i][2], 12, 0xFF777D88));
            EditText e = new EditText(this);
            e.setInputType(InputType.TYPE_CLASS_NUMBER);
            e.setSingleLine(true);
            e.setTextSize(15);
            edits[i] = e;
            c5.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button save = button("설정 저장", v -> saveSettings());
        Button reset = button("기본값으로", v -> {
            for (int i = 0; i < FIELDS.length; i++) edits[i].setText(String.valueOf(DEFAULTS[i]));
            saveSettings();
        });
        LinearLayout.LayoutParams w1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams w2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        w2.leftMargin = dp(8);
        btns.addView(save, w1);
        btns.addView(reset, w2);
        c5.addView(btns, mt(12));

        // 문제 해결
        LinearLayout c6 = card(root, "잘 안 될 때");
        c6.addView(text(
                "· 계단을 못 찾음 → 마커를 계단 한가운데(캐릭터·펫에 안 가려진 곳)로, '인식 허용 오차' 올리기\n"
                        + "· 첫 칸에서 바로 떨어짐 → '방향' 버튼을 반대로 바꾸기\n"
                        + "· 몇 칸 가다 떨어짐 → 속도를 낮추거나 '화면 안정 대기'를 늘리기\n"
                        + "· 버튼이 가끔 안 눌림 → '버튼 누름 시간' 40~60으로\n"
                        + "· 패널이 계단을 가리면 인식이 깨져요. 패널을 구석으로 옮기거나 — 로 접기",
                14, 0xFF333333));

        setContentView(sv);
        // Android 15+ 전체화면(edge-to-edge) 대응
        sv.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return insets;
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        for (int i = 0; i < FIELDS.length; i++) {
            edits[i].setText(String.valueOf(Prefs.getInt(this, FIELDS[i][0], DEFAULTS[i])));
        }
    }

    private void refresh() {
        boolean a11y = isA11yOn();
        a11yStatus.setText(a11y ? "✅ 켜짐" : "❌ 꺼짐 — 아래 버튼으로 켜주세요");
        boolean noti = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        notiStatus.setText(noti ? "✅ 허용됨" : "꺼짐 (없어도 동작하지만 캡처 알림이 안 보여요)");
        capStatus.setText(CaptureService.running ? "✅ 캡처 중 — 무한의 계단을 켜세요" : "⏸ 꺼짐");
    }

    private boolean isA11yOn() {
        if (BotService.instance != null) return true;
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (s == null) return false;
        ComponentName cn = new ComponentName(this, BotService.class);
        return s.contains(cn.flattenToString()) || s.contains(cn.flattenToShortString());
    }

    @SuppressWarnings("deprecation")
    private void requestCapture() {
        if (!isA11yOn()) {
            Toast.makeText(this, "먼저 1번 접근성 권한을 켜주세요", Toast.LENGTH_LONG).show();
            return;
        }
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        Intent i = Build.VERSION.SDK_INT >= 34
                ? mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : mpm.createScreenCaptureIntent();
        startActivityForResult(i, REQ_CAPTURE);
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "화면 캡처가 취소됐어요", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent s = new Intent(this, CaptureService.class)
                .putExtra(CaptureService.EXTRA_CODE, resultCode)
                .putExtra(CaptureService.EXTRA_DATA, data);
        startForegroundService(s);
        Toast.makeText(this, "캡처 시작! 이제 무한의 계단을 켜세요", Toast.LENGTH_LONG).show();
        capStatus.postDelayed(this::refresh, 500);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }

    private void saveSettings() {
        for (int i = 0; i < FIELDS.length; i++) {
            int v;
            try {
                v = Integer.parseInt(edits[i].getText().toString().trim());
            } catch (NumberFormatException e) {
                v = DEFAULTS[i];
            }
            String k = FIELDS[i][0];
            if (Prefs.INTERVAL.equals(k)) v = Prefs.clamp(v, Prefs.MIN_INTERVAL, Prefs.MAX_INTERVAL);
            else if (Prefs.BATCH.equals(k)) v = Prefs.clamp(v, 1, 10);
            else if (Prefs.SCALE.equals(k)) v = Prefs.clamp(v, 25, 100);
            else if (Prefs.TAP_DUR.equals(k)) v = Prefs.clamp(v, 5, 200);
            else if (Prefs.FAIL_STOP.equals(k)) v = Prefs.clamp(v, 300, 10000);
            else v = Math.max(0, v);
            Prefs.putInt(this, k, v);
            edits[i].setText(String.valueOf(v));
        }
        BotService s = BotService.instance;
        if (s != null) s.reloadSettings();
        Toast.makeText(this, "저장했어요", Toast.LENGTH_SHORT).show();
    }

    // ───────── UI 도우미 ─────────

    private int dp(float v) {
        return Math.round(v * density);
    }

    private LinearLayout.LayoutParams mt(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topDp);
        return p;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setStateListAnimator(null);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF3D6FE0);
        g.setCornerRadius(dp(10));
        b.setBackground(g);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout card(LinearLayout root, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setCornerRadius(dp(14));
        c.setBackground(g);
        TextView t = text(title, 17, 0xFF111418);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(t);
        LinearLayout.LayoutParams p = mt(14);
        View spacer = new View(this);
        c.addView(spacer, new LinearLayout.LayoutParams(1, dp(6)));
        root.addView(c, p);
        return c;
    }
}
