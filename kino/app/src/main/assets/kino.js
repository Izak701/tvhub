(function () {
  var C = window.__kinoCfg || {};
  var A = window.KinoApp;

  var AD_SEL = [
    'ins.adsbygoogle', '[id^="google_ads"]', 'div[id^="div-gpt-ad"]', '[id*="adfox"]', '[class*="adfox"]',
    '[id^="yandex_rtb"]', '[id*="yandex_ad"]', '[class*="yandex-ad"]', '[class*="advert"]', '[id*="advert"]',
    '[class~="ads"]', '[class~="ad"]', '[id~="ad"]', '[class*="ad-banner"]', '[class*="ad_banner"]', '[class*="adsbox"]',
    '[class*="ad-container"]', '[class*="ad-slot"]', '[id*="ad-slot"]', '[class*="ad-wrapper"]', '[class*="banner-ad"]',
    '[class*="sponsor"]', '[id*="sponsor"]', '[class*="promo-banner"]', '[class*="popup-ad"]', '[class*="teaser"]',
    '[class*="mgbox"]', '[id*="MarketGid"]', '[class*="mgid"]', '[id*="mgid"]', '[class*="smi2"]', '[id*="smi2"]',
    '[class*="relap"]', '[class*="taboola"]', '[id*="taboola"]', '[class*="outbrain"]',
    'iframe[src*="ads"]', 'iframe[src*="doubleclick"]', 'iframe[src*="adfox"]', 'iframe[src*="banner"]',
    'a[href*="utm_medium=cpc"]', '[class*="cookie-banner"]', '[id*="cookie-banner"]', '[class*="cookie-consent"]',
    '[class*="push-subscribe"]', '[class*="onesignal"]', '[id*="onesignal"]'
  ];

  var DARK = 'html{filter:invert(1) hue-rotate(180deg)!important;background:#fff!important}' +
    'img,video,iframe,picture,canvas,embed,object,[style*="background-image"]{filter:invert(1) hue-rotate(180deg)!important}';

  // «Как в Kino»: тёмные цвета без поломки вёрстки — фон меняем только у светлых блоков (в JS),
  // размеры, позиционирование и прозрачность слоёв не трогаем
  var APP =
    'html,body{background:#0E0E10!important;color:#E8E8EA!important}' +
    'a{color:#E5395A!important}' +
    'input,select,textarea{background:#232327!important;color:#F2F2F2!important;border-color:#2A2A2E!important}' +
    '::-webkit-scrollbar{display:none}';

  function lum(c) {
    var m = c && c.match(/rgba?\(([\d.]+),\s*([\d.]+),\s*([\d.]+)(?:,\s*([\d.]+))?/);
    if (!m) return -1;
    if (m[4] !== undefined && parseFloat(m[4]) < 0.5) return -1; // прозрачный
    return (0.299 * m[1] + 0.587 * m[2] + 0.114 * m[3]) / 255;
  }
  function darken() {
    if (!document.body) return;
    var els = document.body.getElementsByTagName('*');
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (el.__kinoD) continue;
      el.__kinoD = 1;
      var t = el.tagName;
      if (t === 'VIDEO' || t === 'IMG' || t === 'IFRAME' || t === 'CANVAS' || t === 'SVG' || t === 'PICTURE') continue;
      var st = getComputedStyle(el);
      if (st.backgroundImage && st.backgroundImage !== 'none') continue;
      var l = lum(st.backgroundColor);
      var dark = l > 0.75;
      if (dark) el.style.setProperty('background-color', l > 0.92 ? '#18181B' : '#232327', 'important');
      var tl = lum(st.color);
      if ((dark || l < 0) && tl >= 0 && tl < 0.45) el.style.setProperty('color', '#E8E8EA', 'important');
    }
  }

  function style(id, text) {
    var s = document.getElementById(id);
    if (!s) { s = document.createElement('style'); s.id = id; (document.head || document.documentElement).appendChild(s); }
    if (s.textContent !== text) s.textContent = text;
  }

  // ---------- всплывающие окна ----------
  function myHost(h) { var p = (h || '').split('.'); return p.slice(-2).join('.'); }
  if (C.pop && !window.__kinoPop) {
    window.__kinoPop = true;
    try {
      var noop = function () { return null; };
      window.open = noop;
      Object.defineProperty(window, 'open', { value: noop, writable: false });
    } catch (e) {}
    // поп-андеры через a.click() и клики по ссылкам target=_blank на чужие сайты
    try {
      var origClick = HTMLAnchorElement.prototype.click;
      HTMLAnchorElement.prototype.click = function () {
        if (this.target === '_blank' && myHost(this.hostname) !== myHost(location.hostname)) return;
        return origClick.apply(this, arguments);
      };
    } catch (e) {}
    document.addEventListener('click', function (e) {
      var a = e.target && e.target.closest ? e.target.closest('a[target="_blank"]') : null;
      if (a && a.hostname && myHost(a.hostname) !== myHost(location.hostname)) {
        e.preventDefault(); e.stopPropagation();
        if (A && A.hidden) A.hidden('popup');
      }
    }, true);
  }

  function hasPlayer(el) {
    return el.tagName === 'VIDEO' || (el.querySelector && el.querySelector('video,iframe[allowfullscreen],iframe[src*="player"],iframe[src*="embed"],[id*="player"],[class*="player"]'));
  }
  function kill(el, what) {
    if (!el || el.__kinoK) return;
    el.__kinoK = 1;
    el.style.setProperty('display', 'none', 'important');
    if (A && A.hidden) A.hidden(what);
  }
  function unlockScroll() {
    document.documentElement.style.setProperty('overflow', 'auto', 'important');
    if (document.body) document.body.style.setProperty('overflow', 'auto', 'important');
  }

  // нижняя панель навигации сайта: несколько ссылок на этот же сайт
  function navLike(el) {
    var links = el.querySelectorAll('a[href]'), own = 0;
    for (var i = 0; i < links.length; i++) if (myHost(links[i].hostname) === myHost(location.hostname)) own++;
    return own >= 3;
  }

  // ---------- умная защита: оверлеи, липкие баннеры, прозрачные ловушки ----------
  function smart() {
    if (!document.body) return;
    var W = innerWidth, H = innerHeight;
    var all = document.body.querySelectorAll('div,section,aside,a,iframe,ins,span');
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (el.__kinoK || (el.id && el.id.indexOf('__kino') === 0)) continue;
      var st = getComputedStyle(el);
      if (st.position !== 'fixed' && st.position !== 'sticky') continue;
      if (st.display === 'none' || st.visibility === 'hidden') continue;
      if (hasPlayer(el) || el.querySelector('input,nav,[role="navigation"]')) continue;
      var r = el.getBoundingClientRect();
      if (r.width < 40 || r.height < 30) continue;
      var area = r.width * r.height, z = parseInt(st.zIndex) || 0;
      var op = parseFloat(st.opacity);
      // большой оверлей поверх страницы
      if (area > W * H * 0.35 && z >= 100) { kill(el, 'overlay'); unlockScroll(); continue; }
      // прозрачная «ловушка» для клика
      if (area > W * H * 0.3 && (op < 0.1 || (el.tagName === 'A' && !el.textContent.trim()))) { kill(el, 'trap'); continue; }
      // липкий баннер внизу экрана
      var bottom = r.bottom >= H - 6 && r.top > H * 0.45 && r.height < H * 0.5 && r.width > W * 0.5;
      var text = (el.innerText || '').trim();
      var media = el.querySelector('img,iframe,picture,canvas,[style*="background-image"]');
      if (bottom && media && text.length < 300 && !navLike(el)) { kill(el, 'sticky'); continue; }
    }
  }

  // ---------- казино и ставки ----------
  // бренд — сразу реклама; общие слова — только если их несколько (чтобы не прятать фильм «Казино»)
  var BRAND = /1xbet|1хбет|melbet|мелбет|pin-?up[.\s-]?(?:casino|bet)|пин-?ап казино|vavada|вавада|joycasino|джойказино|azino|(?:^|[^а-яёa-z])азино|olimp\d|olimp\s?casino|olimpbet|олимп\s?бет|fonbet|фонбет|winline|винлайн|leonbets|леонбетс|mostbet|мостбет|parimatch|париматч|betboom|бетбум|marathonbet|ligastavok|лига ставок|casino-?x|kometa\s?casino|комета казино|selector casino|cat casino|daddy casino|r7 casino|gama casino|(?:izzi|irwin|martin|lex|monro|vodka|starda|drip|jet|fresh|sol|volna|legzo|kent)\s?casino|rox casino|nomad casino/i;
  var PROMO = /фриспин|free\s?spins?|\b\d{2,3}\s?FS\b|промокод|бонус|депозит|ставк|букмекер|казино|casino|слот|джекпот|jackpot|забери|получи|\d{2,3}\s?%/gi;
  function isGamb(t) {
    if (!t) return false;
    if (BRAND.test(t)) return true;
    var m = t.match(PROMO), u = {};
    if (!m) return false;
    for (var i = 0; i < m.length; i++) u[m[i].toLowerCase()] = 1;
    return Object.keys(u).length >= 2;
  }
  function gambling() {
    if (!document.body) return;
    var W = innerWidth, H = innerHeight;
    var cand = document.body.querySelectorAll('a,img,iframe,div,section,aside');
    for (var i = 0; i < cand.length; i++) {
      var el = cand[i];
      if (el.__kinoK || el.__kinoG) continue;
      el.__kinoG = 1;
      var hit = false;
      if (el.tagName === 'IMG') hit = isGamb((el.alt || '') + ' ' + (el.title || '')) || BRAND.test(el.src || '');
      else if (el.tagName === 'A') {
        var t = (el.innerText || '').trim();
        hit = (t.length < 200 && isGamb(t)) || (myHost(el.hostname) !== myHost(location.hostname) && BRAND.test(el.href));
      } else if (el.tagName === 'IFRAME') hit = BRAND.test(el.src || '');
      else {
        if (el.children.length > 12) continue;
        var tx = (el.innerText || '').trim();
        hit = tx.length > 0 && tx.length < 160 && isGamb(tx) && !!el.querySelector('a,button,img');
      }
      if (!hit || hasPlayer(el)) continue;
      // поднимаемся до контейнера баннера
      var box = el, k = 0;
      while (box.parentElement && box.parentElement !== document.body && k < 5) {
        var p = box.parentElement, r = p.getBoundingClientRect();
        if (hasPlayer(p) || r.width * r.height > W * H * 0.6 || (p.innerText || '').length > 400) break;
        box = p; k++;
        var ps = getComputedStyle(p).position;
        if (ps === 'fixed' || ps === 'sticky') break;
      }
      kill(box, 'casino');
    }
  }

  // ---------- косметические фильтры (EasyList / RU AdList / AdGuard) ----------
  var cosAll = [], cosSeen = {}, tokSeen = {};
  function addCos(list) {
    for (var i = 0; i < list.length; i++) {
      var s = list[i];
      if (cosSeen[s]) continue;
      cosSeen[s] = 1;
      try { document.querySelector(s); cosAll.push(s); } catch (e) {}
    }
  }
  function survey() {
    if (!A || !A.cosmetic || !document.body) return;
    var nt = [], els = document.body.querySelectorAll('[id],[class]');
    for (var i = 0; i < els.length && nt.length < 3000; i++) {
      var el = els[i];
      if (el.id && !tokSeen['#' + el.id]) { tokSeen['#' + el.id] = 1; nt.push('#' + el.id); }
      var cl = el.classList;
      for (var j = 0; cl && j < cl.length; j++) {
        var c = '.' + cl[j];
        if (!tokSeen[c]) { tokSeen[c] = 1; nt.push(c); }
      }
    }
    if (nt.length) try { addCos(JSON.parse(A.cosmetic(JSON.stringify(nt)))); } catch (e) {}
  }
  function cosCss() {
    var out = '';
    for (var i = 0; i < cosAll.length; i += 40)
      out += cosAll.slice(i, i + 40).join(',') + '{display:none!important}\n';
    return out;
  }

  // ---------- поиск видео на странице ----------
  var MEDIA = /\.(mp4|mkv|webm|avi|mov|m4v|m3u8|mpd|mp3|flac|m4a|ogg|opus|ts)(\?|#|$)/i;
  var lastMedia = '';
  function scanMedia() {
    var out = [], seen = {};
    function add(u, n) {
      if (!u || u.indexOf('blob:') === 0 || u.indexOf('data:') === 0 || seen[u]) return;
      try { u = new URL(u, location.href).href; } catch (e) { return; }
      seen[u] = 1; out.push({ url: u, name: (n || '').trim().slice(0, 120) });
    }
    document.querySelectorAll('video,audio').forEach(function (v) {
      add(v.currentSrc || v.src, document.title);
      v.querySelectorAll('source').forEach(function (s) { add(s.src, document.title); });
    });
    document.querySelectorAll('a[href]').forEach(function (a) { if (MEDIA.test(a.href)) add(a.href, a.textContent); });
    var j = JSON.stringify(out);
    if (j !== lastMedia) { lastMedia = j; if (A) A.media(j); }
    return out;
  }

  // ---------- режим «только видео» ----------
  function videoOnly() {
    if (document.getElementById('__kino_vo')) return;
    var box = document.createElement('div');
    box.id = '__kino_vo';
    box.style.cssText = 'position:fixed;inset:0;z-index:2147483647;background:#0E0E10;overflow:auto;padding:16px;font-family:Roboto,system-ui,sans-serif;color:#F2F2F2';
    var h = document.createElement('div');
    h.textContent = document.title || location.host;
    h.style.cssText = 'font-size:20px;font-weight:bold;margin:4px 0 14px';
    box.appendChild(h);
    var players = Array.prototype.slice.call(document.querySelectorAll('video, iframe')).filter(function (f) {
      if (f.tagName === 'VIDEO') return true;
      var s = (f.src || '') + ' ' + (f.getAttribute('allowfullscreen') !== null ? 'fs' : '');
      return /player|embed|video|fs|stream|kodik|alloha|cdn|vk\.com\/video|rutube|youtube/i.test(s);
    });
    players.forEach(function (p) {
      var wrap = document.createElement('div');
      wrap.style.cssText = 'position:relative;width:100%;padding-top:56.25%;margin-bottom:14px;border-radius:12px;overflow:hidden;background:#000';
      p.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;border:0';
      wrap.appendChild(p); box.appendChild(wrap);
    });
    scanMedia().forEach(function (m) {
      var b = document.createElement('div');
      b.textContent = '▶  ' + (m.name || decodeURIComponent(m.url.split('?')[0].split('/').pop()));
      b.style.cssText = 'background:#18181B;border-radius:12px;padding:14px;margin-bottom:8px;font-size:15px;cursor:pointer';
      b.onclick = function () { if (A) A.play(m.url, m.name); };
      box.appendChild(b);
    });
    if (box.children.length === 1) {
      var e = document.createElement('div');
      e.textContent = 'Видео на странице не найдено. Смените режим или откройте нужную страницу.';
      e.style.cssText = 'color:#9A9AA2';
      box.appendChild(e);
    }
    document.body.appendChild(box);
  }

  // ---------- выбор элемента для скрытия ----------
  function selectorOf(el) {
    var parts = [];
    while (el && el.nodeType === 1 && el !== document.body && parts.length < 5) {
      if (el.id && !/\d{3,}/.test(el.id)) { parts.unshift('#' + CSS.escape(el.id)); break; }
      var s = el.tagName.toLowerCase();
      var cls = Array.prototype.filter.call(el.classList, function (c) { return !/\d{2,}/.test(c) && c.length < 40; }).slice(0, 2);
      if (cls.length) s += '.' + cls.map(function (c) { return CSS.escape(c); }).join('.');
      var p = el.parentElement;
      if (p) {
        var same = Array.prototype.filter.call(p.children, function (c) { return c.tagName === el.tagName; });
        if (same.length > 1 && !cls.length) s += ':nth-of-type(' + (same.indexOf(el) + 1) + ')';
      }
      parts.unshift(s);
      el = el.parentElement;
    }
    return parts.join(' > ');
  }
  var picking = false, hl = null;
  function onPickTouch(e) { if (!picking) return; if (hl) hl.style.outline = ''; hl = e.target; hl.style.outline = '3px solid #E5395A'; }
  function onPickClick(e) {
    if (!picking) return;
    e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
    var el = e.target; if (hl) hl.style.outline = '';
    var sel = selectorOf(el);
    el.style.setProperty('display', 'none', 'important');
    if (A) A.picked(sel);
  }
  window.__kinoPick = function (on) {
    picking = on;
    if (on) {
      document.addEventListener('touchstart', onPickTouch, true);
      document.addEventListener('click', onPickClick, true);
    } else {
      if (hl) hl.style.outline = '';
      document.removeEventListener('touchstart', onPickTouch, true);
      document.removeEventListener('click', onPickClick, true);
    }
  };

  // ---------- применение ----------
  function apply() {
    C = window.__kinoCfg || C;
    var sel = (C.cos ? AD_SEL : []).concat(C.hide || []);
    style('__kino_hide', sel.length ? sel.join(',') + '{display:none!important;visibility:hidden!important}' : '');
    if (C.cos) { if (C.css) addCos(C.css); survey(); }
    style('__kino_cos', C.cos ? cosCss() : '');
    style('__kino_theme', C.mode === 'dark' ? DARK : (C.mode === 'app' ? APP : ''));
    if (C.mode === 'app') darken();
    if (C.smart) smart();
    if (C.gamb) gambling();
    scanMedia();
    scanScripts();
    if (C.mode === 'video' && document.readyState !== 'loading') videoOnly();
  }
  window.__kinoApply = apply;

  if (!window.__kinoPlayHook) {
    window.__kinoPlayHook = true;
    document.addEventListener('play', function (e) {
      var v = e.target;
      if (v && (v.tagName === 'VIDEO' || v.tagName === 'AUDIO')) window.__kinoLastVideo = v;
      var u = v && (v.currentSrc || v.src);
      if (!A || !u) return;
      var t = v.currentTime || 0;
      if (u.indexOf('blob:') === 0) { if (A.playingBlob) A.playingBlob(document.title || '', t); return; }
      if (A.playingAt) A.playingAt(u, document.title || '', t); else if (A.playing) A.playing(u, document.title || '');
    }, true);
  }

  // ---------- синхронизация позиции обратно на сайт ----------
  // плеер Kino отдал позицию — ставим её видео сайта: его скрипт сохранит «досмотреть» как обычно
  window.__kinoSync = function (url, sec) {
    var vs = Array.prototype.slice.call(document.querySelectorAll('video'));
    var v = vs.filter(function (x) { return (x.currentSrc || x.src) === url; })[0] || window.__kinoLastVideo || vs[0];
    if (!v) return false;
    try {
      var go = function () {
        v.currentTime = sec;
        v.dispatchEvent(new Event('timeupdate'));
        v.pause();
        v.dispatchEvent(new Event('pause'));
      };
      if (v.readyState >= 1) go(); else v.addEventListener('loadedmetadata', go, { once: true });
      return true;
    } catch (e) { return false; }
  };

  // ---------- поиск вариантов качества в ответах сайта ----------
  // формат «[1080p]ссылка,[720p]ссылка» (Playerjs и похожие плееры), а также ссылки на master.m3u8
  var QRE = /\[([^\[\]]{1,24})\]\s*(https?:\/\/[^\s,"'\[\]<>]+)/g;
  function scanQualities(txt) {
    if (!txt || txt.length > 3000000 || txt.indexOf('[') < 0) return;
    txt = txt.replace(/\\\//g, '/');
    var out = [], seen = {}, m;
    QRE.lastIndex = 0;
    while ((m = QRE.exec(txt)) !== null) {
      var label = m[1].trim(), url = m[2].replace(/\s+or\s+.*/, '');
      if (!/\d{3,4}p|4k|2k|hd|sd|fhd|uhd|ultra|высок|средн|низк|\d{3,4}/i.test(label)) continue;
      if (seen[label]) continue;
      seen[label] = 1; out.push({ label: label, url: url });
    }
    if (out.length > 1 && A && A.qualities) A.qualities(JSON.stringify(out));
  }
  if (!window.__kinoXhr) {
    window.__kinoXhr = true;
    try {
      var oSend = XMLHttpRequest.prototype.send;
      XMLHttpRequest.prototype.send = function () {
        var x = this;
        x.addEventListener('load', function () {
          try { if (!x.responseType || x.responseType === 'text') scanQualities(x.responseText); } catch (e) {}
        });
        return oSend.apply(this, arguments);
      };
    } catch (e) {}
    try {
      var oFetch = window.fetch;
      if (oFetch) window.fetch = function () {
        return oFetch.apply(this, arguments).then(function (r) {
          try {
            var ct = (r.headers.get('content-type') || '');
            if (/json|text|javascript/.test(ct)) r.clone().text().then(scanQualities).catch(function () {});
          } catch (e) {}
          return r;
        });
      };
    } catch (e) {}
  }
  function scanScripts() {
    var ss = document.scripts;
    for (var i = 0; i < ss.length; i++) if (!ss[i].src && !ss[i].__kinoQ) { ss[i].__kinoQ = 1; scanQualities(ss[i].textContent); }
  }

  if (!window.__kinoObs) {
    var t = null;
    window.__kinoObs = new MutationObserver(function () {
      if (t) return;
      t = setTimeout(function () { t = null; apply(); }, 1200);
    });
    window.__kinoObs.observe(document.documentElement, { childList: true, subtree: true });
    document.addEventListener('DOMContentLoaded', apply);
  }
  apply();
})();
