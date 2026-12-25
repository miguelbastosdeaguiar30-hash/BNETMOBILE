package com.miguelbastos.bnet;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.Manifest;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.util.Base64;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.tasks.Task;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

// Plugin Capacitor "BnetScreen": pede a permissao de captura de tela do
// Android (MediaProjection), liga o servico em primeiro plano que captura
// os quadros e repassa cada quadro (JPEG base64) pro JavaScript pelo
// evento "frame". O JS desenha num canvas e usa captureStream().
@CapacitorPlugin(name = "BnetScreen")
public class BnetScreenPlugin extends Plugin {

    private static final int REQUEST_CAPTURE = 4711;
    private PluginCall pendingCall;
    private boolean pendingWithAudio = false;
    private int pendingMaxWidth = 720;
    private int pendingFps = 12;
    private int pendingJpeg = 55;

    @Override
    public void load() {
        ScreenCaptureService.listener = new ScreenCaptureService.FrameListener() {
            @Override
            public void onFrame(String jpegBase64, int width, int height) {
                JSObject data = new JSObject();
                data.put("data", jpegBase64);
                data.put("width", width);
                data.put("height", height);
                notifyListeners("frame", data);
            }

            @Override
            public void onAudio(String pcmBase64, int sampleRate) {
                JSObject data = new JSObject();
                data.put("data", pcmBase64);
                data.put("sampleRate", sampleRate);
                notifyListeners("audio", data);
            }

            @Override
            public void onStopped() {
                notifyListeners("stopped", new JSObject());
            }
        };
    }

    @PluginMethod
    public void start(PluginCall call) {
        Activity activity = getActivity();
        if (activity == null) {
            call.reject("Sem atividade");
            return;
        }
        boolean withAudio = Boolean.TRUE.equals(call.getBoolean("withAudio", false));
        int maxWidth = call.getInt("maxWidth", 720);
        int fps = call.getInt("fps", 12);
        int jpeg = call.getInt("jpegQuality", 55);
        if (ScreenCaptureService.isRunning()) {
            ScreenCaptureService.setAudioEnabled(withAudio);
            ScreenCaptureService.setQuality(fps, jpeg);
            JSObject ret = new JSObject();
            ret.put("ok", true);
            ret.put("width", ScreenCaptureService.captureWidth);
            ret.put("height", ScreenCaptureService.captureHeight);
            ret.put("audio", ScreenCaptureService.isAudioEnabled());
            call.resolve(ret);
            return;
        }
        pendingCall = call;
        pendingWithAudio = withAudio;
        pendingMaxWidth = maxWidth;
        pendingFps = fps;
        pendingJpeg = jpeg;
        MediaProjectionManager manager =
                (MediaProjectionManager) activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        Intent intent = manager.createScreenCaptureIntent();
        startActivityForResult(call, intent, "captureResult");
    }

