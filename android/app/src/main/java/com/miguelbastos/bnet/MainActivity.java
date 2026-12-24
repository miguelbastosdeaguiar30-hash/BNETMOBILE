package com.miguelbastos.bnet;

import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebView;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public class MainActivity extends BridgeActivity {

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(BnetScreenPlugin.class);
        super.onCreate(savedInstanceState);

        try {
            WebSettings settings = getBridge().getWebView().getSettings();
            // Voz dos amigos toca sem precisar de toque (autoplay).
            settings.setMediaPlaybackRequiresUserGesture(false);
            // Site sempre fresco: sem cache do WebView, atualizacao da
            // BNET chega ao fechar/abrir (nada de ficar preso numa
            // versao velha sem popup/correcoes).
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        } catch (Exception ignored) {
        }

        // Quando o site da BNET termina de carregar, injeta a ponte que
        // cria o getDisplayMedia usando a captura nativa do Android.
        getBridge().addWebViewListener(new WebViewListener() {
            @Override
            public void onPageLoaded(WebView webView) {
                String url = webView.getUrl();
                if (url != null && url.contains("miguelbastosdeaguiar30-hash.github.io")) {
                    webView.evaluateJavascript(readAsset("bnet-bridge.js"), null);
                }
            }
        });
    }

    // Em chamada, nao deixa o Android pausar o WebView ao minimizar:
    // sem isto os timers/JS congelam e a voz corta mesmo com o servico
    // em primeiro plano segurando o processo.
    @Override
    public void onPause() {
        super.onPause();
        keepWebViewAliveInCall();
    }

    @Override
    public void onStop() {
        super.onStop();
        keepWebViewAliveInCall();
    }

    private void keepWebViewAliveInCall() {
        if (!CallService.isRunning() && !ScreenCaptureService.isRunning()) return;
        try {
            WebView webView = getBridge().getWebView();
            webView.onResume();
            webView.resumeTimers();
        } catch (Exception ignored) {
        }
    }

    private String readAsset(String name) {
        try (InputStream is = getAssets().open(name);
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
