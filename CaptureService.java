package kr.stairbot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.widget.Toast;

import java.nio.ByteBuffer;

/**
 * 화면 캡처 전용 포그라운드 서비스 (MediaProjection).
 * Android 14+ 규칙: startForeground(type=mediaProjection) → getMediaProjection → registerCallback → createVirtualDisplay 순서.
 */
public class CaptureService extends Service {
    static final String ACTION_STOP = "kr.stairbot.STOP_CAPTURE";
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";
    private static final String CHANNEL = "capture";
    private static final int NOTI_ID = 1;

    static volatile boolean running;
    /** 봇/테스트가 프레임을 원할 때만 복사 (배터리 절약) */
    static volatile boolean wantFrames;
    static volatile CaptureService instance;

    static final Object LOCK = new Object();
    static final Frame FRAME = new Frame();

    interface FrameUser<T> {
        T use(Frame f);
    }

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    @SuppressWarnings("deprecation")
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundNow();

        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(EXTRA_DATA, Intent.class)
                : intent.getParcelableExtra(EXTRA_DATA);
        if (data == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        releaseCapture();
        try {
            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            projection = mpm.getMediaProjection(code, data);
        } catch (Exception e) {
            projection = null;
        }
        if (projection == null) {
            Toast.makeText(this, "화면 캡처 권한을 받지 못했어요", Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startCapture();
        } catch (Exception e) {
            Toast.makeText(this, "화면 캡처 시작 실패: " + e.getMessage(), Toast.LENGTH_LONG).show();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void startForegroundNow() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "화면 인식", NotificationManager.IMPORTANCE_LOW));

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, CaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("계단봇 화면 인식 켜짐")
                .setContentText("무한의 계단 화면에서 계단을 읽고 있어요")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat), "중지", stop).build())
                .setOngoing(true)
                .build();
        startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
    }

    private void startCapture() {
        DisplayMetrics m = Util.realMetrics(this);
        int sw = m.widthPixels, sh = m.heightPixels;
        int scale = Prefs.clamp(Prefs.getInt(this, Prefs.SCALE, Prefs.D_SCALE), 25, 100);
        int w = Math.max(2, (sw * scale / 100) & ~1);
        int h = Math.max(2, (sh * scale / 100) & ~1);

        synchronized (LOCK) {
            FRAME.data = null;
            FRAME.length = 0;
            FRAME.time = 0;
            FRAME.width = w;
            FRAME.height = h;
            FRAME.screenW = sw;
            FRAME.screenH = sh;
        }

        thread = new HandlerThread("capture");
        thread.start();
        Handler handler = new Handler(thread.getLooper());

        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onImage, handler);

        final MediaProjection p = projection;
        p.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                // 사용자가 상태바에서 공유를 끄거나 화면이 잠기면 호출됨
                main.post(() -> {
                    if (projection == p) {
                        projection = null;
                        stopSelf();
                    }
                });
            }
        }, handler);

        display = p.createVirtualDisplay("StairBot", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);

        instance = this;
        running = true;
        BotService.onCaptureState(true);
    }

    private void onImage(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null || !wantFrames) return;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer bb = plane.getBuffer();
            bb.rewind();
            synchronized (LOCK) {
                int n = bb.remaining();
                if (FRAME.data == null || FRAME.data.length < n) FRAME.data = new byte[n];
                bb.get(FRAME.data, 0, n);
                FRAME.length = n;
                FRAME.rowStride = plane.getRowStride();
                FRAME.pixelStride = plane.getPixelStride();
                FRAME.width = img.getWidth();
                FRAME.height = img.getHeight();
                FRAME.time = SystemClock.uptimeMillis();
                LOCK.notifyAll();
            }
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    /**
     * notBefore 이후에 도착한 프레임이 생길 때까지(최대 timeoutMs) 기다렸다가 user에게 넘긴다.
     * 시간이 지나도 새 프레임이 없으면 가장 최근 프레임을 쓴다. 프레임이 한 번도 없으면 null.
     */
    static <T> T withFrame(long notBefore, long timeoutMs, FrameUser<T> user) throws InterruptedException {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        synchronized (LOCK) {
            while (FRAME.data == null || FRAME.time < notBefore) {
                long left = deadline - SystemClock.uptimeMillis();
                if (left <= 0) break;
                LOCK.wait(left);
            }
            if (FRAME.data == null) return null;
            return user.use(FRAME);
        }
    }

    static void stopNow() {
        CaptureService s = instance;
        if (s != null) s.main.post(s::stopSelf);
    }

    private void releaseCapture() {
        running = false;
        if (display != null) {
            display.release();
            display = null;
        }
        if (reader != null) {
            reader.setOnImageAvailableListener(null, null);
            reader.close();
            reader = null;
        }
        MediaProjection p = projection;
        projection = null;
        if (p != null) {
            try {
                p.stop();
            } catch (Exception ignored) {
            }
        }
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
    }

    @Override
    public void onDestroy() {
        releaseCapture();
        wantFrames = false;
        instance = null;
        BotService.onCaptureState(false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