    @com.getcapacitor.annotation.ActivityCallback
    private void captureResult(PluginCall call, androidx.activity.result.ActivityResult result) {
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) {
            JSObject ret = new JSObject();
            ret.put("ok", false);
            call.resolve(ret);
            return;
        }
        Activity activity = getActivity();
        Intent service = new Intent(activity, ScreenCaptureService.class);
        service.putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.getResultCode());
        service.putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.getData());
        service.putExtra(ScreenCaptureService.EXTRA_WITH_AUDIO, pendingWithAudio);
        service.putExtra(ScreenCaptureService.EXTRA_MAX_WIDTH, pendingMaxWidth);
        service.putExtra(ScreenCaptureService.EXTRA_FPS, pendingFps);
        service.putExtra(ScreenCaptureService.EXTRA_JPEG, pendingJpeg);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activity.startForegroundService(service);
        } else {
            activity.startService(service);
        }
        // Espera o servico medir a tela pra devolver o tamanho do canvas.
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            JSObject ret = new JSObject();
            ret.put("ok", true);
            ret.put("width", ScreenCaptureService.captureWidth);
            ret.put("height", ScreenCaptureService.captureHeight);
            ret.put("audio", ScreenCaptureService.isAudioEnabled());
            call.resolve(ret);
        }, 600);
    }

    // Viva-voz: alterna a saida do audio da chamada entre alto-falante
    // e ouvido/fone. on=true -> alto-falante; on=false -> ouvido;
    // restore=true (saiu da chamada) -> volta o modo normal do aparelho.
    @PluginMethod
    public void setSpeakerphone(PluginCall call) {
        Activity activity = getActivity();
        if (activity == null) {
            call.reject("Sem atividade");
            return;
        }
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", true));
        boolean restore = Boolean.TRUE.equals(call.getBoolean("restore", false));
        AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        JSObject ret = new JSObject();
        if (audio == null) {
            ret.put("ok", false);
            call.resolve(ret);
            return;
        }
        try {
            if (restore) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audio.clearCommunicationDevice();
                }
                audio.setSpeakerphoneOn(false);
                audio.setMode(AudioManager.MODE_NORMAL);
            } else {
                audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    int wanted = on ? AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                                    : AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
                    boolean routed = false;
                    for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
                        if (device.getType() == wanted) {
                            routed = audio.setCommunicationDevice(device);
                            break;
                        }
                    }
                    if (!routed) {
                        audio.setSpeakerphoneOn(on);
                    }
                } else {
                    audio.setSpeakerphoneOn(on);
                }
            }
            ret.put("ok", true);
            ret.put("speakerphone", audio.isSpeakerphoneOn());
        } catch (Exception e) {
            ret.put("ok", false);
        }
        call.resolve(ret);
    }

    // Som da tela durante o compartilhamento: liga/desliga a captura do
    // audio interno (midia/jogo) sem parar a tela.
    @PluginMethod
    public void setScreenAudio(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        boolean applied = ScreenCaptureService.setAudioEnabled(on);
        JSObject ret = new JSObject();
        ret.put("ok", applied);
        ret.put("audio", ScreenCaptureService.isAudioEnabled());
        call.resolve(ret);
    }

    // Chamada em segundo plano: o site avisa ao entrar (active=true) e ao
    // sair (active=false) do canal de voz/ligacao. Ligado = servico em
    // primeiro plano tipo microphone + notificacao "em chamada", pra voz
    // continuar com o app minimizado, igual WhatsApp/Discord.
    @PluginMethod
    public void setCallActive(PluginCall call) {
        Activity activity = getActivity();
        JSObject ret = new JSObject();
        if (activity == null) {
            ret.put("ok", false);
            call.resolve(ret);
            return;
        }
        boolean active = Boolean.TRUE.equals(call.getBoolean("active", false));
        try {
            if (active) {
                // Android 13+: sem essa permissao a notificacao "em
                // chamada" fica escondida (o servico roda mesmo assim).
                if (Build.VERSION.SDK_INT >= 33
                        && ContextCompat.checkSelfPermission(activity,
                                Manifest.permission.POST_NOTIFICATIONS)
                                != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(activity,
                            new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4714);
                }
                Intent service = new Intent(activity, CallService.class);
                String label = call.getString("label", "");
                if (label != null && !label.isEmpty()) {
                    service.putExtra(CallService.EXTRA_LABEL, label);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    activity.startForegroundService(service);
                } else {
                    activity.startService(service);
                }
            } else {
                activity.stopService(new Intent(activity, CallService.class));
            }
            ret.put("ok", true);
        } catch (Exception e) {
            ret.put("ok", false);
        }
        call.resolve(ret);
    }

    // Qualidade da tela ao vivo (fps/JPEG; resolucao na proxima captura).
    @PluginMethod
    public void setScreenQuality(PluginCall call) {
        int fps = call.getInt("fps", 12);
        int jpeg = call.getInt("jpegQuality", 55);
        JSObject ret = new JSObject();
        ret.put("ok", ScreenCaptureService.setQuality(fps, jpeg));
        call.resolve(ret);
    }

    @PluginMethod
    public void stop(PluginCall call) {
        Activity activity = getActivity();
        if (activity != null) {
            activity.stopService(new Intent(activity, ScreenCaptureService.class));
        }
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    // ===== Popup externo da chamada (overlay por cima dos outros apps) =====
    // Quadrado com a grade da chamada (quadro composto que o site manda
    // 5x/s: ate 6 pessoas, video/avatar, contorno verde falando).
    // Arrasta pra onde quiser, toca pra voltar pra BNET, x fecha sem
    // sair da chamada. Precisa da permissao especial "exibir sobre
    // outros apps" (SYSTEM_ALERT_WINDOW), liberada pelo usuario.
    private WindowManager overlayWm;
    private View overlayView;
    private ImageView overlayFrame;
    private Button overlayMuteBtn;
    private TextView overlayTitle;
    private WindowManager.LayoutParams overlayParams;

    private int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    private void notifyPopupAction(String action) {
        JSObject data = new JSObject();
        data.put("action", action);
        notifyListeners("popupAction", data);
    }

    @PluginMethod
    public void showCallPopup(PluginCall call) {
        final Activity activity = getActivity();
        JSObject ret = new JSObject();
        if (activity == null) { ret.put("ok", false); call.resolve(ret); return; }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && !Settings.canDrawOverlays(activity)) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
            } catch (Exception ignored) {}
            ret.put("ok", false);
            ret.put("needsPermission", true);
            call.resolve(ret);
            return;
        }
        final String frame = call.getString("frame", "");
        final boolean muted = Boolean.TRUE.equals(call.getBoolean("muted", false));
        final String title = call.getString("title", "BNET");
        activity.runOnUiThread(() -> {
            try {
                if (overlayView == null) buildOverlay(activity);
                applyOverlayState(frame, muted, title);
                ret.put("ok", true);
            } catch (Exception e) {
                ret.put("ok", false);
            }
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void updateCallPopup(PluginCall call) {
        final Activity activity = getActivity();
        JSObject ret = new JSObject();
        if (activity == null || overlayView == null) { ret.put("ok", false); call.resolve(ret); return; }
        final String frame = call.getString("frame", "");
        final boolean muted = Boolean.TRUE.equals(call.getBoolean("muted", false));
        final String title = call.getString("title", "");
        activity.runOnUiThread(() -> {
            try { applyOverlayState(frame, muted, title); ret.put("ok", true); }
            catch (Exception e) { ret.put("ok", false); }
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void hideCallPopup(PluginCall call) {
        final Activity activity = getActivity();
        JSObject ret = new JSObject();
        if (activity != null) {
            activity.runOnUiThread(() -> removeOverlay());
        }
        ret.put("ok", true);
        call.resolve(ret);
    }

    private void applyOverlayState(String frame, boolean muted, String title) {
        if (overlayTitle != null && title != null && !title.isEmpty()) overlayTitle.setText(title);
        if (overlayMuteBtn != null) overlayMuteBtn.setText(muted ? "🔇" : "🎤");
        if (overlayFrame != null && frame != null && frame.contains(",")) {
            try {
                byte[] bytes = Base64.decode(frame.substring(frame.indexOf(',') + 1), Base64.DEFAULT);
                Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bmp != null) overlayFrame.setImageBitmap(bmp);
            } catch (Exception ignored) {}
        }
    }

    private void removeOverlay() {
        try {
            if (overlayWm != null && overlayView != null) overlayWm.removeView(overlayView);
        } catch (Exception ignored) {}
        overlayView = null; overlayFrame = null; overlayMuteBtn = null; overlayTitle = null;
    }

    private void buildOverlay(final Activity activity) {
        overlayWm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(activity, 9), dp(activity, 9), dp(activity, 9), dp(activity, 9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1e1f22"));
        bg.setCornerRadius(dp(activity, 16));
        bg.setStroke(dp(activity, 1), Color.parseColor("#3a3d44"));
        root.setBackground(bg);

        overlayTitle = new TextView(activity);
        overlayTitle.setText("BNET");
        overlayTitle.setTextColor(Color.WHITE);
        overlayTitle.setTextSize(13);
        overlayTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        overlayTitle.setSingleLine(true);
        overlayTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        root.addView(overlayTitle);

        overlayFrame = new ImageView(activity);
        overlayFrame.setScaleType(ImageView.ScaleType.FIT_XY);
        overlayFrame.setBackgroundColor(Color.parseColor("#111214"));
        LinearLayout.LayoutParams frameLp = new LinearLayout.LayoutParams(dp(activity, 208), dp(activity, 208));
        frameLp.topMargin = dp(activity, 7);
        root.addView(overlayFrame, frameLp);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(activity, 8);
        overlayMuteBtn = overlayButton(activity, "🎤", "#383a40");
        Button hangBtn = overlayButton(activity, "📞", "#e03131");
        Button closeBtn = overlayButton(activity, "×", "#383a40");
        overlayMuteBtn.setOnClickListener(v -> notifyPopupAction("mute"));
        hangBtn.setOnClickListener(v -> notifyPopupAction("hang"));
        closeBtn.setOnClickListener(v -> { removeOverlay(); notifyPopupAction("close"); });
        row.addView(overlayMuteBtn); row.addView(hangBtn); row.addView(closeBtn);
        root.addView(row, rowLp);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        overlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        overlayParams.gravity = Gravity.TOP | Gravity.START;
        overlayParams.x = dp(activity, 16);
        overlayParams.y = dp(activity, 90);

        // Arrasta pelo quadrado; toque sem arrastar volta pra BNET.
        overlayFrame.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY; private float touchX, touchY; private boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = overlayParams.x; startY = overlayParams.y;
                        touchX = e.getRawX(); touchY = e.getRawY(); moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(e.getRawX() - touchX);
                        int dy = Math.round(e.getRawY() - touchY);
                        if (Math.abs(dx) > dp(activity, 8) || Math.abs(dy) > dp(activity, 8)) moved = true;
                        if (moved && overlayWm != null && overlayView != null) {
                            overlayParams.x = startX + dx;
                            overlayParams.y = startY + dy;
                            try { overlayWm.updateViewLayout(overlayView, overlayParams); }
                            catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            try {
                                Intent open = new Intent(activity, MainActivity.class);
                                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                                activity.startActivity(open);
                            } catch (Exception ignored) {}
                            notifyPopupAction("open");
                        }
                        return true;
                }
                return false;
            }
        });

        overlayView = root;
        overlayWm.addView(root, overlayParams);
    }

    private Button overlayButton(Activity activity, String text, String color) {
        Button b = new Button(activity);
        b.setText(text);
        b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.parseColor(color));
        b.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(activity, 42), dp(activity, 42));
        lp.leftMargin = dp(activity, 3); lp.rightMargin = dp(activity, 3);
        b.setLayoutParams(lp);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0); b.setMinHeight(0);
        return b;
    }

    // Login com Google NATIVO: abre o seletor de conta do Android e
    // devolve o idToken pro site entrar no Firebase com
    // signInWithCredential. O fluxo web (popup/redirect) quebra dentro
    // do WebView ("missing initial state" / storage particionado).
    // Exige o SHA-1 da assinatura cadastrado no Firebase (app Android).
    @PluginMethod
    public void googleSignIn(PluginCall call) {
        Activity activity = getActivity();
        if (activity == null) {
            JSObject ret = new JSObject();
            ret.put("ok", false);
            ret.put("code", -1);
            call.resolve(ret);
            return;
        }
        String webClientId = "";
        try {
            int resId = activity.getResources().getIdentifier(
                    "default_web_client_id", "string", activity.getPackageName());
            if (resId != 0) webClientId = activity.getString(resId);
        } catch (Exception ignored) {}
        GoogleSignInOptions.Builder builder =
                new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                        .requestEmail();
        if (webClientId != null && !webClientId.isEmpty()) {
            builder.requestIdToken(webClientId);
        }
        GoogleSignInClient client = GoogleSignIn.getClient(activity, builder.build());
        // Sai da conta anterior pra sempre mostrar o seletor de conta.
        client.signOut().addOnCompleteListener(task -> {
            try {
                startActivityForResult(call, client.getSignInIntent(), "googleSignInResult");
            } catch (Exception e) {
                JSObject ret = new JSObject();
                ret.put("ok", false);
                ret.put("code", -2);
                call.resolve(ret);
            }
        });
    }

    @com.getcapacitor.annotation.ActivityCallback
    private void googleSignInResult(PluginCall call, androidx.activity.result.ActivityResult result) {
        JSObject ret = new JSObject();
        try {
            Task<GoogleSignInAccount> task =
                    GoogleSignIn.getSignedInAccountFromIntent(result.getData());
            GoogleSignInAccount account = task.getResult(ApiException.class);
            String idToken = account != null ? account.getIdToken() : null;
            if (idToken == null || idToken.isEmpty()) {
                ret.put("ok", false);
                ret.put("code", -3);
            } else {
                ret.put("ok", true);
                ret.put("idToken", idToken);
                ret.put("email", account.getEmail() != null ? account.getEmail() : "");
                ret.put("displayName", account.getDisplayName() != null ? account.getDisplayName() : "");
            }
        } catch (ApiException e) {
            // 12501 = pessoa cancelou; 10 = SHA-1 nao cadastrado no Firebase.
            ret.put("ok", false);
            ret.put("code", e.getStatusCode());
        } catch (Exception e) {
            ret.put("ok", false);
            ret.put("code", -4);
        }
        call.resolve(ret);
    }
}
