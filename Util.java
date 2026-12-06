package kr.stairbot;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.util.DisplayMetrics;
import android.view.Display;

final class Util {
    private Util() {}

    /** 상태바/내비게이션바를 포함한 실제 화면 크기 (터치 좌표와 같은 기준) */
    @SuppressWarnings("deprecation")
    static DisplayMetrics realMetrics(Context c) {
        DisplayMetrics m = new DisplayMetrics();
        DisplayManager dm = c.getSystemService(DisplayManager.class);
        Display d = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (d != null) d.getRealMetrics(m);
        else m.setTo(c.getResources().getDisplayMetrics());
        return m;
    }
}
