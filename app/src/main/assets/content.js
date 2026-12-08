// Webtoon görsellerini parçalara (tile) böler, yalnızca ekranda ve hemen çevresinde olan
// parçaları çevirtir; çeviri katmanını görselin tam üstüne yerleştirir.
(() => {
  if (window.__wtInit) return;
  window.__wtInit = true;

  const MIN_W = 300, MIN_H = 200, MAX_PARALLEL = 2;
  let enabled = false, running = 0;
  let prefetchAll = true, failUntil = 0;
  const queue = [];
  const states = new WeakMap(); // img -> durum
  const tracked = new Set();

  const style = document.createElement('style');
  style.textContent = `
    .wt-layer{position:absolute;pointer-events:none;overflow:hidden;z-index:2147483000}
    .wt-layer.wt-hidden{display:none}
    .wt-b{position:absolute;display:flex;align-items:center;justify-content:center;text-align:center;
      box-sizing:border-box;font-family:"Comic Neue","Comic Sans MS","Segoe UI",Arial,sans-serif;
      font-weight:700;line-height:1.1;overflow:hidden;border-radius:8px}
    .wt-b>span{display:block;max-width:100%;overflow-wrap:anywhere}
    .wt-d{position:absolute;box-sizing:border-box;border:2px solid #e02020;color:#e02020;
      font:700 11px/1.1 Arial,sans-serif;overflow:hidden;background:rgba(255,255,255,.55)}`;
  document.documentElement.appendChild(style);

  function watch(img) {
    if (tracked.has(img)) return;
    tracked.add(img);
    img.addEventListener('load', scheduleScan);
  }

  function eligible(img) {
    if (!img.complete) return false;
    if (img.naturalWidth < MIN_W || img.naturalHeight < MIN_H) return false;
    return img.getBoundingClientRect().width >= MIN_W * 0.6;
  }

  function ensureState(img) {
    const src = img.currentSrc || img.src;
    let st = states.get(img);
    if (st && st.src === src) return st;
    if (st && st.layer) st.layer.remove();
    if (!src || src.startsWith('blob:') || src.startsWith('data:')) return null;
    const nw = img.naturalWidth, nh = img.naturalHeight;
    st = {
      src, nh,
      T: Math.round(Math.max(800, Math.min(1600, nw * 1.3))), // parça yüksekliği (görsel pikseli)
      layer: null, els: [], W: nw, H: nh, w: 0,
      tiles: new Map(), retryAt: 0
    };
    states.set(img, st);
    return st;
  }

  // Görselin hangi bölümü ekranda / yakınında? (görsel pikseli cinsinden)
  function view(st, r) {
    const scale = st.nh / r.height;           // görsel pikseli / css pikseli
    const vh = innerHeight * scale;
    const top = -r.top * scale;               // ekran üstünün görsel içindeki konumu
    return {
      scale,
      from: Math.max(0, top - vh * 0.5),
      to: Math.min(st.nh, top + vh * 2.5),
      center: top + vh / 2
    };
  }

  function requestTiles(img, st) {
    if (Date.now() < st.retryAt) return;
    const r = img.getBoundingClientRect();
    if (r.height < 10) return;
    const v = view(st, r);
    if (v.to <= v.from) return;
    const i0 = Math.floor(v.from / st.T), i1 = Math.floor((v.to - 1) / st.T);
    for (let i = i0; i <= i1; i++) {
      if (st.tiles.has(i)) continue;
      st.tiles.set(i, 'pending');
      queue.push({ img, st, i, d: 0 });
    }
    pump();
  }

  // Kuyruğu temizle: ekrandan uzaklaşan ön plan parçalarını at, arka plan parçalarını tut.
  // Ekran bölgesine giren arka plan parçası ön plana terfi eder (düşük d = önce işlenir).
  function cleanQueue() {
    for (let k = queue.length - 1; k >= 0; k--) {
      const e = queue[k];
      const r = e.img.getBoundingClientRect();
      let keep = false;
      if (e.st.src === (e.img.currentSrc || e.img.src) && e.img.isConnected && r.height >= 10) {
        const v = view(e.st, r);
        const t0 = e.i * e.st.T, t1 = Math.min(e.st.nh, t0 + e.st.T);
        if (t1 >= v.from && t0 <= v.to) {
          keep = true;
          e.d = Math.abs((t0 + t1) / 2 - v.center) / v.scale; // css pikseli
        } else if (e.bg) {
          keep = true;
          const d = r.top + (t0 + t1) / 2 / v.scale - innerHeight / 2;
          e.d = 1e6 + (d < 0 ? -d * 2 : d);   // ön plan her zaman önce
        }
      }
      if (!keep) { e.st.tiles.delete(e.i); queue.splice(k, 1); }
    }
  }

  // Ön planda iş kalmadıysa bölümün geri kalanından, ekrana en yakın (tercihen aşağıdaki) parçayı seç
  function queueNextBg() {
    if (Date.now() < failUntil) return;
    let best = null, bd = Infinity;
    const vc = innerHeight / 2;
    for (const img of tracked) {
      if (!img.isConnected || !eligible(img)) continue;
      const st = ensureState(img);
      if (!st || Date.now() < st.retryAt) continue;
      const r = img.getBoundingClientRect();
      if (r.height < 10) continue;
      const scale = st.nh / r.height;
      for (let i = 0; i * st.T < st.nh; i++) {
        if (st.tiles.has(i)) continue;
        const t0 = i * st.T, t1 = Math.min(st.nh, t0 + st.T);
        let d = r.top + (t0 + t1) / 2 / scale - vc;
        if (d < 0) d = -d * 2;                 // yukarıda kalanlar daha az öncelikli
        if (d < bd) { bd = d; best = { img, st, i }; }
      }
    }
    if (best) {
      best.st.tiles.set(best.i, 'pending');
      queue.push({ img: best.img, st: best.st, i: best.i, d: 1e6 + bd, bg: true });
    }
  }

  function pump() {
    while (running < MAX_PARALLEL) {
      cleanQueue();
      if (!queue.length && prefetchAll && enabled) queueNextBg();
      if (!queue.length) break;
      let best = 0;
      for (let k = 1; k < queue.length; k++) if (queue[k].d < queue[best].d) best = k;
      const e = queue.splice(best, 1)[0];
      running++;
      runTile(e).finally(() => { running--; pump(); });
    }
  }

  async function runTile({ img, st, i }) {
    const y0 = i * st.T, y1 = Math.min(st.nh, y0 + st.T);
    try {
      const res = await chrome.runtime.sendMessage({
        type: 'read', url: st.src, referer: location.href, y0, y1
      });
      if (!res || res.error) throw new Error((res && res.error) || 'boş cevap');
      if (states.get(img) !== st) return;
      st.tiles.set(i, 'done');
      // Motor tüm görseli tek seferde okuduysa bütün parçalar tamam
      if (res.covered && res.covered[1] - res.covered[0] >= st.nh * 0.99) {
        for (let k = 0; k * st.T < st.nh; k++) st.tiles.set(k, 'done');
      }
      addBlocks(img, st, res);
    } catch (e) {
      console.warn('[Webtoon Çevirmen]', (e && e.message) || e);
      st.tiles.delete(i);
      st.retryAt = Date.now() + 5000;
      failUntil = Date.now() + 8000; // arka plan ön çevirisi hata sonrası kısa süre durur
    }
  }

  // Balonsuz yazı: düz kutu yerine yarı saydam, bulanık zemin + kenarlıklı yazı
  function styleFree(el, b) {
    const m = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(b.bg);
    if (!m) return;
    const r = parseInt(m[1], 16), g = parseInt(m[2], 16), bl = parseInt(m[3], 16);
    const dark = 0.299 * r + 0.587 * g + 0.114 * bl < 128;
    el.style.background = 'rgba(' + r + ',' + g + ',' + bl + ',0.8)';
    el.style.backdropFilter = 'blur(6px)';
    el.style.webkitBackdropFilter = 'blur(6px)';
    el.style.color = dark ? '#fff' : '#000';
    el.style.textShadow = dark
      ? '0 0 3px #000,0 0 3px #000,0 0 3px #000'
      : '0 0 3px #fff,0 0 3px #fff,0 0 3px #fff';
  }

  function addBlocks(img, st, res) {
    st.W = res.W; st.H = res.H;
    const rej = (res.debug && res.rejected) || [];
    if (!res.blocks.length && !rej.length) return;
    if (!st.layer) {
      st.layer = document.createElement('div');
      st.layer.className = 'wt-layer';
      document.documentElement.appendChild(st.layer);
    }
    for (const b of res.blocks) {
      const padX = Math.max(6, b.w * 0.06), padY = Math.max(4, b.h * 0.08);
      const d = {
        x: Math.max(0, b.x - padX), y: Math.max(0, b.y - padY),
        w: Math.min(res.W, b.w + padX * 2), h: Math.min(res.H, b.h + padY * 2)
      };
      const el = document.createElement('div');
      el.className = 'wt-b';
      el.style.background = b.bg;
      el.style.color = b.fg;
      if (res.debug) el.style.outline = b.free ? '2px solid #e08a00' : '2px solid #1a9c3c';
      if (b.free) styleFree(el, b);
      const span = document.createElement('span');
      span.textContent = b.tr || b.text; // çeviri yoksa okunan metin gösterilir (2. aşama)
      el.appendChild(span);
      st.layer.appendChild(el);
      st.els.push({ el, d });
    }
    for (const r of rej) { // tanılama: atlanan bölgeler
      const el = document.createElement('div');
      el.className = 'wt-d';
      el.textContent = r.why;
      st.layer.appendChild(el);
      st.els.push({ el, d: { x: r.x, y: r.y, w: r.w, h: r.h }, dbg: true });
    }
    st.w = 0; // yerleşimi zorla
    layout(img, st);
  }

  function layout(img, st) {
    const L = st.layer;
    if (!L) return;
    const r = img.getBoundingClientRect();
    if (!enabled || !img.isConnected || r.width < 10 || r.height < 10 ||
        getComputedStyle(img).visibility === 'hidden') {
      L.classList.add('wt-hidden');
      return;
    }
    L.classList.remove('wt-hidden');
    L.style.left = (r.left + scrollX) + 'px';
    L.style.top = (r.top + scrollY) + 'px';
    L.style.width = r.width + 'px';
    L.style.height = r.height + 'px';
    if (Math.abs(r.width - st.w) > 0.5) {
      st.w = r.width;
      const sx = r.width / st.W, sy = r.height / st.H;
      for (const { el, d, dbg } of st.els) {
        el.style.left = d.x * sx + 'px';
        el.style.top = d.y * sy + 'px';
        el.style.width = d.w * sx + 'px';
        el.style.height = d.h * sy + 'px';
        if (!dbg) fit(el);
      }
    }
  }

  function fit(el) {
    const span = el.firstChild;
    let lo = 6, hi = Math.min(60, Math.max(8, el.clientHeight));
    for (let i = 0; i < 7; i++) {
      const mid = (lo + hi) / 2;
      el.style.fontSize = mid + 'px';
      if (span.scrollHeight <= el.clientHeight && span.scrollWidth <= el.clientWidth) lo = mid;
      else hi = mid;
    }
    el.style.fontSize = lo + 'px';
  }

  function updateAll() {
    for (const img of tracked) {
      if (!img.isConnected) { cleanup(img); continue; }
      const st = states.get(img);
      if (st && st.layer) layout(img, st);
    }
  }
  function cleanup(img) {
    const st = states.get(img);
    if (st && st.layer) st.layer.remove();
    states.delete(img);
    tracked.delete(img);
  }

  function scan() {
    if (!enabled) return;
    for (const img of tracked) {
      if (!img.isConnected || !eligible(img)) continue;
      const r = img.getBoundingClientRect();
      if (r.bottom < -innerHeight * 3 || r.top > innerHeight * 4) continue;
      const st = ensureState(img);
      if (st) requestTiles(img, st);
    }
    pump();
  }

  // Kaydırırken katmanı görsele hizala ve yeni görünen parçaları iste
  let raf = 0, scanTimer = 0;
  const schedule = () => { if (!raf) raf = requestAnimationFrame(() => { raf = 0; updateAll(); }); };
  function scheduleScan() { if (!scanTimer) scanTimer = setTimeout(() => { scanTimer = 0; scan(); }, 120); }
  addEventListener('scroll', () => { schedule(); scheduleScan(); }, true);
  addEventListener('resize', () => { schedule(); scheduleScan(); });
  setInterval(() => { updateAll(); scan(); }, 700);

  const scanDom = (root) => {
    if (root.tagName === 'IMG') watch(root);
    else if (root.querySelectorAll) root.querySelectorAll('img').forEach(watch);
  };
  new MutationObserver((muts) => {
    for (const m of muts) {
      if (m.type === 'attributes') { watch(m.target); scheduleScan(); }
      else m.addedNodes.forEach((n) => n.nodeType === 1 && scanDom(n));
    }
  }).observe(document.documentElement, {
    childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'srcset']
  });
  scanDom(document.documentElement);

  function setEnabled(v) {
    enabled = !!v;
    updateAll();
    if (enabled) scan();
  }
  chrome.storage.local.get(['enabled', 'prefetchAll']).then((o) => {
    prefetchAll = o.prefetchAll !== false;
    setEnabled(o.enabled);
  });
  chrome.storage.onChanged.addListener((c) => {
    if (c.prefetchAll) prefetchAll = c.prefetchAll.newValue !== false;
    if (c.enabled) setEnabled(c.enabled.newValue);
  });
})();
