<script setup>
import { computed, ref, watch } from 'vue';
import ApiResult from './components/ApiResult.vue';
import ProductPhoto from './components/ProductPhoto.vue';
import StorefrontImage from './components/StorefrontImage.vue';
import LoginPage from './components/LoginPage.vue';
import AdminOrders from './components/AdminOrders.vue';
import AdminProducts from './components/AdminProducts.vue';
import AccountNav from './components/AccountNav.vue';
import AccountProfile from './components/AccountProfile.vue';
import CartPage from './components/CartPage.vue';
import { accountViews, authViews, categories, useShop } from './useShop.js';

const {
  view, pageResult, pageData, isLastPage, modal, loadPage, openProduct, openOrder, closeDialog,
  cart, checkoutCart, addToCart, startAlipayPayment, rememberCheckout, requestRefund, refreshOrder, showOrders, category, filtered, setFilters,
  user, checkingSession, accountError, loginNotice, authenticate, signOut, updateProfile, passwordChanged
} = useShop();
const cartCount = cart.count;
const accountSection = computed(() => accountViews.includes(view.value));
const authSection = computed(() => authViews.includes(view.value));
const listName = computed(() => view.value === 'shop' ? '商品' : view.value === 'refunds' ? '退款记录' : '订单');
const emptyTitle = computed(() => {
  if (view.value === 'shop') return '暂无匹配商品';
  if (pageData.value?.total) return '这一页没有' + listName.value;
  return view.value === 'refunds' ? '暂无退款记录' : '还没有订单';
});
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
  REFUND_PENDING: '退款待审核', REFUND_REJECTED: '退款申请已被驳回',
  REFUNDING: '退款处理中', REFUND_RELEASE: '已退款，库存回补中',
  REFUND_REVIEW: '退款待人工核对', REFUNDED: '已退款',
  PENDING_RELEASE: '待回补', CANCELLED: '交易已取消', REJECTED: '库存不足'
};
const statusClasses = { PAID: 'paid', REJECTED: 'rejected', CANCELLED: 'cancelled', REFUNDED: 'refunded', REFUND_REJECTED: 'rejected' };
const label = status => Object.hasOwn(labels, status) ? labels[status] : status;
const badgeClass = status => Object.hasOwn(statusClasses, status) ? statusClasses[status] : undefined;
const currency = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' });
const price = cents => currency.format(Number(cents) / 100);
const time = value => value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—';
const failureMessage = (result, fallback) => result.message || result.data?.message || fallback;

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
        <a href="#cart" data-nav="cart" :class="{ active: view === 'cart' }" :aria-current="view === 'cart' ? 'page' : undefined"
          :aria-label="cartCount ? '购物车，' + cartCount + ' 种商品' : undefined">
          购物车 <span v-if="cartCount" class="cart-count" aria-hidden="true">{{ cartCount > 99 ? '99+' : cartCount }}</span>
        </a>
        <a v-if="user?.role === 'ADMIN'" href="#admin" :class="{ active: view === 'admin' }" :aria-current="view === 'admin' ? 'page' : undefined">管理订单</a>
        <a v-if="user?.role === 'ADMIN'" href="#admin-products" :class="{ active: view === 'admin-products' }"
          :aria-current="view === 'admin-products' ? 'page' : undefined">商品管理</a>
        <a v-if="!user && !checkingSession" href="#login" :class="{ active: authSection }">登录</a>
        <template v-if="user">
          <a class="account-name" href="#account" :class="{ active: accountSection }"
            :aria-label="user.username + '，个人中心'" :aria-current="view === 'account' ? 'page' : undefined">
            <span>{{ user.username }}</span>
          </a>
          <button class="account-logout" type="button" @click="signOut">退出登录</button>
        </template>
      </nav>
    </div>
  </header>

  <main id="content" class="container">
    <p v-if="accountError && !authSection" class="note" role="alert">{{ accountError }}</p>
    <p v-if="view === 'home' || (authSection && checkingSession)" class="page" role="status">正在检查登录状态…</p>
    <template v-else-if="authSection">
      <LoginPage v-if="!user" :key="view" :registering="view === 'register'"
        :error="accountError" :notice="loginNotice" :authenticate="authenticate" />
    </template>
    <template v-else-if="view === 'cart'">
      <p v-if="checkingSession" class="page" role="status">正在检查登录状态…</p>
      <CartPage v-else-if="user" :cart="cart" :format-price="price" @checkout="checkoutCart" />
    </template>
    <template v-else-if="view === 'admin' || view === 'admin-products'">
      <p v-if="checkingSession" class="page" role="status">正在检查登录状态…</p>
      <template v-else-if="user?.role === 'ADMIN'">
        <AdminProducts v-if="view === 'admin-products'" :format-price="price" />
        <AdminOrders v-else :format-status="label" :status-class="badgeClass" />
      </template>
      <div v-else-if="user" class="page">
        <div class="empty">
          <h1>{{ view === 'admin-products' ? '商品管理' : '管理订单' }}</h1>
          <p role="alert">当前账号没有访问此页面的权限。</p>
          <a class="primary" href="#orders">查看我的订单</a>
        </div>
      </div>
    </template>
    <div v-else :class="{ 'account-layout': accountSection && user }">
      <AccountNav v-if="accountSection && user" :view="view" />
      <div class="view-content">
        <p v-if="accountSection && checkingSession" class="page" role="status">正在检查登录状态…</p>
        <AccountProfile v-else-if="user && (view === 'account' || view === 'account-info')"
          :user="user" :details="view === 'account-info'" @updated="updateProfile" @password-changed="passwordChanged" />
        <section v-else-if="view === 'guide' && user" class="page account-page">
          <h1 class="page-title">实训手册</h1>
          <article class="doc-panel">
            <p>用商品目录和我的订单发起真实请求，在「查看接口详情」中查看 HTTP 状态和原始响应体。</p>
            <div class="doc-links">
              <a href="/docs/项目架构与实施步骤.pdf">架构与实施步骤 PDF</a>
              <a href="/docs/接口文档.pdf">接口文档 PDF</a>
              <a href="/docs/openapi.yaml" download>下载 OpenAPI</a>
            </div>
          </article>
        </section>
        <template v-else-if="!accountSection || user">
          <section v-if="view === 'shop'" class="hero">
            <StorefrontImage class="hero-art" />
            <div class="hero-copy"><h1>咖啡器具</h1></div>
          </section>
          <section :class="view === 'shop' ? 'catalogue' : 'page account-page'" :aria-label="view === 'shop' ? '商品列表' : undefined">
            <div v-if="view !== 'shop'" class="page-head">
              <h1 class="page-title">{{ view === 'refunds' ? '退款记录' : '我的订单' }}</h1>
              <p v-if="view === 'orders'">{{ user?.username }} <code>{{ user?.userId }}</code></p>
              <p v-else>查看退款申请的审核进度和处理结果。</p>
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
            <p v-if="!pageResult" class="empty" role="status">正在加载{{ listName }}…</p>
            <template v-else>
              <template v-if="pageData">
                <div v-if="!pageData.items.length" class="empty">
                  <h2>{{ emptyTitle }}</h2>
                  <template v-if="view === 'shop' && filtered">
                    <p>可以试试其他关键词或分类。</p>
                    <button class="secondary" type="button" @click="resetFilters">清除筛选</button>
                  </template>
                  <p v-else-if="view === 'orders' && pageData.total === 0"><a class="primary" href="#shop">去逛商品目录</a></p>
                  <p v-else-if="view === 'refunds' && pageData.total === 0"><a class="primary" href="#orders">查看我的订单</a></p>
                </div>
                <div v-else-if="view === 'shop'" class="product-grid">
                  <article v-for="product in pageData.items" :key="product.productId" class="product">
                    <button class="product-picture" :aria-label="'查看' + product.name + '详情'" @click="openProduct(product.productId)">
                      <ProductPhoto :product-id="product.productId" :image-key="product.imageKey" />
                    </button>
                    <div class="card-body">
                      <p class="meta">{{ product.availableStock > 0 ? '可售 ' + product.availableStock + ' 件' : '暂无库存' }}</p>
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
                      <p class="meta">下单于 {{ time(order.createdAt) }}</p>
                    </div>
                    <div class="row-right">
                      <span class="status" :class="badgeClass(order.status)">{{ label(order.status) }}</span>
                      <b>{{ price(order.amountCents) }}</b>
                    </div>
                  </button>
                </div>
                <div class="list-toolbar">
                  <span role="status">
                    <template v-if="pageData.page > 1 || !isLastPage">第 {{ pageData.page }} 页 · </template>
                    共 {{ pageData.total }} {{ view === 'shop' ? '件商品' : view === 'refunds' ? '条退款记录' : '笔订单' }}
                  </span>
                  <div class="list-actions">
                    <template v-if="pageData.page > 1 || !isLastPage">
                      <button class="secondary" :disabled="pageData.page <= 1" @click="loadPage(pageData.page - 1)">上一页</button>
                      <button class="secondary" :disabled="isLastPage" @click="loadPage(pageData.page + 1)">下一页</button>
                    </template>
                    <button v-if="view === 'shop' && filtered && pageData.items.length" class="secondary" @click="resetFilters">清除筛选</button>
                    <button class="secondary" @click="loadPage(undefined, true)">刷新</button>
                  </div>
                </div>
              </template>
              <div v-else class="empty">
                <p role="alert">{{ failureMessage(pageResult, '暂时无法加载列表，请重试。') }}</p>
                <button class="secondary" @click="loadPage(undefined, true)">重试</button>
              </div>
              <ApiResult class="list-diagnostics" :result="pageResult" />
            </template>
          </section>
        </template>
      </div>
    </div>
  </main>

  <footer>
    <div class="container foot"><span><strong>屿集</strong> · 咖啡器具商店</span><span>开发联调 · 数据由后端接口返回</span></div>
  </footer>

  <dialog id="detail" ref="dialog" aria-labelledby="dialog-title" @close="!dialog.open && closeDialog()" @click.self="closeDialog">
    <div v-if="modal" id="dialog-content">
      <div class="dialog-inner">
        <div class="dialog-head">
          <h2 v-if="modal.kind === 'product'" id="dialog-title">{{ modal.product?.name || '商品详情' }}</h2>
          <h2 v-else id="dialog-title">
            {{ !modal.order ? '订单详情' : modal.order.itemCount > 1 ? '合并订单' : modal.order.productName + ' × ' + modal.order.quantity }}
          </h2>
          <button class="round" aria-label="关闭" @click="closeDialog">
            <svg class="icon" aria-hidden="true"><use href="#close"/></svg>
          </button>
        </div>
        <template v-if="modal.kind === 'product'">
          <div v-if="modal.product" class="detail-prod">
            <ProductPhoto :product-id="modal.product.productId" :image-key="modal.product.imageKey" />
            <div><strong>{{ price(modal.product.priceCents) }}</strong><p>可售 {{ modal.product.availableStock }} 件</p></div>
          </div>
          <p v-if="modal.product?.description" class="product-description">{{ modal.product.description }}</p>
          <p v-if="!modal.detail" role="status">正在加载商品详情…</p>
          <p v-else-if="!modal.detail.ok" class="form-message" role="alert">{{ failureMessage(modal.detail, '暂时无法加载商品详情。') }}</p>
          <div v-if="modal.added" class="cart-added">
            <div role="status"><svg class="icon" aria-hidden="true"><use href="#check"/></svg>
              已加入购物车 · {{ modal.product.name }} × {{ modal.added }}
            </div>
            <div class="actions">
              <a class="primary" href="#cart">去购物车结算</a>
              <button type="button" class="secondary" @click="closeDialog">继续购物</button>
            </div>
          </div>
          <template v-else-if="modal.product">
            <form v-if="modal.product.availableStock > 0" id="buy-form" @submit.prevent="addToCart">
              <div class="qty-wrap">
                <label for="quantity">购买数量</label>
                <input id="quantity" v-model.number="modal.quantity" type="number" inputmode="numeric"
                  min="1" :max="modal.product.availableStock" required>
              </div>
              <div class="summary">
                <span>预计金额</span><strong id="sum">{{ Number.isInteger(modal.quantity) && modal.quantity >= 1 && modal.quantity <= modal.product.availableStock ? price(modal.product.priceCents * modal.quantity) : '—' }}</strong>
              </div>
              <div class="actions">
                <button class="primary" type="submit">加入购物车</button>
              </div>
            </form>
            <p v-else>当前无可售库存。</p>
          </template>
          <p v-if="modal.addError" class="form-message" role="alert">{{ modal.addError }}</p>
          <ApiResult v-if="modal.detail" class="dialog-diagnostics" :result="modal.detail" />
        </template>
        <template v-else>
          <template v-if="modal.order">
            <div class="order-summary">
              <span class="status" :class="badgeClass(modal.order.status)">{{ label(modal.order.status) }}</span>
              <div><span>订单金额</span><strong>{{ price(modal.order.amountCents) }}</strong></div>
            </div>
            <ul v-if="modal.order.items?.length" class="order-items" aria-label="商品明细">
              <li v-for="item in modal.order.items" :key="item.productId">
                <ProductPhoto :product-id="item.productId" />
                <div><strong>{{ item.productName }}</strong><small>{{ price(item.unitPriceCents) }} × {{ item.quantity }}</small></div>
                <b>{{ price(item.unitPriceCents * item.quantity) }}</b>
              </li>
            </ul>
            <dl class="fields">
              <dt>创建时间</dt><dd>{{ time(modal.order.createdAt) }}</dd>
              <template v-if="modal.order.status === 'PENDING_PAYMENT' && modal.order.expiresAt">
                <dt>支付截止</dt><dd>{{ time(modal.order.expiresAt) }}</dd>
              </template>
              <template v-if="modal.order.cancelReason">
                <dt>取消原因</dt><dd>{{ modal.order.cancelReason === 'PAYMENT_TIMEOUT' ? '超时未付款' : modal.order.cancelReason }}</dd>
              </template>
              <dt>订单编号</dt><dd>{{ modal.order.orderId }}</dd>
            </dl>
          </template>
          <p v-if="modal.refreshing === 'payment'" class="note" role="status">正在向支付宝查询支付结果…</p>
          <template v-else-if="modal.result?.paymentQuery">
            <p class="note" :role="modal.result.ok ? 'status' : 'alert'">{{ paymentQueryMessage(modal.result) }}</p>
          </template>
          <p v-else-if="modal.result?.refund && !modal.result.ok" class="form-message" role="alert">
            {{ failureMessage(modal.result, '退款申请结果暂未确认，请刷新订单。') }}
          </p>
          <p v-else-if="modal.result && !modal.result.ok" class="form-message" role="alert">
            {{ failureMessage(modal.result, '暂时无法获取订单信息，请重试。') }}
          </p>
          <p v-else-if="!modal.result" role="status">正在加载订单详情…</p>
          <template v-if="modal.order">
            <p v-if="modal.order.status === 'PENDING_STOCK'" class="note" role="status">正在核对库存，确认后即可付款。</p>
            <p v-if="modal.order.status === 'REFUND_PENDING'" class="note" role="status">已提交申请，等待管理员审核。</p>
            <p v-if="modal.order.status === 'REFUND_REJECTED'" class="note">原支付仍然有效。</p>
            <p v-if="modal.paymentUrl && !paymentExpired && !modal.result?.paymentQuery && modal.refreshing !== 'payment'" class="note">
              在新标签页完成沙箱付款后，回到这里会自动确认支付结果。
            </p>
            <div class="actions">
              <template v-if="modal.order.status === 'PENDING_PAYMENT'">
                <span v-if="paymentExpired" class="note">付款已截止，等待核对订单。</span>
                <a v-else-if="modal.paymentUrl" class="primary" :href="modal.paymentUrl" target="_blank"
                  rel="noopener noreferrer" @click="rememberCheckout" @auxclick.middle="rememberCheckout">打开沙箱收银台</a>
                <button v-else class="primary" type="button" :disabled="modal.busy || modal.refreshing" @click="startAlipayPayment">
                  {{ modal.busy ? '正在创建支付…' : '支付宝沙箱支付' }}
                </button>
                <button class="secondary" type="button" :disabled="modal.busy || modal.refreshing" @click="refreshOrder(true)">
                  查询支付结果
                </button>
              </template>
              <button v-if="modal.showRefund && modal.order.status === 'PAID'" class="danger" :disabled="modal.busy || modal.refreshing"
                @click="requestRefund">{{ modal.busy ? '正在提交…' : '申请全额退款' }}</button>
              <button class="secondary" :disabled="modal.busy || modal.refreshing" @click="refreshOrder()">刷新订单</button>
              <button v-if="view !== 'orders'" class="secondary" @click="showOrders">查看我的订单</button>
            </div>
          </template>
          <ApiResult v-if="modal.result" class="dialog-diagnostics" :key="modal.result.method + modal.result.path"
            :result="modal.result" />
        </template>
      </div>
    </div>
  </dialog>
</template>
