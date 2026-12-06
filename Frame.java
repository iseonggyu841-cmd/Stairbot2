package kr.stairbot;

/** 화면 캡처 한 장 (RGBA_8888). 화면 좌표로 픽셀을 읽을 수 있게 변환해 준다. */
final class Frame implements StairDetector.PixelSource {
    byte[] data;
    int length;
    int width, height;        // 캡처 이미지 크기
    int rowStride, pixelStride;
    int screenW, screenH;     // 실제 화면 크기
    long time;                // 도착 시각 (SystemClock.uptimeMillis)

    @Override
    public int width() {
        return screenW;
    }

    @Override
    public int height() {
        return screenH;
    }

    @Override
    public int rgb(int sx, int sy) {
        if (screenW <= 0 || screenH <= 0) return 0;
        int fx = (int) ((long) sx * width / screenW);
        int fy = (int) ((long) sy * height / screenH);
        if (fx < 0) fx = 0;
        else if (fx >= width) fx = width - 1;
        if (fy < 0) fy = 0;
        else if (fy >= height) fy = height - 1;
        int i = fy * rowStride + fx * pixelStride;
        if (i < 0 || i + 2 >= length) return 0;
        return ((data[i] & 0xff) << 16) | ((data[i + 1] & 0xff) << 8) | (data[i + 2] & 0xff);
    }
}
