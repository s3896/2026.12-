<script setup>
import { ref, watch } from 'vue';
import hero from '../assets/hero.jpg';
import ApiResult from './components/ApiResult.vue';
import ProductPhoto from './components/ProductPhoto.vue';
import { categories, useShop } from './useShop.js';

const {
  view, pageResult, pageData, isLastPage, modal, loadPage, openProduct, openOrder, closeDialog,
  submitOrder, startAlipayPayment, refreshOrder, showOrders, category, filtered, setFilters
} = useShop();
const searchText = ref('');
function resetFilters() {
  searchText.value = '';
  setFilters('', '全部');
}
const dialog = ref(null);
const paymentExpired = ref(false);
// 打开详情时计算一次，到达截止时间时更新按钮。离开弹窗会清除计时器。
watch(() => modal.value?.order?.expiresAt, (value, previous, onCleanup) => {
  const remaining = Date.parse(value) - Date.now();
  paymentExpired.value = remaining <= 0;
  if (remaining > 0) {
    const timer = setTimeout(() => { paymentExpired.value = true; }, remaining);
    onCleanup(() => clearTimeout(timer));
  }
}, { immediate: true });
const labels = {
  PENDING_STOCK: '待扣库存', PENDING_PAYMENT: '待支付', PAID: '已支付',
  PENDING_RELEASE: '待回补', CANCELLED: '交易已取消', REJECTED: '库存不足'
};
const statusClasses = { PAID: 'paid', REJECTED: 'rejected', CANCELLED: 'cancelled' };
const label = status => Object.hasOwn(labels, status) ? labels[status] : status;
const badgeClass = status => Object.hasOwn(statusClasses, status) ? statusClasses[status] : undefined;
const currency = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' });
const price = cents => currency.format(Number(cents) / 100);
const time = value => value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—';

function paymentQueryMessage(result) {
  if (!result.ok) {
    if (result.status === 429 || result.data?.code === 'PAYMENT_QUERY_LIMIT') return '查询较频繁，请稍等几秒再查。';
    if (result.data?.code === 'PAYMENT_NOT_STARTED' && paymentExpired.value) return '付款期限已过，订单等待超时处理。';
    if (result.data?.code === 'PAYMENT_NOT_STARTED') return '请先发起支付宝沙箱支付，完成付款后再查询。';
    if (result.data?.code === 'PAYMENT_CLOSED') return '这笔支付宝沙箱交易已关闭。';
    if (result.data?.code === 'PAYMENT_CONFLICT') return '支付记录需要核对，请展开接口详情查看请求 ID。';
    return '暂时无法确认支付结果，请稍后再查询。';
  }
  if (result.data.status === 'PAID') return '已确认支付成功。';
  if (result.data.status === 'PENDING_PAYMENT') return '支付宝暂未确认到账，完成付款后可再次查询。';
  return '当前订单状态为「' + label(result.data.status) + '」。';
}

watch(modal, state => {
  if (state && !dialog.value.open) dialog.value.showModal();
  if (!state && dialog.value.open) dialog.value.close();
  document.body.classList.toggle('has-dialog', Boolean(state));
}, { flush: 'post' });
</script>

