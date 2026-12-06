package kr.stairbot;

import java.util.Arrays;

/**
 * 무한의 계단 계단 인식기 (안드로이드 의존성 없음).
 *
 * 원리
 *  - 캐릭터가 서 있는 계단(발판)의 화면 위치 A, 바로 다음 계단까지의 간격 (dx, dy)를 사용자가 한 번 맞춰 둔다.
 *  - 다음 계단은 항상 (x - dx, y - dy) [왼쪽 위] 또는 (x + dx, y - dy) [오른쪽 위] 둘 중 하나에 있다.
 *  - 두 후보 지점의 작은 색상 패치를 "지금 서 있는 계단"의 패치와 비교해서 더 비슷한 쪽을 계단으로 판단한다.
 *  - 찾은 계단을 새 기준으로 삼아 위로 여러 칸을 한 번에 추적한다.
 * 색을 미리 정해 두지 않고 매 프레임 발판 색을 기준으로 삼기 때문에 배경/계단 테마가 바뀌어도 동작한다.
 */
public final class StairDetector {

    /** 화면 좌표로 RGB(0xRRGGBB)를 돌려주는 픽셀 공급자. */
    public interface PixelSource {
        int width();
        int height();
        int rgb(int x, int y);
    }

    public static final int LEFT = -1;
    public static final int RIGHT = 1;
    /** 후보가 화면 밖일 때 쓰는 큰 거리 값 */
    public static final int OUT = 100000;

    public static final class Result {
        public int count;
        public final int[] sides;
        public final float[] xs, ys;
        public final int[] best, other;
        /** 직접 보지 못하고 기억/추론으로 채운 칸 */
        public final boolean[] guessed;
        /** 화면에서 직접 확인한 칸 수 */
        public int measured;
        public String stop = "";
        public float failLX = -1, failLY, failRX, failRY;

        Result(int n) {
            sides = new int[n];
            xs = new float[n];
            ys = new float[n];
            best = new int[n];
            other = new int[n];
            guessed = new boolean[n];
        }

