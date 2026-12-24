package com.miguelbastos.bnet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import androidx.core.app.NotificationCompat;

// Servico em primeiro plano da CHAMADA (tipo microphone): e o que faz a
// voz continuar quando o Miguel minimiza o app ou troca pra outro app,
// igual WhatsApp/Discord. Sem ele, o Android congela o processo/WebView
// em segundo plano e o microfone corta.
//
// So roda enquanto estiver em canal de voz/ligacao: o site avisa pela
// ponte (BnetScreen.setCallActive) ao entrar e ao sair da chamada.
// Notificacao persistente "em chamada" + wake lock parcial pra CPU nao
// dormir no meio da conversa.
public class CallService extends Service {

    public static final String EXTRA_LABEL = "label";
    private static final int NOTIFICATION_ID = 4713;
    private static final String CHANNEL_ID = "bnet_call";

    private static boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    private PowerManager.WakeLock wakeLock;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String label = intent != null ? intent.getStringExtra(EXTRA_LABEL) : null;
        try {
            startForegroundWithNotification(label);
        } catch (Exception e) {
            // Android 14+ exige permissao de microfone concedida pra subir
            // FGS microphone; se algo negar, nao derruba o app: a chamada
            // segue como antes (so nao garante segundo plano).
            running = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        acquireWakeLock();
        // START_STICKY: se o sistema matar e recriar, volta com a
        // notificacao (a chamada em si mora no WebView; se o processo
        // morreu de verdade, o site encerra e manda parar o servico).
        return START_STICKY;
    }

    private void startForegroundWithNotification(String label) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Chamada da BNET", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Mostra que voce esta em chamada na BNET");
            channel.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                        ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 4713, open, piFlags);

        String title = (label != null && !label.trim().isEmpty())
                ? "BNET — em chamada: " + label.trim()
                : "BNET — em chamada";
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText("Sua voz continua mesmo com o app minimizado. Toque pra voltar.")
                .setSmallIcon(android.R.drawable.presence_audio_online)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) return;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BNET:call");
            wakeLock.setReferenceCounted(false);
            // Teto de 4h por seguranca: chamada normal acaba bem antes e
            // o onDestroy solta; isto so evita wake lock eterno se algo
            // travar sem mandar parar.
            wakeLock.acquire(4L * 60L * 60L * 1000L);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        wakeLock = null;
        super.onDestroy();
    }
}
