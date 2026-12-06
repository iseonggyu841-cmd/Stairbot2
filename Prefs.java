package kr.stairbot;

import android.content.Context;
import android.content.SharedPreferences;

/** 설정 저장소 */
final class Prefs {
    private Prefs() {}

    static final String INTERVAL = "interval";     // 탭 간격(ms) = 속도
    static final String TAP_DUR = "tapDur";        // 버튼 누르고 있는 시간(ms)
    static final String BATCH = "batch";           // 한 번 볼 때 누를 칸 수
    static final String SETTLE = "settle";         // 누른 뒤 화면이 멈출 때까지 기다리는 시간(ms)
    static final String MAX_DIST = "maxDist";      // 인식 허용 오차
    static final String MIN_GAP = "minGap";        // 좌/우 구분 최소 차이
    static final String FAIL_STOP = "failStop";    // 계단을 못 찾으면 정지까지(ms)
    static final String TARGET = "target";         // 목표 칸 수 (0 = 무제한)
    static final String SCALE = "scale";           // 캡처 해상도(%)

    static final int D_INTERVAL = 90;
    static final int D_TAP_DUR = 25;
    static final int D_BATCH = 4;
    static final int D_SETTLE = 90;
    static final int D_MAX_DIST = 70;
    static final int D_MIN_GAP = 25;
    static final int D_FAIL_STOP = 1500;
    static final int D_TARGET = 0;
    static final int D_SCALE = 50;

    static final int MIN_INTERVAL = 30;
    static final int MAX_INTERVAL = 400;

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("stairbot", Context.MODE_PRIVATE);
    }

    static int getInt(Context c, String k, int def) {
        return sp(c).getInt(k, def);
    }

    static void putInt(Context c, String k, int v) {
        sp(c).edit().putInt(k, v).apply();
    }

    static float getFloat(Context c, String k, float def) {
        return sp(c).getFloat(k, def);
    }

    static void putFloat(Context c, String k, float v) {
        sp(c).edit().putFloat(k, v).apply();
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
