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
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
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
    public static final String EXTRA_WITH_AUDIO = "withAudio";
    // Qualidade pedida pelo site (onda 4): largura maxima, fps e JPEG.
    // Tetos duros aqui: a ponte e JPEG base64, 1080p60 de verdade
    // travaria o celular -- fps real fica em ~15-20 no maximo.
    public static final String EXTRA_MAX_WIDTH = "maxWidth";
    public static final String EXTRA_FPS = "fps";
    public static final String EXTRA_JPEG = "jpegQuality";
    // Audio interno capturado: PCM 16 bits mono nesta taxa, mandado em
    // pedacos base64 pro JS (que monta a trilha de audio da tela).
    public static final int AUDIO_SAMPLE_RATE = 32000;

    public interface FrameListener {
        void onFrame(String jpegBase64, int width, int height);
        void onAudio(String pcmBase64, int sampleRate);
        void onStopped();
    }

    public static FrameListener listener;
    public static int captureWidth = 720;
    public static int captureHeight = 1280;
    private static boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    private volatile int frameIntervalMs = 80; // ~12 fps (padrao antigo)
    private volatile int jpegQuality = 55;

    // Qualidade ao vivo (fps/JPEG); resolucao so na proxima captura.
    public static boolean setQuality(int fps, int jpeg) {
        ScreenCaptureService svc = instance;
        if (svc == null) return false;
        svc.frameIntervalMs = 1000 / Math.max(5, Math.min(20, fps));
        svc.jpegQuality = Math.max(40, Math.min(70, jpeg));
        return true;
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread thread;
    private Handler handler;
    private long lastFrameAt = 0;

    // Audio do sistema (AudioPlaybackCapture, Android 10+): captura o som
    // de midia/jogo de outros apps pra transmitir junto com a tela, se o
    // Miguel ligar a opcao. Apps podem bloquear a captura do proprio som
    // (ex.: alguns de musica/DRM) -- ai simplesmente vem silencio.
    private static ScreenCaptureService instance;
    private volatile boolean audioWanted = false;
    private AudioRecord audioRecord;
    private Thread audioThread;
    private volatile boolean audioRunning = false;

    // Liga/desliga o som da tela durante o compartilhamento.
    public static boolean setAudioEnabled(boolean on) {
        ScreenCaptureService svc = instance;
        if (svc == null) return false;
        svc.audioWanted = on;
        if (on) svc.startAudioCapture();
        else svc.stopAudioCapture();
        return true;
    }

    public static boolean isAudioEnabled() {
        ScreenCaptureService svc = instance;
        return svc != null && svc.audioWanted && svc.audioRunning;
    }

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
        instance = this;
        audioWanted = intent.getBooleanExtra(EXTRA_WITH_AUDIO, false);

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
        // Reduz pra largura pedida (720 padrao, teto 1080; mantem proporcao).
        int maxWidth = intent.getIntExtra(EXTRA_MAX_WIDTH, 720);
        maxWidth = Math.max(480, Math.min(1080, maxWidth));
        int fps = intent.getIntExtra(EXTRA_FPS, 12);
        frameIntervalMs = 1000 / Math.max(5, Math.min(20, fps));
        jpegQuality = Math.max(40, Math.min(70, intent.getIntExtra(EXTRA_JPEG, 55)));
        if (width > maxWidth) {
            height = Math.round(height * (float) maxWidth / width);
            width = maxWidth;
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
                if (now - lastFrameAt < frameIntervalMs) return;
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
        if (audioWanted) startAudioCapture();
        return START_NOT_STICKY;
    }

    private synchronized void startAudioCapture() {
        if (audioRunning || projection == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return; // sem API
        try {
            AudioPlaybackCaptureConfiguration config =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();
            int minBuffer = AudioRecord.getMinBufferSize(
                    AUDIO_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bufferSize = Math.max(minBuffer, AUDIO_SAMPLE_RATE / 2);
            audioRecord = new AudioRecord.Builder()
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(AUDIO_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build())
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build();
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release();
                audioRecord = null;
                return;
            }
            audioRecord.startRecording();
            audioRunning = true;
            audioThread = new Thread(this::audioLoop, "bnet-screen-audio");
            audioThread.start();
        } catch (Exception e) {
            // Sem permissao/sem suporte: tela segue sem som, sem crash.
            audioRunning = false;
            try { if (audioRecord != null) audioRecord.release(); } catch (Exception ignored) {}
            audioRecord = null;
        }
    }

    private void audioLoop() {
        // ~64ms por pedaco: equilibrio entre atraso e trafego na ponte JS.
        byte[] buffer = new byte[AUDIO_SAMPLE_RATE / 1000 * 64 * 2];
        while (audioRunning && audioRecord != null) {
            int read;
            try {
                read = audioRecord.read(buffer, 0, buffer.length);
            } catch (Exception e) {
                break;
            }
            if (read > 0 && listener != null) {
                byte[] chunk = new byte[read];
                System.arraycopy(buffer, 0, chunk, 0, read);
                listener.onAudio(
                        Base64.encodeToString(chunk, Base64.NO_WRAP),
                        AUDIO_SAMPLE_RATE);
            } else if (read < 0) {
                break;
            }
        }
    }

    private synchronized void stopAudioCapture() {
        audioRunning = false;
        try { if (audioRecord != null) audioRecord.stop(); } catch (Exception ignored) {}
        try { if (audioRecord != null) audioRecord.release(); } catch (Exception ignored) {}
        audioRecord = null;
        audioThread = null;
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
            cropped.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out);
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
        if (instance == this) instance = null;
        stopAudioCapture();
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) {}
        try { if (imageReader != null) imageReader.close(); } catch (Exception ignored) {}
        try { if (projection != null) projection.stop(); } catch (Exception ignored) {}
        try { if (thread != null) thread.quitSafely(); } catch (Exception ignored) {}
        if (listener != null) listener.onStopped();
        super.onDestroy();
    }
}
