// BNET Android — ponte de compartilhamento de tela.
// Injetada pelo app Android (MainActivity) quando o site da BNET carrega.
// O WebView do Android nao tem getDisplayMedia; aqui a gente cria um
// substituto: o Android captura a tela (MediaProjection), manda os quadros
// como JPEG e a gente desenha num <canvas>, cujo captureStream() vira a
// trilha de video que o PeerJS envia pros amigos. Sem mexer no site.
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

  var canvas = null, ctx = null, img = null, stream = null, frameSub = null, stopSub = null;

  function cleanup() {
    if (frameSub) { try { frameSub.remove(); } catch (e) {} frameSub = null; }
    if (stopSub) { try { stopSub.remove(); } catch (e) {} stopSub = null; }
    if (stream) { stream.getTracks().forEach(function (t) { try { t.stop(); } catch (e) {} }); stream = null; }
    canvas = null; ctx = null; img = null;
  }

  async function bnetGetDisplayMedia() {
    // Pede permissao de captura ao Android (janela do sistema).
    var res = await Plugin.start();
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
