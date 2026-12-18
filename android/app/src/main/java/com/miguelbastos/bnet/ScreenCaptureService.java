package com.miguelbastos.bnet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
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
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import androidx.core.app.NotificationCompat;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

// Servico em primeiro plano que captura a tela com MediaProjection e
// entrega quadros JPEG (base64) pro plugin, que repassa pro JavaScript.
// Limitado a ~12 fps e largura maxima de 720px pra nao travar o celular
// nem estourar a ponte JS. Sem audio da tela (so a imagem).
public class ScreenCaptureService extends Service {

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";

    public interface FrameListener {
        void onFrame(String jpegBase64, int width, int height);
        void onStopped();
    }

    public static FrameListener listener;
    public static int captureWidth = 720;
    public static int captureHeight = 1280;
    private static boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread thread;
    private Handler handler;
    private long lastFrameAt = 0;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundWithNotification();

        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        if (data == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(metrics);
        int density = metrics.densityDpi;
        int width = metrics.widthPixels;
        int height = metrics.heightPixels;
        // Reduz pra no maximo 720px de largura (mantem a proporcao).
        if (width > 720) {
            height = Math.round(height * 720f / width);
            width = 720;
        }
        captureWidth = width;
        captureHeight = height;

        MediaProjectionManager manager =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = manager.getMediaProjection(resultCode, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopSelf();
            }
        }, null);

        thread = new HandlerThread("bnet-screen");
        thread.start();
        handler = new Handler(thread.getLooper());

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        imageReader.setOnImageAvailableListener(reader -> {
            long now = System.currentTimeMillis();
            Image image = reader.acquireLatestImage();
            if (image == null) return;
            try {
                if (now - lastFrameAt < 80) return; // ~12 fps
                lastFrameAt = now;
                sendFrame(image);
            } finally {
                image.close();
            }
        }, handler);

        virtualDisplay = projection.createVirtualDisplay(
                "BNET",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, handler);

        running = true;
        return START_NOT_STICKY;
    }

    private void sendFrame(Image image) {
        try {
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * captureWidth;
            Bitmap bitmap = Bitmap.createBitmap(
                    captureWidth + rowPadding / pixelStride,
                    captureHeight,
                    Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(buffer);
            Bitmap cropped = Bitmap.createBitmap(bitmap, 0, 0, captureWidth, captureHeight);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            cropped.compress(Bitmap.CompressFormat.JPEG, 55, out);
            String base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
            if (listener != null) {
                listener.onFrame(base64, captureWidth, captureHeight);
            }
            bitmap.recycle();
            cropped.recycle();
        } catch (Exception e) {
            // Quadro ruim: ignora e espera o proximo.
        }
    }

    private void startForegroundWithNotification() {
        String channelId = "bnet_screen";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    channelId, "Compartilhar tela", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(channel);
        }
        Notification notification = new NotificationCompat.Builder(this, channelId)
                .setContentTitle("BNET compartilhando sua tela")
                .setContentText("Toque pra voltar pra BNET. Pare pelo botao Tela no canal de voz.")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(4712, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(4712, notification);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) {}
        try { if (imageReader != null) imageReader.close(); } catch (Exception ignored) {}
        try { if (projection != null) projection.stop(); } catch (Exception ignored) {}
        try { if (thread != null) thread.quitSafely(); } catch (Exception ignored) {}
        if (listener != null) listener.onStopped();
        super.onDestroy();
    }
}
