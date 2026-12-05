import { computed, onMounted, onUnmounted, reactive, ref, shallowRef } from 'vue';
import { api, clearCsrf, isOrder, isPage, isProduct, orderPath, validate } from './api.js';
import { useCart } from './useCart.js';

const orderViews = ['orders', 'refunds'];
export const accountViews = ['account', 'account-info', 'guide', ...orderViews];
const listViews = ['shop', ...orderViews];
const adminViews = ['admin', 'admin-products'];
export const authViews = ['login', 'register'];
const views = ['shop', 'cart', ...authViews, ...adminViews, ...accountViews];
const pageSize = 20;
const orderRefreshMs = 5000;
const alipayPath = id => orderPath(id) + '/payments/alipay';
const needsOrderRefresh = order => [
  'PENDING_STOCK', 'PENDING_PAYMENT', 'PENDING_RELEASE', 'REFUND_PENDING', 'REFUNDING', 'REFUND_RELEASE'
].includes(order?.status);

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
  if (!tab) return 'home';
  return views.includes(tab) ? tab : 'shop';
};

export function useShop() {
  const view = ref(readView());
  const user = shallowRef(null);
  const cart = useCart(user, openOrder);
  const checkingSession = ref(true);
  const accountError = ref('');
  const loginNotice = ref('');
  let sessionReady;
  let returnView;
  const landingView = () => user.value?.role === 'ADMIN' ? 'admin' : 'shop';
  let resumeProduct;
  const pages = reactive({ shop: 1, orders: 1, refunds: 1 });
  const keyword = ref('');
  const category = ref('全部');
  const filtered = computed(() => Boolean(keyword.value) || category.value !== '全部');
  const catalogue = shallowRef(null);
  const pageResult = shallowRef(null);
  const modal = shallowRef(null);
  let listVersion = 0;
  let orderRefreshTimer;
  let refreshingOrders = false;
  let openedCheckout;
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
    if (!listViews.includes(tab)) return;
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
      if (tab === 'refunds') params.set('refundOnly', 'true');
      const path = (isShop ? '/api/products' : '/api/orders') + '?' + params;
      const response = await api(path);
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

  async function openProduct(id, quantity = 1) {
    const state = reactive({ kind: 'product', quantity, busy: false });
    modal.value = state;
    const result = validate(await api('/api/products/' + encodeURIComponent(id)), isProduct,
      '商品详情响应字段不符合接口文档。');
    if (modal.value !== state) return;
    state.detail = result;
    if (result.ok) state.product = result.data;
  }

  async function openOrder(id, created) {
    const state = reactive({
      kind: 'order', id, busy: false, refreshing: false, paymentUrl: null, showRefund: false
    });
    modal.value = state;
    const result = created || validate(await api(orderPath(id)), isOrder,
      '订单详情响应字段不符合接口文档。');
    if (modal.value !== state) return;
    state.result = result;
    if (result.ok) {
      state.order = result.data;
      // 仅在从订单列表打开已支付订单时提供退款入口。付款确认或刷新详情时不重新计算。
      state.showRefund = !created && view.value === 'orders' && state.order.status === 'PAID';
      syncOrderRow(state.order);
    }
  }

  function addToCart() {
    const state = modal.value;
    if (state?.kind !== 'product' || !state.product || state.busy) return;
    const quantity = state.quantity;
    if (!Number.isInteger(quantity) || quantity < 1 || quantity > state.product.availableStock) return;
    if (!user.value) {
      // 登录后回到原商品和数量，保留买家最后一次选择。
      resumeProduct = { id: state.product.productId, quantity };
      requireLogin('shop');
      return;
    }
    state.addError = cart.add(state.product, quantity);
    if (!state.addError) state.added = quantity;
  }

  async function startAlipayPayment() {
    const state = modal.value;
    if (state?.kind !== 'order' || state.order?.status !== 'PENDING_PAYMENT'
      || state.busy || state.refreshing || state.paymentUrl || Date.parse(state.order.expiresAt) <= Date.now()) return;
    state.busy = true;
    const result = validate(await api(alipayPath(state.id), { method: 'POST' }),
      data => data?.orderId === state.id && isAlipaySandboxUrl(data.paymentUrl),
      '支付响应缺少有效的支付宝沙箱收银台地址。');
    if (modal.value !== state) return;
    state.busy = false;
    state.result = result;
    if (result.ok) {
      state.paymentUrl = result.data.paymentUrl;
    }
  }

  function rememberCheckout() {
    const state = modal.value;
    if (!state?.paymentUrl || !user.value) return;
    // 只主动查本标签页确实打开过收银台的订单。列表里的其他待支付订单继续只读商城订单。
    openedCheckout = {
      id: state.id,
      buyer: user.value.userId,
      expiresAt: Date.parse(state.order.expiresAt),
      nextCheck: Date.now() + orderRefreshMs,
      remaining: 3
    };
  }

  async function requestRefund() {
    const state = modal.value;
    if (!state?.showRefund || state.order?.status !== 'PAID' || state.busy || state.refreshing) return;
    if (!window.confirm('提交全额退款申请？管理员审核通过后，将原路退回。')) return;
    state.busy = true;
    const result = validate(await api(alipayPath(state.id) + '/refund', { method: 'POST' }),
      data => isOrder(data) && data.orderId === state.id, '退款响应缺少订单状态，请刷新订单。');
    if (result.ok && view.value === 'orders') void loadPage(pages.orders, false, true);
    if (modal.value !== state) return;
    state.busy = false;
    state.result = { ...result, refund: true };
    if (result.ok) state.order = { ...result.data, items: result.data.items || state.order.items };
  }

  async function fetchOrderStatus(id, checkPayment) {
    const path = checkPayment ? alipayPath(id) + '/query' : orderPath(id);
    return validate(await api(path, {
      method: checkPayment ? 'POST' : 'GET'
    }), data => isOrder(data) && data.orderId === id, '响应缺少当前订单的有效数据。');
  }

  function syncOrderRow(order) {
    if (openedCheckout?.id === order.orderId && order.status !== 'PENDING_PAYMENT') openedCheckout = undefined;
    const result = pageResult.value;
    if (!orderViews.includes(view.value) || !result?.ok
      || !result.data.items.some(row => row.orderId === order.orderId && row.status !== order.status)) return;
    // 弹窗和列表各自保存响应。先把服务端确认的状态写回当前行，再重新拉取这一页。
    pageResult.value = {
      ...result,
      data: { ...result.data, items: result.data.items.map(row => row.orderId === order.orderId ? order : row) }
    };
    void loadPage(undefined, false, true);
  }

  async function refreshOrder(checkPayment = false, silent = false) {
    const state = modal.value;
    if (state?.kind !== 'order' || state.refreshing || state.busy
      || (checkPayment && state.order?.status !== 'PENDING_PAYMENT')) return;
    const buyer = user.value?.userId;
    if (checkPayment && openedCheckout?.id === state.id) openedCheckout.nextCheck = Date.now() + orderRefreshMs;
    state.refreshing = silent ? 'background' : checkPayment ? 'payment' : 'order';
    const result = await fetchOrderStatus(state.id, checkPayment);
    if (result.ok && buyer === user.value?.userId) syncOrderRow(result.data);
    if (modal.value !== state) return result;
    state.refreshing = false;
    if (!silent || (result.ok && result.data.status !== state.order?.status)) {
      state.result = { ...result, paymentQuery: checkPayment };
    }
    if (result.ok) {
      state.order = { ...result.data, items: result.data.items || state.order?.items };
      if (state.order.status !== 'PENDING_PAYMENT') state.paymentUrl = null;
    }
    return result;
  }

  async function checkOpenedCheckout() {
    const checkout = openedCheckout;
    if (!checkout) return false;
    if (checkout.buyer !== user.value?.userId || Date.now() > checkout.expiresAt + 30000) {
      openedCheckout = undefined;
      return false;
    }
    if (!checkout.remaining || Date.now() < checkout.nextCheck) return false;
    const state = modal.value?.id === checkout.id ? modal.value : null;
    if (state && (state.refreshing || state.busy || state.order?.status !== 'PENDING_PAYMENT')) return false;
    checkout.remaining--;
    checkout.nextCheck = Date.now() + orderRefreshMs;
    if (state) {
      await refreshOrder(true, true);
    } else {
      const result = await fetchOrderStatus(checkout.id, true);
      if (result.ok && checkout.buyer === user.value?.userId) syncOrderRow(result.data);
    }
    return true;
  }

  function showOrders() {
    closeDialog();
    if (view.value === 'orders') loadPage();
    else window.location.hash = 'orders';
  }

  function checkoutCart() {
    return cart.checkout(() => readView() === 'cart');
  }

  async function readSession() {
    checkingSession.value = true;
    const result = await api('/api/auth/me');
    user.value = result.ok ? result.data : null;
    if (!result.ok && result.status !== 401) accountError.value = '暂时无法检查登录状态。';
    checkingSession.value = false;
  }

  function requireLogin(destination) {
    returnView = destination;
    closeDialog();
    if (readView() !== 'login') window.location.hash = 'login';
  }

  function sessionExpired() {
    openedCheckout = undefined;
    user.value = null;
    accountError.value = '登录已失效，请重新登录。';
    requireLogin(readView());
  }

  function updateProfile(profile) {
    if (profile?.userId !== user.value?.userId) return;
    clearCsrf();
    user.value = profile;
  }

  function passwordChanged() {
    clearCsrf();
    openedCheckout = undefined;
    user.value = null;
    pageResult.value = null;
    accountError.value = '';
    loginNotice.value = '密码已修改，请用新密码重新登录。';
    requireLogin('account-info');
  }

  async function authenticate(credentials, registering) {
    accountError.value = '';
    loginNotice.value = '';
    const path = registering ? '/api/auth/register' : '/api/auth/login';
    const result = await api(path, { method: 'POST', body: credentials });
    if (!result.ok) {
      const fallback = registering ? '暂时无法注册，请重试。' : '暂时无法登录，请重试。';
      accountError.value = result.data?.message || result.message || fallback;
      return;
    }
    clearCsrf();
    user.value = result.data;
    const destination = returnView || landingView();
    returnView = undefined;
    window.location.hash = destination;
  }

  async function signOut() {
    const result = await api('/api/auth/logout', { method: 'POST' });
    if (!result.ok && result.status !== 401) {
      accountError.value = result.data?.message || result.message || '退出失败，请重试。';
      return;
    }
    clearCsrf();
    user.value = null;
    openedCheckout = undefined;
    accountError.value = '';
    loginNotice.value = '';
    resumeProduct = null;
    pageResult.value = null;
    returnView = undefined;
    closeDialog();
    window.location.hash = 'login';
  }

  async function navigate() {
    const requested = readView();
    if (requested !== view.value && authViews.includes(view.value) && authViews.includes(requested)) {
      accountError.value = '';
    }
    view.value = requested;
    listVersion++;
    pageResult.value = null;
    closeDialog();
    // 根地址先恢复会话；刷新时已登录的用户可以直接回到对应角色的首页。
    if (requested === 'home' || authViews.includes(requested)) {
      await sessionReady;
      if (requested !== readView()) return;
      if (requested === 'home' || user.value) {
        window.location.replace('#' + (user.value ? landingView() : 'login'));
      }
      return;
    }
    if (accountViews.includes(requested) || adminViews.includes(requested) || requested === 'cart') {
      await sessionReady;
      if (requested !== readView()) return;
      if (!user.value) return requireLogin(requested);
    }
    if (listViews.includes(requested)) {
      void loadPage(pages[requested], true);
    }
    if (requested === 'cart') void cart.refresh();
    if (!user.value && !checkingSession.value) {
      returnView = undefined;
      resumeProduct = null;
    }
    if (requested === 'shop' && resumeProduct && user.value) {
      const { id, quantity } = resumeProduct;
      resumeProduct = null;
      void openProduct(id, quantity);
    }
    window.scrollTo(0, 0);
  }

  async function refreshVisibleOrders() {
    if (document.hidden || !user.value || refreshingOrders) return;
    refreshingOrders = true;
    try {
      const checked = await checkOpenedCheckout();
      if (!checked && needsOrderRefresh(modal.value?.order)) await refreshOrder(false, true);
      if (orderViews.includes(view.value) && pageData.value?.items.some(needsOrderRefresh)) {
        await loadPage(pages[view.value], false, true);
      }
    } finally {
      refreshingOrders = false;
    }
  }

  function resumeOrderRefresh() {
    if (document.hidden) return;
    if (openedCheckout && openedCheckout.remaining === 0) openedCheckout.remaining = 3;
    void refreshVisibleOrders();
  }

  onMounted(() => {
    window.addEventListener('hashchange', navigate);
    window.addEventListener('mall-session-expired', sessionExpired);
    window.addEventListener('focus', resumeOrderRefresh);
    document.addEventListener('visibilitychange', resumeOrderRefresh);
    sessionReady = readSession();
    orderRefreshTimer = setInterval(refreshVisibleOrders, orderRefreshMs);
    navigate();
  });
  onUnmounted(() => {
    window.removeEventListener('hashchange', navigate);
    window.removeEventListener('mall-session-expired', sessionExpired);
    window.removeEventListener('focus', resumeOrderRefresh);
    document.removeEventListener('visibilitychange', resumeOrderRefresh);
    clearInterval(orderRefreshTimer);
    listVersion++;
    closeDialog();
  });

  return {
    view, pageData, pageResult, isLastPage, modal, loadPage, openProduct, openOrder,
    keyword, category, filtered, setFilters,
    user, checkingSession, accountError, loginNotice, authenticate, signOut, updateProfile, passwordChanged,
    cart, checkoutCart, closeDialog, addToCart, startAlipayPayment, rememberCheckout, requestRefund, refreshOrder, showOrders
  };
}
