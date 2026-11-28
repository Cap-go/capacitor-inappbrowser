#!/usr/bin/env node
// Local test server for the downloadPreview Maestro failure flows (kill mid-download, low memory,
// network failure). Plain node, no dependencies. Usage: node scripts/maestro-download-server.mjs [port]
//
//   GET  /page       test page opened in the plugin webview (heartbeat + links + live server state)
//   GET  /slow.pdf   PDF attachment streamed slowly (about 15 s), used while the app is killed or trimmed
//   GET  /drop.pdf   PDF attachment that advertises 4 MB, sends 100 KB and then destroys the socket
//   GET  /ok.pdf     small PDF attachment (recovery check)
//   GET  /state      JSON with what the server really saw (requests, in-flight, bytes, drops)
//   POST /chaos      /chaos?name=<label> records that the runner delivered a chaos action (trim memory, ...)
//   GET  /health     liveness probe
import http from 'node:http';

const port = Number(process.argv[2] || process.env.MAESTRO_DOWNLOAD_SERVER_PORT || 8796);
const SLOW_TOTAL = 1_200_000;
const SLOW_CHUNK = 40_000;
const SLOW_INTERVAL_MS = 500;
const DROP_ADVERTISED = 4_000_000;
const DROP_SENT = 100_000;

const state = {
  slow: { requests: 0, inflight: 0, completed: 0, aborted: 0, bytesSent: 0 },
  drop: { requests: 0, dropped: 0 },
  ok: { requests: 0, completed: 0 },
  chaos: 'none',
};
const t0 = Date.now();
const sanitizeLogMessage = (message) =>
  String(message ?? '').replace(/[\r\n\u2028\u2029]/g, ' ').slice(0, 500);
const log = (message) =>
  console.log(`[server +${((Date.now() - t0) / 1000).toFixed(1)}s] ${sanitizeLogMessage(message)}`);

const pdfBytes = (size) => {
  const header = Buffer.from('%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Count 1/Kids[3 0 R]>>endobj\n3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>>endobj\n');
  const body = Buffer.alloc(Math.max(0, size - header.length - 6), 0x20);
  return Buffer.concat([header, body, Buffer.from('%%EOF\n')]);
};

const page = `<!doctype html>
<html lang="en">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>Download failure page</title>
    <style>
      body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; padding: 24px; }
      #server, #result { font-size: 18px; font-weight: bold; margin: 12px 0; }
      #finish { display: inline-block; padding: 16px 24px; font-size: 20px; background: #166534; color: #fff; border: 0; border-radius: 8px; }
      a { display: block; margin: 12px 0; font-size: 18px; }
    </style>
  </head>
  <body>
    <h1>Download failure page</h1>
    <p id="server">SERVER waiting</p>
    <p id="result"></p>
    <a id="slow-link" href="/slow.pdf">Download slow PDF</a>
    <a id="drop-link" href="/drop.pdf">Download dropped PDF</a>
    <a id="ok-link" href="/ok.pdf">Download small PDF</a>
    <button id="finish" type="button">Finish test</button>
    <script>
      const loadId = Math.random().toString(36).slice(2);
      const post = (detail) => window.mobileApp.postMessage({ detail });
      let beat = 0;
      setInterval(() => { beat += 1; post({ type: 'alive', loadId, beat }); }, 300);
      const poll = async () => {
        try {
          const state = await (await fetch('/state', { cache: 'no-store' })).json();
          const s = state.slow;
          document.getElementById('server').textContent =
            'SERVER slowInflight=' + s.inflight + ' slowBytes=' + s.bytesSent + ' slowCompleted=' + s.completed +
            ' dropDropped=' + state.drop.dropped + ' chaos=' + state.chaos;
          post({ type: 'server', loadId, state });
        } catch (error) {
          post({ type: 'server-error', loadId, error: String(error) });
        }
      };
      setInterval(poll, 300);
      poll();
      window.__setResult = (text) => { document.getElementById('result').textContent = text; };
      document.getElementById('finish').addEventListener('click', () => post({ type: 'finish', loadId }));
    </script>
  </body>
</html>`;

const attachment = (name, length) => ({
  'Content-Type': 'application/pdf',
  'Content-Disposition': `attachment; filename="${name}"`,
  'Content-Length': String(length),
  'Cache-Control': 'no-store',
});

const server = http.createServer((req, res) => {
  const url = new URL(req.url, `http://${req.headers.host}`);
  if (url.pathname === '/health') {
    res.end('ok');
    return;
  }
  if (url.pathname === '/page') {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(page);
    return;
  }
  if (url.pathname === '/state') {
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    res.end(JSON.stringify(state));
    return;
  }
  if (url.pathname === '/chaos' && req.method === 'POST') {
    const chaosName = url.searchParams.get('name') || 'unnamed';
    state.chaos = sanitizeLogMessage(chaosName).slice(0, 64);
    log(`chaos delivered: ${state.chaos}`);
    res.end('ok');
    return;
  }
  if (url.pathname === '/ok.pdf') {
    state.ok.requests += 1;
    const body = pdfBytes(2_000);
    res.writeHead(200, attachment('recovered.pdf', body.length));
    res.end(body, () => {
      state.ok.completed += 1;
      log('ok.pdf completed');
    });
    return;
  }
  if (url.pathname === '/drop.pdf') {
    state.drop.requests += 1;
    const body = pdfBytes(DROP_SENT);
    log(`drop.pdf request #${state.drop.requests}`);
    res.writeHead(200, attachment('drop-mid.pdf', DROP_ADVERTISED));
    res.write(body, () => {
      setTimeout(() => {
        state.drop.dropped += 1;
        log(`drop.pdf destroying the socket after ${body.length} of ${DROP_ADVERTISED} bytes`);
        res.socket.destroy();
      }, 700);
    });
    return;
  }
  if (url.pathname === '/slow.pdf') {
    state.slow.requests += 1;
    const id = state.slow.requests;
    let sent = 0;
    let open = true;
    state.slow.inflight += 1;
    log(`slow.pdf request #${id} start`);
    res.writeHead(200, attachment('slow-download.pdf', SLOW_TOTAL));
    const finish = (outcome) => {
      if (!open) return;
      open = false;
      clearInterval(timer);
      state.slow.inflight -= 1;
      if (outcome === 'completed') state.slow.completed += 1;
      else state.slow.aborted += 1;
      log(`slow.pdf request #${id} ${outcome} after ${sent} of ${SLOW_TOTAL} bytes`);
    };
    const timer = setInterval(() => {
      const chunk = Math.min(SLOW_CHUNK, SLOW_TOTAL - sent);
      const first = sent === 0 ? pdfBytes(chunk) : Buffer.alloc(chunk, 0x20);
      sent += chunk;
      state.slow.bytesSent += chunk;
      if (sent >= SLOW_TOTAL) {
        res.end(first, () => finish('completed'));
        clearInterval(timer);
      } else {
        res.write(first);
      }
    }, SLOW_INTERVAL_MS);
    res.on('close', () => finish(sent >= SLOW_TOTAL ? 'completed' : 'aborted'));
    return;
  }
  res.writeHead(404);
  res.end('not found');
});

server.listen(port, '0.0.0.0', () => log(`listening on ${port}`));
