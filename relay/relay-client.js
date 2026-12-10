(function () {
  var BASE = 'http://127.0.0.1:19000';

  function ping(ms) {
    return new Promise(function (resolve) {
      var done = false;
      var timer = setTimeout(function () {
        if (!done) { done = true; resolve(false); }
      }, ms || 1200);
      fetch(BASE + '/ping', { method: 'GET' })
        .then(function (r) { return r.json(); })
        .then(function (j) {
          if (done) return;
          done = true;
          clearTimeout(timer);
          resolve(!!(j && j.ok));
        })
        .catch(function () {
          if (done) return;
          done = true;
          clearTimeout(timer);
          resolve(false);
        });
    });
  }

  function post(url, body, headers, timeoutSec) {
    return fetch(BASE + '/relay', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        url: url,
        body: body || '',
        headers: headers || {},
        timeout: timeoutSec || 25
      })
    }).then(function (r) { return r.json(); });
  }

  window.RelayClient = { ping: ping, post: post, base: BASE };
})();
