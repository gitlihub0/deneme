// content.js'in beklediği chrome.* API'sini Android köprüsüne (WTBridge) bağlar.
(function () {
  window.__wtEnabled = __ENABLED__;
  window.__wtPrefetch = __PREFETCH__;
  if (window.__wtShim) return;
  window.__wtShim = true;

  const pending = {};
  const listeners = [];
  let seq = 0;

  window.__wtResolve = function (id, json) {
    const f = pending[id];
    if (f) { delete pending[id]; f(JSON.parse(json)); }
  };

  window.chrome = window.chrome || {};
  window.chrome.runtime = {
    sendMessage: function (msg) {
      return new Promise(function (res) {
        const id = ++seq;
        pending[id] = res;
        try { WTBridge.translate(id, JSON.stringify(msg)); }
        catch (e) { delete pending[id]; res({ error: String(e) }); }
      });
    }
  };
  window.chrome.storage = {
    local: {
      get: function () {
        return Promise.resolve({ enabled: window.__wtEnabled, prefetchAll: window.__wtPrefetch });
      }
    },
    onChanged: { addListener: function (f) { listeners.push(f); } }
  };

  window.__wtSet = function (key, value) {
    const change = {};
    if (key === 'enabled') { window.__wtEnabled = value; change.enabled = { newValue: value }; }
    else { window.__wtPrefetch = value; change.prefetchAll = { newValue: value }; }
    listeners.forEach(function (f) { f(change); });
  };
})();