<template>
  <header class="mast">
    <div class="container mast-inner">
      <a class="logo" href="#shop" aria-label="屿集，回到商品目录">
        <span class="logo-mark"><svg aria-hidden="true"><use href="#brand"/></svg></span><span>屿集</span>
      </a>
      <span class="identity">咖啡器具商店</span>
      <nav aria-label="主导航">
        <a href="#shop" data-nav="shop" :class="{ active: view === 'shop' }" :aria-current="view === 'shop' ? 'page' : undefined">商品目录</a>
        <a href="#orders" data-nav="orders" :class="{ active: view === 'orders' }" :aria-current="view === 'orders' ? 'page' : undefined">我的订单</a>
      </nav>
      <a class="guide-link" href="#guide" data-nav="guide" :class="{ active: view === 'guide' }" :aria-current="view === 'guide' ? 'page' : undefined">
        <svg class="icon" aria-hidden="true"><use href="#book"/></svg>实训手册
      </a>
    </div>
  </header>

  <main id="content" class="container">
    <template v-if="view === 'guide'">
      <section class="page">
        <h1 class="page-title">实训手册</h1>
        <article class="doc-panel">
          <p>用商品目录和我的订单发起真实请求。每次响应都可查看 HTTP 状态和原始响应体。</p>
          <div class="doc-links">
            <a href="/docs/项目架构与实施步骤.pdf">架构与实施步骤 PDF</a>
            <a href="/docs/接口文档.pdf">接口文档 PDF</a>
            <a href="/docs/openapi.yaml" download>下载 OpenAPI</a>
          </div>
        </article>
      </section>
    </template>
    <template v-else>
      <section v-if="view === 'shop'" class="hero">
        <img class="hero-art" :src="hero" alt="">
        <div class="hero-copy"><span class="kicker">屿集 · 咖啡器具商店</span><h1>器具选集</h1></div>
      </section>
      <section :class="view === 'shop' ? 'catalogue' : 'page'" :aria-label="view === 'shop' ? '商品列表' : undefined">
        <div v-if="view === 'orders'" class="page-head">
          <h1 class="page-title">我的订单</h1><p>买家 <code>demo-001</code></p>
        </div>
        <div v-if="view === 'shop'" class="catalog-controls">
          <form class="catalog-search" role="search" @submit.prevent="setFilters(searchText, category)">
            <input v-model="searchText" type="search" aria-label="搜索商品" placeholder="搜索商品名称，如手冲、咖啡杯">
            <button class="primary" type="submit">搜索</button>
          </form>
          <div class="tabs" role="group" aria-label="商品分类">
            <button v-for="group in categories" :key="group" type="button" class="chip"
              :class="{ selected: group === category }" :aria-pressed="group === category"
              @click="setFilters(searchText, group)">{{ group }}</button>
          </div>
        </div>
        <p v-if="!pageResult" role="status">正在查询…</p>
        <template v-else>
          <ApiResult v-if="view !== 'shop' || !pageResult.ok" :result="pageResult" />
          <template v-if="pageData">
            <div v-if="view === 'shop' && filtered" class="filter-summary">
              <span role="status">找到 {{ pageData.total }} 件商品</span>
              <button type="button" @click="resetFilters">清除筛选</button>
            </div>
            <p v-if="!pageData.items.length" class="empty">{{ view === 'shop' && filtered ? '没有找到符合条件的商品，试试其他关键词或分类。' : (view === 'shop' ? '这一页没有商品。' : '这一页没有订单。') }}</p>
            <div v-else-if="view === 'shop'" class="product-grid">
              <article v-for="product in pageData.items" :key="product.productId" class="product">
                <button class="product-picture" :aria-label="'查看' + product.name + '详情'" @click="openProduct(product.productId)">
                  <ProductPhoto :product-id="product.productId" />
                </button>
                <div class="card-body">
                  <p class="meta">可售 {{ product.availableStock }} 件</p>
                  <h3><button @click="openProduct(product.productId)">{{ product.name }}</button></h3>
                  <div class="card-end">
                    <span class="price">{{ price(product.priceCents) }}</span>
                    <button class="secondary product-detail-button" type="button"
                      :aria-label="'查看详情：' + product.name" @click="openProduct(product.productId)">查看详情</button>
                  </div>
                </div>
              </article>
            </div>
            <div v-else class="order-list">
              <button v-for="order in pageData.items" :key="order.orderId" class="order-row" @click="openOrder(order.orderId)">
                <ProductPhoto :product-id="order.productId" />
                <div>
                  <h3>{{ order.productName }} × {{ order.quantity }}</h3>
                  <p class="meta break">{{ order.orderId }} · {{ time(order.createdAt) }}</p>
                </div>
                <div class="row-right">
                  <span class="status" :class="badgeClass(order.status)">{{ label(order.status) }}</span>
                  <b>{{ price(order.amountCents) }}</b>
                </div>
              </button>
            </div>
            <div class="pagination">
              <span>第 {{ pageData.page }} 页 · 共 {{ pageData.total }} 条</span>
              <button class="secondary" :disabled="pageData.page <= 1" @click="loadPage(pageData.page - 1)">上一页</button>
              <button class="secondary" :disabled="isLastPage" @click="loadPage(pageData.page + 1)">下一页</button>
            </div>
          </template>
          <button class="secondary" @click="loadPage(undefined, true)">{{ pageData ? '刷新' : '重试' }}</button>
          <ApiResult v-if="view === 'shop' && pageResult.ok" class="catalog-response" :result="pageResult" />
        </template>
      </section>
    </template>
  </main>

  <footer>
    <div class="container foot"><span><strong>屿集</strong> · 咖啡器具商店</span><span>开发联调 · 数据由后端接口返回</span></div>
  </footer>

  <dialog id="detail" ref="dialog" aria-labelledby="dialog-title" @close="!dialog.open && closeDialog()" @click.self="closeDialog">
    <div v-if="modal" id="dialog-content">
      <div class="dialog-inner">
        <div class="dialog-head">
          <h2 v-if="modal.kind === 'product'" id="dialog-title">{{ modal.product?.name || '商品详情' }}</h2>
          <h2 v-else id="dialog-title">{{ modal.order ? modal.order.productName + ' × ' + modal.order.quantity : '订单详情' }}</h2>
          <button class="round" aria-label="关闭" @click="closeDialog">
            <svg class="icon" aria-hidden="true"><use href="#close"/></svg>
          </button>
        </div>
        <template v-if="modal.kind === 'product'">
          <div v-if="modal.product" class="detail-prod">
            <ProductPhoto :product-id="modal.product.productId" />
            <div><strong>{{ price(modal.product.priceCents) }}</strong><p>可售 {{ modal.product.availableStock }} 件</p></div>
          </div>
          <p v-if="!modal.detail" role="status">正在查询…</p>
          <ApiResult v-else :result="modal.detail" />
          <template v-if="modal.product">
            <form v-if="modal.product.availableStock > 0" id="buy-form" @submit.prevent="submitOrder">
              <div class="qty-wrap">
                <label for="quantity">购买数量</label>
                <input id="quantity" v-model.number="modal.quantity" type="number" inputmode="numeric"
                  min="1" max="2147483647" :disabled="modal.busy" required>
              </div>
              <div class="summary">
                <span>预计金额</span><strong id="sum">{{ Number.isInteger(modal.quantity) && modal.quantity >= 1 && modal.quantity <= 2147483647 ? price(modal.product.priceCents * modal.quantity) : '—' }}</strong>
              </div>
              <div class="actions"><button class="primary" type="submit" :disabled="modal.busy">提交订单</button></div>
            </form>
            <p v-else>当前无可售库存。</p>
          </template>
          <div id="action-result">
            <p v-if="modal.busy" role="status">订单请求已发出，等待响应…</p>
            <ApiResult v-else-if="modal.action" :result="modal.action" />
          </div>
        </template>
        <template v-else>
          <template v-if="modal.order">
            <span class="status" :class="badgeClass(modal.order.status)">{{ label(modal.order.status) }}</span>
            <dl class="fields">
              <dt>订单编号</dt><dd>{{ modal.order.orderId }}</dd>
              <dt>订单金额</dt><dd>{{ price(modal.order.amountCents) }}</dd>
              <dt>创建时间</dt><dd>{{ time(modal.order.createdAt) }}</dd>
              <dt>支付截止</dt><dd>{{ time(modal.order.expiresAt) }}</dd>
              <dt>取消原因</dt><dd>{{ modal.order.cancelReason === 'PAYMENT_TIMEOUT' ? '超时未付款' : modal.order.cancelReason || '—' }}</dd>
            </dl>
          </template>
          <p v-if="modal.refreshing === 'payment'" class="note" role="status">正在向支付宝查询支付结果…</p>
          <template v-else-if="modal.result?.paymentQuery">
            <p class="note" :role="modal.result.ok ? 'status' : 'alert'">{{ paymentQueryMessage(modal.result) }}</p>
            <ApiResult :result="modal.result" collapsible />
          </template>
          <ApiResult v-else-if="modal.result" :key="modal.result.method + modal.result.path" :result="modal.result" />
          <p v-else role="status">正在查询…</p>
          <template v-if="modal.order">
            <p v-if="modal.paymentUrl && !paymentExpired && !modal.result?.paymentQuery && modal.refreshing !== 'payment'" class="note">
              在新标签页完成沙箱付款后，回到这里查询结果。
            </p>
            <div class="actions">
              <template v-if="modal.order.status === 'PENDING_PAYMENT'">
                <span v-if="paymentExpired" class="note">付款已截止，等待核对订单。</span>
                <a v-else-if="modal.paymentUrl" class="primary" :href="modal.paymentUrl" target="_blank"
                  rel="noopener noreferrer">打开沙箱收银台</a>
                <button v-else class="primary" type="button" :disabled="modal.busy || modal.refreshing" @click="startAlipayPayment">
                  {{ modal.busy ? '正在创建支付…' : '支付宝沙箱支付' }}
                </button>
                <button class="secondary" type="button" :disabled="modal.busy || modal.refreshing" @click="refreshOrder(true)">
                  查询支付结果
                </button>
              </template>
              <button class="secondary" :disabled="modal.busy || modal.refreshing" @click="refreshOrder()">刷新订单</button>
              <button class="secondary" @click="showOrders">查看我的订单</button>
            </div>
          </template>
        </template>
      </div>
    </div>
  </dialog>
</template>
