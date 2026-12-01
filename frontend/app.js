(() => {
  'use strict';

  const content = document.querySelector('#content');
  const dialog = document.querySelector('#detail');
  const dialogContent = document.querySelector('#dialog-content');
  const pageSize = 20;
  const buyerHeaders = { 'X-Demo-User': 'demo-001' };
  const pages = { shop: 1, orders: 1 };
  const photos = { 'SKU-1001': 'kettle', 'SKU-1002': 'dripper', 'SKU-1003': 'mug', 'SKU-1004': 'grinder' };
  const labels = {
    PENDING_STOCK: '待扣库存', PENDING_PAYMENT: '待支付', PAID: '已支付',
    PENDING_RELEASE: '待回补', CANCELLED: '已取消', REJECTED: '库存不足'
  };
  const categories = ['shop', 'orders', 'guide'];
  const statusClasses = { PAID: 'paid', REJECTED: 'rejected', CANCELLED: 'cancelled' };
  const currency = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' });
  let view;
  let listVersion = 0;
  let modal;

  const esc = value => String(value ?? '').replace(/[&<>"']/g, char =>
    ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
  const icon = name => '<svg class="icon" aria-hidden="true"><use href="#' + name + '"/></svg>';
  const price = cents => currency.format(Number(cents) / 100);
  const time = value => value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—';
  const orderPath = id => '/api/orders/' + encodeURIComponent(id);
  const badge = name => '<span class="status ' + (statusClasses[name] || '') + '">' + esc(labels[name] || name) + '</span>';
  const photo = productId => Object.hasOwn(photos, productId)
    ? '<img src="./assets/' + photos[productId] + '.jpg" alt="">'
    : '<span class="photo-placeholder" aria-hidden="true">' + icon('bag') + '</span>';

  async function api(path, { method = 'GET', body, headers = {} } = {}) {
    const result = { method, path, ok: false };
    try {
      const response = await fetch(path, {
        method, cache: 'no-store', redirect: 'error',
        headers: { Accept: 'application/json', ...(body ? { 'Content-Type': 'application/json' } : {}), ...headers },
        body: body ? JSON.stringify(body) : undefined
      });
      result.status = response.status;
      result.ok = response.ok;
      result.location = response.headers.get('Location');
      result.requestId = response.headers.get('X-Request-ID');
      result.raw = await response.text();
      try { result.data = JSON.parse(result.raw); } catch { result.data = null; }
    } catch {
      result.ok = false;
      result.message = '浏览器无法取得接口响应，请检查联调入口和网络。';
    }
    return result;
  }

  function diagnostic(result) {
    const status = result.status ? 'HTTP ' + result.status : '网络错误';
    const hint = result.message || (result.ok ? '' : result.data?.message);
    const code = result.data?.code;
    const requestId = result.requestId || result.data?.requestId;
    return '<section class="api-result ' + (result.ok ? '' : 'api-error') + '" role="status">'
      + '<div><code>' + esc(result.method + ' ' + result.path) + '</code> <strong>' + status + '</strong></div>'
      + (code || hint ? '<p>' + esc([code, hint].filter(Boolean).join(' · ')) + '</p>' : '')
      + (requestId ? '<p>请求 ID <code>' + esc(requestId) + '</code></p>' : '')
      + (result.raw ? '<details><summary>查看原始响应体</summary><pre>' + esc(result.raw) + '</pre></details>' : '')
      + '</section>';
  }

  function invalidPayload(result, message) {
    return { ...result, ok: false, message };
  }

  const isPage = data => Array.isArray(data?.items) && Number.isInteger(data.page)
    && Number.isInteger(data.size) && data.size > 0 && Number.isInteger(data.total);
  const isProduct = data => typeof data?.productId === 'string' && typeof data.name === 'string'
    && Number.isInteger(data.priceCents) && Number.isInteger(data.availableStock);
  const isOrder = data => typeof data?.orderId === 'string' && typeof data.productName === 'string'
    && typeof data.status === 'string' && Number.isInteger(data.amountCents);

  function listShell(tab, section) {
    if (tab === 'orders') return '<section class="page"><div class="page-head"><h1 class="page-title">我的订单</h1>'
      + '<p>买家 <code>demo-001</code></p></div>' + section + '</section>';
    return '<section class="hero"><img class="hero-art" src="./assets/hero.jpg" alt="">'
      + '<div class="hero-copy"><span class="kicker">屿集 · 咖啡器具商店</span><h1>器具选集</h1></div></section>'
      + '<section class="catalogue" aria-label="商品列表">' + section + '</section>';
  }

  function drawPage(tab, data) {
    const productList = tab === 'shop';
    const buttons = data.items.map(item => productList
      ? '<article class="product"><button class="product-picture" data-product="' + esc(item.productId)
        + '" aria-label="' + esc('查看' + item.name + '详情') + '">' + photo(item.productId) + '</button>'
        + '<div class="card-body"><p class="meta">' + esc(item.productId) + ' · 可售 ' + item.availableStock
        + ' 件</p><h3><button data-product="' + esc(item.productId) + '">' + esc(item.name) + '</button></h3>'
        + '<div class="price">' + price(item.priceCents) + '</div></div></article>'
      : '<button class="order-row" data-order="' + esc(item.orderId) + '">' + photo(item.productId)
        + '<div><h3>' + esc(item.productName) + ' × ' + esc(item.quantity) + '</h3><p class="meta break">'
        + esc(item.orderId) + ' · ' + esc(time(item.createdAt)) + '</p></div><div class="row-right">'
        + badge(item.status) + '<b>' + price(item.amountCents) + '</b></div></button>').join('');
    const end = data.page * data.size >= Math.min(data.total, 10000);
    const controls = '<div class="pagination"><span>第 ' + data.page + ' 页 · 共 ' + data.total + ' 条</span>'
      + '<button class="secondary" data-page="' + (data.page - 1) + '"' + (data.page <= 1 ? ' disabled' : '') + '>上一页</button>'
      + '<button class="secondary" data-page="' + (data.page + 1) + '"' + (end ? ' disabled' : '') + '>下一页</button></div>';
    return (buttons ? '<div class="' + (productList ? 'product-grid' : 'order-list') + '">' + buttons + '</div>'
      : '<p class="empty">这一页没有' + (productList ? '商品' : '订单') + '。</p>') + controls;
  }

  async function loadPage() {
    const tab = view;
    if (tab === 'guide') return;
    const revision = ++listVersion;
    const isShop = tab === 'shop';
    const path = (isShop ? '/api/products' : '/api/orders') + '?page=' + pages[tab] + '&size=' + pageSize;
    content.innerHTML = listShell(tab, '<p role="status">正在查询…</p>');
    let result = await api(path, { headers: isShop ? {} : buyerHeaders });
    if (view !== tab || revision !== listVersion) return;
    const data = result.data;
    const isItem = isShop ? isProduct : isOrder;
    if (result.ok && (!isPage(data) || !data.items.every(isItem))) {
      result = invalidPayload(result, '响应结构与接口文档不一致，请检查分页字段和列表数据。');
    }
    content.innerHTML = listShell(tab, diagnostic(result) + (result.ok
      ? drawPage(tab, data) + '<button class="secondary" data-retry>刷新</button>'
      : '<button class="secondary" data-retry>重试</button>'));
  }

  const closeButton = '<button class="round" data-close aria-label="关闭">' + icon('close') + '</button>';

  function showDialog(title, body) {
    dialogContent.innerHTML = '<div class="dialog-inner"><div class="dialog-head"><h2 id="dialog-title">'
      + esc(title) + '</h2>' + closeButton + '</div>' + body + '</div>';
    if (!dialog.open) dialog.showModal();
    document.body.classList.add('has-dialog');
  }

  function stillShowing(state) {
    return dialog.open && modal === state;
  }

  async function openProduct(id) {
    const state = { kind: 'product' };
    modal = state;
    showDialog('商品详情', '<p role="status">正在查询…</p>');
    let result = await api('/api/products/' + encodeURIComponent(id));
    if (!stillShowing(state)) return;
    if (result.ok && !isProduct(result.data)) result = invalidPayload(result, '商品详情响应字段不符合接口文档。');
    if (!result.ok) return showDialog('商品详情', diagnostic(result));

    state.product = result.data;
    const product = state.product;
    const form = product.availableStock > 0
      ? '<form id="buy-form"><div class="qty-wrap"><label for="quantity">购买数量</label>'
        + '<input id="quantity" type="number" inputmode="numeric" min="1" max="2147483647" value="1" required></div>'
        + '<div class="summary"><span>预计金额</span><strong id="sum">' + price(product.priceCents) + '</strong></div>'
        + '<div class="actions"><button class="primary" type="submit">提交订单</button></div></form>'
      : '<p>当前无可售库存。</p>';
    showDialog(product.name, '<div class="detail-prod">' + photo(product.productId) + '<div><strong>'
      + price(product.priceCents) + '</strong><p>可售 ' + product.availableStock + ' 件</p></div></div>'
      + diagnostic(result) + form + '<div id="action-result"></div>');
  }

  function drawOrder(state, order, results) {
    state.order = order;
    const payButtons = order.status === 'PENDING_PAYMENT' && !state.pendingPayment
      ? '<button class="primary" data-pay="SUCCESS">测试支付成功</button><button class="danger" data-pay="FAILED">测试支付失败</button>' : '';
    showDialog(order.productName + ' × ' + order.quantity,
      badge(order.status) + '<dl class="fields"><dt>订单编号</dt><dd>' + esc(order.orderId)
      + '</dd><dt>订单金额</dt><dd>' + price(order.amountCents) + '</dd><dt>创建时间</dt><dd>'
      + esc(time(order.createdAt)) + '</dd><dt>支付截止</dt><dd>' + esc(time(order.expiresAt))
      + '</dd><dt>取消原因</dt><dd>' + esc(order.cancelReason || '—') + '</dd></dl>'
      + results.map(diagnostic).join('')
      + (state.pendingPayment ? '<p>后端已受理支付，等待订单状态确认。</p>' : '')
      + '<div class="actions">' + payButtons + '<button class="secondary" data-refresh-order>刷新订单</button>'
      + '<button class="secondary" data-all-orders>查看我的订单</button></div>');
  }

  async function openOrder(id, fromMutation) {
    const state = modal = { kind: 'order', id };
    showDialog('订单详情', '<p role="status">正在查询…</p>');
    if (fromMutation) return drawOrder(state, fromMutation.data, [fromMutation]);
    let result = await api(orderPath(id), { headers: buyerHeaders });
    if (!stillShowing(state)) return;
    if (result.ok && !isOrder(result.data)) result = invalidPayload(result, '订单详情响应字段不符合接口文档。');
    if (result.ok) drawOrder(state, result.data, [result]);
    else showDialog('订单详情', diagnostic(result));
  }

  async function submitOrder(form) {
    const state = modal;
    if (state?.kind !== 'product' || !state.product || state.busy) return;
    const input = form.querySelector('#quantity');
    if (!input.reportValidity()) return;
    const quantity = input.valueAsNumber;
    if (state.quantity !== quantity) {
      state.quantity = quantity;
      state.key = crypto.randomUUID();
    }
    state.busy = true;
    const id = state.product.productId;
    input.disabled = true;
    form.querySelector('button').disabled = true;
    const status = dialogContent.querySelector('#action-result');
    status.textContent = '订单请求已发出，等待响应…';
    let result = await api('/api/orders', {
      method: 'POST', headers: { ...buyerHeaders, 'Idempotency-Key': state.key },
      body: { productId: id, quantity }
    });
    if (!stillShowing(state)) return;
    if (result.ok && !isOrder(result.data)) result = invalidPayload(result, '下单响应缺少订单对象。');
    if (result.ok) return openOrder(result.data.orderId, result);
    status.innerHTML = diagnostic(result);
    state.busy = false;
    input.disabled = false;
    form.querySelector('button').disabled = false;
  }

  async function pay(state, outcome, button) {
    if (state.busy || state.pendingPayment) return;
    state.busy = true;
    const buttons = dialogContent.querySelectorAll('[data-pay], [data-refresh-order]');
    buttons.forEach(item => { item.disabled = true; });
    button.textContent = '提交中…';
    let result = await api('/demo/payments', {
      method: 'POST', headers: buyerHeaders, body: { orderId: state.id, outcome }
    });
    if (!stillShowing(state)) return;
    state.busy = false;
    if (result.ok && result.status === 202 && result.data?.accepted === true && result.data.orderId === state.id) {
      state.pendingPayment = result;
      drawOrder(state, state.order, [result]);
      return refreshOrder(state, 10);
    }
    if (result.ok && !isOrder(result.data)) result = invalidPayload(result, '支付响应缺少订单对象或受理凭证。');
    drawOrder(state, result.ok ? result.data : state.order, [result]);
  }

  async function refreshOrder(state, attempts = 1) {
    if (state.refreshing || state.busy) return;
    state.refreshing = true;
    const path = orderPath(state.id);
    const location = state.pendingPayment?.location;
    // A same-order, same-origin Location is usable; never send buyer headers to another origin.
    let pollPath = path;
    if (location) {
      try {
        const target = new URL(location, window.location.origin);
        if (target.origin === window.location.origin && target.pathname === path) pollPath = target.pathname + target.search;
      } catch { /* The documented order-detail route is available as a fallback. */ }
    }
    try {
      for (let attempt = 0; attempt < attempts && stillShowing(state); attempt++) {
        if (attempt > 0) await new Promise(resolve => setTimeout(resolve, 1000));
        if (!stillShowing(state)) break;
        let result = await api(pollPath, { headers: buyerHeaders });
        if (!stillShowing(state)) break;
        if (result.ok && !isOrder(result.data)) result = invalidPayload(result, '订单详情响应字段不符合接口文档。');
        const responseHistory = state.pendingPayment ? [state.pendingPayment, result] : [result];
        if (result.ok) {
          const current = result.data.status;
          if (current !== 'PENDING_PAYMENT' && current !== 'PENDING_STOCK') state.pendingPayment = null;
        }
        drawOrder(state, result.ok ? result.data : state.order, responseHistory);
        if (!state.pendingPayment || !result.ok) break;
      }
    } finally {
      state.refreshing = false;
    }
  }

  function renderGuide() {
    content.innerHTML = '<section class="page"><h1 class="page-title">实训手册</h1><article class="doc-panel">'
      + '<p>用商品目录和我的订单发起真实请求。每次响应都可查看 HTTP 状态和原始响应体。</p>'
      + '<div class="doc-links"><a href="/docs/项目架构与实施步骤.pdf">架构与实施步骤 PDF</a>'
      + '<a href="/docs/接口文档.pdf">接口文档 PDF</a><a href="/docs/openapi.yaml" download>下载 OpenAPI</a></div></article></section>';
  }

  function navigate() {
    const tab = location.hash.slice(1);
    view = categories.includes(tab) ? tab : 'shop';
    if (dialog.open) dialog.close();
    document.querySelectorAll('[data-nav]').forEach(link => {
      const active = link.dataset.nav === view;
      link.classList.toggle('active', active);
      if (active) link.setAttribute('aria-current', 'page');
      else link.removeAttribute('aria-current');
    });
    if (view === 'guide') renderGuide();
    else loadPage();
    window.scrollTo(0, 0);
  }

  content.addEventListener('click', event => {
    const button = event.target.closest('button');
    if (!button) return;
    if (button.dataset.product) return openProduct(button.dataset.product);
    if (button.dataset.order) return openOrder(button.dataset.order);
    if (button.hasAttribute('data-page')) pages[view] = Number(button.dataset.page);
    if (button.hasAttribute('data-page') || button.hasAttribute('data-retry')) loadPage();
  });

  dialog.addEventListener('submit', event => {
    if (event.target.id !== 'buy-form') return;
    event.preventDefault();
    submitOrder(event.target);
  });
  dialog.addEventListener('input', event => {
    const input = event.target;
    if (input.id !== 'quantity' || modal?.kind !== 'product') return;
    dialogContent.querySelector('#sum').textContent = input.validity.valid
      ? price(modal.product.priceCents * input.valueAsNumber) : '—';
  });
  dialog.addEventListener('click', event => {
    const button = event.target.closest('button');
    if (event.target === dialog || button?.hasAttribute('data-close')) return dialog.close();
    if (!button || modal?.kind !== 'order') return;
    if (button.dataset.pay) return pay(modal, button.dataset.pay, button);
    if (button.hasAttribute('data-refresh-order')) return refreshOrder(modal);
    if (button.hasAttribute('data-all-orders')) {
      dialog.close();
      if (view === 'orders') loadPage();
      else location.hash = 'orders';
    }
  });
  dialog.addEventListener('close', () => {
    if (dialog.open) return;
    modal = null;
    document.body.classList.remove('has-dialog');
  });
  window.addEventListener('hashchange', navigate);
  navigate();
})();
