(function () {
  var NATIVE = 'BoloRelay';

  function hasNative() {
    return !!(window[NATIVE] && typeof window[NATIVE].post === 'function');
  }

  function ping() {
    if (hasNative()) {
      try {
        return Promise.resolve(!!JSON.parse(window[NATIVE].ping()).ok);
      } catch (e) {
        return Promise.resolve(false);
      }
    }
    return Promise.resolve(false);
  }

  function post(url, body, headers, timeoutSec) {
    var payload = {
      url: url,
      body: body || '',
      headers: headers || {},
      timeout: timeoutSec || 25
    };
    if (hasNative()) {
      try {
        var raw = window[NATIVE].post(JSON.stringify(payload));
        return Promise.resolve(JSON.parse(raw));
      } catch (e) {
        return Promise.resolve({ ok: false, status: 0, text: String(e) });
      }
    }
    return fetch('http://127.0.0.1:19000/relay', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    }).then(function (r) { return r.json(); })
      .catch(function (e) {
        return { ok: false, status: 0, text: String(e) };
      });
  }

  window.RelayClient = { hasNative: hasNative, ping: ping, post: post };
})();
