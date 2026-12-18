package com.miguelbastos.bnet;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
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
        if (ScreenCaptureService.isRunning()) {
            JSObject ret = new JSObject();
            ret.put("ok", true);
            ret.put("width", ScreenCaptureService.captureWidth);
            ret.put("height", ScreenCaptureService.captureHeight);
            call.resolve(ret);
            return;
        }
        pendingCall = call;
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
            call.resolve(ret);
        }, 600);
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
