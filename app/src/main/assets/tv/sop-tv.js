// SOP — script de la TV nueva. Código propio de SOP: no copia nada de TizenTube.
// Viaja dentro del APK y TvActivity lo inyecta al empezar cada página de la interfaz web de TV.
// T1 (la casa) engancha y vigila; T2 pone la identidad de SOP y la regla 3; el reproductor (T3) y lo de SOP (T6) vienen después.
//  · atrapa la orden de abrir un video, un Short o una lista y se la pasa a SOP: la página nunca reproduce;
//  · la interfaz queda como invitado sin pantallas ni avisos de cuenta, y sin el nombre de la fuente en sus textos (T2);
//  · colores, letra, anillo de foco, logo e iconos de SOP, según el tema del perfil (T2);
//  · si algo empieza a sonar en la página igual, lo para y lo cuenta;
//  · fija el modo de memoria limitada de la interfaz;
//  · apaga la búsqueda por voz con el interruptor de la propia interfaz (el WebView no tiene micrófono);
//  · avisa cuándo la interfaz está lista para el control (para destapar la ola de SOP);
//  · mide los cuadros de la página en el segundo que sigue a cada tecla y apunta dónde caen los más largos;
//  · a los 20 s dice qué enganches encontró (vigía de enganches).
// TvActivity reemplaza __LIGERO__, __HZ__, __TEMA__, __INICIO__, __SEGUIDOS__, __CUENTA__ y __OCULTAR__ antes de inyectarlo.
(function () {
  if (window.__sopTv) return;
  window.__sopTv = true;

  var LIGERO = __LIGERO__;
  // «Modo rendimiento» de este aparato (Ajustes de SOP → Rendimiento): sin animaciones de la interfaz ni sombras difuminadas.
  var RENDIMIENTO = __RENDIMIENTO__;
  var SIN_MOVIMIENTO = __MOVIMIENTO_REDUCIDO__;
  var HZ = __HZ__;
  // Los canales que sigue el perfil de SOP ({"UC…": 1}): con ellos se marcan los botones «Suscribirse» de la interfaz, que como
  // invitado los traería todos sin marcar. TvActivity los vuelve a mandar al volver del reproductor (__sopSeguidos).
  var SEGUIDOS = __SEGUIDOS__ || {};
  // La sesión de la cuenta vive en la propia interfaz (cookies del WebView); CUENTA trae el estado inicial al arrancar.
  var CUENTA = __CUENTA__ || {};
  var OCULTAR = __OCULTAR__ || {};
  var INICIO_CONFIG = __INICIO_CONFIG__ || { activo: false };
  // Pieza H: el historial propio del perfil activo, en JSON, inyectado por TvActivity al crear el WebView. Alimenta la
  // sección Historial de la interfaz: las vistas ocurren en el reproductor de SOP y el servidor nunca las registra, así
  // que su Historial llega vacío haya sesión o no. Formato: [{id, titulo, canal, miniatura, esShort, fechaMs}, ...],
  // lo más reciente primero.
  var HISTORIAL = __HISTORIAL__ || [];
  // Marca de la última respuesta del Historial que se ha reescrito (no se reescribe dos veces la misma).
  var historialUltimaClave = '';
  var sesionWebActiva = !!CUENTA.vinculada;
  var nombreCuenta = CUENTA.nombre ? String(CUENTA.nombre) : '';
  var cmdCuenta = null;
  window.__sopSeguidos = function (o) { if (o && typeof o === 'object') SEGUIDOS = o; };
  // El id del canal de una clave de estado de suscripción (base64 de un registro que lleva el id «UC…»)
  function canalDeClave(k) {
    try { var m = /UC[\w-]{22}/.exec(atob(decodeURIComponent(String(k)))); return m ? m[0] : null; } catch (e) { return null; }
  }
  var t0 = Date.now();
  function ms() { return Date.now() - t0; }

  function enviar(o) {
    try {
      var s = JSON.stringify(o);
      if (window.sopPuente && window.sopPuente.postMessage) window.sopPuente.postMessage(s);
      else if (window.SopPuenteJs && window.SopPuenteJs.post) window.SopPuenteJs.post(s);
    } catch (e) { }
  }

  // ---------- el idioma de SOP ----------
  // La interfaz se recarga sola sin el idioma en la dirección (al cambiar de cuenta, al entrar al perfil para niños): lo
  // lleva la preferencia de la página. TvActivity la pone antes de cargar; si la página la cambió, se repone aquí.
  try {
    var prefs = document.cookie.split('; ').filter(function (c) { return c.indexOf('PREF=') === 0; }).map(function (c) { return c.slice(5); });
    if (!prefs.length || prefs.some(function (v) { return !/(^|&)hl=es-419(&|$)/.test(v); })) {
      var valorPref = (prefs.sort(function (a, b) { return b.length - a.length; })[0] || '').split('&')
        .filter(function (x) { return x && x.indexOf('hl=') !== 0; }).concat('hl=es-419').join('&');
      document.cookie = 'PREF=' + valorPref + '; domain=.youtube.com; path=/; max-age=63072000; secure';
      document.cookie = 'PREF=' + valorPref + '; path=/; max-age=63072000; secure';
    }
  } catch (e) { }

  // ---------- sin pantallas de cuenta al arrancar (T2) ----------
  // La interfaz enseña su pantalla de iniciar sesión la primera vez (y cada tanto) según las fechas que guarda en su
  // almacén, y una vez su aviso «Saliste de tu cuenta». SOP deja esas fechas en el futuro antes de que la interfaz las lea.
  var sembradas = 0;
  (function () {
    try {
      var K = 'yt.leanback.default::recurring_actions', ahora = Date.now(), lejos = ahora + 3650 * 864e5;
      var o = null;
      try { o = JSON.parse(localStorage.getItem(K) || 'null'); } catch (e) { o = null; }
      if (!o || typeof o !== 'object' || !o.data || typeof o.data !== 'object' || !o.data.data || typeof o.data.data !== 'object') {
        o = { data: { data: {}, idData: {}, lastPruned: ahora }, e: lejos };
      }
      var d = o.data.data;
      if (!d.whos_watching_fullscreen_zero_accounts) {
        d.whos_watching_fullscreen_zero_accounts = { timesFired: 1, earliestKnownTime: ahora, dailiesBitSet: 1, dailiesTimestamp: ahora };
      }
      for (var k in d) {
        if (/whos_watching|welcome|sign_?in/i.test(k) && d[k] && typeof d[k] === 'object' && !(d[k].lastFired > ahora)) { d[k].lastFired = lejos; sembradas++; }
      }
      localStorage.setItem(K, JSON.stringify(o));
      var A = 'yt.leanback.default::was-shown-shared-device-message';
      if (!localStorage.getItem(A)) { localStorage.setItem(A, '{"data":true}'); sembradas++; }
    } catch (e) { }
  })();

  // ---------- interruptores de la interfaz: memoria limitada y sin voz ----------
  // Sin voz: el WebView no tiene micrófono. Esconder el botón con estilo no sirve (la búsqueda le sigue dando el foco y OK
  // lleva a iniciar sesión); con este interruptor la interfaz trata al aparato como uno sin voz y no lo pinta.
  var cfg, modoTraido = null, modoPuesto = false, sinVoz = false, sinCuenta = false, animTraidas = null;
  function aplicarModo() {
    try {
      var fs = cfg && cfg.featureSwitches;
      if (!fs) return false;
      if (modoTraido === null) modoTraido = !!fs.isLimitedMemory;
      if (fs.isLimitedMemory !== LIGERO) fs.isLimitedMemory = LIGERO;
      // E-020: cómo vienen los interruptores de animación de la interfaz en esta caja (solo se apunta, antes de que el Modo
      // rendimiento los cambie)
      if (animTraidas === null) animTraidas = 'anim ' + fs.enableAnimations + ' · listas ' + fs.enableListAnimations + ' · desplazamiento ' + fs.enableOnScrollLinearAnimation +
        ' · calidad ' + ((cfg.clientData && cfg.clientData.legacyApplicationQuality) || '?');
      // Modo rendimiento: las animaciones propias de la interfaz con sus interruptores (la variante D de E-020), y además las
      // de las tarjetas de las listas, las dibujadas, la del reproductor y las miniaturas en alta del avance (no se usan).
      if (RENDIMIENTO) {
        fs.enableAnimations = false;
        fs.enableListAnimations = false;
        fs.enableOnScrollLinearAnimation = false;
        fs.enableVirtualListItemTransition = false;
        fs.isSqueezebackAnimatable = false;
        fs.supportsLottieAnimations = false;
        fs.supportsPlayerResizeAnimation = false;
        fs.enableHdStoryboardThumbnails = false;
      }
      fs.forceVoiceIncapable = true;
      fs.enableMicrophoneAccessSetting = false;
      sinVoz = fs.forceVoiceIncapable === true;
      // T2: apagar aviso de menú sin cuenta y sonido de arranque; whosWatchingEnabled queda vivo para el cambiador de cuentas (Pieza S)
      fs.showMenuHintSignedOut = false;
      fs.enableStartupSound = false;
      sinCuenta = true;
      modoPuesto = true;
      return true;
    } catch (e) { return false; }
  }
  try {
    Object.defineProperty(window, 'tectonicConfig', {
      configurable: true,
      get: function () { return cfg; },
      set: function (v) { cfg = v; aplicarModo(); }
    });
  } catch (e) { }
  var vueltasModo = 0;
  var relojModo = setInterval(function () {
    if (aplicarModo() || ++vueltasModo > 120) clearInterval(relojModo);
  }, 250);

  // ---------- respuestas que lee la página (T2: regla 3 y cero avisos de cuenta) ----------
  // La interfaz pide sus datos por XHR y los convierte con JSON.parse: aquí se limpian antes de que los pinte.
  //  · salen enteros el aviso de iniciar sesión, las promociones y los anuncios;
  //  · el riel pierde su entrada «Acceder» (SOP entra por su propia puerta) y la vuelta a los Shorts al arrancar;
  //  · también Suscripciones y Biblioteca (para un invitado son solo «Acceder»; las de SOP llegan en T6b) y la
  //    Configuración de la interfaz (toda de la fuente: suscripción de pago, compras, vincular el teléfono);
  //  · en los textos de la propia interfaz se quita el nombre de la fuente; en los demás (títulos de videos, canales)
  //    solo si el texto entero es la marca (la firma «YouTube Music» de sus listas pasa a «Música»).
  var parseOriginal = JSON.parse;
  var respuestas = 0, quitados = 0, reescritos = 0;
  var iconosRiel = {};   // título de cada entrada del riel → su tipo de icono: la identidad les pone los iconos de SOP
  var RIEL_FUERA = { FEsubscriptions: 1, FElibrary: 1 };

  // Renderizadores cuyo texto es de la interfaz: ahí sí se reescribe.
  var DE_INTERFAZ = {
    shelfHeaderRenderer: 1, guideEntryRenderer: 1, menuServiceItemRenderer: 1, menuNavigationItemRenderer: 1,
    toggleMenuServiceItemRenderer: 1, buttonRenderer: 1, toggleButtonRenderer: 1, messageRenderer: 1, alertRenderer: 1,
    alertWithButtonRenderer: 1, overlayMessageRenderer: 1, overlayPanelHeaderRenderer: 1, overlayPanelItemRenderer: 1,
    compactLinkRenderer: 1, tvSurfaceHeaderRenderer: 1, chipCloudChipRenderer: 1, emptyStateRenderer: 1,
    backgroundPromoRenderer: 1, searchBarRenderer: 1, tvSecondaryNavSectionRenderer: 1,
    entityMetadataRenderer: 1, twoColumnRenderer: 1, urlSignInRenderer: 1, signInRenderer: 1,
    accountSelectorRenderer: 1, carouselAccountRenderer: 1, pinCodeGateRenderer: 1,
    dialogRenderer: 1, modalWithTitleAndButtonRenderer: 1, confirmDialogRenderer: 1,
    listItemViewModel: 1, buttonViewModel: 1, compactListItemRenderer: 1, kidsHomeRenderer: 1,
    popupRenderer: 1, toastRenderer: 1, settingBooleanRenderer: 1, settingReadOnlyItemRenderer: 1,
    settingActionRenderer: 1, hintRenderer: 1
  };
  function quitable(o) {
    if (!o || typeof o !== 'object' || Array.isArray(o) || o.__sop === 1) return false;
    var g = o.guideEntryRenderer, b = g && g.navigationEndpoint && g.navigationEndpoint.browseEndpoint;
    if (!sesionWebActiva && b && RIEL_FUERA[b.browseId] === 1) return true;
    // «Ocultar Shorts» y «Ocultar En directo» de SOP (T6b): sus entradas del riel y sus tarjetas
    if (g && g.navigationEndpoint && !g.navigationEndpoint.sopDestino) {
      if (OCULTAR.shorts && g.navigationEndpoint.reelWatchEndpoint) return true;
      if (OCULTAR.directo && b && b.browseId === 'FEtopics_live') return true;
    }
    var t = o.tileRenderer;
    if (t && (OCULTAR.shorts || OCULTAR.directo)) {
      var sc = t.onSelectCommand || {};
      if (OCULTAR.shorts && sc.reelWatchEndpoint) return true;
      if (OCULTAR.directo && esDirecto(t)) return true;
    }
    for (var k in o) {
      if (/Renderer$|ViewModel$/.test(k)) return /nudge|promo|upsell|masthead|adslot|^ad[A-Z]|statementbanner/i.test(k);
    }
    return false;
  }
  function esDirecto(t) {
    try { var h = JSON.stringify(t.header || {}); return h.indexOf('"LIVE"') >= 0 || h.indexOf('LIVE_NOW') >= 0; } catch (e) { return false; }
  }
  // Un estante que se quedó sin tarjetas (todas eran Shorts o directos ocultos) se quita entero
  function estanteVacio(o) {
    if (!(OCULTAR.shorts || OCULTAR.directo) || !o || typeof o !== 'object') return false;
    var s = o.shelfRenderer, h = s && s.content && s.content.horizontalListRenderer;
    return !!(h && h.items && h.items.length === 0);
  }
  // Entrada de SOP al pie del riel: únicamente «Ajustes de SOP» (la cuenta vive solo arriba en el riel).
  // Lleva una orden propia (sopDestino) que la interfaz no conoce: el envoltorio de órdenes la manda a SOP, solo con OK.
  // La interfaz pinta esa entrada pero no le guarda los datos (su orden no le dice nada): el OK la reconoce por su título
  var TITULOS_SOP = {};
  function entradasSop(r) {
    var it = r.items, sec = it && it.length && it[0] && it[0].guideSectionRenderer;
    if (!sec || !sec.items || !sec.items.length) return;
    for (var i = 0; i < sec.items.length; i++) {
      var g0 = sec.items[i] && sec.items[i].guideEntryRenderer;
      if (g0 && g0.navigationEndpoint && g0.navigationEndpoint.sopDestino) return;
    }
    function entrada(destino, icono, titulo) {
      iconosRiel[titulo] = icono;
      return { guideEntryRenderer: { navigationEndpoint: { applicationSettingsEndpoint: {}, sopDestino: destino }, icon: { iconType: icono },
        formattedTitle: { simpleText: titulo } } };
    }
    if (TEMA && TEMA.avanzado) {
      TITULOS_SOP = { 'Momentos guardados': 'momentos', 'Ajustes de SOP': 'ajustes' };
      sec.items.push(entrada('momentos', 'BOOKMARK', 'Momentos guardados'));
    } else {
      TITULOS_SOP = { 'Ajustes de SOP': 'ajustes' };
    }
    sec.items.push(entrada('ajustes', 'SETTINGS', 'Ajustes de SOP'));
  }
  // Quita el nombre de la fuente y de sus productos de un texto de la interfaz, sin dejar huecos.
  var MARCA = /YouTube|Google/;
  var DIR_ACTIVAR = /\b(?:yt\.be|youtube\.com|google\.com)\/(?:activate|device)\b/i;
  // También las firmas que la interfaz pone en las tarjetas («Seleccionado por …» en los mixes de la búsqueda).
  var SOLO_MARCA = /^\s*(?:(?:auto-?generated|generado automáticamente|creado automáticamente|seleccionad[oa]s?|elegid[oa]s?|recomendad[oa]s?|curated|selected|recommended)\s+(?:by|por)\s+)?(?:YouTube|Google)(?:[\s\u00a0]+(?:Music|Shorts|Premium|Kids|TV|Mix))?\s*$/i;
  var FIRMA_ELEGIDO = /^\s*(?:seleccionad[oa]s?|elegid[oa]s?|recomendad[oa]s?|curated|selected|recommended)\s+(?:by|por)\s+(?:YouTube|Google)\s*$/i;
  var URL_WORDMARK = /youtube\/wordmark|branding\/livingroom|ytlr\/img\/logo_youtube|ytk-kids-logo/i;
  var URL_FONDO_MARCA = /who_tube_gradient|youtube_account_splash|ftux_immersive|ytm_cast_splash|sign-in-promo|ytlr\/img\/kids\/backgrounds\/|uni_gradient|tv_with_remote/i;
  var VACIO_SVG = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg"/>');
  var olaDataUriCache = '';
  function olaDataUri() {
    if (!olaDataUriCache && typeof TEMA !== 'undefined' && typeof OLA === 'string') {
      olaDataUriCache = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" viewBox="8 24 92 64">' + OLA.replace(/COLOR/g, TEMA.acento) + '</svg>');
    }
    return olaDataUriCache || VACIO_SVG;
  }
  function sinMarca(s) {
    if (!MARCA.test(s)) return s;
    if (FIRMA_ELEGIDO.test(s)) return 'Seleccionado para ti';
    return s
      .replace(/\b(?:Abrir|Ir a|Open|Go to|Descargar|Download|Instalar|Install|Obtener|Get)[\s\u00a0]+(?:la[\s\u00a0]+app[\s\u00a0]+de[\s\u00a0]+)?YouTube[\s\u00a0]+Kids\b/gi, 'Perfil para niños')
      .replace(/YouTube[\s\u00a0]+Kids/gi, 'Perfil para niños')
      .replace(/YouTube[\s\u00a0]+Music/gi, 'Música').replace(/YouTube[\s\u00a0]+Shorts/gi, 'Shorts')
      .replace(/\b(?:la[\s\u00a0]+)?app[\s\u00a0]+de[\s\u00a0]+YouTube\b/gi, 'la app')
      .replace(/\b(Abr(?:ir|e))[\s\u00a0]+YouTube[\s\u00a0]+en\b/gi, '$1 SOP en')
      .replace(/\bOpen[\s\u00a0]+YouTube[\s\u00a0]+on\b/gi, 'Open SOP on')
      .replace(/[\s\u00a0]*\b(?:de|del|en|por|con|para|desde|a|by|on|from|for|with|of|to|at)[\s\u00a0]+(?:YouTube|Google)(?:[\s\u00a0]+(?:Premium|Kids|TV))?/gi, '')
      .replace(/(?:YouTube|Google)(?:[\s\u00a0]+(?:Premium|Kids|TV))?[\s\u00a0]*/gi, '')
      .replace(/[\s\u00a0]{2,}/g, ' ').replace(/\s+([.,:;!?])/g, '$1').trim();
  }
  // Título de cada video, Short o lista según los datos de su tarjeta: el aviso de SOP lo toma de aquí, venga la orden de
  // una tarjeta, de la búsqueda (sus tarjetas son de otro tipo) o del menú de una tarjeta (ahí el foco está en el menú).
  var titulos = {}, nTitulos = 0;
  function anotarTitulo(k, v) {
    var id = v.contentId, t = '';
    if (typeof id !== 'string' || !id) return;
    if (k === 'tileRenderer') t = textoDe(v.metadata && v.metadata.tileMetadataRenderer && v.metadata.tileMetadataRenderer.title);
    else if (k === 'lockupViewModel') t = textoDe(v.metadata && v.metadata.lockupMetadataViewModel && v.metadata.lockupMetadataViewModel.title);
    else t = textoDe(v.title);
    if (!t) return;
    if (nTitulos > 3000) { titulos = {}; nTitulos = 0; }
    if (!(id in titulos)) nTitulos++;
    titulos[id] = t.slice(0, 140);
  }
  // Algunos textos traen su color fijo en los datos (el @nombre de un canal, en blanco): la interfaz lo pone en línea y la
  // hoja no lo alcanza. En el tema claro, el blanco fijo pasa al color de texto de SOP, salvo sobre una miniatura o una insignia.
  var textoArgb = -1;
  function colorDeTexto(n) {
    if (TEMA.oscuro || typeof n !== 'number') return n;
    var c = n >>> 0, a = c >>> 24, r = (c >>> 16) & 255, g = (c >>> 8) & 255, b = c & 255;
    if (a < 200 || r < 230 || g < 230 || b < 230) return n;
    if (textoArgb < 0) { var h = hexA(TEMA.texto); textoArgb = 4278190080 + h[0] * 65536 + h[1] * 256 + h[2]; }
    return textoArgb;
  }
  function recorrer(x, interfaz, prof, sobre) {
    if (!x || typeof x !== 'object' || prof > 60) return;
    if (Array.isArray(x)) {
      for (var i = x.length - 1; i >= 0; i--) {
        if (quitable(x[i])) { x.splice(i, 1); quitados++; }
        else { recorrer(x[i], interfaz, prof + 1, sobre); if (estanteVacio(x[i])) { x.splice(i, 1); quitados++; } }
      }
      return;
    }
    for (var k in x) {
      if (k === 'adPlacements' || k === 'adSlots' || k === 'playerAds') { delete x[k]; quitados++; continue; }
      var v = x[k];
      if (k === 'textColor' && !sobre && typeof v === 'number') { var nc = colorDeTexto(v); if (nc !== v) { x[k] = nc; reescritos++; } continue; }
      if (typeof v === 'string') {
        if (k === 'url') {
          if (URL_WORDMARK.test(v)) { x[k] = olaDataUri(); reescritos++; }
          else if (URL_FONDO_MARCA.test(v)) { x[k] = VACIO_SVG; quitados++; }
        } else if ((k === 'simpleText' || k === 'text' || k === 'label' || k === 'content' || k === 'title') && (interfaz || SOLO_MARCA.test(v))) {
          var n = sinMarca(v);
          if (n !== v) { x[k] = n; reescritos++; }
        }
      } else if (v && typeof v === 'object') {
        // «Suscribirse»: con sesión en la interfaz manda la cuenta web; como invitado usan los Seguidos de SOP
        if (!sesionWebActiva && k === 'subscribeButtonRenderer' && v.channelId) v.subscribed = !!SEGUIDOS[v.channelId];
        if (!sesionWebActiva && k === 'subscriptionStateEntity') { var cs = canalDeClave(v.key); if (cs) v.subscribed = !!SEGUIDOS[cs]; }
        if (k === 'guideEntryRenderer' && v.icon && v.icon.iconType) iconosRiel[sinMarca(textoDe(v.formattedTitle))] = v.icon.iconType;
        if (k === 'tileRenderer' || k === 'lockupViewModel' || k === 'showMenuCommand') { try { anotarTitulo(k, v); } catch (e) { } }
        recorrer(v, interfaz || DE_INTERFAZ[k] === 1, prof + 1, sobre || /[Oo]verlay|[Bb]adge|[Tt]humbnail/.test(k));
      }
    }
  }
  // ---------- el Inicio de SOP (T6a) ----------
  // El Inicio de un invitado trae solo la búsqueda y el aviso de iniciar sesión (la página nunca reproduce, así que nunca
  // aprende qué recomendar). SOP lo llena con sus estantes, armados con las fuentes del Inicio del teléfono (TvInicio.kt) y
  // pintados con las piezas de la interfaz. TvActivity inyecta lo último armado (INICIO) y, si lo rehace, lo manda aquí.
  // Mientras no hay nada armado (la primera vez), una tarjeta de SOP. Sin nada que enfocar, la interfaz espera unos 11 s antes
  // de seguir (medido en el emulador en T2): por eso nunca se deja el Inicio vacío.
  var INICIO = __INICIO__;
  var inicioPintado = '';
  function txt(s) { return { simpleText: String(s) }; }
  function mosaico(it, esShort) {
    var corto = esShort || it.s === true;
    var abrir = corto ? { reelWatchEndpoint: { videoId: it.id } } : { watchEndpoint: { videoId: it.id } };
    var urlMini = (it.miniatura && String(it.miniatura).length > 0)
      ? String(it.miniatura)
      : ('https://i.ytimg.com/vi/' + it.id + '/hqdefault.jpg');
    var mini = { thumbnails: [{ url: urlMini, width: 480, height: 360 }] };
    var marca = corto ? { text: txt('Short'), style: 'SHORTS' } : it.vivo ? { text: txt('EN VIVO'), style: 'LIVE' } : it.d ? { text: txt(it.d), style: 'DEFAULT' } : null;
    var lineas = [];
    if (it.c) lineas.push({ lineRenderer: { items: [{ lineItemRenderer: { text: txt(it.c) } }] } });
    if (it.l) lineas.push({ lineRenderer: { items: [{ lineItemRenderer: { text: txt(it.l) } }] } });
    var menu = [{ menuNavigationItemRenderer: { text: { runs: [{ text: 'Reproducir' }] }, navigationEndpoint: abrir } }];
    if (it.cid) menu.push({ menuNavigationItemRenderer: { text: { runs: [{ text: 'Ir al canal' }] }, navigationEndpoint: { browseEndpoint: { browseId: it.cid } } } });
    return { tileRenderer: {
      style: 'TILE_STYLE_YTLR_DEFAULT',
      header: { tileHeaderRenderer: { thumbnail: mini, thumbnailOverlays: marca ? [{ thumbnailOverlayTimeStatusRenderer: marca }] : [] } },
      metadata: { tileMetadataRenderer: { title: txt(it.t || ''), lines: lineas } },
      onSelectCommand: abrir,
      contentId: it.id,
      contentType: 'TILE_CONTENT_TYPE_VIDEO',
      onLongPressCommand: { showMenuCommand: { contentId: it.id, thumbnail: mini, title: txt(it.t || ''), subtitle: txt(it.c || ''), menu: { menuRenderer: { items: menu } } } }
    }, __sop: 1 };
  }
  function estante(e) {
    var items = [];
    for (var i = 0; i < e.i.length; i++) items.push(mosaico(e.i[i], e.s === true));
    return { shelfRenderer: {
      content: { horizontalListRenderer: { items: items, collapsedItemCount: 0, visibleItemCount: 0 } },
      headerRenderer: { shelfHeaderRenderer: { avatarLockup: { avatarLockupRenderer: { title: { runs: [{ text: e.t }] }, size: 'AVATAR_LOCKUP_SIZE_SMALL' } } } },
      tvhtml5Style: { style: 'TV_SHELF_STYLE_DEFAULT', sizeStrategy: 'TV_SHELF_SIZE_STRATEGY_FIXED' }
    }, __sop: 1, sopClave: e.k || (e.s ? 'shorts' : '') };
  }
  // Pieza H: un mosaico del historial propio, reutilizando `mosaico(it, esShort)` del Inicio de SOP.
  // Pieza M1: pasa la `miniatura` guardada para que la portada de la canción se pinte tal cual se guardó.
  function mosaicoHistorial(h) {
    var it = { id: h.id, t: h.titulo || '', c: h.canal || '', l: '', d: '', s: h.esShort === true,
               miniatura: h.miniatura || '' };
    return mosaico(it, h.esShort === true);
  }
  // Pieza H / Correctivo H2: el estante del Historial de SOP, con la misma forma que `estante()`. Excluye ids ya presentes
  // en la respuesta del servidor (`enServ`) para sumar sin duplicar; si no queda ninguno nuevo o el historial está vacío,
  // devuelve null.
  function estanteHistorial(enServ) {
    if (!HISTORIAL || !HISTORIAL.length) return null;
    var items = [];
    for (var i = 0; i < HISTORIAL.length && items.length < 60; i++) {
      var h = HISTORIAL[i];
      if (!h || typeof h.id !== 'string' || h.id.length !== 11) continue;
      if (enServ && enServ[h.id]) continue;
      items.push(mosaicoHistorial(h));
    }
    if (!items.length) return null;
    return { shelfRenderer: {
      content: { horizontalListRenderer: { items: items, collapsedItemCount: 0, visibleItemCount: 0 } },
      headerRenderer: { shelfHeaderRenderer: { avatarLockup: { avatarLockupRenderer: { title: { runs: [{ text: 'Visto hace poco' }] }, size: 'AVATAR_LOCKUP_SIZE_SMALL' } } } },
      tvhtml5Style: { style: 'TV_SHELF_STYLE_DEFAULT', sizeStrategy: 'TV_SHELF_SIZE_STRATEGY_FIXED' }
    }, __sop: 1 };
  }
  // Correctivo H3: encuentra, dentro de los contenidos de la página Biblioteca, la repisa del servidor cuyo título de
  // cabecera es «Historial». Devuelve el elemento completo del arreglo (no una copia), listo para que H3.2 lo marque
  // con __sop y mute su lista. Si no la encuentra, si su forma no es la esperada, o si su título difiere, devuelve null
  // y el camino H2 de histPropioSiToca sigue intacto.
  //
  // Ruta de la cabecera — A COMPROBAR en el emulador (punto B4.1): las cabeceras que SOP construye (estante,
  // estanteHistorial) llevan el título bajo avatarLockup.avatarLockupRenderer.title. La cabecera del servidor puede
  // tener otra forma; aquí se prueban las dos rutas conocidas y, si ninguna da texto, la ayudante devuelve null y
  // degrada. Las rutas probadas, en orden:
  //   1. sh.avatarLockup.avatarLockupRenderer.title  (la que usa estante())
  //   2. sh.title                                     (forma plana, usada en otras cabeceras de la interfaz)
  function repisaHistorialDeBiblioteca(l) {
    if (!Array.isArray(l)) return null;
    for (var i = 0; i < l.length; i++) {
      var el = l[i];
      if (!el || typeof el !== 'object' || el.__sop === 1) continue;
      var s = el.shelfRenderer;
      if (!s) continue;
      var h = s.headerRenderer && s.headerRenderer.shelfHeaderRenderer;
      if (!h) continue;
      var t = '';
      try {
        if (h.avatarLockup && h.avatarLockup.avatarLockupRenderer && h.avatarLockup.avatarLockupRenderer.title) {
          t = textoDe(h.avatarLockup.avatarLockupRenderer.title);
        } else if (h.title) {
          t = textoDe(h.title);
        }
      } catch (e) { t = ''; }
      if (t !== 'Historial') continue;
      var hl = s.content && s.content.horizontalListRenderer;
      if (!hl || !Array.isArray(hl.items)) return null;
      return el;
    }
    return null;
  }

  var mixesVistos = {};
  function anotarMixDe(x, prof) {
    if (!x || typeof x !== 'object' || prof > 14 || x.__sop === 1) return;
    if (Array.isArray(x)) { for (var i = 0; i < x.length; i++) anotarMixDe(x[i], prof + 1); return; }
    var pp = x.playlistPanelRenderer || x.playlistVideoListRenderer;
    if (pp && typeof pp.playlistId === 'string' && /^(RD|VL|PL|OLAK)/.test(pp.playlistId) && Array.isArray(pp.contents)) {
      var plKey = pp.playlistId.replace(/^VL/, '');
      var ids = [];
      for (var j = 0; j < pp.contents.length; j++) {
        var it = pp.contents[j];
        var v = (it && (it.playlistPanelVideoRenderer || it.playlistVideoRenderer || it.tileRenderer)) || null;
        var w = v && ((v.navigationEndpoint && v.navigationEndpoint.watchEndpoint) || (v.onSelectCommand && v.onSelectCommand.watchEndpoint));
        var vid = (v && (v.videoId || v.contentId)) || (w && w.videoId) || '';
        if (typeof vid === 'string' && vid.length === 11 && ids.indexOf(vid) < 0) ids.push(vid);
      }
      if (ids.length >= 2) mixesVistos[plKey] = ids.slice(0, 60);
    }
    for (var k in x) if (x[k] && typeof x[k] === 'object') anotarMixDe(x[k], prof + 1);
  }
  function recogerIdsServidor(x, mapa, prof) {
    if (!x || typeof x !== 'object' || prof > 12 || x.__sop === 1) return;
    if (Array.isArray(x)) { for (var i = 0; i < x.length; i++) recogerIdsServidor(x[i], mapa, prof + 1); return; }
    if (typeof x.contentId === 'string' && x.contentId.length === 11) mapa[x.contentId] = 1;
    if (x.watchEndpoint && typeof x.watchEndpoint.videoId === 'string' && x.watchEndpoint.videoId.length === 11) mapa[x.watchEndpoint.videoId] = 1;
    if (x.reelWatchEndpoint && typeof x.reelWatchEndpoint.videoId === 'string' && x.reelWatchEndpoint.videoId.length === 11) mapa[x.reelWatchEndpoint.videoId] = 1;
    for (var k in x) {
      if (x[k] && typeof x[k] === 'object') recogerIdsServidor(x[k], mapa, prof + 1);
    }
  }
  function esRespuestaHistorial(r) {
    if (ultBrowseId && Date.now() - ultBrowseEn < 15000) {
      return ultBrowseId === 'FEhistory' || ultBrowseId === 'FElibrary';
    }
    if (/(?:FEhistory|FElibrary)/.test(String(location.hash || ''))) return true;
    try {
      var sn = r && r.contents && r.contents.tvBrowseRenderer && r.contents.tvBrowseRenderer.secondaryNavigation;
      if (sn && JSON.stringify(sn).indexOf('FEhistory') >= 0) return true;
    } catch (e) { }
    return false;
  }
  // Correctivo H2: en Historial/Biblioteca, el estante propio «Visto hace poco» se pinta SIEMPRE que haya entradas propias
  // no presentes ya en la lista del servidor, encima del contenido del servidor (o solo, si el servidor llega vacío).
  // Correctivo H3: en la página Biblioteca, antes de construir la hermana «Visto hace poco», se intenta fundir los
  // propios dentro de la repisa «Historial» del servidor. Si la fusión ocurre, no se construye la hermana (todo en 1).
  // Si no ocurre (no es Biblioteca, no hay repisa, estructura inesperada, ya marcada, o sin propios nuevos para la
  // repisa), el camino H2 sigue exactamente como antes.
  function histPropioSiToca(r) {
    if (!HISTORIAL || !HISTORIAL.length || !esRespuestaHistorial(r)) return false;
    var b = r && r.contents && r.contents.tvBrowseRenderer;
    var c = b && b.content && b.content.tvSurfaceContentRenderer;
    var gr = c && c.content && c.content.gridRenderer;
    if (gr && Array.isArray(gr.items)) {
      if (gr.__sop === 1) return false;
      var enServG = {};
      recogerIdsServidor(gr.items, enServG, 0);
      var nuevosG = [];
      for (var gi = 0; gi < HISTORIAL.length && nuevosG.length < 60; gi++) {
        var hg = HISTORIAL[gi];
        if (!hg || typeof hg.id !== 'string' || hg.id.length !== 11) continue;
        if (enServG[hg.id]) continue;
        nuevosG.push(mosaicoHistorial(hg));
      }
      if (!nuevosG.length) return false;
      gr.__sop = 1;
      Array.prototype.unshift.apply(gr.items, nuevosG);
      if (r.responseContext) r.responseContext.maxAgeSeconds = 0;
      return true;
    }
    var l = c && c.content && c.content.sectionListRenderer && c.content.sectionListRenderer.contents;
    if (!l || !l.length) return false;
    // Correctivo H3: fusión dentro de la repisa «Historial» de la página Biblioteca.
    var esBiblioteca = (ultBrowseId === 'FElibrary') || /FElibrary/.test(String(location.hash || ''));
    if (esBiblioteca) {
      var repisa = repisaHistorialDeBiblioteca(l);
      if (repisa && repisa.__sop !== 1) {
        var hl = repisa.shelfRenderer.content.horizontalListRenderer;
        var enRep = {};
        recogerIdsServidor(hl.items, enRep, 0);
        var nuevosR = [];
        for (var ri = 0; ri < HISTORIAL.length && nuevosR.length < 60; ri++) {
          var hr = HISTORIAL[ri];
          if (!hr || typeof hr.id !== 'string' || hr.id.length !== 11) continue;
          if (enRep[hr.id]) continue;
          nuevosR.push(mosaicoHistorial(hr));
        }
        if (nuevosR.length) {
          repisa.__sop = 1;
          Array.prototype.unshift.apply(hl.items, nuevosR);
          hl.collapsedItemCount = 0;
          hl.visibleItemCount = 0;
          if (r.responseContext) r.responseContext.maxAgeSeconds = 0;
          return true;
        }
        // Sin propios nuevos para la repisa: se cae al camino H2 tal cual. La hermana decidirá con su propio mapa.
      }
    }
    for (var j = 0; j < l.length; j++) if (l[j] && l[j].__sop === 1) return false;
    var enServ = {};
    recogerIdsServidor(l, enServ, 0);
    var estante = estanteHistorial(enServ);
    if (!estante) return false;
    var pos = 0;
    while (pos < l.length && l[pos] && l[pos].searchBarRenderer) pos++;
    l.splice(pos, 0, estante);
    if (r.responseContext) r.responseContext.maxAgeSeconds = 0;
    return true;
  }
  // Pieza H: el aviso que manda TvActivity cuando el reproductor termina de anotar una vista. Actualiza HISTORIAL en
  // memoria; la próxima respuesta de la sección Historial lo pinta.
  window.__sopHistorialAñadido = function (o) {
    if (!o || typeof o !== 'object' || !o.id || String(o.id).length !== 11) return;
    var h = { id: String(o.id), titulo: o.titulo ? String(o.titulo) : '', canal: o.canal ? String(o.canal) : '',
              miniatura: o.miniatura ? String(o.miniatura) : '', esShort: o.esShort === true,
              esMusica: o.esMusica === true, fechaMs: Number(o.fechaMs) || Date.now() };
    // Lo más reciente primero; si el id ya estaba, se mueve arriba.
    var nuevos = [h];
    for (var i = 0; i < HISTORIAL.length; i++) {
      var x = HISTORIAL[i];
      if (x && String(x.id) === h.id) continue;
      nuevos.push(x);
    }
    HISTORIAL = nuevos.slice(0, 60);
    historialUltimaClave = '';
  };
  function tarjetaInicio(n, titulo, texto) {
    return { feedNudgeRenderer: {
      title: { runs: [{ text: titulo }] },
      subtitle: { runs: [{ text: texto }] },
      primaryButton: { buttonRenderer: { isDisabled: false, text: { runs: [{ text: 'Buscar' }] }, command: { searchEndpoint: { query: '' } } } },
      style: n.style, applyModernizedStyle: n.applyModernizedStyle, enableHorizontalButtons: false,
      contentsLocation: n.contentsLocation, trimStyle: n.trimStyle, disableDropShadow: true, selectedButtonIndex: 0
    }, __sop: 1 };
  }
  // Sin cuenta, la respuesta del Inicio llega con «maxAgeSeconds: 0»: la interfaz no la guarda y, al volver de un canal, la
  // vuelve a pedir y deja el foco en el primer mosaico. Con estantes de SOP se guarda 20 min, como las demás secciones
  // (Videojuegos trae 1200), y Atrás deja el foco donde estaba. También se avisa qué piezas va a pintar.
  var PIEZAS_INICIO = ['shelfRenderer', 'shelfHeaderRenderer', 'avatarLockupRenderer', 'horizontalListRenderer', 'tileRenderer',
    'tileHeaderRenderer', 'thumbnailOverlayTimeStatusRenderer', 'tileMetadataRenderer', 'lineRenderer', 'lineItemRenderer',
    'menuRenderer', 'menuNavigationItemRenderer'];
  function guardable(r) {
    try {
      var rc = r.responseContext;
      if (!rc) return;
      rc.maxAgeSeconds = 1200;
      var pd = rc.webResponseContextExtensionData && rc.webResponseContextExtensionData.webResponseContextPreloadData;
      if (pd && pd.preloadMessageNames && pd.preloadMessageNames.push) {
        for (var i = 0; i < PIEZAS_INICIO.length; i++) if (pd.preloadMessageNames.indexOf(PIEZAS_INICIO[i]) < 0) pd.preloadMessageNames.push(PIEZAS_INICIO[i]);
      }
    } catch (e) { }
  }
  function esRespuestaInicio(r) {
    var b = r && r.contents && r.contents.tvBrowseRenderer;
    if (!b) return false;
    if (ultBrowseId && Date.now() - ultBrowseEn < 15000) {
      return ultBrowseId === 'default' || ultBrowseId === 'FEwhat_to_watch';
    }
    var h = String(location.hash || '');
    return /^#?\/?$|^#\/\?/.test(h) || /FEwhat_to_watch/.test(h);
  }
  function claveDeEstanteDom(el) {
    if (!el || typeof el !== 'object') return '';
    if (el.sopClave) return String(el.sopClave);
    if (el.reelShelfRenderer) return 'shorts';
    var s = el.shelfRenderer;
    if (!s) return '';
    var h = s.headerRenderer && s.headerRenderer.shelfHeaderRenderer;
    var tit = '';
    if (h) {
      if (h.avatarLockup && h.avatarLockup.avatarLockupRenderer && h.avatarLockup.avatarLockupRenderer.title) tit = textoDe(h.avatarLockup.avatarLockupRenderer.title);
      else if (h.title) tit = textoDe(h.title);
    }
    var tl = String(tit || '').toLowerCase().trim();
    if (tl === 'shorts') return 'shorts';
    var items = s.content && s.content.horizontalListRenderer && s.content.horizontalListRenderer.items;
    if (items && items.length) {
      var primer = items[0] && (items[0].tileRenderer || items[0].shortsLockupViewModel);
      if (items[0] && items[0].shortsLockupViewModel) return 'shorts';
      if (primer && primer.onSelectCommand && primer.onSelectCommand.reelWatchEndpoint) return 'shorts';
    }
    if (/^porque viste|seguir viendo|continuar viendo/.test(tl)) return 'vistos';
    if (/^lo nuevo de|suscripciones|canales/.test(tl)) return 'canales';
    if (/^porque te gust|favorit/.test(tl)) return 'favorito';
    if (/^m[aá]s sobre/.test(tl)) return 'tema';
    if (/^porque buscaste/.test(tl)) return 'busquedas';
    if (/populares|tendencias|trending/.test(tl)) return 'populares';
    if (/m[uú]sica|music/.test(tl)) return 'musica';
    if (/videojuegos|gaming/.test(tl)) return 'videojuegos';
    if (/noticias|news/.test(tl)) return 'noticias';
    if (/deportes|sports/.test(tl)) return 'deportes';
    return '';
  }
  function personalizarInicio(r) {
    if (!INICIO_CONFIG || !INICIO_CONFIG.activo || !esRespuestaInicio(r)) return;
    var b = r.contents && r.contents.tvBrowseRenderer;
    var c = b && b.content && b.content.tvSurfaceContentRenderer;
    var l = c && c.content && c.content.sectionListRenderer && c.content.sectionListRenderer.contents;
    if (!Array.isArray(l) || !l.length) return;
    var ocultos = INICIO_CONFIG.ocultos || {};
    var orden = Array.isArray(INICIO_CONFIG.orden) ? INICIO_CONFIG.orden : [];
    var rango = {};
    for (var oi = 0; oi < orden.length; oi++) rango[orden[oi]] = oi;
    var fijos = [], estantes = [];
    for (var i = 0; i < l.length; i++) {
      var el = l[i];
      if (!el || typeof el !== 'object') continue;
      if (el.searchBarRenderer || el.feedNudgeRenderer) { fijos.push(el); continue; }
      var cl = claveDeEstanteDom(el);
      if (cl && ocultos[cl]) continue;
      estantes.push({ el: el, idx: i, rank: (cl && rango.hasOwnProperty(cl)) ? rango[cl] : 9999 });
    }
    estantes.sort(function (a, b2) { return a.rank !== b2.rank ? a.rank - b2.rank : a.idx - b2.idx; });
    l.length = 0;
    for (var fi = 0; fi < fijos.length; fi++) l.push(fijos[fi]);
    for (var si = 0; si < estantes.length; si++) l.push(estantes[si].el);
  }
  function inicioPropio(r) {
    if (sesionWebActiva) return;
    var b = r.contents && r.contents.tvBrowseRenderer, c = b && b.content && b.content.tvSurfaceContentRenderer;
    var l = c && c.content && c.content.sectionListRenderer && c.content.sectionListRenderer.contents;
    if (!l || !l.length) return;
    var otros = 0, aviso = -1;
    for (var i = 0; i < l.length; i++) {
      if (l[i] && l[i].feedNudgeRenderer) aviso = i; else if (!(l[i] && l[i].searchBarRenderer)) otros++;
    }
    if (aviso < 0 || otros !== 0) return;
    var e = INICIO && INICIO.e, nuevos = [];
    if (e && e.length) {
      for (var j = 0; j < l.length; j++) if (l[j] && l[j].searchBarRenderer) nuevos.push(l[j]);
      for (var k = 0; k < e.length; k++) if (e[k] && e[k].i && e[k].i.length) nuevos.push(estante(e[k]));
      l.length = 0;
      for (var m = 0; m < nuevos.length; m++) l.push(nuevos[m]);
      inicioPintado = 'datos';
      guardable(r);
      enviar({ t: 'inicio', como: 'datos', estantes: e.length, f: INICIO.f || '', h: INICIO.h || 0 });
    } else if (INICIO && INICIO.fallo) {
      l[aviso] = tarjetaInicio(l[aviso].feedNudgeRenderer, 'No se pudo armar tu Inicio',
        'Revisa la conexión. Mientras, busca o elige una sección del riel.');
      inicioPintado = 'fallo';
      enviar({ t: 'inicio', como: 'fallo' });
    } else {
      l[aviso] = tarjetaInicio(l[aviso].feedNudgeRenderer, 'Preparando tu Inicio…',
        'SOP lo arma con lo que ves. La primera vez tarda unos segundos; mientras, busca o elige una sección del riel.');
      inicioPintado = 'espera';
      enviar({ t: 'inicio', como: 'espera' });
    }
  }
  // E-040: OK dos veces seguidas en la casita del riel refresca el Inicio. Sin cuenta en la interfaz, la app rehace el Inicio de
  // SOP y lo manda a __sopInicioListo con «refresco»; con cuenta, se le pide a la interfaz el suyo otra vez. En los dos casos la
  // respuesta guardada del Inicio (que SOP deja guardar 20 min para que Atrás conserve el foco) se da por caducada: si no, la
  // interfaz pintaría la de antes sin ir a la red.
  var ultimaRespInicio = null, refrescoInicioEn = 0, casaOkEn = 0, tragarOkArriba = false;
  function esCasa(g) {
    var d = g && g.data, be = d && d.navigationEndpoint && d.navigationEndpoint.browseEndpoint;
    return !!(d && ((d.icon && d.icon.iconType === 'WHAT_TO_WATCH') || (be && /^(default|FEwhat_to_watch)$/.test(be.browseId || ''))));
  }
  function pedirInicioOtraVez() {
    try { if (ultimaRespInicio && ultimaRespInicio.responseContext) ultimaRespInicio.responseContext.maxAgeSeconds = 0; } catch (e) { }
    if (!instOrden || !/^#?\/?$|FEwhat_to_watch/.test(String(location.hash || ''))) return;
    try { instOrden.resolveCommand({ browseEndpoint: { browseId: 'default' } }); } catch (e) { }
  }
  function refrescarInicio() {
    if (Date.now() - refrescoInicioEn < 3000) return;   // un refresco a la vez
    refrescoInicioEn = Date.now();
    enviar({ t: 'refrescarInicio', cuenta: !!sesionWebActiva });
    if (sesionWebActiva) pedirInicioOtraVez();
  }
  // Lo que SOP acaba de armar. Si ya se pintaron estantes, no cambia nada: mientras la TV está abierta el Inicio es el mismo
  // (la interfaz lo vuelve a pedir al volver de un canal o al pasar por «Principal», y con otros estantes el foco saltaría);
  // lo nuevo queda guardado para la próxima apertura. Si se ve la espera (o el fallo), se le pide a la interfaz que lo pida.
  window.__sopInicioListo = function (d, refresco) {
    if (sesionWebActiva || !d || typeof d !== 'object') return;
    // E-040: lo rehecho a pedido (doble OK en la casita) sí se pinta ya, aunque haya estantes a la vista
    if (refresco) {
      if (d.e && d.e.length) { INICIO = d; inicioPintado = 'refresco'; pedirInicioOtraVez(); }
      return;
    }
    if (inicioPintado === 'datos') return;
    INICIO = d;
    var enInicio = /^#?\/?$|FEwhat_to_watch/.test(String(location.hash || ''));
    var hay = !!(d.e && d.e.length);
    // Se vuelve a pedir solo si cambia lo que se ve: estantes donde había espera o fallo, o el fallo donde había espera
    if (enInicio && instOrden && ((hay && (inicioPintado === 'espera' || inicioPintado === 'fallo')) || (d.fallo && inicioPintado === 'espera'))) {
      try { instOrden.resolveCommand({ browseEndpoint: { browseId: 'FEwhat_to_watch' } }); } catch (e) { }
    }
  };
  function leerTopbar(o, prof) {
    var res = { signIn: false, cmd: null, nombre: '' };
    if (!o || typeof o !== 'object' || prof > 6) return res;
    if (Array.isArray(o)) {
      for (var i = 0; i < o.length; i++) {
        var sub = leerTopbar(o[i], prof + 1);
        if (sub.signIn) res.signIn = true;
        if (sub.cmd && !res.cmd) res.cmd = sub.cmd;
        if (sub.nombre && !res.nombre) res.nombre = sub.nombre;
      }
      return res;
    }
    var ic = o.icon && o.icon.iconType;
    if (ic === 'SIGN_IN') res.signIn = true;
    var nep = o.navigationEndpoint || o.onSelectCommand || o.command;
    if (nep && nep.signalNavigationEndpoint && nep.signalNavigationEndpoint.signal === 'ACCOUNT_SETTINGS' && !res.cmd) {
      res.cmd = nep;
    }
    var nom = textoDe(o.accountName || o.channelHandle);
    if (nom && !res.nombre) res.nombre = nom;
    for (var k in o) {
      if (o[k] && typeof o[k] === 'object') {
        var s = leerTopbar(o[k], prof + 1);
        if (s.signIn) res.signIn = true;
        if (s.cmd && !res.cmd) res.cmd = s.cmd;
        if (s.nombre && !res.nombre) res.nombre = s.nombre;
      }
    }
    return res;
  }
  function medirEscala() {
    var dpr = window.devicePixelRatio || 1;
    var iw = window.innerWidth || 0;
    var ih = window.innerHeight || 0;
    var cw = (document.documentElement && document.documentElement.clientWidth) || 0;
    var sw = (document.documentElement && document.documentElement.scrollWidth) || 0;
    var vvs = (window.visualViewport && typeof window.visualViewport.scale === 'number') ? window.visualViewport.scale : -1;
    var fs = (document.documentElement && document.documentElement.style && document.documentElement.style.fontSize) || '';
    return {
      iw: iw, ih: ih, cw: cw, sw: sw, vvs: vvs, dpr: dpr,
      fisico: Math.round(iw * dpr), fs: fs
    };
  }
  function ajustarFuenteRaizSiDesborda() {
    try {
      var de = document.documentElement;
      if (!de) return false;
      var cw = de.clientWidth || 0;
      var iw = window.innerWidth || 0;
      var vvs = (window.visualViewport && typeof window.visualViewport.scale === 'number') ? window.visualViewport.scale : 1;
      if (cw > 0 && iw > cw + 2 && Math.abs(vvs - 1) <= 0.02) {
        var ideal = (Math.round(cw * 10000 / 1280) / 100) + '%';
        if (de.style.fontSize !== ideal) {
          de.style.fontSize = ideal;
          try { window.dispatchEvent(new Event('resize')); } catch (e) { }
          return true;
        }
      }
    } catch (e) { }
    return false;
  }
  function revisarSesion(r) {
    var activa = null, nom = '';
    try {
      var stp = r.responseContext && r.responseContext.serviceTrackingParams;
      if (stp && stp.length) {
        for (var i = 0; i < stp.length; i++) {
          var ps = stp[i] && stp[i].params;
          if (!ps) continue;
          for (var j = 0; j < ps.length; j++) {
            if (ps[j] && ps[j].key === 'logged_in') { activa = ps[j].value === '1'; break; }
          }
          if (activa !== null) break;
        }
      }
      if (r.topbar) {
        var tb = leerTopbar(r.topbar, 0);
        if (tb.cmd) cmdCuenta = tb.cmd;
        if (tb.nombre) nom = tb.nombre;
        if (activa === null) activa = !tb.signIn && (!!tb.cmd || !!tb.nombre);
      }
      if (r.actions && r.actions.length) {
        var tbA = leerTopbar(r.actions, 0);
        if (tbA.nombre) nom = tbA.nombre;
      }
    } catch (e) { }
    if (activa === null) return;
    var nomFinal = activa ? (nom || nombreCuenta) : '';
    if (activa !== sesionWebActiva || nomFinal !== nombreCuenta) {
      // Pieza A: al cambiar la sesión, el contexto de la secuencia guardado deja de valer (puede ser el de
      // invitado o el de la cuenta anterior). Se tira aquí mismo, antes de actualizar la firma.
      ultContextoYt = null;
      ultContextoYtFirma = null;
      sesionWebActiva = activa;
      nombreCuenta = nomFinal;
      CUENTA.vinculada = activa;
      CUENTA.nombre = nomFinal;
      shortsVistos = {};
      seqContRiel = '';
      var antes = medirEscala();
      var ajustada = ajustarFuenteRaizSiDesborda();
      enviar({ t: 'sesionWeb', activa: activa, nombre: nomFinal, escala: medirEscala(), escalaAntes: ajustada ? antes : null });
      forzarTemaOscuro();   // Pieza O: la sesión cambió, la interfaz puede repintar con su tema; se vuelve a forzar
    }
  }
  function abrirCuentaInterfaz() {
    if (!instOrden) return false;
    var cmd = cmdCuenta || { signalNavigationEndpoint: { signal: 'ACCOUNT_SETTINGS' } };
    try { instOrden.resolveCommand(cmd); return true; } catch (e) { return false; }
  }
  window.__sopAbrirCuenta = abrirCuentaInterfaz;
  var shortsVistos = {}, seqContRiel = '', ultContextoYt = null, cortoRielToken = 0, esperandoTandaRielHasta = 0;
  var ultBrowseId = '', ultBrowseEn = 0, enMusica = false;
  function registrarBrowseId(bid) {
    if (!bid || typeof bid !== 'string') return;
    ultBrowseId = bid;
    ultBrowseEn = Date.now();
    if (/^(FEtopics_music|FEmusic)/i.test(bid)) enMusica = true;
    else if (/^(default|FEwhat_to_watch|FEsubscriptions|FEtopics_gaming|FEtopics_news|FEtopics_live|FEtopics_sports|FEhistory|FElibrary|FEexplore)$/i.test(bid)) enMusica = false;
  }
  try {
    var origXhrSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send = function (body) {
      try {
        if (typeof body === 'string' && body.length > 40 && body.charAt(0) === '{' && body.indexOf('"context"') > 0 && body.indexOf('"client"') > 0) {
          var p = parseOriginal(body);
          if (p && p.context && p.context.client) {
            // Pieza A: el contexto se guarda junto a la firma de la sesión vigente al capturarlo.
            ultContextoYt = p.context;
            ultContextoYtFirma = firmaSesion();
          }
          if (p && typeof p.browseId === 'string') registrarBrowseId(p.browseId);
        }
      } catch (e) { }
      return origXhrSend.apply(this, arguments);
    };
  } catch (e) { }
  // Pieza A: el contexto de la secuencia tiene que ser el de la sesión que la interfaz tiene ahora mismo.
  // El script no puede leer las cookies de sesión (son HttpOnly), así que la firma es la que ya mantiene
  // revisarSesion: sesionWebActiva + nombreCuenta. Se guarda junto al contexto capturado; si la firma
  // cambia, el contexto guardado deja de valer y se descarta. El próximo XHR de la interfaz con
  // `context.client` lo repone —ya con la sesión nueva— antes de que se vuelva a pedir una tanda.
  var ultContextoYtFirma = null;
  function firmaSesion() { return (sesionWebActiva ? '1' : '0') + '|' + (nombreCuenta || ''); }
  function contextoYt() {
    var f = firmaSesion();
    if (ultContextoYt && ultContextoYtFirma === f) return ultContextoYt;
    if (ultContextoYt && ultContextoYtFirma !== f) {
      // La sesión cambió desde que se capturó: no vale reutilizarlo. Se tira y se pide uno nuevo en el próximo XHR.
      ultContextoYt = null;
      ultContextoYtFirma = null;
    }
    try {
      var c = window.ytcfg && window.ytcfg.get && window.ytcfg.get('INNERTUBE_CONTEXT');
      if (c && c.client) { ultContextoYt = c; ultContextoYtFirma = f; return c; }
    } catch (e) { }
    return null;
  }
  // Anuncios fuera de la tanda: marca «esto es un anuncio» una entrada de reel_watch_sequence.
  // El marcador más fiable de los que se ven en secuencias públicas es `adClientParams` no vacío
  // dentro de `reelWatchEndpoint`; le sigue `adSlotEntry`/`adSlot`. `params` vacío NO sirve solo:
  // algunos Shorts normales también lo traen vacío en la primera entrada.
  // A COMPROBAR en la verificación: si en una tanda real los anuncios solo traen `params` (y no
  // `adClientParams` ni `adSlotEntry`), hay que sumar ese marcador aquí antes de cerrar la pieza.
  function esEntradaDeAnuncio(e) {
    if (!e || typeof e !== 'object') return false;
    if (e.adSlotRenderer || e.adSlotEntryRenderer) return true;
    var rw = e.command && e.command.reelWatchEndpoint;
    if (!rw) return false;
    if (rw.adClientParams && String(rw.adClientParams).length > 0) return true;
    if (rw.adSlotEntry || rw.adSlot) return true;
    if (rw.isAd === true) return true;
    if (rw.adLoggingData && typeof rw.adLoggingData === 'object') return true;
    return false;
  }
  function pedirTandaShorts(token, idRespaldo, abrirAlLlegar, titRespaldo, saltos, tokenOrden) {
    var ctx = contextoYt();
    if (!token || !ctx) {
      if (abrirAlLlegar) abrirCortoDesdeRiel(idRespaldo, titRespaldo, [], tokenOrden);
      return;
    }
    try {
      fetch('/youtubei/v1/reel/reel_watch_sequence?prettyPrint=false&t=' + Date.now(), {
        method: 'POST',
        credentials: 'include',
        cache: 'no-store',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ context: ctx, sequenceParams: token })
      }).then(function (resp) { return resp.json(); }).then(function (j) {
        if (abrirAlLlegar && tokenOrden !== cortoRielToken) return;
        var cont = (j && j.continuation) ? String(j.continuation) : '';
        if (cont) seqContRiel = cont;
        var entries = (j && j.entries) || [], nuevos = [], vistosLocal = {}, anuncios = 0;
        for (var i = 0; i < entries.length; i++) {
          if (esEntradaDeAnuncio(entries[i])) { anuncios++; continue; }
          var rw = entries[i] && entries[i].command && entries[i].command.reelWatchEndpoint;
          var vid = rw && rw.videoId ? String(rw.videoId) : '';
          if (vid && !shortsVistos[vid] && !vistosLocal[vid]) {
            vistosLocal[vid] = 1;
            nuevos.push(vid);
          }
        }
        if (anuncios > 0) enviar({ t: 'anunciosFuera', cuantos: anuncios, desde: 'secuencia' });
        if (nuevos.length === 0 && cont && saltos < 2) {
          pedirTandaShorts(cont, idRespaldo, abrirAlLlegar, titRespaldo, saltos + 1, tokenOrden);
          return;
        }
        if (nuevos.length > 0) {
          for (var k = 0; k < nuevos.length; k++) shortsVistos[nuevos[k]] = 1;
          if (abrirAlLlegar) abrirCortoDesdeRiel(nuevos[0], '', nuevos.slice(1), tokenOrden);
          else enviar({ t: 'colaShorts', base: idRespaldo, ids: nuevos });
        } else if (abrirAlLlegar) {
          abrirCortoDesdeRiel(idRespaldo, titRespaldo, [], tokenOrden);
        }
      }).catch(function () {
        if (abrirAlLlegar && tokenOrden === cortoRielToken) abrirCortoDesdeRiel(idRespaldo, titRespaldo, [], tokenOrden);
      });
    } catch (e) {
      if (abrirAlLlegar) abrirCortoDesdeRiel(idRespaldo, titRespaldo, [], tokenOrden);
    }
  }
  function limpiar(r) {
    revisarSesion(r);
    if (r && typeof r === 'object' && (r.replacementEndpoint || r.sequenceContinuation || (r.entries && r.continuation))) {
      if (r.responseContext) r.responseContext.maxAgeSeconds = 0;
    }
    if (Date.now() < cortoRielPendienteHasta) {
      try { if (r && typeof r === 'object' && rielClaves.length < 6) rielClaves.push(Object.keys(r).filter(function (k) { return k !== 'responseContext'; }).slice(0, 6).join(',')); } catch (e) { }
      if (Date.now() - okAbrirEn > 9000) { cortoRielPendienteHasta = 0; }
      else {
        var xRiel = idDe(r.replacementEndpoint, 0) ||
          (r.playerResponse && r.playerResponse.videoDetails && r.playerResponse.videoDetails.videoId
            ? { id: r.playerResponse.videoDetails.videoId, tipo: 'short', seg: 0, lista: '' } : null);
        if (xRiel && xRiel.id) {
          var titRiel = tituloDeOrden({ reelItemWatchResponse: r }) ||
            (r.playerResponse && r.playerResponse.videoDetails && r.playerResponse.videoDetails.title ? String(r.playerResponse.videoDetails.title).slice(0, 140) : '');
          var seqCont = r.sequenceContinuation ? String(r.sequenceContinuation) : '';
          var tok = ++cortoRielToken;
          if (!shortsVistos[xRiel.id]) {
            shortsVistos[xRiel.id] = 1;
            abrirCortoDesdeRiel(xRiel.id, titRiel, [], tok);
            if (seqCont) pedirTandaShorts(seqCont, xRiel.id, false, '', 0, tok);
          } else {
            cortoRielPendienteHasta = 0;
            esperandoTandaRielHasta = Date.now() + 8000;
            pedirTandaShorts(seqContRiel || seqCont, xRiel.id, true, titRiel, 0, tok);
          }
        }
      }
    }
    if (r.contents && r.contents.tvBrowseRenderer && /^(default|FEwhat_to_watch)$/.test(ultBrowseId) && Date.now() - ultBrowseEn < 15000) ultimaRespInicio = r;
    try { anotarMixDe(r, 0); } catch (e) { }
    inicioPropio(r);
    try { personalizarInicio(r); } catch (e) { }
    try { if (histPropioSiToca(r)) enviar({ t: 'historialPintado', estantes: 1, items: Math.min(HISTORIAL.length, 60) }); } catch (e) { }
    if (r.startupBehaviours) { delete r.startupBehaviours; quitados++; }   // «volver a los Shorts» al arrancar
    if (r.footer && r.items) { delete r.footer; quitados++; }               // la Configuración de la interfaz
    recorrer(r, false, 0, false);
    try { entradasSop(r); } catch (e) { }                                    // en su lugar, las de SOP (T6b)
  }
  JSON.parse = function () {
    var r = parseOriginal.apply(this, arguments);
    try {
      if (r && typeof r === 'object' && r.responseContext) {
        if (r.contents || r.continuationContents || r.onResponseReceivedActions || r.items) respuestas++;
        limpiar(r);
      }
    } catch (e) { }
    return r;
  };

  // ---------- la orden de abrir ----------
  function idDe(c, prof) {
    if (!c || typeof c !== 'object' || prof > 4) return null;
    if (c.watchEndpoint && c.watchEndpoint.videoId) return { id: c.watchEndpoint.videoId, tipo: 'video', seg: c.watchEndpoint.startTimeSeconds || 0, lista: c.watchEndpoint.playlistId || '' };
    if (c.reelWatchEndpoint && c.reelWatchEndpoint.videoId) return { id: c.reelWatchEndpoint.videoId, tipo: 'short', seg: 0, lista: '' };
    if (c.watchPlaylistEndpoint && c.watchPlaylistEndpoint.playlistId) return { id: c.watchPlaylistEndpoint.playlistId, tipo: 'lista', seg: 0, lista: c.watchPlaylistEndpoint.playlistId };
    var listas = [
      c.commandExecutorCommand && c.commandExecutorCommand.commands,
      c.serialCommand && c.serialCommand.commands,
      c.parallelCommand && c.parallelCommand.commands
    ];
    for (var j = 0; j < listas.length; j++) {
      var lista = listas[j];
      if (!lista || !lista.length) continue;
      for (var i = 0; i < lista.length; i++) { var x = idDe(lista[i], prof + 1); if (x) return x; }
    }
    return null;
  }
  function caminoReel(c, prof) {
    if (!c || typeof c !== 'object' || prof > 4) return '';
    if (c.reelWatchEndpoint) return c.reelWatchEndpoint.videoId ? 'reelWatchEndpoint(con id)' : 'reelWatchEndpoint(sin id)';
    var env = [
      ['commandExecutorCommand', c.commandExecutorCommand && c.commandExecutorCommand.commands],
      ['serialCommand', c.serialCommand && c.serialCommand.commands],
      ['parallelCommand', c.parallelCommand && c.parallelCommand.commands]
    ];
    for (var j = 0; j < env.length; j++) {
      var lista = env[j][1];
      if (!lista || !lista.length) continue;
      for (var i = 0; i < lista.length; i++) {
        var sub = caminoReel(lista[i], prof + 1);
        if (sub) return env[j][0] + '>' + sub;
      }
    }
    return '';
  }
  // Título para el aviso y el vigía. Primero, el de los datos que trae la orden: la entrada Shorts del riel abre un Short
  // sin tarjeta (con solo pasar el foco por ella la interfaz manda la orden, y la segunda trae los datos del Short).
  function textoDe(x) {
    if (!x) return '';
    if (typeof x === 'string') return x;
    if (x.simpleText) return String(x.simpleText);
    if (typeof x.content === 'string') return x.content;
    if (x.runs && x.runs.length) { var s = ''; for (var i = 0; i < x.runs.length; i++) s += (x.runs[i] && x.runs[i].text) || ''; return s; }
    return '';
  }
  function tituloDeOrden(c) {
    try {
      var r = c && c.reelItemWatchResponse;
      var h = r && r.overlay && r.overlay.reelPlayerOverlayRenderer && r.overlay.reelPlayerOverlayRenderer.reelPlayerHeaderSupportedRenderers;
      return textoDe(h && h.reelPlayerHeaderRenderer && h.reelPlayerHeaderRenderer.reelTitleText).slice(0, 140);
    } catch (e) { return ''; }
  }
  function tarjetaEnfocada() {
    var f = document.activeElement;
    return (f && f.closest && f.closest('ytlr-tile-renderer, yt-lockup-view-model')) || null;
  }
  // Si no, el de la tarjeta enfocada: la primera línea que no es una duración ni una marca corta. Nunca el de otro botón:
  // fuera de una tarjeta el foco puede estar en el riel o en el botón de iniciar sesión, y ese texto no es el título.
  function tituloEnfocado() {
    try {
      var t = tarjetaEnfocada();
      if (!t) return '';
      var lineas = String(t.innerText || '').split('\n');
      for (var i = 0; i < lineas.length && i < 6; i++) {
        var l = lineas[i].trim();
        if (l.length < 3 || /^[\d:]+$/.test(l) || (l.length <= 8 && l === l.toUpperCase())) continue;
        return l.slice(0, 140);
      }
    } catch (e) { }
    return '';
  }
  function esDeCuenta(c, prof) {
    if (!c || typeof c !== 'object' || prof > 4) return false;
    if (c.startSignInCommand || c.signInEndpoint) return true;
    // Lo que pide cuenta (suscribirse, votar, guardar): para un invitado acaba en la pantalla de iniciar sesión de la interfaz.
    if (c.authDeterminedCommand || c.authRequiredCommand || c.identityActionContext) return true;
    if (c.signalNavigationEndpoint && c.signalNavigationEndpoint.signal === 'ACCOUNT_SETTINGS') return true;
    var l = c.commandExecutorCommand && c.commandExecutorCommand.commands;
    if (l && l.length) for (var i = 0; i < l.length; i++) if (esDeCuenta(l[i], prof + 1)) return true;
    return false;
  }
  // «Suscribirse» o «Anular suscripción» de un botón de la interfaz: solo lee acciones de comando directas, nunca
  // renderizadores o respuestas anidadas (como reelItemWatchResponse), que también traen endpoints de suscripción dentro.
  function suscripcion(c, prof) {
    if (!c || typeof c !== 'object' || prof > 4 || c.openPopupAction) return null;
    if (Array.isArray(c)) {
      for (var i = 0; i < c.length; i++) { var r = suscripcion(c[i], prof + 1); if (r) return r; }
      return null;
    }
    var e = c.subscribeEndpoint || c.unsubscribeEndpoint;
    if (e && e.channelIds && /^UC[\w-]{22}$/.test(e.channelIds[0])) return { id: e.channelIds[0], on: !!c.subscribeEndpoint };
    var listas = [
      c.commandExecutorCommand && c.commandExecutorCommand.commands,
      c.serialCommand && c.serialCommand.commands,
      c.parallelCommand && c.parallelCommand.commands,
      c.signalServiceEndpoint && c.signalServiceEndpoint.actions
    ];
    for (var j = 0; j < listas.length; j++) {
      if (listas[j]) { var rx = suscripcion(listas[j], prof + 1); if (rx) return rx; }
    }
    return null;
  }
  function sinAbrir(c) {
    var l = c && c.commandExecutorCommand && c.commandExecutorCommand.commands;
    if (!l || !l.length) return null;
    var resto = [];
    for (var i = 0; i < l.length; i++) if (!idDe(l[i], 0)) resto.push(l[i]);
    return resto.length ? { commandExecutorCommand: { commands: resto } } : null;
  }
  var ordenLista = false, bienvenidas = 0;
  // T3: la entrada «Shorts» del riel manda abrir los Shorts con solo dejar el foco en ella (hallazgo de T1); con el reproductor
  // de SOP eso lo abriría al bajar por el riel. Decisión de T3: esa orden solo pasa si se acaba de pulsar OK.
  // La interfaz no repite la orden al pulsar OK (solo pasa el foco al contenido): con OK sobre esa entrada la manda el script.
  var okEn = 0, okAbrirEn = 0, instOrden = null; var sopEn = 0;   // la última entrada de SOP abierta (la orden llega dos veces por OK)
  var cortoRielPendienteHasta = 0, ultimoShortRiel = { id: '', en: 0 }, rielClaves = [];
  function abrirCortoDesdeRiel(id, titulo, siguientes, tokenOrden) {
    cortoRielPendienteHasta = 0;
    esperandoTandaRielHasta = 0;
    if (!id) return;
    if (tokenOrden === undefined && Date.now() - okAbrirEn > 9000) {
      enviar({ t: 'cortoBloqueado', camino: 'respuesta reel sin OK', id: id, desde: 'riel', donde: String(location.hash || '').slice(0, 80) });
      return;
    }
    if (ultimoShortRiel.id === id && Date.now() - ultimoShortRiel.en < 3000) return;
    ultimoShortRiel = { id: id, en: Date.now() };
    pausarMedida();
    trasReproductor = true;
    enviar({ t: 'abrir', id: id, tipo: 'short', seg: 0, lista: '', titulo: titulo || titulos[id] || '', siguientes: siguientes || [], desde: 'fuera', donde: String(location.hash || '').slice(0, 80) });
  }
  // T6a: al volver a estar a la vista, la interfaz manda abrir su página principal («default») y el Inicio se recarga con el
  // foco en el primer mosaico. Tras el reproductor de SOP eso se descarta una vez: Atrás vuelve a la misma tarjeta (hallazgo (b)).
  var trasReproductor = false, volverHasta = 0;
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'visible' && trasReproductor) { trasReproductor = false; volverHasta = Date.now() + 3000; }
  }, true);
  window.addEventListener('keyup', function (e) {
    if (tragarOkArriba && (e.keyCode === 13 || e.keyCode === 23)) { tragarOkArriba = false; e.preventDefault(); e.stopPropagation(); }
  }, true);
  window.addEventListener('mouseup', function (e) {
    if (e && e.isTrusted && e.button === 0) { okEn = Date.now(); okAbrirEn = okEn; }
  }, true);
  window.addEventListener('keydown', function (e) {
    if (e.keyCode === 37 || e.keyCode === 38 || e.keyCode === 39 || e.keyCode === 40 || e.keyCode === 4 || e.keyCode === 27) {
      okAbrirEn = 0;
      cortoRielPendienteHasta = 0;
      if (e.keyCode === 4 || e.keyCode === 27) { cortoRielToken++; esperandoTandaRielHasta = 0; }
      return;
    }
    if (e.keyCode !== 13 && e.keyCode !== 23) return;
    okEn = Date.now();
    okAbrirEn = okEn;
    try {
      var f = document.activeElement, g = f && f.closest && f.closest('ytlr-guide-entry-renderer');
      // E-040: el primer OK en la casita hace lo de siempre (pasa el foco al contenido); el segundo, seguido, ya cae en el
      // primer mosaico: no abre nada y refresca el Inicio.
      if (!e.repeat) {
        if (casaOkEn && okEn - casaOkEn < 700) {
          casaOkEn = 0; okAbrirEn = 0; tragarOkArriba = true;
          e.preventDefault(); e.stopPropagation();
          refrescarInicio();
          return;
        }
        casaOkEn = esCasa(g) ? okEn : 0;
      }
      var ne = g && g.data && g.data.navigationEndpoint;
      var destino = g && !g.data ? TITULOS_SOP[String(g.textContent || '').trim()] : null;
      if (destino) {
        okAbrirEn = 0;
        e.preventDefault(); e.stopPropagation();
        if (Date.now() - sopEn > 1000) {
          sopEn = Date.now();
          if (destino === 'cuenta') abrirCuentaInterfaz();
          else enviar({ t: 'ajustes', seccion: destino });
        }
        return;
      }
      if (ne && ((ne.reelWatchEndpoint && !ne.reelWatchEndpoint.videoId) || ne.sopDestino) && instOrden) {
        e.preventDefault(); e.stopPropagation();
        if (ne.reelWatchEndpoint && !ne.reelWatchEndpoint.videoId) {
          cortoRielPendienteHasta = Date.now() + 8000;
          // E-021: si en 8,5 s no se abrió ningún Short, el vigía apunta qué respuestas llegaron (sin inventar ninguno)
          rielClaves = []; var abiertoAntes = ultimoShortRiel.en;
          setTimeout(function () {
            if (ultimoShortRiel.en !== abiertoAntes || esperandoTandaRielHasta > Date.now()) return;
            enviar({ t: 'cortoBloqueado', camino: 'riel sin Short en la respuesta: ' + (rielClaves.join(' | ') || 'ninguna respuesta'),
              id: '', desde: 'riel', donde: String(location.hash || '').slice(0, 80) });
          }, 8500);
        }
        instOrden.resolveCommand(ne);
      } else if (ne && !ne.reelWatchEndpoint) {
        okAbrirEn = 0;
      }
    } catch (er) { }
  }, true);
  function engancharOrden() {
    var y = window._yttv;
    if (!y) return false;
    var hecho = false;
    for (var k in y) {
      try {
        var inst = y[k] && y[k].instance;
        if (inst && typeof inst.resolveCommand === 'function') {
          if (!inst.__sop) {
            var original = inst.resolveCommand;
            inst.resolveCommand = function (cmd) {
              // T2: al pulsar Atrás en la raíz, la interfaz lanza la despedida de salida; se cierra y vuelve a la SOP de siempre.
              // Las demás órdenes de cuenta/bienvenida/cambiador pasan libres para entrar por código y cambiar de cuenta.
              var bienvenida = cmd && cmd.startWelcomeCommand;
              if (bienvenida) {
                var ctx = bienvenida.identityActionContext;
                if (ctx && ctx.eventTrigger === 'ACCOUNT_EVENT_TRIGGER_ON_EXIT') { bienvenidas++; enviar({ t: 'salir' }); return true; }
              }
              // Las entradas de SOP del riel: la interfaz manda su orden también al pasar el foco; solo cuenta la del OK
              if (cmd && cmd.sopDestino) {
                if (Date.now() - okEn < 1500 && Date.now() - sopEn > 1000) {
                  sopEn = Date.now();
                  if (cmd.sopDestino === 'cuenta') abrirCuentaInterfaz();
                  else enviar({ t: 'ajustes', seccion: String(cmd.sopDestino) });
                }
                return true;
              }
              if (cmd && cmd.applicationSettingsEndpoint) { enviar({ t: 'ajustes' }); return true; }
              // «Suscribirse» como invitado va a los Seguidos de SOP; con sesión en la interfaz manda la cuenta web.
              if (!sesionWebActiva && Date.now() - okEn < 1500 && !idDe(cmd, 0) && !(cmd && cmd.browseEndpoint)) {
                var sub = null;
                try { sub = suscripcion(cmd, 0); } catch (e) { }
                // E-022: con el foco en una tarjeta o en el riel no se pulsó «Suscribirse»: una orden de suscripción que llega
                // entonces no es de la persona y no cambia los Seguidos (salía «Ya no sigues este canal.» sobre una tarjeta)
                var fSub = document.activeElement;
                if (sub && (tarjetaEnfocada() || (fSub && fSub.closest && fSub.closest('ytlr-guide-entry-renderer')))) {
                  enviar({ t: 'suscripcionIgnorada', on: sub.on, donde: String(location.hash || '').slice(0, 80) });
                  sub = null;
                }
                if (sub) {
                  if (sub.on) SEGUIDOS[sub.id] = 1; else delete SEGUIDOS[sub.id];
                  enviar({ t: 'seguir', id: sub.id, on: sub.on });
                  var hechas = {}, bs = document.querySelectorAll('ytlr-subscribe-button-renderer');
                  for (var bi = 0; bi < bs.length; bi++) {
                    var bd = bs[bi].data, clave = bd && bd.channelId === sub.id && bd.subscribedEntityKey;
                    if (!clave || hechas[clave]) continue;
                    hechas[clave] = 1;
                    try {
                      original.call(this, { entityUpdateCommand: { entityBatchUpdate: { mutations: [{ entityKey: clave, type: 'ENTITY_MUTATION_TYPE_REPLACE',
                        payload: { subscriptionStateEntity: { key: clave, subscribed: sub.on } } }] } } });
                    } catch (e) { }
                  }
                  return true;
                }
              }
              var be = cmd && cmd.browseEndpoint;
              if (be && typeof be.browseId === 'string') registrarBrowseId(be.browseId);
              if (cmd && cmd.searchEndpoint) enMusica = false;
              if (be || (cmd && cmd.searchEndpoint)) okAbrirEn = 0;
              if (be && be.browseId === 'default' && Date.now() < volverHasta) { volverHasta = 0; enviar({ t: 'inicio', como: 'quieto' }); return true; }
              var camReel = '';
              try { camReel = caminoReel(cmd, 0); } catch (e) { }
              var x = null;
              try { x = idDe(cmd, 0); } catch (e) { }
              // Pieza C: los Shorts se abren solo con OK reciente del usuario, en toda cuenta y toda entrada.
              if ((camReel || (x && x.tipo === 'short')) && Date.now() - okAbrirEn > 1500) {
                var fAct = document.activeElement;
                var origenFocus = tarjetaEnfocada() ? 'tarjeta' : (fAct && fAct.closest && fAct.closest('ytlr-guide-entry-renderer') ? 'riel' : 'fuera');
                enviar({ t: 'cortoBloqueado', camino: camReel || 'short', id: x ? x.id : '', desde: origenFocus, donde: String(location.hash || '').slice(0, 80) });
                return true;
              }
              if (x) {
                var focoTarj = tarjetaEnfocada();
                if (x.tipo === 'video' && focoTarj && esShortTile(focoTarj)) x.tipo = 'short';
                if (x.tipo === 'short' && (Date.now() < esperandoTandaRielHasta || (!focoTarj && shortsVistos[x.id]))) return true;
                if (x.tipo === 'short') cortoRielPendienteHasta = 0;
                pausarMedida();   // el reproductor de SOP tapa la página: ese rato no es un cuadro
                trasReproductor = true;
                var hashStr = String(location.hash || '');
                var listaAct = (x.lista || listaDePagina() || '').replace(/^VL/, '');
                var sigAbrir = [];
                if (listaAct && focoTarj) {
                  var filasAb = filasDe(focoTarj), seenAb = (x.tipo === 'lista');
                  for (var fi = 0; fi < filasAb.length && sigAbrir.length < 50; fi++) {
                    if (seenAb && filasAb[fi].id !== x.id && sigAbrir.indexOf(filasAb[fi].id) < 0) sigAbrir.push(filasAb[fi].id);
                    if (filasAb[fi].id === x.id) seenAb = true;
                  }
                }
                if (sigAbrir.length === 0 && listaAct && mixesVistos[listaAct]) {
                  var mv = mixesVistos[listaAct], seenMv = (x.tipo === 'lista' || mv.indexOf(x.id) < 0);
                  for (var mi = 0; mi < mv.length && sigAbrir.length < 50; mi++) {
                    if (seenMv && mv[mi] !== x.id && sigAbrir.indexOf(mv[mi]) < 0) sigAbrir.push(mv[mi]);
                    if (mv[mi] === x.id) seenMv = true;
                  }
                }
                var esMusicaOrigen = (x.tipo !== 'short') && (enMusica || /FEtopics_music|FEmusic/i.test(hashStr) || (listaAct && /^(VL|OLAK)/.test(listaAct)));
                enviar({ t: 'abrir', id: x.id, tipo: x.tipo, seg: x.seg, lista: listaAct, musica: !!esMusicaOrigen, siguientes: sigAbrir, titulo: tituloDeOrden(cmd) || titulos[x.id] || tituloEnfocado(), desde: focoTarj ? 'tarjeta' : 'fuera', donde: hashStr.slice(0, 80), bid: ultBrowseId ? String(ultBrowseId).slice(0, 40) : '', bidSeg: ultBrowseEn ? Math.round((Date.now() - ultBrowseEn) / 1000) : -1 });
                // «Reproducir» del menú de una tarjeta trae también «cerrar el menú»: eso sí lo hace la interfaz.
                var resto = null;
                try { resto = sinAbrir(cmd); } catch (e) { }
                if (resto) {
                  var args = Array.prototype.slice.call(arguments);
                  args[0] = resto;
                  try { original.apply(this, args); } catch (e) { }
                }
                return true;
              }
              return original.apply(this, arguments);
            };
            inst.__sop = true;
            if (!instOrden) instOrden = inst;
          }
          hecho = true;
        }
      } catch (e) { }
    }
    return hecho;
  }
  // El botón del canal del reproductor de SOP: al cerrarse el reproductor, la interfaz abre la página del canal (como «Ir al
  // canal» del menú de una tarjeta). Atrás desde ahí vuelve a donde se estaba.
  window.__sopIrACanal = function (id) {
    if (!instOrden || !/^UC[\w-]{22}$/.test(String(id))) return false;
    try { instOrden.resolveCommand({ browseEndpoint: { browseId: String(id) } }); return true; } catch (e) { return false; }
  };
  window.__sopIrAInicio = function () {
    if (instOrden) {
      try { instOrden.resolveCommand({ browseEndpoint: { browseId: 'FEwhat_to_watch' } }); return true; } catch (e) { }
    }
    try { location.hash = '#/'; return true; } catch (e) { return false; }
  };
  // Pieza O: si el tema del perfil es Gris oscuro, la interfaz no puede salir en el claro de la cuenta.
  // El mecanismo real está a comprobar en emulador: se aplican las dos vías conocidas (atributo «dark» y cookie PREF f6=400).
  var temaOscuroPuesto = false;
  function forzarTemaOscuro() {
    try {
      // La app maneja dos temas (Claro y Gris oscuro, por perfil). Solo se fuerza el oscuro cuando el tema
      // activo ES Gris oscuro; en Claro esta pieza no toca nada: el motor de pintado ya aclara la interfaz.
      // (TEMA se declara más abajo en el archivo: la llamada inmediata de O.2 puede llegar antes y no aplicar;
      // la de revisarSesion, periódica, lo aplica en cuanto el script termina de cargar.)
      if (typeof TEMA === 'undefined' || !TEMA.oscuro) return false;
      var de = document.documentElement;
      if (!de) return false;
      // Vía 1: atributo «dark» en la raíz (patrón de tv.youtube.com)
      if (!de.hasAttribute('dark')) de.setAttribute('dark', '');
      // Vía 2: cookie PREF con f6=400, solo si no existe ya (no pisa otras preferencias del usuario en este WebView)
      var c = document.cookie || '';
      if (!/(?:^|;\s*)PREF=/.test(c)) {
        document.cookie = 'PREF=f6=400; path=/; SameSite=Lax';
      }
      // Vía 3: color-scheme por si la interfaz lo consulta
      if (de.style && de.style.colorScheme !== 'dark') de.style.colorScheme = 'dark';
      temaOscuroPuesto = true;
      return true;
    } catch (e) { return false; }
  }
  forzarTemaOscuro();
  window.addEventListener('hashchange', forzarTemaOscuro);
  var vueltasOrden = 0;
  var relojOrden = setInterval(function () {
    vueltasOrden++;
    if (engancharOrden()) ordenLista = true;
    if (vueltasOrden > 240) clearInterval(relojOrden);   // sigue mirando un minuto por si la interfaz crea otra instancia
  }, 250);

  // Si aun así algo empieza a sonar en la página, se para y se cuenta.
  document.addEventListener('playing', function (e) {
    var v = e.target;
    if (!v || !v.tagName) return;
    var tag = v.tagName.toUpperCase();
    if (tag === 'AUDIO') { try { v.muted = true; v.pause(); } catch (x) { } contarSonido('audio'); return; }
    if (tag !== 'VIDEO') return;
    try { v.pause(); } catch (x) { }
    var h = String(location.hash || '');
    enviar({ t: h.indexOf('watch') >= 0 ? 'escapado' : 'sonido', donde: h.slice(0, 80) });
  }, true);

  // La página nunca suena por su cuenta (SOP, 2026-12-07: «el único sonido permitido es el del reproductor de SOP»).
  // Además del sonido de arranque (enableStartupSound, arriba), trae el jingle de la marca al arrancar y un juego de sonidos de
  // la interfaz, los dos por el audio web: todo lo que se conecta a la salida pasa por un volumen a cero (así lo que espera a
  // que un sonido acabe sigue funcionando). Los elementos de audio, también fuera del documento, suenan mudos.
  var ultimoSonido = 0;
  function contarSonido(donde) {
    var ahora = Date.now();
    if (ahora - ultimoSonido < 5000) return;
    ultimoSonido = ahora;
    enviar({ t: 'sonido', donde: donde });
  }
  try {
    if (window.AudioNode && window.AudioDestinationNode) {
      var conectarAudio = AudioNode.prototype.connect;
      var mudos = typeof WeakMap === 'function' ? new WeakMap() : null;
      AudioNode.prototype.connect = function (destino) {
        if (destino instanceof AudioDestinationNode && mudos) {
          var ctx = destino.context, cero = mudos.get(ctx);
          if (!cero) {
            cero = ctx.createGain();
            cero.gain.value = 0;
            conectarAudio.call(cero, destino);
            mudos.set(ctx, cero);
          }
          contarSonido('audio web');
          var resto = Array.prototype.slice.call(arguments, 1);
          return conectarAudio.apply(this, [cero].concat(resto));
        }
        return conectarAudio.apply(this, arguments);
      };
    }
  } catch (e) { }
  try {
    var tocarMedio = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function () {
      if (this.tagName && this.tagName.toUpperCase() === 'AUDIO') { try { this.muted = true; } catch (x) { } contarSonido('audio'); }
      return tocarMedio.apply(this, arguments);
    };
  } catch (e) { }

  // La salida que pide la interfaz (Atrás en la raíz).
  try { window.close = function () { enviar({ t: 'salir' }); }; } catch (e) { }

  // ---------- identidad de SOP (T2): colores, letra, anillo de foco, logo e iconos ----------
  // La interfaz no usa variables de color: los trae escritos en sus reglas. SOP los cambia una vez en cada hoja
  // (y en las que lleguen después), sin vigilar el documento. Lo que no se puede cambiar así va en una hoja propia.
  var TEMA = __TEMA__;
  var rgbRe = /rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*(?:,\s*([\d.]+)\s*)?\)/g;
  function hexA(h) { return [parseInt(h.substr(1, 2), 16), parseInt(h.substr(3, 2), 16), parseInt(h.substr(5, 2), 16)]; }
  var P = {
    fondo: hexA(TEMA.fondo), elevada: hexA(TEMA.elevada), texto: hexA(TEMA.texto), suave: hexA(TEMA.suave),
    acento: hexA(TEMA.acento), lila: hexA(TEMA.lila)
  };
  function css(c, a) { return a >= 1 ? 'rgb(' + c[0] + ', ' + c[1] + ', ' + c[2] + ')' : 'rgba(' + c[0] + ', ' + c[1] + ', ' + c[2] + ', ' + (Math.round(a * 1000) / 1000) + ')'; }
  // grupo: 't' texto, 'f' fondo, 'l' líneas, 's' sombras. Devuelve null si el color se queda.
  function cambio(g, r, gr, b, a) {
    if (r >= 200 && gr <= 60 && b <= 90) return css(P.acento, a);                 // el rojo de la marca → el acento de SOP
    if (Math.max(r, gr, b) - Math.min(r, gr, b) > 14) return cambioTono(g, r, gr, b, a);
    var v = r, o = TEMA.oscuro;
    if (g === 'l' && v >= 230 && v < 250 && a >= 1) return css(P.acento, 1);       // anillo de las tarjetas
    if (g === 'f' && v >= 230 && v < 250 && a >= 1) return css(P.acento, TEMA.tinte); // relleno del foco: tinte, sin caja
    if (g === 't' && v >= 10 && v < 25 && a >= 1) return css(P.texto, 1);          // texto sobre el relleno del foco
    if (o) return TEMA.avanzado ? cambioAvanzado(g, v, a) : null;                         
    if (g === 't') {
      if (v >= 250) return a >= 1 ? null : (a >= 0.5 ? css(P.suave, 1) : css(P.texto, a));
      if (v >= 230) return css(P.texto, a);
      if (v >= 120) return css(P.suave, a);
      if (v >= 60) return css(P.suave, a * 0.75);                                 // texto desactivado
      return css(P.texto, a);
    }
    if (g === 'f') {
      if (v >= 250) return a >= 1 ? null : css(P.texto, a * 0.8);
      if (v >= 100) return css(P.lila, a);
      if (v >= 25) return css(P.elevada, a);
      if (v >= 10) return css(P.fondo, a);
      return null;                                                                  // el negro (velos sobre imágenes, video) se queda
    }
    if (g === 'l') {
      if (v >= 250) return a >= 1 ? null : css(P.texto, a);
      if (v >= 25) return css(P.texto, 0.2);
      if (v >= 10) return css(P.fondo, a);
      return null;
    }
    if (g === 's' && v >= 250 && a < 1) return css(P.texto, a);
    return null;
  }
  // Los colores con tono también son prestados (SOP, 2026-12-13: «no puede haber apariencias de terceros en SOP»): la
  // paleta del perfil para niños (morados y azul marino de fondo; magentas, rosas, amarillos y azules de sus insignias y
  // botones) y el azul de los enlaces. Los morados pasan a las superficies de SOP y los vivos a su acento. Se quedan los
  // grises con un leve tinte, los verdes (aciertos) y los colores puros (los de los subtítulos).
  var MORADOS_EN_LINEA = ['26, 0, 89', '49, 26, 106', '70, 70, 141', '74, 59, 98', '71, 73, 113', '0, 0, 102'];
  function esMorado(r, gr, b) { return b > r && b > gr + 30 && Math.max(r, gr, b) <= 180; }
  function cambioTono(g, r, gr, b, a) {
    var mx = Math.max(r, gr, b), mn = Math.min(r, gr, b);
    if ((r === 0 || r === 255) && (gr === 0 || gr === 255) && (b === 0 || b === 255)) return null;
    if (gr >= r + 40 && gr >= b + 40) return null;
    if (esMorado(r, gr, b)) {
      if (g === 't') return css(P.texto, a);
      if (g === 's') return css(P.fondo, a);
      if (g === 'l') return css(P.elevada, a);
      if (mx >= 130) return css(P.acento, TEMA.tinte);                             // el relleno del foco
      return css(mx >= 100 ? P.elevada : P.fondo, a);
    }
    if (mx - mn < 60) return null;
    if (g === 'f') return css(P.elevada, a);
    if (g === 's') return css(P.fondo, a);
    return css(P.acento, a);
  }
  // la plata. El negro (el video, los velos sobre las imágenes) y los blancos translúcidos (los realces) se quedan.
  function cambioAvanzado(g, v, a) {
    if (g === 't') {
      if (v >= 230) return css(P.texto, a);
      if (v >= 120) return css(P.suave, a);
      return null;
    }
    if (g === 'f') {
      if (v >= 10 && v < 25) return css(P.fondo, a);
      if (v >= 25 && v < 100) return css(P.elevada, a);
      return null;
    }
    if (g === 'l' && v >= 25 && v < 100) return css(P.elevada, a);
    return null;
  }
  var GRUPO = {
    'color': 't', 'caret-color': 't', '-webkit-text-fill-color': 't',
    'background-color': 'f', 'background-image': 'f',
    'border-top-color': 'l', 'border-right-color': 'l', 'border-bottom-color': 'l', 'border-left-color': 'l',
    'outline-color': 'l', 'text-decoration-color': 'l', 'column-rule-color': 'l',
    'box-shadow': 's', 'text-shadow': 's', 'fill': 't', 'stroke': 't'
  };
  var pintadas = 0, anillos = 0, letras = 0;
  // Una regla que pone su propio fondo oscuro o del color de la marca (la duración y «EN VIVO» sobre la miniatura, el
  // contador de una lista) se queda con su texto claro: en el tema claro de SOP pasarlo a oscuro lo volvería ilegible.
  function fondoPropioOscuro(st) {
    var m = /rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*(?:,\s*([\d.]+)\s*)?\)/.exec(st.getPropertyValue('background-color') || '');
    if (!m) return false;
    var r = +m[1], g = +m[2], b = +m[3], a = m[4] === undefined ? 1 : parseFloat(m[4]);
    return a >= 0.35 && (Math.max(r, g, b) < 60 || (r >= 200 && g <= 60 && b <= 90));
  }
  // E-020, variante E: las animaciones de la interfaz son transiciones de su hoja. El movimiento «fuerte» (filas y mosaicos que
  // se deslizan) es un transform de 0,3 s con una curva que se pasa y vuelve. SOP: «algo suave, no tan fuerte como teníamos»
  // (D, sin animaciones, se sintió más rápida pero se vio fea). Aquí cada movimiento de 0,25 s o más pasa a 0,12 s con una curva
  // de salida suave, sin rebote. Los fundidos y los cambios de color del foco (0,15 s) se quedan como vienen. Se hace una sola
  // vez por regla, al pintar la hoja: nada corre al mover el foco.
  var transicionesCortas = 0;
  var DUR_MOVIMIENTO = SIN_MOVIMIENTO ? '0.001s' : '0.12s', CURVA_MOVIMIENTO = 'cubic-bezier(0.2, 0, 0, 1)';
  function segundos(t) { t = String(t).trim(); var v = parseFloat(t); return isNaN(v) ? 0 : (/ms$/.test(t) ? v / 1000 : v); }
  function acortarMovimiento(st) {
    var props = st.getPropertyValue('transition-property'), durs = st.getPropertyValue('transition-duration');
    if (!props || !durs || (props.indexOf('transform') < 0 && props.indexOf('all') < 0)) return;
    var P = props.split(','), D = durs.split(','), T = (st.getPropertyValue('transition-timing-function') || 'ease').split(/,(?![^(]*\))/);
    var cambio = false, nd = [], nt = [];
    for (var i = 0; i < P.length; i++) {
      var pr = P[i].trim(), d = D[i % D.length], t = T[i % T.length].trim();
      if ((pr === 'transform' || pr === 'all') && (SIN_MOVIMIENTO || segundos(d) >= 0.25)) { nd.push(DUR_MOVIMIENTO); nt.push(CURVA_MOVIMIENTO); cambio = true; }
      else { nd.push(String(d).trim()); nt.push(t); }
    }
    if (!cambio) return;
    st.setProperty('transition-duration', nd.join(', '), st.getPropertyPriority('transition-duration'));
    st.setProperty('transition-timing-function', nt.join(', '), st.getPropertyPriority('transition-timing-function'));
    transicionesCortas++;
  }
  function pintarRegla(st, sel) {
    var foco = false;
    try { acortarMovimiento(st); } catch (e) { }
    var claroPropio = !TEMA.oscuro && fondoPropioOscuro(st);
    // Los datos de una tarjeta que van encima de su imagen (la tarjeta grande de un mix en la búsqueda) son una regla de
    // una sola clase, puesta abajo del todo y en posición absoluta: en el tema claro su texto va en blanco.
    if (!TEMA.oscuro && sel && /^\.[A-Za-z][\w-]*$/.test(sel) && st.getPropertyValue('position') === 'absolute' &&
        st.getPropertyValue('bottom') === '0px') sobreImagen(sel.slice(1));
    for (var i = 0; i < st.length; i++) {
      var p = st[i], g = GRUPO[p];
      if (p === 'font-family') {
        var ff = st.getPropertyValue(p);
        if (ff.indexOf('YTSans') >= 0) { st.setProperty(p, ff.replace(/"?YTSans"?\s*,\s*/g, ''), st.getPropertyPriority(p)); letras++; }
        continue;
      }
      if (p === 'background-image') {
        var bi0 = st.getPropertyValue(p);
        if (bi0) {
          if (URL_WORDMARK.test(bi0)) {
            st.setProperty(p, svgUrl('8 24 92 64', OLA, TEMA.acento), st.getPropertyPriority(p));
            st.setProperty('background-size', 'contain', 'important');
            st.setProperty('background-repeat', 'no-repeat', 'important');
            pintadas++; continue;
          }
          if (URL_FONDO_MARCA.test(bi0) || (sel === '.rBcGuc' && bi0.indexOf('gradient') >= 0)) {
            st.setProperty(p, 'none', 'important');
            st.setProperty('background-color', TEMA.fondo, 'important');
            pintadas++; continue;
          }
        }
      }
      if (!g || (claroPropio && (g === 't' || g === 's'))) continue;
      var v = st.getPropertyValue(p);
      if (!v || v.indexOf('rgb') < 0) continue;
      var nuevo = v.replace(rgbRe, function (m, r, gr, b, a) {
        var al = a === undefined ? 1 : parseFloat(a);
        var c = cambio(g, +r, +gr, +b, al);
        if (c && g === 'f' && +r >= 230 && +r < 250 && al >= 1) foco = true;
        if (c && g === 'f' && esMorado(+r, +gr, +b) && Math.max(+r, +gr, +b) >= 130) foco = true;
        return c || m;
      });
      if (nuevo !== v) { st.setProperty(p, nuevo, st.getPropertyPriority(p)); pintadas++; }
    }
    // El foco de SOP es un anillo (Tv.kt): donde la interfaz rellenaba de blanco, tinte suave y anillo del acento.
    // Mantener los desplazamientos de las filas. Quitar solo la ampliación de foco.
    if (foco || /zylon-focus|:focus/.test(sel)) {
      var trFoco = st.getPropertyValue('transform');
      if (trFoco && /scale\(1\.\d+\)/.test(trFoco)) {
        st.setProperty('transform', trFoco.replace(/scale\(1\.\d+\)/g, 'scale(1)'), st.getPropertyPriority('transform'));
      }
    }
    if (foco && !st.getPropertyValue('outline-style')) {
      st.setProperty('outline', '3px solid ' + TEMA.acento);
      st.setProperty('outline-offset', '-3px');
      anillos++;
    }
    if (!TEMA.oscuro) anotarVelo(st, sel);
  }
  // Los velos de la página (el ::before de ytlr-surface-page) son una familia de reglas «.base.estado::before»: en unos
  // estados, el degradado que funde la imagen destacada (que SOP ya pasa al fondo claro); en otros, un velo negro sólido
  // al 80 %, como el de la carga al abrir un álbum o una lista. En el tema claro ese negro era un fogonazo gris en toda la
  // pantalla (SOP, 2026-12-07). El negro se queda en los demás velos (sobre miniaturas, el video), así que solo cambia
  // en las familias cuyos degradados ya son del fondo claro: ahí el negro pasa al fondo de SOP, con la misma opacidad.
  var reFamilia = /^\.([A-Za-z][\w-]*)\.[A-Za-z][\w-]*(::?(before|after))?$/;
  var familiasClaras = {}, velosNegros = [], velosAclarados = 0;
  var fondoRgb = 'rgb(' + P.fondo[0] + ', ' + P.fondo[1] + ', ' + P.fondo[2] + ')', fondoRgba = 'rgba(' + P.fondo[0] + ', ' + P.fondo[1] + ', ' + P.fondo[2] + ',';
  function esNegro(m, r, gr, b, a) { return Math.max(+r, +gr, +b) < 10 && (a === undefined || parseFloat(a) >= 0.5); }
  function anotarVelo(st, sel) {
    var f = sel && reFamilia.exec(sel);
    if (!f) return;
    var bi = st.getPropertyValue('background-image') || '';
    if (f[2] && (bi.indexOf(fondoRgb) >= 0 || bi.indexOf(fondoRgba) >= 0)) familiasClaras[f[1]] = 1;
    var negro = false;
    ['background-color', 'background-image'].forEach(function (p) {
      (st.getPropertyValue(p) || '').replace(rgbRe, function (m, r, gr, b, a) { if (esNegro(m, r, gr, b, a)) negro = true; return m; });
    });
    if (negro) velosNegros.push({ st: st, base: f[1] });
  }
  function aclararVelos() {
    velosNegros = velosNegros.filter(function (x) {
      if (!familiasClaras[x.base]) return true;
      ['background-color', 'background-image'].forEach(function (p) {
        var v = x.st.getPropertyValue(p);
        if (!v || v.indexOf('rgb') < 0) return;
        var nuevo = v.replace(rgbRe, function (m, r, gr, b, a) { return esNegro(m, r, gr, b, a) ? css(P.fondo, a === undefined ? 1 : parseFloat(a)) : m; });
        if (nuevo !== v) { x.st.setProperty(p, nuevo, x.st.getPropertyPriority(p)); velosAclarados++; }
      });
      return false;
    });
  }
  // Cada regla se pinta una sola vez: pintar dos veces no da lo mismo (el fondo claro de SOP parecería un relleno de foco).
  var vistas = typeof WeakSet === 'function' ? new WeakSet() : null;
  var cuantas = typeof WeakMap === 'function' ? new WeakMap() : null;
  function pintarLista(list) {
    for (var i = 0; i < list.length; i++) {
      var r = list[i];
      if ((r.type === 1 || r.type === 8) && r.style) { if (!vistas.has(r)) { vistas.add(r); pintarRegla(r.style, r.selectorText); } }
      else if (r.cssRules) pintarLista(r.cssRules);
    }
  }
  function pintarHojas() {
    if (!vistas || !cuantas) return;
    var hs = document.styleSheets;
    for (var i = 0; i < hs.length; i++) {
      var h = hs[i], reglas;
      try { reglas = h.cssRules; } catch (e) { continue; }
      if (!reglas || h === hojaSop) continue;
      if (cuantas.get(h) === reglas.length) continue;          // sin reglas nuevas: no se recorre
      try { pintarLista(reglas); } catch (e) { }
      cuantas.set(h, reglas.length);
    }
    try { aclararVelos(); } catch (e) { }
  }

  // Lo que va en una hoja propia: el fondo, el logo de SOP y los iconos de SOP en lugar de los de la marca.
  function svgUrl(viewBox, cuerpo, color) {
    var s = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="' + viewBox + '">' + cuerpo + '</svg>';
    return 'url("data:image/svg+xml,' + encodeURIComponent(s.replace(/COLOR/g, color)) + '")';
  }
  var OLA = '<path fill="COLOR" d="M10,74 C30,70 36,29 63,27 C79,26 86,36 82,46 C76,39 65,39 58,46 C48,55 53,70 70,73 C82,75 92,70 98,64 C86,80 62,85 37,81 C24,79 16,76 10,74 Z"/>';
  var TRAZO = 'fill="none" stroke="COLOR" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"';
  // Los iconos de la interfaz son prestados: en el riel van los de SOP, todos con el mismo trazo que los del teléfono.
  var ICONOS = {
    SEARCH: '<path ' + TRAZO + ' d="M10.5,17 A6.5,6.5 0 1 0 10.5,4 A6.5,6.5 0 0 0 10.5,17 Z"/><path ' + TRAZO + ' d="M15.4,15.4 L20,20"/>',
    WHAT_TO_WATCH: '<path ' + TRAZO + ' d="M4,11 L12,4 L20,11 V19.5 A0.5,0.5 0 0 1 19.5,20 H14.5 V14 H9.5 V20 H4.5 A0.5,0.5 0 0 1 4,19.5 Z"/>',
    SUBSCRIPTIONS: '<path ' + TRAZO + ' d="M9,11 A3.2,3.2 0 1 0 9,4.6 A3.2,3.2 0 0 0 9,11 Z"/><path ' + TRAZO + ' d="M2.8,19.5 C2.8,16.5 5.5,14.6 9,14.6 C12.5,14.6 15.2,16.5 15.2,19.5"/>' +
      '<path ' + TRAZO + ' d="M16.2,10.6 A2.7,2.7 0 1 0 16.2,5.2"/><path ' + TRAZO + ' d="M17,14.4 C19.4,14.5 21.2,16 21.2,18.4"/>',
    BOOKMARK: '<path ' + TRAZO + ' d="M7,4.5 H17"/><path ' + TRAZO + ' d="M5,8 H19"/>' +
      '<path ' + TRAZO + ' d="M5.5,11.5 H18.5 A1.5,1.5 0 0 1 20,13 V18.5 A1.5,1.5 0 0 1 18.5,20 H5.5 A1.5,1.5 0 0 1 4,18.5 V13 A1.5,1.5 0 0 1 5.5,11.5 Z"/><path ' + TRAZO + ' d="M10.5,14.2 L14,16 L10.5,17.8 Z"/>',
    LIVE: '<path ' + TRAZO + ' d="M12,14 A2,2 0 1 0 12,10 A2,2 0 0 0 12,14 Z"/><path ' + TRAZO + ' d="M8.2,8.2 A5.4,5.4 0 0 0 8.2,15.8"/><path ' + TRAZO + ' d="M15.8,8.2 A5.4,5.4 0 0 1 15.8,15.8"/>' +
      '<path ' + TRAZO + ' d="M5.4,5.4 A9.4,9.4 0 0 0 5.4,18.6"/><path ' + TRAZO + ' d="M18.6,5.4 A9.4,9.4 0 0 1 18.6,18.6"/>',
    GAMING: '<path ' + TRAZO + ' d="M7.5,8 H16.5 A4.5,4.5 0 0 1 21,12.5 V14.5 A2.5,2.5 0 0 1 16.6,16.1 L15,14.5 H9 L7.4,16.1 A2.5,2.5 0 0 1 3,14.5 V12.5 A4.5,4.5 0 0 1 7.5,8 Z"/>' +
      '<path ' + TRAZO + ' d="M7.5,10.8 V14.2 M5.8,12.5 H9.2"/><path ' + TRAZO + ' d="M15.7,11.3 h0.01 M17.9,13.3 h0.01"/>',
    NEWS: '<path ' + TRAZO + ' d="M4.5,5.5 A1,1 0 0 1 5.5,4.5 H15.5 A1,1 0 0 1 16.5,5.5 V19.5 H6 A1.5,1.5 0 0 1 4.5,18 Z"/>' +
      '<path ' + TRAZO + ' d="M16.5,8.5 H19.5 V18 A1.5,1.5 0 0 1 18,19.5 H16.5"/><path ' + TRAZO + ' d="M7.5,8.2 H13.5 M7.5,11.7 H13.5 M7.5,15.2 H11"/>',
    TROPHY: '<path ' + TRAZO + ' d="M7.5,4 H16.5 V9 A4.5,4.5 0 0 1 7.5,9 Z"/><path ' + TRAZO + ' d="M7.5,5.8 H4.8 V7.3 A3,3 0 0 0 7.9,10.3"/>' +
      '<path ' + TRAZO + ' d="M16.5,5.8 H19.2 V7.3 A3,3 0 0 1 16.1,10.3"/><path ' + TRAZO + ' d="M12,13.5 V17.3"/><path ' + TRAZO + ' d="M9.5,17.3 H14.5 L15.5,20 H8.5 Z"/>',
    SETTINGS: '<path ' + TRAZO + ' d="M9.98,5.40 L10.24,2.97 L13.76,2.97 L14.02,5.40 L15.24,5.91 L17.14,4.37 L19.63,6.86 L18.09,8.76 L18.60,9.98 L21.03,10.24' +
      ' L21.03,13.76 L18.60,14.02 L18.09,15.24 L19.63,17.14 L17.14,19.63 L15.24,18.09 L14.02,18.60 L13.76,21.03 L10.24,21.03 L9.98,18.60 L8.76,18.09 L6.86,19.63' +
      ' L4.37,17.14 L5.91,15.24 L5.40,14.02 L2.97,13.76 L2.97,10.24 L5.40,9.98 L5.91,8.76 L4.37,6.86 L6.86,4.37 L8.76,5.91 Z"/>' +
      '<path ' + TRAZO + ' d="M12,14.8 A2.8,2.8 0 1 0 12,9.2 A2.8,2.8 0 0 0 12,14.8 Z"/>',
    YOUTUBE_MUSIC: '<path ' + TRAZO + ' d="M9.5,17.5 V5.5 L19,3.5 V15.5"/><path ' + TRAZO + ' d="M7,20 A2.5,2.5 0 1 0 7,15 A2.5,2.5 0 0 0 7,20 Z"/><path ' + TRAZO + ' d="M16.5,18 A2.5,2.5 0 1 0 16.5,13 A2.5,2.5 0 0 0 16.5,18 Z"/>',
    YOUTUBE_SHORTS: '<path ' + TRAZO + ' d="M8.5,3 H15.5 A3.5,3.5 0 0 1 19,6.5 V17.5 A3.5,3.5 0 0 1 15.5,21 H8.5 A3.5,3.5 0 0 1 5,17.5 V6.5 A3.5,3.5 0 0 1 8.5,3 Z"/><path ' + TRAZO + ' d="M10.3,9 L14.8,12 L10.3,15 Z"/>'
  };
  var TRES_PUNTOS = '<circle cx="12" cy="5.5" r="1.7" fill="COLOR"/><circle cx="12" cy="12" r="1.7" fill="COLOR"/><circle cx="12" cy="18.5" r="1.7" fill="COLOR"/>';
  var HISTORIAL = '<path ' + TRAZO + ' d="M4.6,12 A7.4,7.4 0 1 0 6.8,6.8"/><path ' + TRAZO + ' d="M4.3,4.6 V8.1 H7.8"/><path ' + TRAZO + ' d="M12,8 V12 L14.8,13.8"/>';
  var PERSONA = '<path ' + TRAZO + ' d="M12,11.6 A3.5,3.5 0 1 0 12,4.6 A3.5,3.5 0 0 0 12,11.6 Z"/><path ' + TRAZO + ' d="M5.2,19.5 C5.2,16.2 8.2,14.2 12,14.2 C15.8,14.2 18.8,16.2 18.8,19.5"/>';
  ICONOS.PERSONA = PERSONA;
  // Glifos prestados que salen fuera del riel, por su carácter: las sugerencias de la búsqueda (la lupa de SOP) y el
  // logo de la fuente en «Cambiar · Sin cuenta» de la página de cuenta (la persona de SOP).
  var GLIFOS = { 'e180': 'SEARCH', 'e7c3': 'PERSONA' };
  var hojaSop = null, reglasBase = '', reglasIconos = '', reglasSobre = '', clasesSobre = {};
  function sobreImagen(cl) {
    if (clasesSobre[cl]) return;
    clasesSobre[cl] = 1;
    var s = 'yt-lockup-metadata-view-model.' + cl;
    reglasSobre += s + ', ' + s + ' * { color: #FFFFFF !important; text-shadow: 0 0.0625rem 0.25rem rgba(0, 0, 0, 0.6) !important; }\n';
    ponerHoja();
  }
  function ponerHoja() {
    if (!hojaSop) {
      try { hojaSop = new CSSStyleSheet(); } catch (e) { return false; }
      try { document.adoptedStyleSheets = document.adoptedStyleSheets.concat([hojaSop]); } catch (e) { hojaSop = null; return false; }
    }
    try { hojaSop.replaceSync(reglasBase + reglasIconos + reglasSobre); } catch (e) { }
    return true;
  }
  reglasBase =
    'html, body { background-color: ' + TEMA.fondo + ' !important; }\n' +
    // «Iniciar sesión» trae la foto por defecto de la fuente: va la persona de SOP en un círculo de la paleta
    'yt-avatar-icon image[style*="sign_in_avatar"] { background-image: ' + svgUrl('0 0 24 24', PERSONA, TEMA.texto) + ' !important;' +
    ' background-color: ' + TEMA.elevada + ' !important; background-size: 62% !important; background-repeat: no-repeat !important;' +
    ' background-position: center !important; border-radius: 50% !important; }\n' +
    'ytlr-logo-entity > * { background-image: ' + svgUrl('8 24 92 64', OLA, TEMA.acento) + ' !important; background-size: contain !important;' +
    ' background-position: right center !important; background-repeat: no-repeat !important; }\n' +
    // Pieza I: identidad SOP total en cambiador, acceso por código/QR, pantalla de código PIN y eliminación del splash rojo.
    '.rBcGuc, .rBcGuc.zylon-focus, .BWOy.rBcGuc.zylon-focus, .f5zxRe, .f5zxRe.oDGd3e, .f5zxRe.AlpJAb, .xzfQTd, .CBLPGe, ytlr-account-selector, ytlr-accounts-container' +
    ' { background-color: ' + TEMA.fondo + ' !important; background-image: none !important; outline: none !important; }\n' +
    // E-020, sospechoso 2: antes `body:has(.rBcGuc)` y `body:has(ytlr-account-selector:focus-within)`, que el motor vuelve a
    // evaluar en cada cambio de foco de toda la página. Ahora una clase en el body que pone el script (marcarCuenta).
    'body.sop-cuenta ytlr-redux-connect-ytlr-logo-entity { opacity: 0 !important; }\n' +
    'ytlr-account-selector ytlr-logo-entity, ytlr-pin-code-gate-renderer ytlr-logo-entity' +
    ' { display: block !important; opacity: 1 !important; position: absolute !important; top: 2rem !important; left: 50% !important;' +
    ' transform: translateX(-50%) !important; width: 7.5rem !important; height: 4.5rem !important; z-index: 2 !important; pointer-events: none !important; }\n' +
    'ytlr-account-selector ytlr-logo-entity > *, ytlr-pin-code-gate-renderer ytlr-logo-entity > *' +
    ' { display: block !important; width: 100% !important; height: 100% !important; opacity: 1 !important; background-position: center !important; }\n' +
    '.t6OPnf, .splash-screen-loader .logo, .yLthfe, ytlr-thumbnail-details[style*="youtube/wordmark"], ytlr-thumbnail-details[style*="branding/livingroom"], ytlr-thumbnail-details[style*="logo_youtube"]' +
    ' { background-image: ' + svgUrl('8 24 92 64', OLA, TEMA.acento) + ' !important; background-size: contain !important; background-repeat: no-repeat !important; background-position: center !important; }\n' +
    'ytlr-two-column-renderer ytlr-thumbnail-details[style*="youtube/wordmark"], ytlr-two-column-renderer ytlr-thumbnail-details[style*="branding/livingroom"], .yLthfe' +
    ' { background-position: left center !important; width: 6.5rem !important; height: 4.2rem !important; }\n' +
    'ytlr-qr-code-renderer .eo7I7b { position: relative !important; }\n' +
    // Perfil para niños (SOP, 2026-12-13: «que todas sean de SOP al igual que la de KIDS»): sus fondos ilustrados fuera,
    // su logo por la ola, su avatar por la persona de SOP y sus dibujos por iconos de SOP en una superficie de la paleta.
    '[style*="/ytlr/img/kids/backgrounds/"] { background-image: none !important; background-color: ' + TEMA.fondo + ' !important; }\n' +
    '[style*="ytk-kids-logo"] { background-image: ' + svgUrl('8 24 92 64', OLA, TEMA.acento) + ' !important; background-size: contain !important;' +
    ' background-repeat: no-repeat !important; background-position: center !important; }\n' +
    '[style*="ytk_guest_avatar"] { background-image: ' + svgUrl('0 0 24 24', PERSONA, TEMA.acento) + ' !important; background-color: ' + TEMA.elevada + ' !important;' +
    ' background-size: 55% !important; background-repeat: no-repeat !important; background-position: center !important; border-radius: 50% !important; }\n' +
    dibujo('setup-youtube-kid-thumbnail', ICONOS.SUBSCRIPTIONS) + dibujo('parent_feature_tour/v0/settings', ICONOS.SETTINGS) +
    dibujo('parent_feature_tour/v0/blocking_reporting', TRES_PUNTOS) + dibujo('parent_feature_tour/v0/wia', HISTORIAL) +
    '.sop-oculto { display: none !important; }\n' +
    // Toda imagen de la interfaz que SOP no cambia por una suya se quita (ilustraciones, degradados y fondos de color).
    '[style*="gstatic.com/ytlr/img/"]:not([style*="sign_in_avatar"]):not([style*="ytk-kids-logo"]):not([style*="ytk_guest_avatar"])' +
    ':not([style*="setup-youtube-kid-thumbnail"]):not([style*="parent_feature_tour"]) { background-image: none !important; }\n' +
    'img[src*="gstatic.com/ytlr/img/"] { visibility: hidden !important; }\n' +
    // El relleno que la interfaz pone a mano detrás de cada miniatura: en el perfil para niños, su morado.
    MORADOS_EN_LINEA.map(function (c) { return '[style*="background-color: rgb(' + c + ')"]'; }).join(', ') +
    ' { background-color: ' + TEMA.elevada + ' !important; }\n' +
    'ytlr-qr-code-renderer .eo7I7b::after { content: "" !important; position: absolute !important; left: 50% !important; top: 50% !important;' +
    ' width: 5.5rem !important; height: 4rem !important; transform: translate(-50%, -50%) !important; border-radius: 0.75rem !important;' +
    ' background-color: #FFFFFF !important; background-image: ' + svgUrl('8 24 92 64', OLA, TEMA.acento) + ' !important;' +
    ' background-size: 4.1rem 2.9rem !important; background-position: center !important; background-repeat: no-repeat !important; pointer-events: none !important; }\n' +
    '.splash-screen-loader, .splash-screen-loader .container, .splash-screen-loader .container.cairo' +
    ' { background-color: ' + TEMA.fondo + ' !important; background-image: none !important; }\n' +
    '.splash-screen-loader .msg, .splash-screen-loader .logo { opacity: 0 !important; visibility: hidden !important; }\n' +
    // E-023: tras cambiar de cuenta quedaba a la vista la carga de la interfaz, blanca (el fondo claro de SOP) con un rectángulo
    // morado (su barra, con el rojo de la marca pasado al acento de SOP). Dentro de la carga no se pinta nada más que el fondo.
    '.splash-screen-loader .container * { visibility: hidden !important; }\n' +
    // En listas y mixes, el título completo no se corta a media palabra («Mix de tus can»).
    'ytlr-two-column-renderer ytlr-entity-metadata-renderer yt-formatted-string, ' +
    'ytlr-tv-surface-header-renderer yt-formatted-string, ' +
    'ytlr-playlist-header-renderer yt-formatted-string { white-space: normal !important; overflow: visible !important; text-overflow: clip !important; max-width: none !important; }\n' +
    // El reproductor propio de la página nunca muestra nada (todo suena en el de SOP), pero cuando la interfaz lo da por
    // activo se pone a toda pantalla, detrás de lo demás y con fondo negro: en la página de un sencillo de Música quedaba el
    // fondo negro con las letras oscuras (2026-12-07). Sin fondo, se ve el de SOP.
    'ytlr-player { background-color: transparent !important; }\n';
  // La ficha de datos de la interfaz (el título de la imagen destacada de Música o Videojuegos, el nombre de un álbum o
  // de una lista) trae el título en blanco, heredado, sin regla propia que SOP pueda cambiar. En el tema claro quedaba
  // blanco sobre el fondo claro, o sobre el degradado de la imagen destacada, que SOP también aclara: no se leía
  // (SOP, 2026-12-07). Ahí el título va con el color de texto de SOP, con un halo del fondo por si cae sobre la foto;
  // las líneas de debajo (artista, canciones, vistas) y las insignias conservan su color.
  if (!TEMA.oscuro) reglasBase +=
    'ytlr-entity-metadata-renderer { color: ' + TEMA.texto + ' !important; }\n' +
    'ytlr-entity-metadata-renderer yt-formatted-string { color: inherit !important;' +
    ' text-shadow: 0 0 0.5rem ' + css(P.fondo, 0.9) + ', 0 0 0.125rem ' + css(P.fondo, 0.9) + ' !important; }\n' +
    'ytlr-account-selector, ytlr-accounts-container, .OrDm7b, .F08lhb, .WWhkfb, .P4rqN, ytlr-two-column-renderer,' +
    ' ytlr-pin-code-gate-renderer, ytlr-account-selector yt-formatted-string, .WWhkfb .Zvja2e .ZfNUK { color: ' + TEMA.texto + ' !important; }\n';
  // Modo rendimiento: sin sombras difuminadas, que la GPU vuelve a dibujar en cada cuadro que se mueve (el dibujo en la GPU
  // era lo que pesaba en los cuadros lentos de E-020). El foco de SOP es un anillo, que sigue; el halo del texto, también.
  if (RENDIMIENTO) reglasBase += '*, *::before, *::after { box-shadow: none !important; }\n';

  function dibujo(trozoUrl, icono) {
    return '[style*="' + trozoUrl + '"] { background-image: ' + svgUrl('0 0 24 24', icono, TEMA.acento) + ' !important; background-color: ' + TEMA.elevada + ' !important;' +
      ' background-size: auto 42% !important; background-repeat: no-repeat !important; background-position: center !important; border-radius: 0.75rem !important; }\n';
  }

  // Los iconos van por clase, y la clase de cada icono se averigua en el riel: la entrada que trae ese icono en la
  // respuesta (iconosRiel, de recorrer) dice qué clase pinta su glifo. Se hace una vez, cuando el riel aparece.
  var clasesHechas = {}, clasesNo = {}, tiposHechos = {}, glifosHechos = {};
  function reglaIcono(cl, cuerpo) {
    return '.' + cl + '::before { content: "" !important; display: inline-block !important; width: 1em !important; height: 1em !important;' +
      ' background-color: currentColor !important; -webkit-mask: ' + svgUrl('0 0 24 24', cuerpo, '#000') + ' center / contain no-repeat !important; }\n';
  }
  // Devuelve cuántas entradas a la vista quedan con su icono prestado (-1 si el riel aún no está).
  function cambiarIconos() {
    var entradas = document.getElementsByTagName('ytlr-guide-entry-renderer');
    if (!entradas.length) return -1;
    var nuevas = '', faltan = 0;
    for (var i = 0; i < entradas.length; i++) {
      var titulo = String(entradas[i].textContent || '').trim(), tipo = iconosRiel[titulo];
      if (!tipo || tiposHechos[titulo]) continue;
      var cuerpo = ICONOS[tipo.indexOf('SHORTS') >= 0 ? 'YOUTUBE_SHORTS' : tipo];
      if (!cuerpo) continue;
      var ic = entradas[i].querySelector('yt-icon');
      if (!ic) continue;
      var hecho = false;
      for (var j = 0; j < ic.classList.length; j++) {
        var cl = ic.classList[j];
        if (clasesHechas[cl]) { hecho = true; continue; }
        if (clasesNo[cl] || !/^[A-Za-z][\w-]*$/.test(cl)) continue;
        var antes = '';
        try { antes = getComputedStyle(ic, '::before').content; } catch (e) { }
        if (!antes || antes === 'none') continue;
        if (!claseConGlifo(cl)) { clasesNo[cl] = 1; continue; }
        clasesHechas[cl] = 1; hecho = true;
        nuevas += reglaIcono(cl, cuerpo);
      }
      if (hecho) tiposHechos[titulo] = 1; else faltan++;
    }
    nuevas += cambiarGlifos();
    if (nuevas) { reglasIconos += nuevas; ponerHoja(); }
    for (var g in GLIFOS) if (!glifosHechos[g]) faltan++;
    return faltan;
  }
  // Los glifos de GLIFOS, por su carácter en las hojas de la interfaz (la fuente de iconos llega con el riel).
  function cambiarGlifos() {
    var buscados = [];
    for (var g in GLIFOS) if (!glifosHechos[g]) buscados.push(g);
    if (!buscados.length) return '';
    var nuevas = '', hs = document.styleSheets;
    for (var i = 0; i < hs.length; i++) {
      var reglas; try { reglas = hs[i].cssRules; } catch (e) { continue; }
      if (!reglas || hs[i] === hojaSop) continue;
      for (var k = 0; k < reglas.length; k++) {
        var sel = reglas[k].selectorText;
        if (!sel || !/^\.[A-Za-z][\w-]*::before$/.test(sel)) continue;
        var c = (reglas[k].style && reglas[k].style.getPropertyValue('content')) || '';
        for (var b = 0; b < buscados.length; b++) {
          if (c.indexOf(String.fromCharCode(parseInt(buscados[b], 16))) < 0) continue;
          var cl = sel.slice(1, -8);
          if (!clasesHechas[cl]) { clasesHechas[cl] = 1; nuevas += reglaIcono(cl, ICONOS[GLIFOS[buscados[b]]]); }
          glifosHechos[buscados[b]] = 1;
        }
      }
    }
    return nuevas;
  }
  function claseConGlifo(cl) {
    var buscado = '.' + cl + '::before', hs = document.styleSheets;
    for (var i = 0; i < hs.length; i++) {
      var reglas; try { reglas = hs[i].cssRules; } catch (e) { continue; }
      if (!reglas || hs[i] === hojaSop) continue;
      for (var k = 0; k < reglas.length; k++) {
        // solo la regla que pone el glifo (un carácter de uso privado), no las comunes a todos los iconos
        if (reglas[k].selectorText === buscado && /[-]/.test((reglas[k].style && reglas[k].style.getPropertyValue('content')) || '')) return true;
      }
    }
    return false;
  }

  // Cuándo: ya mismo (el fondo y el logo), cada vez que entra una hoja nueva en <head> y en unas pasadas al principio
  // por las reglas que la interfaz añada después. La ola de SOP tapa el arranque, así que no se ve el cambio.
  ponerHoja();
  pintarHojas();
  var pendientePintar = false, pendienteCuenta = false, ytcfgLimpiado = false;
  function limpiarMsgs(o) {
    if (!o || typeof o !== 'object') return;
    for (var k in o) {
      var v = o[k];
      if (typeof v === 'string' && MARCA.test(v)) o[k] = sinMarca(v);
    }
  }
  function limpiarYtcfg() {
    try {
      var yc = window.ytcfg;
      if (!yc) return false;
      if (yc.msgs) limpiarMsgs(yc.msgs);
      if (typeof yc.setMessage === 'function' && !yc.__sopMsg) {
        var origSetMsg = yc.setMessage;
        yc.setMessage = function (m) {
          if (m && typeof m === 'object') limpiarMsgs(m);
          else if (typeof arguments[1] === 'string' && MARCA.test(arguments[1])) arguments[1] = sinMarca(arguments[1]);
          return origSetMsg.apply(this, arguments);
        };
        yc.__sopMsg = true;
      }
      if (typeof yc.set === 'function' && !yc.__sopSet) {
        var origSet = yc.set;
        yc.set = function (a) {
          var r = origSet.apply(this, arguments);
          if (yc.msgs) limpiarMsgs(yc.msgs);
          return r;
        };
        yc.__sopSet = true;
      }
      ytcfgLimpiado = true;
      return true;
    } catch (e) { return false; }
  }
  limpiarYtcfg();
  // Las pantallas de cuenta y del perfil para niños, con las palabras de SOP (SOP, 2026-12-13: «toda interfaz que no sea
  // de SOP será cambiada de arriba abajo»). Van las dos versiones, la de español y la de inglés, por si el idioma no llega.
  var TEXTOS_SOP = {
    'Agrega tu Cuenta': 'Vincula tu cuenta', 'Agrega tu cuenta': 'Vincula tu cuenta', 'Add your Account': 'Vincula tu cuenta',
    'Acceder con el teléfono': 'Con el celular', 'Sign in with your phone': 'Con el celular',
    'Agregar una cuenta infantil': 'Perfil para niños', 'Add a kid account': 'Perfil para niños',
    'Escanea el código QR o visita': 'Escanea el código con la cámara del celular', 'Scan QR code or go to': 'Escanea el código con la cámara del celular',
    'Ingresa el siguiente código': 'y confirma este código', 'Enter the code': 'y confirma este código',
    'Crea el perfil de tu hijo': 'Perfil para niños', "Create your kid's profile": 'Perfil para niños',
    'Escanear o ingresar un código': 'Con el celular', 'Scan or type a code': 'Con el celular',
    'Continuar como invitado': 'Sin cuenta', 'Continue as a guest': 'Sin cuenta',
    'Usar sin acceder a una cuenta': 'Solo en este dispositivo, sin iniciar sesión', 'Use signed out': 'Solo en este dispositivo, sin iniciar sesión',
    'Elige una experiencia de contenido para tu hijo': '¿Qué edad tiene?', 'Choose a content experience for your child': '¿Qué edad tiene?',
    'Niños en preescolar': 'Preescolar', 'Preschool': 'Preescolar', 'Niños pequeños': 'Pequeños', 'Younger': 'Pequeños',
    'Niños más grandes': 'Mayores', 'Older': 'Mayores',
    'Información de privacidad importante sobre YouTube Kids': 'Información de privacidad importante',
    'Conoce las funciones para padres': 'Para madres y padres', 'Parent feature tour': 'Para madres y padres',
    'YOUTUBE_KIDS': 'Niños', 'Saliste de la cuenta': 'Sin cuenta', 'Signed out': 'Sin cuenta',
    // El selector de perfiles: «Agregar una cuenta» no cabía y se cortaba; el engranaje de un perfil sin cuenta lo quita.
    'Agregar una cuenta': 'Agregar', 'Add account': 'Agregar', 'Restablecer': 'Quitar perfil', 'Reset': 'Quitar perfil'
  };
  var PREFIJOS_SOP = [
    ['Si accedes a tu cuenta', 'Con tu cuenta ves en la pantalla tus suscripciones, tus listas y lo que ya viste.'],
    ['With your own account', 'Con tu cuenta ves en la pantalla tus suscripciones, tus listas y lo que ya viste.'],
    ['Elige contenido que les encantará', 'Un perfil con videos para su edad, sin iniciar sesión.'],
    ['es una experiencia más segura', 'Videos pensados para su edad, para explorar, aprender y divertirse.'],
    ['is a safer experience', 'Videos pensados para su edad, para explorar, aprender y divertirse.'],
    // En SOP el engranaje abre los Ajustes de SOP, no los de la interfaz.
    ['Ve a Configuración para', 'Con el engranaje del menú abres los Ajustes de SOP.'],
    ['Go to Settings to', 'Con el engranaje del menú abres los Ajustes de SOP.']
  ];
  // Lo que no va: entrar con el control lleva a la página de acceso de la cuenta (correo y contraseña), que SOP no viste con
  // su cara; se entra escaneando el código con el celular. Y la dirección de la fuente bajo el código.
  var OCULTAR_SOP = { 'Acceder con el control remoto': 'ytlr-compact-link-renderer', 'Sign in with your remote': 'ytlr-compact-link-renderer' };
  var DIRECCION_FUENTE = /^\s*(?:https?:\/\/)?(?:www\.)?(?:yt\.be|youtube\.com)\/(?:tv\/)?activate\s*$/i;
  function textoSop(s) {
    var t = s.trim();
    if (!t) return null;
    if (TEXTOS_SOP.hasOwnProperty(t)) return TEXTOS_SOP[t];
    for (var i = 0; i < PREFIJOS_SOP.length; i++) if (t.indexOf(PREFIJOS_SOP[i][0]) === 0) return PREFIJOS_SOP[i][1];
    return null;
  }
  // El aviso para madres y padres es un texto legal: se deja entero, solo sin el nombre del servicio.
  function sinMarcaAviso(s) {
    var n = s.replace(/YouTube[\s\u00a0]+Kids/g, 'el servicio para niños')
      .replace(/(?:tu|su)[\s\u00a0]+[Cc]uenta[\s\u00a0]+de[\s\u00a0]+Google/g, 'su cuenta').replace(/Google/g, 'el proveedor del servicio')
      .replace(/YouTube/g, 'el servicio')
      .replace(/\b([Dd])e el (servicio|proveedor)/g, '$1el $2').replace(/\b([Aa]) el (servicio|proveedor)/g, '$1l $2');
    return n.charAt(0) === 'e' && /^el (servicio|proveedor)/.test(n) ? 'E' + n.slice(1) : n;
  }
  // Solo en las capas del perfil para niños (las que llevan su logo): en otras, el nombre puede ser parte de un título.
  function deNinos(el) {
    var ov = el.closest('ytlr-animated-overlay');
    return !!(ov && ov.querySelector('[style*="ytk-kids-logo"]'));
  }
  function vestirTextos(raiz, superpuesta) {
    var w = document.createTreeWalker(raiz, NodeFilter.SHOW_TEXT, null), tn, cambiar = [];
    while ((tn = w.nextNode())) cambiar.push(tn);
    for (var i = 0; i < cambiar.length; i++) {
      tn = cambiar[i];
      var s = tn.nodeValue, el = tn.parentElement;
      if (!s || !el) continue;
      var t = s.trim();
      if (OCULTAR_SOP.hasOwnProperty(t)) { var c = el.closest(OCULTAR_SOP[t]); if (c) c.classList.add('sop-oculto'); continue; }
      if (DIRECCION_FUENTE.test(s)) { (el.closest('yt-formatted-string') || el).classList.add('sop-oculto'); continue; }
      // En el aviso para madres y padres, el botón del medio es el que desplaza el texto con arriba y abajo: decía solo «o».
      var ns = t === 'o' && el.closest('ytlr-button-renderer') ? 'Leer' : textoSop(s);
      if (ns !== null) {
        if (ns === t) continue;
        var fs = el.closest('yt-formatted-string');
        // Un texto largo viene a veces en trozos: va entero en el primero y los demás se vacían.
        if (fs && fs.textContent.trim() !== t) fs.textContent = ns; else tn.nodeValue = ns;
        continue;
      }
      if (superpuesta && MARCA.test(s) && deNinos(el)) { var na = sinMarcaAviso(s); if (na !== s) tn.nodeValue = na; }
    }
  }
  // E-020, sospechoso 2: la clase sop-cuenta mientras hay pantalla de cuenta (cambiador o acceso por código). Se mira al aparecer
  // esas pantallas y, mientras sigue puesta, una vez por segundo hasta que se van: fuera de ellas no cuesta nada al navegar.
  var relojCuenta = 0;
  function marcarCuenta() {
    var b = document.body;
    if (!b) return;
    var hay = !!document.querySelector('.rBcGuc, ytlr-account-selector');
    if (hay !== b.classList.contains('sop-cuenta')) b.classList.toggle('sop-cuenta', hay);
    if (hay && !relojCuenta) relojCuenta = setInterval(function () { if (!document.querySelector('.rBcGuc, ytlr-account-selector')) { clearInterval(relojCuenta); relojCuenta = 0; document.body.classList.remove('sop-cuenta'); } }, 1000);
  }
  function limpiarDomCuenta() {
    limpiarYtcfg();
    try { marcarCuenta(); } catch (e) { }
    try {
      var vestir = document.querySelectorAll('ytlr-accounts-container, ytlr-account-selector, yt-unified-overlay-stage');
      for (var v = 0; v < vestir.length; v++) vestirTextos(vestir[v], vestir[v].tagName === 'YT-UNIFIED-OVERLAY-STAGE');
    } catch (e) { }
    try {
      var nodos = document.querySelectorAll('ytlr-account-selector, ytlr-two-column-renderer, ytlr-pin-code-gate-renderer, ytlr-sign-in-renderer, ytlr-modal-with-title-and-button-renderer, ytlr-popup-container, ytlr-dialog-renderer, ytlr-confirm-dialog-renderer, ytlr-guide-entry-renderer, ytlr-compact-link-renderer, ytlr-button-renderer, ytlr-setting-category-collection-renderer, yt-unified-overlay-stage, .rBcGuc');
      for (var i = 0; i < nodos.length; i++) {
        var raizC = nodos[i];
        var esUiFija = !raizC.closest || !raizC.closest('ytlr-tile-renderer, ytlr-video-with-context-renderer, ytlr-metadata-line-renderer');
        var w = document.createTreeWalker(raizC, NodeFilter.SHOW_TEXT, null);
        var tn;
        while ((tn = w.nextNode())) {
          var s = tn.nodeValue;
          if (!s) continue;
          if (tn.parentElement && tn.parentElement.closest && tn.parentElement.closest('ytlr-qr-code-renderer')) continue;
          if (DIRECCION_FUENTE.test(s)) { (tn.parentElement.closest('yt-formatted-string') || tn.parentElement).classList.add('sop-oculto'); continue; }
          if (DIR_ACTIVAR.test(s)) { tn.nodeValue = 'Escanea el código QR con la cámara de tu teléfono.'; continue; }
          if (!MARCA.test(s)) continue;
          if (!esUiFija && !/YouTube[\s\u00a0]+Kids/i.test(s)) continue;
          var ns = sinMarca(s);
          if (ns !== s) tn.nodeValue = ns;
        }
        // E-023: fondos rosados o rojos de la interfaz en las pantallas de cuenta, sea cual sea su clase (las clases cambian
        // entre versiones de la interfaz y la regla de Pieza I solo cubría las de entonces). Solo aquí: son pantallas pequeñas.
        var todos = raizC.querySelectorAll('*');
        for (var t = 0; t < todos.length && t < 400; t++) {
          var elC = todos[t];
          if (elC.closest && elC.closest('ytlr-qr-code-renderer')) continue;
          var csC = null;
          try { csC = getComputedStyle(elC); } catch (e) { }
          if (!csC) continue;
          if (colorPrestado(csC.backgroundColor)) elC.style.setProperty('background-color', TEMA.fondo, 'important');
          if (csC.backgroundImage && csC.backgroundImage.indexOf('gradient') >= 0 && /rgba?\(\s*(?:2[0-5]\d|1[89]\d)\s*,\s*(?:\d{1,2}|1[01]\d)\s*,/.test(csC.backgroundImage)) {
            elC.style.setProperty('background-image', 'none', 'important');
            elC.style.setProperty('background-color', TEMA.fondo, 'important');
          }
        }
        var minis = raizC.querySelectorAll('ytlr-thumbnail-details[style], .rBcGuc[style], .f5zxRe[style]');
        for (var j = 0; j < minis.length; j++) {
          var el = minis[j], bi = el.style && el.style.backgroundImage;
          if (!bi) continue;
          if (URL_WORDMARK.test(bi)) {
            el.style.setProperty('background-image', svgUrl('8 24 92 64', OLA, TEMA.acento), 'important');
            el.style.setProperty('background-size', 'contain', 'important');
            el.style.setProperty('background-repeat', 'no-repeat', 'important');
          } else if (URL_FONDO_MARCA.test(bi) || (el.classList && el.classList.contains('rBcGuc') && bi.indexOf('gradient') >= 0)) {
            el.style.setProperty('background-image', 'none', 'important');
            el.style.setProperty('background-color', TEMA.fondo, 'important');
          }
        }
      }
    } catch (e) { }
  }
  // Rojo o rosa de la marca (mucho rojo, poco verde): no es de la paleta de SOP. Transparentes y grises, fuera.
  function colorPrestado(c) {
    var m = /rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([\d.]+))?/.exec(String(c || ''));
    if (!m || (m[4] !== undefined && parseFloat(m[4]) < 0.2)) return false;
    var r = +m[1], g = +m[2], b = +m[3];
    return r >= 180 && g <= 120 && b <= 170 && r - Math.max(g, b) >= 80;
  }
  function limpiarCuentaLuego() {
    if (pendienteCuenta) return;
    pendienteCuenta = true;
    setTimeout(function () { pendienteCuenta = false; limpiarDomCuenta(); }, 40);
  }
  function splashActivo() {
    var sp = document.querySelector('.splash-screen-loader');
    if (!sp) return false;
    try {
      var cs = getComputedStyle(sp);
      if (cs.display === 'none' || cs.visibility === 'hidden') return false;
      var msg = sp.querySelector('.container');
      if (msg && getComputedStyle(msg).display !== 'none') return true;
      // E-023 (cambio de cuenta): la carga de la interfaz puede estar a la vista sin su caja de mensaje (solo el fondo y la
      // barra); entonces también cuenta como activa y el velo de SOP no se levanta encima de ella
      if (!(sp.offsetWidth > 0 && sp.offsetHeight > 0 && parseFloat(cs.opacity || '1') > 0.05)) return false;
      var arriba = document.elementFromPoint(window.innerWidth / 2, window.innerHeight / 2);
      return !!(arriba && sp.contains(arriba));
    } catch (e) { return false; }
  }
  var relojCargaCuenta = 0;
  function avisarCargaCuenta(motivo) {
    enviar({ t: 'cargandoCuenta', motivo: String(motivo || '') });
    if (!listaEnviada || relojCargaCuenta) return;
    var intentosC = 0;
    relojCargaCuenta = setInterval(function () {
      intentosC++;
      if ((interfazUsable() && !splashActivo()) || intentosC > 180) {
        clearInterval(relojCargaCuenta);
        relojCargaCuenta = 0;
        limpiarDomCuenta();
        requestAnimationFrame(function () {
          requestAnimationFrame(function () {
            enviar({ t: 'listaCuenta', timeout: intentosC > 180, hash: String(location.hash || '').slice(0, 80) });
          });
        });
      }
    }, 100);
  }
  try {
    var origSetItem = Storage.prototype.setItem;
    Storage.prototype.setItem = function (k, v) {
      if (k === 'kabuki-reload-splash-data') avisarCargaCuenta('splash');
      return origSetItem.apply(this, arguments);
    };
  } catch (e) { }
  window.addEventListener('beforeunload', function () { avisarCargaCuenta('recarga'); });
  function pintarLuego() {
    if (pendientePintar) return;
    pendientePintar = true;
    setTimeout(function () { pendientePintar = false; pintarHojas(); }, 30);
  }
  var vigiaHead = setInterval(function () {
    limpiarYtcfg();
    if (!document.head) return;
    clearInterval(vigiaHead);
    try { new MutationObserver(pintarLuego).observe(document.head, { childList: true }); } catch (e) { }
    pintarLuego();
  }, 20);
  // E-020: medida del vigía del cuerpo, para el A/B de fluidez (se manda con los cuadros).
  var vigLlamadas = 0, vigNodos = 0, vigMs = 0, vigPeor = 0;
  var vigiaCuerpo = setInterval(function () {
    limpiarYtcfg();
    if (!document.body) return;
    clearInterval(vigiaCuerpo);
    try {
      new MutationObserver(function (muts) {
        var t0 = performance.now();
        vigLlamadas++;
        // Las pantallas de cuenta y del perfil para niños cambian sus textos al moverse por ellas: se repasan mientras estén.
        if (!pendienteCuenta && document.querySelector('ytlr-accounts-container, ytlr-account-selector, yt-unified-overlay-stage ytlr-animated-overlay')) limpiarCuentaLuego();
        for (var i = 0; i < muts.length; i++) {
          vigNodos += muts[i].addedNodes.length;
          var a = muts[i].addedNodes;
          for (var j = 0; j < a.length; j++) {
            var nd = a[j];
            if (!nd || nd.nodeType !== 1) continue;
            if ((nd.classList && nd.classList.contains('splash-screen-loader')) || (nd.querySelector && nd.querySelector('.splash-screen-loader'))) {
              if (splashActivo()) avisarCargaCuenta('loader');
            }
            if (/^YTLR-(ACCOUNT-SELECTOR|TWO-COLUMN-RENDERER|PIN-CODE-GATE-RENDERER|SIGN-IN-RENDERER)/.test(nd.tagName) ||
                (nd.classList && nd.classList.contains('rBcGuc')) ||
                (nd.querySelector && nd.querySelector('ytlr-account-selector, ytlr-two-column-renderer, ytlr-pin-code-gate-renderer, .rBcGuc'))) {
              limpiarCuentaLuego();
            }
          }
        }
        var dv = performance.now() - t0;
        vigMs += dv;
        if (dv > vigPeor) vigPeor = dv;
      }).observe(document.body, { childList: true, subtree: true });
    } catch (e) { }
    limpiarDomCuenta();
  }, 50);
  document.addEventListener('DOMContentLoaded', function () { pintarLuego(); limpiarDomCuenta(); });
  // Lo que SOP esconde no se puede enfocar: la interfaz mueve el foco por su propia lista, no por lo que se ve, y caía en
  // la entrada quitada («Acceder con el control remoto»), enseñando su ilustración. Si el foco cae ahí, se reenvía la
  // misma flecha (dos veces) y, si no hay nada más allá, la contraria.
  var FLECHAS = { 37: 'ArrowLeft', 38: 'ArrowUp', 39: 'ArrowRight', 40: 'ArrowDown' }, CONTRARIA = { 37: 39, 38: 40, 39: 37, 40: 38 };
  function focoEnOculto() { return !!document.querySelector('.sop-oculto ytlr-button.zylon-focus, .sop-oculto ytlr-menu-item.zylon-focus'); }
  function mandarFlecha(k) {
    var t = document.activeElement || document.body;
    ['keydown', 'keyup'].forEach(function (tipo) {
      t.dispatchEvent(new KeyboardEvent(tipo, { key: FLECHAS[k], code: FLECHAS[k], keyCode: k, which: k, bubbles: true, cancelable: true }));
    });
  }
  function saltarOculto(k, n) {
    if (n > 3 || !focoEnOculto()) return;
    mandarFlecha(n < 2 ? k : CONTRARIA[k]);
    setTimeout(function () { saltarOculto(k, n + 1); }, 60);
  }
  window.addEventListener('keydown', function (e) {
    if (!e.isTrusted || !FLECHAS[e.keyCode] || !document.querySelector('.sop-oculto')) return;
    var k = e.keyCode;
    setTimeout(function () { saltarOculto(k, 0); }, 60);
  }, true);
  [500, 1000, 2000, 4000, 8000, 15000, 30000, 60000].forEach(function (d) { setTimeout(function () { pintarHojas(); limpiarDomCuenta(); }, d); });
  var vueltasIconos = 0;
  var relojIconos = setInterval(function () {
    vueltasIconos++;
    if ((cambiarIconos() === 0 && vueltasIconos > 4) || vueltasIconos > 120) clearInterval(relojIconos);
  }, 500);

  // ---------- sin red ----------
  // Sin conexión la interfaz no muestra ningún aviso: deja «Cargando…» o los marcadores grises hasta que vuelva la red.
  // SOP lo dice con su propio aviso mientras dure.
  window.addEventListener('offline', function () { enviar({ t: 'red', hay: false }); });
  window.addEventListener('online', function () { enviar({ t: 'red', hay: true }); });

  // ---------- lista para el control ----------
  // La interfaz está lista cuando algo dentro de ella tiene el foco, no está el splash rojo y ya hay contenido o pantalla de cuenta.
  function interfazUsable() {
    var f = document.activeElement;
    if (!f || f === document.body || f === document.documentElement || !f.closest || !f.closest('ytlr-app')) return false;
    if (splashActivo()) return false;
    return !!document.querySelector('ytlr-tile-renderer, yt-lockup-view-model, ytlr-account-selector, ytlr-two-column-renderer, ytlr-pin-code-gate-renderer, ytlr-feed-nudge-renderer, ytlr-guide-entry-renderer');
  }
  var vueltasLista = 0, listaEnviada = false;
  var relojLista = setInterval(function () {
    vueltasLista++;
    if (interfazUsable() || (vueltasLista > 150 && document.activeElement && document.activeElement.closest && document.activeElement.closest('ytlr-app'))) {
      clearInterval(relojLista);
      listaEnviada = true;
      limpiarDomCuenta();
      requestAnimationFrame(function () {
        requestAnimationFrame(function () {
          var antes = medirEscala();
          var ajustada = ajustarFuenteRaizSiDesborda();
          enviar({ t: 'lista', ms: ms(), hash: String(location.hash || '').slice(0, 80), escala: medirEscala(), escalaAntes: ajustada ? antes : null });
        });
      });
    } else if (vueltasLista > 600) {
      clearInterval(relojLista);
      listaEnviada = true;
      enviar({ t: 'lista', ms: -1, escala: medirEscala() });
    }
  }, 100);

  // ---------- en qué pantalla está ----------
  function avisarPantalla() { enviar({ t: 'pantalla', hash: String(location.hash || '').slice(0, 80) }); }
  window.addEventListener('hashchange', avisarPantalla);

  // ---------- cuadros en el segundo que sigue a cada tecla ----------
  var presupuesto = 1000 / HZ;
  var ultimaTecla = 0, teclaNombre = '', previo = 0, corriendo = false;
  var n = 0, lentos = 0, tirones = 0, congelados = 0, peor = 0, suma = 0;
  var largos = [];
  function cuadro(t) {
    if (previo > 0) {
      var d = t - previo;
      if (d > 0) {
        n++; suma += d;
        if (d > presupuesto * 1.5) lentos++;
        if (d > 50) tirones++;
        if (d > 700) congelados++;
        if (d > peor) peor = d;
        if (d > 300 && largos.length < 20) largos.push({ ms: Math.round(d), hash: String(location.hash || '').slice(0, 60), tecla: teclaNombre, tras: Math.round(t - ultimaTecla) });
      }
    }
    previo = t;
    if (t - ultimaTecla <= 1000) requestAnimationFrame(cuadro);
    else { corriendo = false; previo = 0; }
  }
  // T3: con el reproductor encima la página no pinta; sin esto, todo ese rato contaba como un solo cuadro (de 30 s y más).
  function pausarMedida() { previo = 0; ultimaTecla = -1e9; }
  document.addEventListener('visibilitychange', function () { if (document.hidden) pausarMedida(); });
  window.addEventListener('keydown', function (e) {
    var ahora = performance.now();
    ultimaTecla = ahora;
    teclaNombre = String(e.key || e.keyCode || '').slice(0, 16);
    if (!corriendo) {
      corriendo = true;
      previo = ahora;
      requestAnimationFrame(cuadro);
    }
  }, true);
  // Cada 2 s se manda lo medido desde el envío anterior (la app lo acumula y lo guarda).
  setInterval(function () {
    if (n === 0 && largos.length === 0) return;   // como main: sin teclas no se llama al puente (lo del vigía viaja en el próximo envío)
    enviar({ t: 'cuadros', n: n, lentos: lentos, tirones: tirones, congelados: congelados, suma: Math.round(suma), peor: Math.round(peor), largos: largos,
      vigLlamadas: vigLlamadas, vigNodos: vigNodos, vigMs: Math.round(vigMs * 10) / 10, vigPeor: Math.round(vigPeor * 10) / 10 });
    n = 0; lentos = 0; tirones = 0; congelados = 0; suma = 0; peor = 0; largos = [];
    vigLlamadas = 0; vigNodos = 0; vigMs = 0; vigPeor = 0;
  }, 2000);

  // ---------- vigía de enganches ----------
  setTimeout(function () {
    enviar({
      t: 'enganches', orden: ordenLista, modo: modoPuesto, modoTraido: modoTraido, animTraidas: (animTraidas || '?') + ' · movimientos acortados ' + transicionesCortas, sinVoz: sinVoz, estilo: !!hojaSop, rendimiento: RENDIMIENTO,
      sinCuenta: sinCuenta, respuestas: respuestas, quitados: quitados, reescritos: reescritos,
      tema: (TEMA.oscuro ? 'oscuro' : 'claro') + ' · ' + pintadas + ' colores · ' + anillos + ' anillos · ' + velosAclarados + ' velos · ' + Object.keys(clasesHechas || {}).length + ' iconos · ' + Object.keys(clasesSobre).length + ' sobre imagen · títulos ' + nTitulos +
        ' · fechas ' + sembradas + ' · bienvenidas ' + bienvenidas,
      ancho: window.innerWidth, alto: window.innerHeight
    });
  }, 20000);
  // ---------- Pieza M: vista previa en las listas ----------
  // SOP (2026-12-14): «cuando abro una lista o un mix al quedarme sobre ella debería reproducir la canción por sí sola».
  // En la página de una lista, un álbum o un mix, con el foco quieto 2 s en una canción, SOP la hace sonar en su reproductor
  // (solo el audio, TvPrevia) y, cuando suena, su carátula queda de fondo detrás de la lista con un velo del tema. La página
  // sigue sin sonar por su cuenta. Al moverse solo corre un temporizador: nada se mide ni se pinta por tecla (E-020).
  // Arranca al entrar a la lista con OK o al moverse dentro de ella; al volver del reproductor espera a que te muevas.
  var PREVIA_MS = 2000;
  var previaReloj = 0, previaPendiente = '', previaSonando = '', previaArmada = false, previaLista = '', previaOkEn = 0;
  var previaFilas = {}, fondoPrevia = null, estiloPrevia = null;
  function listaDePagina() {
    var m = /[?&](?:c=|list=)((?:VL)?[\w-]+)/.exec(String(location.hash || ''));
    return m ? m[1].replace(/^VL/, '') : '';
  }
  function esShortTile(el) {
    try {
      var d = (el && el.data) || el, sc = d && d.onSelectCommand;
      if (sc && sc.reelWatchEndpoint) return true;
      var webUrl = sc && sc.commandMetadata && sc.commandMetadata.webCommandMetadata && sc.commandMetadata.webCommandMetadata.url;
      if (webUrl && webUrl.indexOf('/shorts/') >= 0) return true;
      var navUrl = d && d.navigationEndpoint && d.navigationEndpoint.commandMetadata && d.navigationEndpoint.commandMetadata.webCommandMetadata && d.navigationEndpoint.commandMetadata.webCommandMetadata.url;
      if (navUrl && navUrl.indexOf('/shorts/') >= 0) return true;
      var hdr = (d && d.header && (d.header.tileHeaderRenderer || d.header.trackTileHeaderRenderer)) || {};
      var ov = hdr.thumbnailOverlays;
      if (ov && ov.length) for (var i = 0; i < ov.length; i++) {
        var r = ov[i] && ov[i].thumbnailOverlayTimeStatusRenderer;
        if (r) {
          if (r.style === 'SHORTS') return true;
          if (r.icon && r.icon.iconType === 'YOUTUBE_SHORTS') return true;
          var rt = textoDe(r.text).trim().toUpperCase();
          if (rt === 'SHORTS' || rt === 'SHORT') return true;
        }
        var b = ov[i] && ov[i].thumbnailOverlayBadgeViewModel;
        if (b && /SHORTS?/i.test(textoDe(b.text || b))) return true;
      }
    } catch (e) { }
    return false;
  }
  function filaEnfocada(lista) {
    var e = document.activeElement, n = 0;
    while (e && n++ < 6 && !(e.data && e.data.onSelectCommand)) e = e.parentElement;
    var w = e && e.data && e.data.onSelectCommand && e.data.onSelectCommand.watchEndpoint;
    if (!w || !w.videoId || !lista || w.playlistId !== lista) return null;
    if (lista === 'LL' && esShortTile(e)) return null;   // «Videos que me gustan»: un Short no suena sin video en vista previa
    return { id: w.videoId, el: e };
  }
  function arteDe(o, prof) {
    if (!o || typeof o !== 'object' || prof > 5) return '';
    if (o.thumbnails && o.thumbnails.length) {
      var mejor = '', ancho = -1;
      for (var i = 0; i < o.thumbnails.length; i++) {
        var t = o.thumbnails[i];
        if (t && t.url && (t.width || 0) <= 1280 && (t.width || 0) > ancho) { mejor = t.url; ancho = t.width || 0; }
      }
      return mejor || (o.thumbnails[0] && o.thumbnails[0].url) || '';
    }
    for (var k in o) { if (o[k] && typeof o[k] === 'object') { var r = arteDe(o[k], prof + 1); if (r) return r; } }
    return '';
  }
  function filasDe(el) {
    var cont = el && el.closest ? el.closest('ytlr-playlist-video-list-renderer, ytlr-playlist-panel-renderer, ytlr-horizontal-list-renderer, ytlr-grid-renderer') : null;
    var items = (cont && cont.data && cont.data.contents) || (cont && cont.data && cont.data.items) || [], out = [];
    for (var i = 0; i < items.length; i++) {
      var tr = (items[i] && (items[i].tileRenderer || items[i].playlistPanelVideoRenderer || items[i].playlistVideoRenderer)) || null;
      var sc = tr && (tr.onSelectCommand || tr.navigationEndpoint);
      var w = (sc && sc.watchEndpoint) || (sc && sc.reelWatchEndpoint);
      var vid = (w && w.videoId) || (tr && tr.videoId) || (items[i] && items[i].lockupViewModel && items[i].lockupViewModel.contentId);
      if (!vid || String(vid).length !== 11) continue;
      var h = (tr && tr.header) || {}, th = h.trackTileHeaderRenderer || h.tileHeaderRenderer || {};
      var md = tr && tr.metadata && tr.metadata.tileMetadataRenderer;
      out.push({ id: vid, titulo: (textoDe(th.title) || textoDe(md && md.title) || textoDe(tr && tr.title)).slice(0, 140), arte: arteDe(h, 0) || arteDe(tr && tr.thumbnail, 0), corto: esShortTile(tr) });
    }
    return out;
  }
  function previaEmpezar() {
    previaReloj = 0;
    var lista = listaDePagina(), f = filaEnfocada(lista);
    if (!f || f.id !== previaPendiente || !previaArmada || document.visibilityState !== 'visible') return;
    var filas = filasDe(f.el), i0 = -1, sig = [];
    previaFilas = {};
    for (var i = 0; i < filas.length; i++) { previaFilas[filas[i].id] = filas[i]; if (filas[i].id === f.id) i0 = i; }
    if (i0 >= 0) for (var j = i0 + 1; j < filas.length && sig.length < 50; j++) sig.push(filas[j].id);
    previaLista = lista;
    enviar({ t: 'previa', id: f.id, lista: lista, titulo: (previaFilas[f.id] && previaFilas[f.id].titulo) || '', siguientes: sig });
  }
  function revisarPrevia() {
    if (previaReloj) { clearTimeout(previaReloj); previaReloj = 0; }
    var lista = listaDePagina();
    if (previaLista && lista !== previaLista) { previaLista = ''; enviar({ t: 'previaFin' }); quitarFondoPrevia(); }
    if (!lista) { previaArmada = false; return; }
    if (!previaArmada) return;
    var f = filaEnfocada(lista);
    if (!f || f.id === previaSonando) return;
    previaPendiente = f.id;
    previaReloj = setTimeout(previaEmpezar, PREVIA_MS);
  }
  function asegurarEstiloPrevia() {
    if (estiloPrevia) return;
    var c = hexA(TEMA.fondo);
    try { estiloPrevia = new CSSStyleSheet(); } catch (e) { return; }
    var animEq = SIN_MOVIMIENTO ? '' : '@keyframes sopEq{0%,100%{transform:scaleY(.28)}50%{transform:scaleY(1)}}';
    estiloPrevia.replaceSync(
      animEq +
      '#sop-previa{position:fixed;left:0;top:0;width:100%;height:100%;z-index:0;pointer-events:none;opacity:0;overflow:hidden;' +
      'background-size:cover;background-position:center;transform:scale(1.18);' + (SIN_MOVIMIENTO ? '' : 'transition:opacity .16s ease-out;') + '}' +
      '#sop-previa.ver{opacity:1}' +
      'body.sop-previa-video #sop-previa{background-image:none !important;transform:none}' +
      '#sop-previa::after{content:"";position:absolute;left:0;top:0;width:100%;height:100%;' +
      'background:linear-gradient(90deg,' + css(c, 0.90) + ' 0%,' + css(c, 0.78) + ' 48%,' + css(c, 0.56) + ' 100%)}' +
      'body.sop-previa html,body.sop-previa,body.sop-previa ytlr-app,body.sop-previa #container,body.sop-previa ytlr-surface-page{background-color:transparent !important;background-image:none !important}' +
      'body.sop-previa ytlr-playlist-video-list-renderer,body.sop-previa ytlr-two-column-renderer{text-shadow:0 1px 4px ' + css(c, 0.85) + '}' +
      '.sop-eq-badge{position:absolute;left:0.45rem;bottom:0.45rem;display:flex;align-items:flex-end;gap:0.16rem;height:1.25rem;padding:0.25rem 0.38rem;border-radius:0.35rem;background:rgba(0,0,0,0.78);border:1px solid rgba(255,255,255,0.22);z-index:5;pointer-events:none}' +
      '.sop-eq-b{width:0.2rem;height:0.75rem;border-radius:0.1rem;background:' + TEMA.acento + ';transform-origin:bottom;' +
      (SIN_MOVIMIENTO ? '' : 'animation:sopEq .68s ease-in-out infinite;') + '}' +
      '.sop-eq-b:nth-child(1){transform:scaleY(.55);animation-delay:0s}' +
      '.sop-eq-b:nth-child(2){transform:scaleY(.95);animation-delay:.18s}' +
      '.sop-eq-b:nth-child(3){transform:scaleY(.4);animation-delay:.34s}' +
      '.sop-eq-b:nth-child(4){transform:scaleY(.8);animation-delay:.1s}'
    );
    try { document.adoptedStyleSheets = document.adoptedStyleSheets.concat([estiloPrevia]); } catch (e) { }
  }
  function limpiarIndicadorEq() {
    var viejos = document.querySelectorAll('.sop-eq-badge');
    for (var i = 0; i < viejos.length; i++) if (viejos[i].parentNode) viejos[i].parentNode.removeChild(viejos[i]);
  }
  function pintarIndicadorEq(id) {
    limpiarIndicadorEq();
    if (!id) return;
    var tiles = document.querySelectorAll('ytlr-tile-renderer, yt-lockup-view-model');
    for (var i = 0; i < tiles.length; i++) {
      var t = tiles[i], d = t.data;
      var wid = d && d.onSelectCommand && d.onSelectCommand.watchEndpoint && d.onSelectCommand.watchEndpoint.videoId;
      var cid = d && d.contentId;
      if (wid !== id && cid !== id) continue;
      var thumb = t.querySelector('ytlr-thumbnail-details, yt-thumbnail-view-model, .thumbnail-container') || t;
      try { if (getComputedStyle(thumb).position === 'static') thumb.style.position = 'relative'; } catch (e) { }
      var badge = document.createElement('div');
      badge.className = 'sop-eq-badge';
      badge.innerHTML = '<span class="sop-eq-b"></span><span class="sop-eq-b"></span><span class="sop-eq-b"></span><span class="sop-eq-b"></span>';
      thumb.appendChild(badge);
      break;
    }
  }
  function ponerFondoPrevia(url) {
    if (!url || !document.body) return;
    asegurarEstiloPrevia();
    if (!fondoPrevia) { fondoPrevia = document.createElement('div'); fondoPrevia.id = 'sop-previa'; }
    if (fondoPrevia.parentNode !== document.body) document.body.insertBefore(fondoPrevia, document.body.firstChild);
    var img = new Image();
    img.onload = function () {
      if (!previaSonando) return;
      fondoPrevia.style.backgroundImage = 'url("' + String(img.src).replace(/["\\]/g, '') + '")';
      document.body.classList.add('sop-previa');
      fondoPrevia.classList.add('ver');
    };
    img.onerror = function () {
      if (previaSonando && !/\/hqdefault\.jpg$/i.test(img.src)) img.src = 'https://i.ytimg.com/vi/' + previaSonando + '/hqdefault.jpg';
    };
    img.src = url;
  }
  function quitarFondoPrevia() {
    limpiarIndicadorEq();
    if (fondoPrevia) fondoPrevia.classList.remove('ver');
    if (document.body) {
      document.body.classList.remove('sop-previa');
      document.body.classList.remove('sop-previa-video');
    }
    if (document.documentElement) document.documentElement.style.backgroundColor = '';
  }
  window.__sopPreviaSuena = function (id) {
    previaSonando = String(id || '');
    var f = previaFilas[previaSonando];
    ponerFondoPrevia((f && f.arte) || ('https://i.ytimg.com/vi/' + previaSonando + '/maxresdefault.jpg'));
    pintarIndicadorEq(previaSonando);
  };
  window.__sopPreviaVideo = function (si) {
    asegurarEstiloPrevia();
    if (!document.body) return;
    if (si) {
      if (!fondoPrevia) { fondoPrevia = document.createElement('div'); fondoPrevia.id = 'sop-previa'; }
      if (fondoPrevia.parentNode !== document.body) document.body.insertBefore(fondoPrevia, document.body.firstChild);
      document.body.classList.add('sop-previa');
      document.body.classList.add('sop-previa-video');
      fondoPrevia.classList.add('ver');
      if (document.documentElement) document.documentElement.style.setProperty('background-color', 'transparent', 'important');
    } else {
      document.body.classList.remove('sop-previa-video');
      if (document.documentElement) document.documentElement.style.backgroundColor = '';
    }
  };
  window.__sopPreviaFin = function () { previaSonando = ''; quitarFondoPrevia(); };
  window.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    if (previaReloj) { clearTimeout(previaReloj); previaReloj = 0; }   // cualquier tecla cancela la cuenta (M5)
    if (k >= 37 && k <= 40) { if (!previaArmada && listaDePagina()) previaArmada = true; }
    else if (k === 13 || k === 23) previaOkEn = Date.now();
  }, true);
  document.addEventListener('focusin', function () {
    if (previaArmada || previaLista) revisarPrevia();
    if (previaSonando && !document.querySelector('.sop-eq-badge')) pintarIndicadorEq(previaSonando);
  }, true);
  window.addEventListener('hashchange', function () {
    if (listaDePagina() && Date.now() - previaOkEn < 6000) {
      previaArmada = true;
      setTimeout(revisarPrevia, 1200); setTimeout(revisarPrevia, 3000);   // por si el foco cae en la primera sin avisar
    }
    revisarPrevia();
  });
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState !== 'visible') { if (previaReloj) { clearTimeout(previaReloj); previaReloj = 0; } previaArmada = false; }
  }, true);
})();