        public String arrows() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < count; i++) sb.append(sides[i] == LEFT ? '←' : '→');
            return sb.toString();
        }
    }

    private static final int GX = 5, GY = 3, N = GX * GY;
    /** 패치 15점 중 가장 비슷한 10점만 평균 (캐릭터/펫이 일부 가려도 버티도록) */
    private static final int KEEP = 10;

    private final float ax, ay, dx, dy, rx, ry;
    private final int maxDist, minGap;
    private final int[] ref = new int[N], pl = new int[N], pr = new int[N], pm = new int[N], tmp = new int[N];
    /** 이전 프레임에서 본 '깨끗한' 계단 모양. 발판이 캐릭터/펫에 가려졌을 때 보조 기준으로 쓴다. */
    private final int[] memRef = new int[N];
    private boolean hasMem;
    /** 읽지 말아야 할 영역 (조작 패널 위치) {left, top, right, bottom} */
    private volatile float[] exclude;

    /**
     * @param ax,ay   캐릭터가 서 있는 계단 위의 기준점(화면 좌표)
     * @param dx,dy   다음 계단 같은 지점까지의 가로/세로 간격 (dy는 위쪽이 양수)
     * @param maxDist 이 값보다 다르면 "계단 아님"
     * @param minGap  좌/우 후보의 차이가 이보다 작으면 "판단 불가"
     */
    public StairDetector(float ax, float ay, float dx, float dy, int maxDist, int minGap) {
        this.ax = ax;
        this.ay = ay;
        this.dx = dx;
        this.dy = dy;
        this.maxDist = maxDist;
        this.minGap = minGap;
        this.rx = Math.max(1f, dx * 0.30f);
        this.ry = Math.max(1f, dy * 0.18f);
    }

    public float anchorX() { return ax; }
    public float anchorY() { return ay; }

    public Result trace(PixelSource src, int lookahead) {
        return trace(src, lookahead, null, 0);
    }

    /**
     * @param prior  이전 프레임에서 멀리까지 읽어 둔 방향들 (없으면 null). 가까운 계단이 캐릭터/펫에
     *               가려졌을 때 보충용으로만 쓴다.
     */
    public Result trace(PixelSource src, int lookahead, int[] prior, int priorN) {
        Result r = new Result(Math.max(1, lookahead));
        if (!inBounds(src, ax, ay)) {
            r.stop = "발판 마커가 화면 가장자리에 있거나 패널에 가려져 있어요";
            return r;
        }
        sample(src, ax, ay, ref);
        float cx = ax, cy = ay;
        int guessRun = 0;
        while (r.count < r.sides.length) {
            int k = r.count;
            float ny = cy - dy, lx = cx - dx, rxp = cx + dx;
            boolean okL = inBounds(src, lx, ny), okR = inBounds(src, rxp, ny);
            if (!okL && !okR) {
                r.stop = "화면 끝까지 읽음";
                break;
            }
            int dL = okL ? match(sample(src, lx, ny, pl)) : OUT;
            int dR = okR ? match(sample(src, rxp, ny, pr)) : OUT;
            int b = Math.min(dL, dR), o = Math.max(dL, dR);
            int side = dL <= dR ? LEFT : RIGHT;
            int pri = (prior != null && k < priorN) ? prior[k] : 0;
            String why = null;
            if (b > maxDist) why = "계단처럼 보이는 곳이 없음 (오차 " + b + ")";
            else if (o >= OUT && b * 2 > maxDist) why = "화면 가장자리라 확실하지 않음 (오차 " + b + ")";
            else if (o - b < minGap) why = "왼쪽/오른쪽 구분이 안 됨 (차이 " + (o - b) + ")";

            if (why == null) {
                if (pri != 0 && pri != side && o - b < minGap * 2) {
                    // 확신이 약한데 멀리서 깨끗하게 봤던 기억과 다르면 기억을 따른다 (가림 대비)
                    cx = pri == LEFT ? lx : rxp;
                    cy = ny;
                    add(r, pri, cx, cy, -1, -1, true);
                    guessRun++;
                } else {
                    cx = side == LEFT ? lx : rxp;
                    cy = ny;
                    add(r, side, cx, cy, b, o, false);
                    // 방금 찾은 계단(가려지지 않은 깨끗한 계단)을 다음 비교 기준으로
                    System.arraycopy(side == LEFT ? pl : pr, 0, ref, 0, N);
                    guessRun = 0;
                }
                continue;
            }
            // 이번 칸을 못 읽음 → (1) 이전 프레임 기억으로 보충 (연속 2칸까지)
            if (pri != 0 && guessRun < 2) {
                cx = pri == LEFT ? lx : rxp;
                cy = ny;
                add(r, pri, cx, cy, -1, -1, true);
                guessRun++;
                continue;
            }
            // (2) 두 칸 위를 본다: 맨 왼쪽(←←) / 맨 오른쪽(→→)에 계단이 있으면 확정, 가운데면 판단 불가
            if (r.count + 2 <= r.sides.length) {
                int two = twoLevel(src, cx, cy);
                if (two != 0) {
                    add(r, two, cx + two * dx, cy - dy, -1, -1, true);
                    cx += two * 2 * dx;
                    cy -= 2 * dy;
                    add(r, two, cx, cy, -1, -1, false);
                    guessRun = 0;
                    continue;
                }
            }
            r.stop = why;
            setFail(r, lx, rxp, ny);
            break;
        }
        if (r.count == r.sides.length) r.stop = "OK";
        if (r.measured > 0) {
            System.arraycopy(ref, 0, memRef, 0, N);
            hasMem = true;
        }
        return r;
    }

    private static void add(Result r, int side, float x, float y, int b, int o, boolean guessed) {
        int i = r.count++;
        r.sides[i] = side;
        r.xs[i] = x;
        r.ys[i] = y;
        r.best[i] = b;
        r.other[i] = o;
        r.guessed[i] = guessed;
        if (!guessed) r.measured++;
    }

    /** 현재 계단 기준 두 칸 위 세 후보(왼왼/가운데/오오) 중 계단 찾기. ←← 이면 LEFT, →→ 이면 RIGHT, 모르면 0 */
    private int twoLevel(PixelSource src, float cx, float cy) {
        float y2 = cy - 2 * dy;
        float xl = cx - 2 * dx, xr = cx + 2 * dx;
        int dl = inBounds(src, xl, y2) ? match(sample(src, xl, y2, pl)) : OUT;
        int dm = inBounds(src, cx, y2) ? match(sample(src, cx, y2, pm)) : OUT;
        int dr = inBounds(src, xr, y2) ? match(sample(src, xr, y2, pr)) : OUT;
        int min = Math.min(dl, Math.min(dm, dr));
        int second = dl == min ? Math.min(dm, dr) : dm == min ? Math.min(dl, dr) : Math.min(dl, dm);
        if (min > maxDist || second - min < minGap) return 0;
        if (second >= OUT && min * 2 > maxDist) return 0;
        if (min == dm) return 0;
        if (min == dl) {
            System.arraycopy(pl, 0, ref, 0, N);
            return LEFT;
        }
        System.arraycopy(pr, 0, ref, 0, N);
        return RIGHT;
    }

    /** 기억해 둔 계단 모양을 지운다 (새 게임 시작 시). */
    public void forget() {
        hasMem = false;
    }

    private int match(int[] cand) {
        int d = dist(ref, cand);
        if (hasMem) d = Math.min(d, dist(memRef, cand));
        return d;
    }

    private static void setFail(Result r, float lx, float rx, float y) {
        r.failLX = lx;
        r.failLY = y;
        r.failRX = rx;
        r.failRY = y;
    }

    /** 조작 패널처럼 캡처에 찍히지만 게임 화면이 아닌 영역을 지정 (null = 없음) */
    public void setExclude(float[] rect) {
        exclude = rect;
    }

    private boolean inBounds(PixelSource s, float cx, float cy) {
        if (cx - rx < 0 || cx + rx > s.width() - 1 || cy - ry < 0 || cy + ry > s.height() - 1) return false;
        float[] e = exclude;
        if (e != null && cx + rx >= e[0] && cx - rx <= e[2] && cy + ry >= e[1] && cy - ry <= e[3]) return false;
        return true;
    }

    private int[] sample(PixelSource s, float cx, float cy, int[] out) {
        int idx = 0;
        float hx = (GX - 1) / 2f, hy = (GY - 1) / 2f;
        for (int j = 0; j < GY; j++) {
            float oy = (j - hy) / hy * ry;
            for (int i = 0; i < GX; i++) {
                float ox = (i - hx) / hx * rx;
                out[idx++] = s.rgb(Math.round(cx + ox), Math.round(cy + oy));
            }
        }
        return out;
    }

    private int dist(int[] a, int[] b) {
        for (int i = 0; i < N; i++) {
            int x = a[i], y = b[i];
            tmp[i] = Math.abs(((x >> 16) & 0xff) - ((y >> 16) & 0xff))
                    + Math.abs(((x >> 8) & 0xff) - ((y >> 8) & 0xff))
                    + Math.abs((x & 0xff) - (y & 0xff));
        }
        Arrays.sort(tmp);
        int sum = 0;
        for (int i = 0; i < KEEP; i++) sum += tmp[i];
        return sum / KEEP;
    }
}
