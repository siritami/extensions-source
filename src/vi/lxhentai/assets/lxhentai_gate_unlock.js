/* Submit the Turnstile token from the page context, then reload so the server serves the keyed viewer. */
(function() {
  try {
    var csrf = (typeof csrf_token !== 'undefined' && csrf_token) ? csrf_token : '';
    fetch('/get_token', {
      method: 'POST',
      credentials: 'same-origin',
      headers: {
        'Accept': 'application/json',
        'Content-Type': 'application/json',
        'X-CSRF-TOKEN': csrf
      },
      body: JSON.stringify({ 'cf-turnstile-response': __LX_GATE_TOKEN__ })
    }).then(function(r) {
      return r.text().then(function(t) {
        try { window.lxViewerGate.postMessage(JSON.stringify({ status: r.status, body: t })); } catch (e) {}
        setTimeout(function() { location.reload(); }, 200);
      });
    }).catch(function(e) {
      try { window.lxViewerGate.postMessage('ERR ' + e); } catch (e2) {}
      setTimeout(function() { location.reload(); }, 200);
    });
    return 'posted';
  } catch (e) {
    return 'ERR ' + e;
  }
})()
