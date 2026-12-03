import { computed, onMounted, onUnmounted, reactive, ref, shallowRef } from 'vue';
import { api, buyerHeaders, isOrder, isPage, isProduct, orderPath, validate } from './api.js';

const views = ['shop', 'orders', 'guide'];
const pageSize = 20;
const alipayPath = id => orderPath(id) + '/payments/alipay';
const needsOrderRefresh = order => order?.status === 'PENDING_RELEASE'
  || (order?.status === 'PENDING_PAYMENT' && Date.parse(order.expiresAt) <= Date.now());

function isAlipaySandboxUrl(value) {
  if (typeof value !== 'string') return false;
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && url.hostname === 'openapi-sandbox.dl.alipaydev.com'
      && url.pathname === '/gateway.do' && !url.username && !url.password && !url.port;
  } catch {
    return false;
  }
}
// 商品接口尚未返回分类。这里仅维护陈列分组，商品名称、库存和价格都取自接口。
const categoriesById = new Map([
  ['SKU-1001', '手冲壶'],
  ['SKU-1002', '滤杯'],
  ['SKU-1003', '咖啡杯']
]);
export const categories = ['全部', ...new Set(categoriesById.values()), '其他器具'];
const readView = () => {
  const tab = window.location.hash.slice(1);
  return views.includes(tab) ? tab : 'shop';
};

