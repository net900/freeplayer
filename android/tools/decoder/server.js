// Local test server for the on-demand decoder manifest (emulator 10.0.2.2).
const http = require('http');
const fs = require('fs');
const path = require('path');
const root = __dirname;
const port = 8099;
http.createServer((req, res) => {
  const url = decodeURIComponent((req.url || '').split('?')[0]);
  const rel = url === '/decoder/manifest.json' ? 'manifest.json' : url.replace(/^\//, '');
  const file = path.join(root, rel);
  if (!file.startsWith(root) || !fs.existsSync(file) || !fs.statSync(file).isFile()) {
    res.writeHead(404); res.end('not found'); return;
  }
  if (file.endsWith('.json')) res.setHeader('Content-Type', 'application/json');
  res.writeHead(200);
  fs.createReadStream(file).pipe(res);
}).listen(port, () => console.log('decoder test server on ' + port));
