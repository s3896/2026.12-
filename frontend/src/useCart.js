import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { api, isOrder, isProduct, validate } from './api.js';

const emptyCart = () => ({ items: [], pending: null });
const storageKey = buyer => 'yuji-cart:' + buyer;
const usable = row => row.availableStock >= row.quantity;

function readCart(buyer, fallback = emptyCart()) {
  try {
    const saved = JSON.parse(localStorage.getItem(storageKey(buyer)));
    if (Array.isArray(saved?.items)) return saved;
  } catch { /* 无法读取本机存储时仍可使用当前页面的购物车。 */ }
  return fallback;
}

export function useCart(user, openOrder) {
  const data = ref(emptyCart());
  const active = reactive(new Set());
  const error = ref('');
  const busy = computed(() => active.has(user.value?.userId));
  const pending = computed(() => data.value.pending);
  const items = computed(() => data.value.items);
  const count = computed(() => items.value.length);
  const selected = computed(() => items.value.filter(row => row.selected && usable(row)));
  const total = computed(() => {
    if (!pending.value) return selected.value.reduce((sum, row) => sum + row.priceCents * row.quantity, 0);
    const prices = new Map(items.value.map(row => [row.productId, row.priceCents]));
    return pending.value.items.reduce((sum, item) => sum + (prices.get(item.productId) || 0) * item.quantity, 0);
  });

  watch(() => user.value?.userId, buyer => {
    data.value = buyer ? readCart(buyer) : emptyCart();
    error.value = '';
  }, { flush: 'sync' });

  function syncTab(event) {
    const buyer = user.value?.userId;
    if (buyer && event.key === storageKey(buyer)) data.value = readCart(buyer);
  }

  onMounted(() => window.addEventListener('storage', syncTab));
  onUnmounted(() => window.removeEventListener('storage', syncTab));

  function save(buyer, snapshot) {
    try {
      localStorage.setItem(storageKey(buyer), JSON.stringify(snapshot));
    } catch { /* 当前页面仍保存这次购物车更新。 */ }
    if (user.value?.userId === buyer) data.value = snapshot;
  }

  function change(transform) {
    const buyer = user.value?.userId;
    if (!buyer || busy.value) return false;
    const current = readCart(buyer, data.value);
    if (current.pending) return false;
    save(buyer, { ...current, items: transform(current.items) });
    return true;
  }

  function add(product, quantity) {
    let problem = '';
    const changed = change(rows => {
      const existing = rows.find(row => row.productId === product.productId);
      const requested = quantity + (existing?.quantity || 0);
      if (requested > product.availableStock) {
        problem = '加入的数量超过当前可售库存，请调整数量。';
        return rows;
      }
      const item = { ...product, quantity: requested, selected: true };
      return existing ? rows.map(row => row === existing ? item : row) : [...rows, item];
    });
    return changed ? problem : '请先到购物车完成上一笔结算。';
  }

  function update(id, transform) {
    change(rows => rows.map(row => row.productId === id ? transform(row) : row));
  }

  function setQuantity(id, quantity) {
    if (!Number.isInteger(quantity)) return;
    update(id, row => ({ ...row, quantity: Math.min(Math.max(1, quantity), Math.max(1, row.availableStock)) }));
  }

  function select(id, checked) {
    update(id, row => ({ ...row, selected: checked && usable(row) }));
  }

  function selectAll(checked) {
    change(rows => rows.map(row => ({ ...row, selected: checked && usable(row) })));
  }

  function remove(id) {
    change(rows => rows.filter(row => row.productId !== id));
  }

  async function refresh() {
    const buyer = user.value?.userId;
    if (!buyer || pending.value || !items.value.length) return;
    const results = await Promise.all(items.value.map(async row => {
      const result = await api('/api/products/' + encodeURIComponent(row.productId));
      if (result.ok && isProduct(result.data)) return [row.productId, { ...result.data, unavailable: false }];
      return [row.productId, result.status === 404 ? { availableStock: 0, unavailable: true } : undefined];
    }));
    if (user.value?.userId !== buyer) return;
    const latest = new Map(results);
    change(rows => rows.map(row => ({ ...row, ...latest.get(row.productId) })));
  }

  async function checkout(canOpen) {
    const buyer = user.value?.userId;
    if (!buyer || busy.value) return;
    error.value = '';
    active.add(buyer);
    let refreshStock = false;

    const submit = async () => {
      if (user.value?.userId !== buyer) return;
      const saved = readCart(buyer, data.value);
      const chosen = saved.items.filter(row => row.selected && usable(row));
      if (!saved.pending && !chosen.length) return;
      if (!saved.pending && chosen.length > 10) {
        error.value = '一次最多结算 10 种商品，请减少勾选的商品。';
        return;
      }
      const attempt = saved.pending || {
        key: crypto.randomUUID(),
        items: chosen.map(({ productId, quantity }) => ({ productId, quantity }))
      };
      // 先保存订单幂等键。网络响应丢失或页面刷新时，重试沿用原商品和数量。
      save(buyer, { ...saved, pending: attempt });
      const result = validate(await api('/api/orders', {
        method: 'POST', headers: { 'Idempotency-Key': attempt.key }, body: { items: attempt.items }
      }), isOrder, '结算响应暂未确认，请重试同一笔结算。');
      const latest = readCart(buyer, { ...saved, pending: attempt });
      if (!result.ok) {
        if (result.status >= 400 && result.status < 500 && ![401, 408, 429].includes(result.status)) {
          save(buyer, { ...latest, pending: null });
        }
        if (user.value?.userId === buyer) error.value = result.message || result.data?.message || '暂时无法确认结算结果。';
        return;
      }
      const rejected = ['REJECTED', 'CANCELLED'].includes(result.data.status);
      const purchased = new Map(attempt.items.map(item => [item.productId, item.quantity]));
      const remaining = rejected ? latest.items : latest.items.map(row => ({
        ...row, quantity: row.quantity - (purchased.get(row.productId) || 0)
      })).filter(row => row.quantity > 0);
      save(buyer, { items: remaining, pending: null });
      if (user.value?.userId !== buyer) return;
      if (rejected) {
        error.value = '这笔订单无法结算，商品已保留在购物车。请检查库存后重试。';
        refreshStock = true;
      } else if (canOpen()) {
        void openOrder(result.data.orderId, result);
      }
    };

    try {
      // 同一浏览器打开多个标签页时，串行确认同一账号的结算操作。
      if (navigator.locks) await navigator.locks.request(storageKey(buyer), submit);
      else await submit();
    } finally {
      active.delete(buyer);
      if (refreshStock && user.value?.userId === buyer) void refresh();
    }
  }

  return { items, count, selected, total, error, busy, pending, add, setQuantity, select, selectAll, remove, refresh, checkout };
}