export function useShop() {
  const view = ref(readView());
  const pages = reactive({ shop: 1, orders: 1 });
  const keyword = ref('');
  const category = ref('全部');
  const filtered = computed(() => Boolean(keyword.value) || category.value !== '全部');
  const catalogue = shallowRef(null);
  const pageResult = shallowRef(null);
  const modal = shallowRef(null);
  let listVersion = 0;
  let orderRefreshTimer;
  let refreshingExpiredOrders = false;
  const matches = computed(() => catalogue.value?.items.filter(product =>
    (categoriesById.get(product.productId) || '其他器具') === category.value
  ) || []);
  const pageData = computed(() => {
    if (!pageResult.value?.ok) return null;
    if (view.value !== 'shop' || category.value === '全部') return pageResult.value.data;
    const page = pages.shop;
    const offset = (page - 1) * pageSize;
    return { items: matches.value.slice(offset, offset + pageSize), page, size: pageSize, total: matches.value.length };
  });
  const isLastPage = computed(() => {
    const data = pageData.value;
    return data && data.page * data.size >= Math.min(data.total, 10000);
  });

  function setFilters(text, group) {
    keyword.value = text.trim();
    category.value = group;
    return loadPage(1);
  }

  async function loadPage(page = pages[view.value], reload = false, silent = false) {
    const tab = view.value;
    if (tab === 'guide') return;
    pages[tab] = page;
    const revision = ++listVersion;
    const isShop = tab === 'shop';
    const search = isShop ? keyword.value : '';
    // 分类仍在前端维护。只有选择具体分类时才需要读取关键词的多页匹配结果。
    const collecting = isShop && category.value !== '全部';
    if (isShop && reload) catalogue.value = null;
    if (collecting && catalogue.value?.keyword === search) {
      pageResult.value = catalogue.value.result;
      return;
    }
    if (!silent) pageResult.value = null;
    const size = collecting ? 100 : pageSize;
    let requestPage = collecting ? 1 : page;
    const items = new Map();
    while (true) {
      const params = new URLSearchParams({ page: requestPage, size });
      if (search) params.set('keyword', search);
      const path = (isShop ? '/api/products' : '/api/orders') + '?' + params;
      const response = await api(path, { headers: isShop ? {} : buyerHeaders });
      if (view.value !== tab || revision !== listVersion) return;
      const result = validate(response, data => isPage(data) && data.page === requestPage
        && data.size === size && data.items.every(isShop ? isProduct : isOrder),
        '响应结构与接口文档不一致，请检查分页字段和列表数据。');
      if (!result.ok) {
        if (!silent) pageResult.value = result;
        return;
      }
      const data = result.data;
      if (!collecting) {
        if (isShop) catalogue.value = page === 1 && data.items.length === data.total
          ? { keyword: search, items: data.items, result } : null;
        pageResult.value = result;
        return;
      }
      if (data.total > 10000) {
        pageResult.value = { ...result, ok: false, message: '匹配商品超过 10000 条，请先用更具体的关键词缩小范围。' };
        return;
      }
      for (const product of data.items) items.set(product.productId, product);
      if (requestPage * size >= data.total) {
        if (items.size !== data.total) {
          pageResult.value = { ...result, ok: false, message: '查询期间商品目录发生变化，请重试。' };
          return;
        }
        catalogue.value = { keyword: search, items: [...items.values()], result };
        pages.shop = Math.min(page, Math.max(1, Math.ceil(matches.value.length / pageSize)));
        pageResult.value = result;
        return;
      }
      requestPage++;
    }
  }

  function closeDialog() {
    modal.value = null;
  }

  async function openProduct(id) {
    const state = reactive({ kind: 'product', quantity: 1, busy: false });
    modal.value = state;
    const result = validate(await api('/api/products/' + encodeURIComponent(id)), isProduct,
      '商品详情响应字段不符合接口文档。');
    if (modal.value !== state) return;
    state.detail = result;
    if (result.ok) state.product = result.data;
  }

  async function openOrder(id, created) {
    const state = reactive({
      kind: 'order', id, busy: false, refreshing: false, paymentUrl: null
    });
    modal.value = state;
    const result = created || validate(await api(orderPath(id), { headers: buyerHeaders }), isOrder,
      '订单详情响应字段不符合接口文档。');
    if (modal.value !== state) return;
    state.result = result;
    if (result.ok) state.order = result.data;
  }

  async function submitOrder() {
    const state = modal.value;
    if (state?.kind !== 'product' || !state.product || state.busy) return;
    const quantity = state.quantity;
    if (!Number.isInteger(quantity) || quantity < 1 || quantity > 2147483647) return;
    if (state.lastQuantity !== quantity) {
      state.lastQuantity = quantity;
      state.key = crypto.randomUUID();
    }
    state.busy = true;
    state.action = null;
    const result = validate(await api('/api/orders', {
      method: 'POST',
      headers: { ...buyerHeaders, 'Idempotency-Key': state.key },
      body: { productId: state.product.productId, quantity }
    }), isOrder, '下单响应缺少订单对象。');
    if (modal.value !== state) return;
    state.busy = false;
    if (result.ok) return openOrder(result.data.orderId, result);
    state.action = result;
  }

  async function startAlipayPayment() {
    const state = modal.value;
    if (state?.kind !== 'order' || state.order?.status !== 'PENDING_PAYMENT'
      || state.busy || state.refreshing || state.paymentUrl || Date.parse(state.order.expiresAt) <= Date.now()) return;
    state.busy = true;
    const result = validate(await api(alipayPath(state.id), { method: 'POST', headers: buyerHeaders }),
      data => data?.orderId === state.id && isAlipaySandboxUrl(data.paymentUrl),
      '支付响应缺少有效的支付宝沙箱收银台地址。');
    if (modal.value !== state) return;
    state.busy = false;
    state.result = result;
    if (result.ok) {
      state.paymentUrl = result.data.paymentUrl;
    }
  }

  async function refreshOrder(checkPayment = false, silent = false) {
    const state = modal.value;
    if (state?.kind !== 'order' || state.refreshing || state.busy
      || (checkPayment && state.order?.status !== 'PENDING_PAYMENT')) return;
    state.refreshing = silent ? 'background' : checkPayment ? 'payment' : 'order';
    const path = checkPayment ? alipayPath(state.id) + '/query' : orderPath(state.id);
    const result = validate(await api(path, {
      method: checkPayment ? 'POST' : 'GET', headers: buyerHeaders
    }), data => isOrder(data) && data.orderId === state.id, '响应缺少当前订单的有效数据。');
    if (modal.value !== state) return;
    state.refreshing = false;
    if (!silent || (result.ok && result.data.status !== state.order.status)) {
      state.result = { ...result, paymentQuery: checkPayment };
    }
    if (result.ok) {
      state.order = result.data;
      if (state.order.status !== 'PENDING_PAYMENT') state.paymentUrl = null;
    }
  }

  function showOrders() {
    closeDialog();
    if (view.value === 'orders') loadPage();
    else window.location.hash = 'orders';
  }

  function navigate() {
    view.value = readView();
    closeDialog();
    if (view.value !== 'guide') loadPage(pages[view.value], true);
    window.scrollTo(0, 0);
  }

  // 到期后只读商城接口，让列表和详情跟上后台状态，无需反复向支付宝查单。
  async function refreshExpiredOrders() {
    if (document.hidden || refreshingExpiredOrders) return;
    refreshingExpiredOrders = true;
    try {
      if (needsOrderRefresh(modal.value?.order)) await refreshOrder(false, true);
      if (view.value === 'orders' && pageData.value?.items.some(needsOrderRefresh)) {
        await loadPage(pages.orders, false, true);
      }
    } finally {
      refreshingExpiredOrders = false;
    }
  }

  onMounted(() => {
    window.addEventListener('hashchange', navigate);
    orderRefreshTimer = setInterval(refreshExpiredOrders, 5000);
    navigate();
  });
  onUnmounted(() => {
    window.removeEventListener('hashchange', navigate);
    clearInterval(orderRefreshTimer);
    listVersion++;
    closeDialog();
  });

  return {
    view, pageData, pageResult, isLastPage, modal, loadPage, openProduct, openOrder,
    keyword, category, filtered, setFilters,
    closeDialog, submitOrder, startAlipayPayment, refreshOrder, showOrders
  };
}
