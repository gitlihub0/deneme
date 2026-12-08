(function () {
  'use strict';
  if (window.__lmt) return;
  var B = window.LMTBridge;
  if (!B) return;

  var S = { enabled: false, font: 1, items: new Map(), byId: {}, seq: 0, inflight: 0, MAX: 3 };

  var layer = document.createElement('div');
  layer.id = '__lmt_layer';
  layer.style.cssText =
    'position:absolute;left:0;top:0;width:0;height:0;overflow:visible;z-index:2147483647;' +
    'pointer-events:none;display:none;';
  document.documentElement.appendChild(layer);

  function eligible(img) {
    if (!img.complete || img.naturalWidth < 250 || img.naturalHeight < 150) return false;
    var r = img.getBoundingClientRect();
    if (r.width < 200 || r.height < 120) return false;
    var cs = getComputedStyle(img);
    return cs.visibility !== 'hidden' && cs.display !== 'none';
  }

  function drop(it) {
    if (it.state === 'busy' && S.inflight > 0) S.inflight--;
    if (it.id) delete S.byId[it.id];
    if (it.box && it.box.parentNode) it.box.parentNode.removeChild(it.box);
    S.items.delete(it.el);
  }

  function makeItem(img, src) {
    var box = document.createElement('div');
    box.style.cssText = 'position:absolute;pointer-events:none;overflow:visible;';
    var badge = document.createElement('div');
    badge.style.cssText =
      'position:absolute;left:6px;top:6px;padding:3px 8px;border-radius:10px;font:12px sans-serif;' +
      'background:rgba(0,0,0,.65);color:#fff;display:none;pointer-events:none;max-width:80%;';
    var wrap = document.createElement('div');
    wrap.style.cssText = 'position:absolute;left:0;top:0;width:100%;height:100%;';
    box.appendChild(wrap);
    box.appendChild(badge);
    layer.appendChild(box);
    var it = {
      el: img, src: src, id: null, state: 'idle', tries: 0, t: 0,
      box: box, badge: badge, wrap: wrap, regions: null, lastW: 0
    };
    badge.addEventListener('click', function () {
      if (it.state === 'fail') { it.state = 'idle'; it.tries = 0; scan(); }
    });
    S.items.set(img, it);
    return it;
  }

  function setBadge(it, text, clickable) {
    if (!text) { it.badge.style.display = 'none'; return; }
    it.badge.textContent = text;
    it.badge.style.display = 'block';
    it.badge.style.pointerEvents = clickable ? 'auto' : 'none';
  }

  function lum(hex) {
    var n = parseInt(hex.slice(1), 16);
    var r = (n >> 16) & 255, g = (n >> 8) & 255, b = n & 255;
    return (0.299 * r + 0.587 * g + 0.114 * b) / 255;
  }

  function fit(el) {
    var sp = el.firstChild;
    var w = el.clientWidth - 6, h = el.clientHeight - 6;
    if (w <= 0 || h <= 0) return;
    var len = (sp.textContent || '').length || 1;
    var s = Math.min(Math.sqrt((w * h) / (len * 1.9)) * S.font, 44);
    while (s > 6) {
      sp.style.fontSize = s + 'px';
      if (sp.offsetHeight <= h && sp.scrollWidth <= sp.clientWidth + 1) break;
      s -= 1;
    }
  }

  function refit(it) {
    var kids = it.wrap.children;
    for (var i = 0; i < kids.length; i++) fit(kids[i]);
  }

  function render(it) {
    it.wrap.textContent = '';
    var regs = it.regions || [];
    for (var i = 0; i < regs.length; i++) {
      var r = regs[i];
      var el = document.createElement('div');
      var bg = /^#[0-9a-fA-F]{6}$/.test(r.bg) ? r.bg : '#ffffff';
      var fg = lum(bg) < 0.45 ? '#ffffff' : '#111111';
      el.style.cssText =
        'position:absolute;box-sizing:border-box;display:flex;align-items:center;justify-content:center;' +
        'padding:2px;overflow:hidden;border-radius:6px;font-weight:600;line-height:1.15;text-align:center;' +
        'font-family:Roboto,"Noto Sans",Arial,sans-serif;overflow-wrap:anywhere;' +
        'left:calc(' + (r.x * 100) + '% - 3px);top:calc(' + (r.y * 100) + '% - 3px);' +
        'width:calc(' + (r.w * 100) + '% + 6px);height:calc(' + (r.h * 100) + '% + 6px);' +
        'background:' + bg + ';color:' + fg + ';';
      var sp = document.createElement('span');
      sp.style.cssText = 'display:block;width:100%;';
      sp.textContent = r.text;
      el.appendChild(sp);
      it.wrap.appendChild(el);
    }
    it.lastW = 0; // bir sonraki layout'ta sığdır
  }

  function layout() {
    if (!S.enabled) return;
    var lr = layer.getBoundingClientRect();
    S.items.forEach(function (it) {
      var r = it.el.getBoundingClientRect();
      var st = it.box.style;
      st.left = (r.left - lr.left) + 'px';
      st.top = (r.top - lr.top) + 'px';
      st.width = r.width + 'px';
      st.height = r.height + 'px';
      if (it.regions && Math.abs(r.width - it.lastW) > 2) {
        it.lastW = r.width;
        refit(it);
      }
    });
  }

  function start(it) {
    var id = 'i' + (++S.seq);
    it.id = id; it.state = 'busy'; it.t = Date.now();
    S.byId[id] = it; S.inflight++;
    setBadge(it, 'Çevriliyor…', false);
    var src = it.src;
    try {
      if (src.indexOf('data:') === 0) {
        B.translateData(id, src.substring(src.indexOf(',') + 1));
      } else if (src.indexOf('blob:') === 0) {
        fetch(src).then(function (r) { return r.blob(); }).then(function (b) {
          var fr = new FileReader();
          fr.onload = function () {
            var s = String(fr.result);
            B.translateData(id, s.substring(s.indexOf(',') + 1));
          };
          fr.readAsDataURL(b);
        }).catch(function () { window.__lmt.fail(id, 'blob okunamadı', false); });
      } else if (/^https?:/i.test(src)) {
        B.translate(id, src, location.href);
      } else {
        window.__lmt.fail(id, 'desteklenmeyen kaynak', false);
      }
    } catch (e) {
      window.__lmt.fail(id, 'köprü hatası', false);
    }
  }

  function scan() {
    if (!S.enabled) return;
    var vh = window.innerHeight || 800;
    var cands = [];

    S.items.forEach(function (it) {
      if (!document.documentElement.contains(it.el)) drop(it);
      else if (it.state === 'busy' && Date.now() - it.t > 200000) {
        if (S.inflight > 0) S.inflight--;
        it.state = 'fail'; it.t = Date.now(); it.tries++;
        setBadge(it, '⚠ zaman aşımı (dokun: tekrar dene)', true);
      }
    });

    var imgs = document.images;
    for (var i = 0; i < imgs.length; i++) {
      var img = imgs[i];
      if (!eligible(img)) continue;
      var src = img.currentSrc || img.src;
      var it = S.items.get(img);
      if (it && it.src !== src) { drop(it); it = null; }
      if (!it) it = makeItem(img, src);
      cands.push(it);
    }

    layout();

    var free = S.MAX - S.inflight;
    if (free <= 0) return;
    var ready = [];
    cands.forEach(function (it) {
      if (it.state !== 'idle' && !(it.state === 'fail' && it.tries < 2 && Date.now() - it.t > 15000)) return;
      var r = it.el.getBoundingClientRect();
      if (r.bottom > -vh * 1.2 && r.top < vh * 2.2) ready.push({ it: it, d: Math.abs(r.top) });
    });
    ready.sort(function (a, b) { return a.d - b.d; });
    for (var k = 0; k < ready.length && k < free; k++) start(ready[k].it);
  }

  var raf = 0;
  function schedule() {
    if (raf) return;
    raf = requestAnimationFrame(function () { raf = 0; scan(); });
  }
  window.addEventListener('scroll', schedule, { passive: true });
  window.addEventListener('resize', schedule);
  setInterval(scan, 700);

  window.__lmt = {
    setEnabled: function (v) {
      S.enabled = !!v;
      layer.style.display = S.enabled ? 'block' : 'none';
      if (S.enabled) {
        S.items.forEach(function (it) { it.lastW = 0; });
        scan();
      }
    },
    setFont: function (f) {
      f = Number(f);
      if (!isFinite(f) || f <= 0) f = 1;
      if (f === S.font) return;
      S.font = f;
      S.items.forEach(function (it) { if (it.regions) { it.lastW = 0; } });
      schedule();
    },
    reset: function () {
      var all = [];
      S.items.forEach(function (it) { all.push(it); });
      all.forEach(drop);
      S.inflight = 0;
      scan();
    },
    done: function (id, regions) {
      var it = S.byId[id];
      if (!it) return;
      delete S.byId[id];
      if (S.inflight > 0) S.inflight--;
      it.state = 'done';
      it.regions = regions || [];
      setBadge(it, '', false);
      render(it);
      layout();
      schedule();
    },
    fail: function (id, msg, fatal) {
      var it = S.byId[id];
      if (!it) return;
      delete S.byId[id];
      if (S.inflight > 0) S.inflight--;
      it.state = 'fail'; it.t = Date.now(); it.tries++;
      setBadge(it, '⚠ ' + msg + ' (dokun: tekrar dene)', true);
      schedule();
    }
  };
})();
