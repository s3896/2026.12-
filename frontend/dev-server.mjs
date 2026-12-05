import { createReadStream, statSync } from 'node:fs';
import { createServer, request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { extname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer as createViteServer } from 'vite';

const frontend = fileURLToPath(new URL('.', import.meta.url));
const docs = fileURLToPath(new URL('../docs/', import.meta.url));
const port = Number(process.env.FRONTEND_PORT || 4173);
const inventory = new URL(process.env.INVENTORY_URL || 'http://127.0.0.1:8083');
const orders = new URL(process.env.ORDER_URL || 'http://127.0.0.1:8081');
const gateway = process.env.GATEWAY_URL ? new URL(process.env.GATEWAY_URL) : null;

const mime = {
  '.md': 'text/markdown; charset=utf-8', '.yaml': 'text/yaml; charset=utf-8',
  '.pdf': 'application/pdf',
  '.docx': 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
};
const requestHeaders = ['accept', 'content-type', 'content-length', 'cookie', 'x-csrf-token', 'idempotency-key', 'x-request-id'];
const responseHeaders = ['content-type', 'location', 'retry-after', 'set-cookie', 'x-request-id'];

function reply(res, status, code, message) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify({ code, message }));
}

function apiOrigin(method, path) {
  if (method === 'GET' && /^\/api\/products(?:\/[^/]+)?$/.test(path)) return gateway || inventory;
  if (method === 'GET' && ['/api/auth/me', '/api/auth/csrf', '/api/auth/avatar', '/api/admin/orders', '/api/admin/products'].includes(path)) return gateway || orders;
  if (method === 'POST' && ['/api/auth/login', '/api/auth/register', '/api/auth/logout', '/api/auth/username', '/api/auth/password', '/api/auth/avatar'].includes(path)) return gateway || orders;
  if (method === 'POST' && /^\/api\/admin\/orders\/[^/]+\/refund-review$/.test(path)) return gateway || orders;
  if (method === 'POST' && path === '/api/admin/products') return gateway || orders;
  if (method === 'POST' && /^\/api\/admin\/products\/[^/]+\/(changes|image)$/.test(path)) return gateway || orders;
  if (method === 'GET' && /^\/api\/orders(?:\/[^/]+)?$/.test(path)) return gateway || orders;
  if (method === 'POST' && (path === '/api/orders' || path === '/demo/payments'
    || /^\/api\/orders\/[^/]+\/payments\/alipay(?:\/(?:query|refund))?$/.test(path))) return gateway || orders;
  return null;
}

function proxy(req, res, origin, url) {
  const target = new URL(origin.origin);
  target.pathname = url.pathname;
  target.search = url.search;
  const headers = Object.fromEntries(requestHeaders
    .filter(name => req.headers[name] !== undefined && !(name === 'cookie' && url.pathname.startsWith('/api/products')))
    .map(name => [name, req.headers[name]]));
  const request = target.protocol === 'https:' ? httpsRequest : httpRequest;
  const upstream = request(target, { method: req.method, headers }, response => {
    const forwarded = { 'Cache-Control': 'no-store' };
    for (const name of responseHeaders) {
      if (response.headers[name] !== undefined) forwarded[name] = response.headers[name];
    }
    res.writeHead(response.statusCode, forwarded);
    response.on('error', error => res.destroy(error));
    response.pipe(res);
  });
  upstream.setTimeout(15000, () => upstream.destroy(Object.assign(new Error('upstream timeout'), { code: 'ETIMEDOUT' })));
  upstream.on('error', error => {
    if (res.headersSent) return res.destroy(error);
    if (res.destroyed) return;
    if (error.code === 'ETIMEDOUT') return reply(res, 504, 'UPSTREAM_TIMEOUT', '请求已转发，等待上游响应超时。');
    reply(res, 502, 'UPSTREAM_UNAVAILABLE', '无法连接上游 ' + origin.origin + '，请检查服务是否启动。');
  });
  res.on('close', () => { if (!res.writableEnded) upstream.destroy(); });
  req.pipe(upstream);
}

function docFile(path) {
  const name = decodeURIComponent(path.slice('/docs/'.length));
  if (/[/\\:\0]/.test(name) || !Object.hasOwn(mime, extname(name))) return null;
  return join(docs, name);
}

const server = createServer((req, res) => {
  let url;
  let file;
  try {
    url = new URL(req.url, 'http://127.0.0.1');
    const origin = apiOrigin(req.method, url.pathname);
    if (origin) return proxy(req, res, origin, url);
    if (/^\/(api|demo|internal)(\/|$)/.test(url.pathname)) {
      return reply(res, 404, 'NOT_FOUND', '当前入口没有此路径。');
    }
    if (!url.pathname.startsWith('/docs/')) return vite.middlewares(req, res);
    if (req.method === 'GET' || req.method === 'HEAD') file = docFile(url.pathname);
  } catch {
    return reply(res, 400, 'BAD_REQUEST', '请求地址格式不正确。');
  }
  const entry = file && statSync(file, { throwIfNoEntry: false });
  if (!entry?.isFile?.()) return reply(res, 404, 'NOT_FOUND', '当前入口没有此路径。');
  res.writeHead(200, {
    'Content-Type': mime[extname(file)],
    'Content-Length': entry.size,
    'Cache-Control': 'no-cache'
  });
  if (req.method === 'HEAD') return res.end();
  const stream = createReadStream(file);
  stream.on('error', error => res.destroy(error));
  stream.pipe(res);
});

const vite = await createViteServer({
  root: frontend,
  appType: 'mpa',
  server: { middlewareMode: true, hmr: { server } }
});

server.listen(port, '127.0.0.1', () => {
  console.log('开发联调入口 http://127.0.0.1:' + server.address().port);
  console.log(gateway ? '网关 ' + gateway.origin : '商品 ' + inventory.origin + ' · 订单 ' + orders.origin);
});
