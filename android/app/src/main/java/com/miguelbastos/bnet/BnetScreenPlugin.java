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
        if (ScreenCaptureService.isRunning()) {
            ScreenCaptureService.setAudioEnabled(withAudio);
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
}
