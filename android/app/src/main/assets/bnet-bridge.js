// BNET Android — ponte de compartilhamento de tela + chamada.
// Injetada pelo app Android (MainActivity) quando o site da BNET carrega.
// O WebView do Android nao tem getDisplayMedia; aqui a gente cria um
// substituto: o Android captura a tela (MediaProjection), manda os quadros
// como JPEG e a gente desenha num <canvas>, cujo captureStream() vira a
// trilha de video que o PeerJS envia pros amigos. Sem mexer no site.
//
// Som da tela (opcional): o Android captura o audio interno de midia/jogo
// (AudioPlaybackCapture) e manda PCM; aqui vira uma trilha de audio no
// mesmo stream, que da pra ligar/desligar durante o compartilhamento.
// Apps podem bloquear a captura do proprio som -- ai vem silencio.
(function () {
  if (window.__bnetAndroidBridge) return;
  window.__bnetAndroidBridge = true;
  var Cap = window.Capacitor;
  if (!Cap || !Cap.Plugins || !Cap.Plugins.BnetScreen) return;
  var Plugin = Cap.Plugins.BnetScreen;
  window.__bnetIsAndroidApp = true;
  // Viva-voz nativo: a pagina chama Plugin.setSpeakerphone({on}) direto;
  // isto aqui e so um atalho/registro de que a ponte suporta.
  window.__bnetSetSpeakerphone = function (on, restore) {
    if (typeof Plugin.setSpeakerphone !== "function") return Promise.resolve({ ok: false });
    return Plugin.setSpeakerphone({ on: !!on, restore: !!restore });
  };
  // Chamada em segundo plano: a pagina avisa entrar/sair da chamada e o
  // app segura o microfone com servico em primeiro plano + notificacao.
  window.__bnetSetCallActive = function (active, label) {
    if (typeof Plugin.setCallActive !== "function") return Promise.resolve({ ok: false });
    return Plugin.setCallActive({ active: !!active, label: label || "" });
  };
  window.__bnetSetScreenAudio = function (on) {
    if (typeof Plugin.setScreenAudio !== "function") return Promise.resolve({ ok: false });
    return Plugin.setScreenAudio({ on: !!on });
  };


  // Popup externo da chamada: overlay por cima dos outros apps.
  var popupActionCb = null, popupListenerReady = false;
  window.__bnetNativePopup = {
    kind: "android",
    show: function (state) {
      if (typeof Plugin.showCallPopup !== "function") return Promise.resolve({ ok: false });
      return Plugin.showCallPopup(state || {});
    },
    update: function (state) {
      if (typeof Plugin.updateCallPopup === "function") Plugin.updateCallPopup(state || {});
    },
    hide: function () {
      if (typeof Plugin.hideCallPopup === "function") Plugin.hideCallPopup();
    },
    onAction: function (cb) {
      popupActionCb = cb;
      if (!popupListenerReady && typeof Plugin.addListener === "function") {
        popupListenerReady = true;
        Plugin.addListener("popupAction", function (d) {
          if (popupActionCb && d && d.action) popupActionCb(d.action);
        });
      }
    }
  };

  var canvas = null, ctx = null, img = null, stream = null;
  var frameSub = null, stopSub = null, audioSub = null;
  var audioCtx = null, audioDest = null, audioTrack = null, nextAudioAt = 0;

  function cleanup() {
    if (frameSub) { try { frameSub.remove(); } catch (e) {} frameSub = null; }
    if (stopSub) { try { stopSub.remove(); } catch (e) {} stopSub = null; }
    if (audioSub) { try { audioSub.remove(); } catch (e) {} audioSub = null; }
    if (stream) { stream.getTracks().forEach(function (t) { try { t.stop(); } catch (e) {} }); stream = null; }
    if (audioCtx) { try { audioCtx.close(); } catch (e) {} audioCtx = null; }
    audioDest = null; audioTrack = null; nextAudioAt = 0;
    canvas = null; ctx = null; img = null;
  }

  // PCM 16 bits mono (base64) -> agenda no AudioContext que alimenta a
  // trilha de audio do stream da tela, com uma folguinha anti-engasgo.
  function onPcmChunk(f) {
    if (!audioCtx || !audioDest || !f || !f.data) return;
    try {
      var raw = atob(f.data);
      var samples = raw.length >> 1;
      if (!samples) return;
      var rate = f.sampleRate || 32000;
      var buf = audioCtx.createBuffer(1, samples, rate);
      var ch = buf.getChannelData(0);
      for (var i = 0; i < samples; i++) {
        var lo = raw.charCodeAt(i * 2), hi = raw.charCodeAt(i * 2 + 1);
        var v = (hi << 8) | lo;
        if (v >= 32768) v -= 65536;
        ch[i] = v / 32768;
      }
      var src = audioCtx.createBufferSource();
      src.buffer = buf;
      src.connect(audioDest);
      var now = audioCtx.currentTime;
      if (nextAudioAt < now + 0.05) nextAudioAt = now + 0.12;
      if (nextAudioAt > now + 1.5) nextAudioAt = now + 0.12; // atrasou demais: ressincroniza
      src.start(nextAudioAt);
      nextAudioAt += buf.duration;
    } catch (e) {}
  }

  async function bnetGetDisplayMedia(constraints) {
    var withAudio = !!(constraints && constraints.audio);
    // Pede permissao de captura ao Android (janela do sistema).
    var res = await Plugin.start({ withAudio: withAudio });
    if (!res || !res.ok) {
      var err = new Error("Compartilhamento cancelado");
      err.name = "NotAllowedError";
      throw err;
    }
    canvas = document.createElement("canvas");
    canvas.width = res.width || 720;
    canvas.height = res.height || 1280;
    ctx = canvas.getContext("2d");
    ctx.fillStyle = "#111";
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    img = new Image();
    var drawing = false;
    frameSub = await Plugin.addListener("frame", function (f) {
      if (drawing || !f || !f.data) return;
      drawing = true;
      img.onload = function () {
        try {
          if (canvas.width !== img.naturalWidth || canvas.height !== img.naturalHeight) {
            canvas.width = img.naturalWidth; canvas.height = img.naturalHeight;
          }
          ctx.drawImage(img, 0, 0);
        } catch (e) {}
        drawing = false;
      };
      img.onerror = function () { drawing = false; };
      img.src = "data:image/jpeg;base64," + f.data;
    });
    stream = canvas.captureStream(12);
    // Trilha de audio sempre presente (silencio quando desligado): assim
    // ligar/desligar o som no meio nao precisa renegociar a chamada.
    try {
      var AC = window.AudioContext || window.webkitAudioContext;
      if (AC) {
        audioCtx = new AC();
        if (audioCtx.resume) audioCtx.resume().catch(function () {});
        audioDest = audioCtx.createMediaStreamDestination();
        audioTrack = audioDest.stream.getAudioTracks()[0];
        if (audioTrack) {
          audioTrack.enabled = withAudio;
          stream.addTrack(audioTrack);
        }
        audioSub = await Plugin.addListener("audio", onPcmChunk);
      }
    } catch (e) { /* sem trilha de audio: tela segue muda */ }
    var track = stream.getVideoTracks()[0];
    stopSub = await Plugin.addListener("stopped", function () {
      if (track) { try { track.dispatchEvent(new Event("ended")); } catch (e) {} if (track.onended) track.onended(); }
      cleanup();
    });
    var origStop = track.stop.bind(track);
    track.stop = function () { try { Plugin.stop(); } catch (e) {} cleanup(); origStop(); };
    return stream;
  }

  if (!navigator.mediaDevices) navigator.mediaDevices = {};
  // Substitui (ou cria) o getDisplayMedia so dentro do app Android.
  navigator.mediaDevices.getDisplayMedia = bnetGetDisplayMedia;
})();
