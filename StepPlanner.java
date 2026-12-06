package kr.stairbot;

import java.util.Arrays;

/**
 * 한 화면에서 멀리까지 읽은 계단 방향을 기억해 두고(다음 화면의 보충용),
 * 이번에 실제로 누를 칸만 잘라서 돌려준다.
 */
public final class StepPlanner {
    private static final int[] EMPTY = new int[0];
    private final int[] queue = new int[256];
    private int qn;
    private int blind;

    public void reset() {
        qn = 0;
        blind = 0;
    }

    /** trace()에 넘길 이전 기억 */
    public int[] prior() {
        return queue;
    }

    public int priorCount() {
        return qn;
    }

    /** @return 지금 눌러야 할 방향들(LEFT/RIGHT). 비어 있으면 아무것도 누르지 않는다. */
    public int[] take(StairDetector.Result r, int batch) {
        if (r == null || r.count == 0) return EMPTY;
        if (r.measured == 0) {
            // 화면에서 하나도 직접 확인 못 하고 기억만으로 채움 → 연속 1번까지만 허용
            if (++blind > 1) return EMPTY;
        } else {
            blind = 0;
        }
        int exec = Math.min(Math.max(1, batch), r.count);
        qn = 0;
        for (int i = exec; i < r.count && qn < queue.length; i++) queue[qn++] = r.sides[i];
        return Arrays.copyOf(r.sides, exec);
    }
}
