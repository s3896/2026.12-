<script setup>
import { onMounted, onUnmounted, reactive, ref } from 'vue';
import ProductPhoto from './ProductPhoto.vue';
import { api, isPage, isProduct, validate } from '../api.js';

defineProps({ formatPrice: { type: Function, required: true } });
const size = 20;
const data = ref(null);
const search = ref('');
const keyword = ref('');
const busy = ref(false);
const editing = ref(null);
const creating = ref(false);
const emptyProduct = () => ({ name: '', price: '', stock: '0', description: '' });
const newProduct = reactive(emptyProduct());
const description = ref('');
const priceDraft = ref('');
const stockDraft = ref('');
const error = ref('');
const notice = ref('');
let offerBaseline;
let syncTimer;
let checkingSync = false;

const isAdminProduct = row => isProduct(row) && Number.isInteger(row.revision)
  && ['ON_SALE', 'OFF_SALE', 'DELETED'].includes(row.status);
const pathFor = product => '/api/admin/products/' + encodeURIComponent(product.productId);

async function fetchPage(page) {
  return validate(await api('/api/admin/products?' + new URLSearchParams({ page, size, keyword: keyword.value })),
    body => isPage(body) && body.items.every(isAdminProduct), '商品列表响应格式有误。');
}

async function load(page = 1) {
  const result = await fetchPage(page);
  if (result.ok) {
    if (!result.data.items.length && page > 1 && result.data.total > 0) {
      await load(Math.ceil(result.data.total / size));
      return;
    }
    data.value = result.data;
  } else {
    error.value = result.data?.message || result.message || '暂时无法加载商品。';
  }
}

async function browse(page) {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  editing.value = null;
  try {
    await load(page);
  } finally {
    busy.value = false;
  }
}

function setSearch() {
  keyword.value = search.value.trim();
  void browse(1);
}

function edit(product) {
  editing.value = editing.value === product.productId ? null : product.productId;
  description.value = product.description || '';
  resetOffer(product);
  error.value = '';
  notice.value = '';
}

function resetOffer(product) {
  const cents = String(product.priceCents).padStart(3, '0');
  priceDraft.value = cents.slice(0, -2) + '.' + cents.slice(-2);
  stockDraft.value = String(product.availableStock);
  offerBaseline = { priceCents: product.priceCents, availableStock: product.availableStock };
}

function readPrice(text) {
  if (!/^\d+(\.\d{1,2})?$/.test(text.trim())) return null;
  const [yuan, fraction = ''] = text.trim().split('.');
  const price = Number(yuan + fraction.padEnd(2, '0'));
  return Number.isSafeInteger(price) ? price : null;
}

function readStock(text) {
  if (!/^\d+$/.test(text.trim())) return null;
  const stock = Number(text);
  return Number.isInteger(stock) && stock <= 2147483647 ? stock : null;
}

function validOffer() {
  const price = readPrice(priceDraft.value);
  const stock = readStock(stockDraft.value);
  return price !== null && (price > 0 || price === offerBaseline.priceCents) && stock !== null
    && (price !== offerBaseline.priceCents || stock !== offerBaseline.availableStock);
}

async function createProduct(event) {
  if (busy.value) return;
  const priceCents = readPrice(newProduct.price);
  const availableStock = readStock(newProduct.stock);
  notice.value = '';
  if (priceCents === null || priceCents < 1 || availableStock === null) {
    error.value = '请输入至少 0.01 元的价格（最多两位小数）和非负整数库存。';
    return;
  }
  busy.value = true;
  error.value = '';
  try {
    const publish = event.submitter?.value === 'publish';
    const result = validate(await api('/api/admin/products', {
      method: 'POST',
      body: {
        name: newProduct.name.trim(),
        description: newProduct.description, priceCents, availableStock, publish
      }
    }), isAdminProduct, '新增商品响应格式有误，请刷新核对。');
    if (!result.ok) {
      error.value = result.data?.message || result.message || '暂时无法新增商品。';
      return;
    }
    creating.value = false;
    Object.assign(newProduct, emptyProduct());
    keyword.value = search.value = result.data.productId;
    await load(1);
    if (data.value?.items.some(item => item.productId === result.data.productId)) {
      editing.value = result.data.productId;
      description.value = result.data.description || '';
      resetOffer(result.data);
    }
    notice.value = publish ? '商品已新增并上架。' : '商品已新增，可以上传图片后上架。';
  } finally {
    busy.value = false;
  }
}

async function submit(product, suffix, body, message) {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const result = validate(await api(pathFor(product) + suffix, { method: 'POST', body }),
      isAdminProduct, '商品修改响应格式有误，请刷新核对。');
    if (!result.ok) {
      error.value = result.data?.message || result.message || '商品操作失败，请稍后重试。';
      if (result.status === 409) {
        editing.value = null;
        await load(data.value.page);
      }
      return;
    }
    notice.value = message;
    if (result.data.status === 'DELETED') {
      editing.value = null;
      await load(data.value.page);
    } else {
      data.value.items = data.value.items.map(row => row.productId === product.productId ? result.data : row);
    }
    return result.data;
  } finally {
    busy.value = false;
  }
}

function change(product, action, message) {
  void submit(product, '/changes', { revision: product.revision, action,
    ...(action === 'DESCRIPTION' ? { description: description.value } : {}) }, message);
}

async function saveOffer(product) {
  if (!validOffer()) return;
  const priceCents = readPrice(priceDraft.value);
  const availableStock = readStock(stockDraft.value);
  const update = { revision: product.revision, action: 'PRICE_STOCK' };
  if (priceCents !== offerBaseline.priceCents) update.priceCents = priceCents;
  if (availableStock !== offerBaseline.availableStock) {
    update.availableStock = availableStock;
    update.expectedStock = offerBaseline.availableStock;
  }
  const saved = await submit(product, '/changes', update, '价格和库存设置已保存。');
  if (saved) resetOffer(saved);
}

function remove(product) {
  if (window.confirm(`确认删除「${product.name}」？删除后商城和后台列表都将隐藏此商品，历史订单仍可查询。`)) {
    change(product, 'DELETE', '商品已删除。');
  }
}

function pickImage(productId) {
  document.getElementById('image-' + productId)?.click();
}

function upload(product, event) {
  const file = event.target.files[0];
  event.target.value = '';
  if (!file) return;
  if (file.size > 2 * 1024 * 1024) {
    error.value = '图片大小不能超过 2 MB。';
    notice.value = '';
    return;
  }
  const body = new FormData();
  body.append('revision', product.revision);
  body.append('file', file);
  void submit(product, '/image', body, '商品图片已替换。');
}

async function refreshCloudStatus() {
  const displayed = data.value;
  if (busy.value || checkingSync || !displayed?.items.some(row => row.cloudSyncStatus === 'PENDING')) return;
  checkingSync = true;
  try {
    const result = await fetchPage(displayed.page);
    if (!result.ok || busy.value || displayed !== data.value) return;
    const rows = new Map(result.data.items.map(row => [row.productId, row]));
    // 只刷新同一修订版的同步状态，保留正在编辑的价格和库存。
    for (const row of displayed.items) {
      const current = rows.get(row.productId);
      if (current?.revision === row.revision) row.cloudSyncStatus = current.cloudSyncStatus;
    }
  } finally {
    checkingSync = false;
  }
}

onMounted(() => {
  void browse(1);
  syncTimer = window.setInterval(refreshCloudStatus, 1000);
});
onUnmounted(() => window.clearInterval(syncTimer));
</script>

<template>
  <section class="page admin-products">
    <div class="page-head admin-product-heading">
      <h1 class="page-title">商品管理</h1>
      <button v-if="!creating" type="button" class="primary" :disabled="busy" @click="creating = true">新增商品</button>
    </div>
    <form v-if="creating" class="admin-product new-product" @submit.prevent="createProduct">
      <h2>新增商品</h2>
      <div class="new-product-fields">
        <div class="new-product-sku">
          <strong>商品编号（SKU）</strong>
          <span class="meta">保存后自动生成</span>
        </div>
        <label for="new-product-name">商品名称
          <input id="new-product-name" v-model="newProduct.name" maxlength="100" required :disabled="busy">
        </label>
        <label for="new-product-price">价格（元）
          <input id="new-product-price" v-model="newProduct.price" inputmode="decimal" maxlength="17" required :disabled="busy">
        </label>
        <label for="new-product-stock">可售库存
          <input id="new-product-stock" v-model="newProduct.stock" inputmode="numeric" maxlength="10" required :disabled="busy">
        </label>
      </div>
      <label for="new-product-description">商品描述
        <textarea id="new-product-description" v-model="newProduct.description" rows="3" maxlength="2000"
          aria-describedby="new-description-limit" :disabled="busy"></textarea>
        <small id="new-description-limit" class="meta">选填 · {{ newProduct.description.length }} / 2000</small>
      </label>
      <div class="admin-product-actions">
        <button type="submit" value="draft" class="secondary" :disabled="busy">保存为未上架</button>
        <button type="submit" value="publish" class="primary" :disabled="busy">新增并上架</button>
        <button type="button" class="secondary" :disabled="busy" @click="creating = false">取消</button>
      </div>
    </form>
    <form class="admin-product-search" role="search" @submit.prevent="setSearch">
      <input v-model="search" aria-label="按名称或 SKU 搜索" maxlength="128" placeholder="搜索名称或 SKU" :disabled="busy">
      <button type="submit" class="primary" :disabled="busy">搜索</button>
    </form>
    <p v-if="error" class="form-message" role="alert">{{ error }}</p>
    <p v-if="notice" class="note" role="status">{{ notice }}</p>
    <p v-if="busy" class="meta" role="status">正在处理…</p>
    <p v-else-if="data && !data.items.length" class="empty">没有符合条件的商品。</p>
    <div v-if="data?.items.length" class="admin-product-list">
      <article v-for="product in data.items" :key="product.productId" class="admin-product">
        <div class="admin-product-row">
          <div class="admin-product-image">
            <ProductPhoto :product-id="product.productId" :image-key="product.imageKey" />
          </div>
          <div class="admin-product-meta">
            <h2>{{ product.name }}</h2>
            <p class="meta">{{ product.productId }} · 可售 {{ product.availableStock }} 件</p>
            <strong>{{ formatPrice(product.priceCents) }}</strong>
            <small v-if="product.cloudSyncStatus === 'PENDING'" class="meta">等待同步到 OSS</small>
            <small v-else-if="product.cloudSyncStatus === 'SYNCED'" class="cloud-synced">已同步到 OSS</small>
          </div>
          <span class="status" :class="product.status === 'ON_SALE' ? 'paid' : 'cancelled'">
            {{ product.status === 'ON_SALE' ? '已上架' : '已下架' }}
          </span>
          <div class="admin-product-actions">
            <button type="button" class="secondary" :disabled="busy" :aria-expanded="editing === product.productId"
              @click="edit(product)">{{ editing === product.productId ? '收起编辑' : '编辑商品' }}</button>
            <button v-if="product.status === 'ON_SALE'" type="button" class="secondary" :disabled="busy"
              @click="change(product, 'OFF_SALE', '商品已下架。')">下架</button>
            <button v-else type="button" class="primary" :disabled="busy"
              @click="change(product, 'ON_SALE', '商品已上架。')">上架</button>
            <button type="button" class="danger" :disabled="busy" @click="remove(product)">删除</button>
          </div>
        </div>
        <div v-if="editing === product.productId" class="admin-product-editor">
          <form @submit.prevent="saveOffer(product)">
            <label :for="'price-' + product.productId">价格（元）</label>
            <input :id="'price-' + product.productId" v-model="priceDraft" inputmode="decimal" maxlength="17" required :disabled="busy">
            <label :for="'stock-' + product.productId">可售库存</label>
            <input :id="'stock-' + product.productId" v-model="stockDraft" inputmode="numeric" maxlength="10" required :disabled="busy">
            <button type="submit" class="primary" :disabled="busy || !validOffer()">保存价格和库存</button>
          </form>
          <form @submit.prevent="change(product, 'DESCRIPTION', '商品描述已保存。')">
            <label :for="'description-' + product.productId">商品描述</label>
            <textarea :id="'description-' + product.productId" v-model="description" rows="4" maxlength="2000"
              aria-describedby="description-limit" :disabled="busy" placeholder="填写规格、材质或使用说明"></textarea>
            <small id="description-limit" class="meta">{{ description.length }} / 2000</small>
            <button type="submit" class="primary" :disabled="busy || description.trim() === (product.description || '')">
              保存描述
            </button>
          </form>
          <div class="admin-product-image-editor">
            <p><strong>商品图片</strong></p>
            <p class="meta">JPG 或 PNG，不超过 2 MB，最长边 2048 像素。</p>
            <input :id="'image-' + product.productId" type="file" accept="image/jpeg,image/png" hidden
              :disabled="busy" @change="upload(product, $event)">
            <button type="button" class="primary" :disabled="busy" @click="pickImage(product.productId)">替换图片</button>
          </div>
        </div>
      </article>
    </div>
    <div v-if="data && data.total > size" class="admin-product-actions">
      <button type="button" class="secondary" :disabled="busy || data.page === 1" @click="browse(data.page - 1)">上一页</button>
      <span>第 {{ data.page }} 页 · 共 {{ data.total }} 件商品</span>
      <button type="button" class="secondary" :disabled="busy || data.page * size >= Math.min(data.total, 10000)"
        @click="browse(data.page + 1)">下一页</button>
    </div>
  </section>
</template>

<style scoped>
.admin-products { display: grid; gap: 14px; }
.admin-product-heading { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; }
.admin-product-search, .admin-product-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.admin-products input:not([type=file]), .admin-products textarea {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: .65rem .8rem;
  background: #fff;
  color: inherit;
  font: inherit;
}
.admin-product-search input { width: min(320px, 100%); min-width: 0; }
.new-product { display: grid; gap: .9rem; }
.new-product-fields { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: .75rem; }
.new-product label { display: grid; gap: .25rem; font-weight: 700; }
.new-product-sku { display: grid; gap: .25rem; align-content: start; }
.new-product-sku .meta { padding: .65rem 0; }
.new-product label .meta { font-weight: 400; }
.new-product h2 { font-size: 1.1rem; }
.new-product input, .new-product textarea, .admin-product-editor input:not([type=file]) { width: 100%; }
.cloud-synced { color: #315d40; }
.admin-product-list { display: grid; gap: 10px; }
.admin-product { border: 1px solid var(--line); border-radius: 12px; background: #fff; padding: 15px; }
.admin-product-row { display: grid; grid-template-columns: 76px minmax(0, 1fr) auto auto; align-items: center; gap: 14px; }
.admin-product-image { width: 76px; aspect-ratio: 1; display: grid; place-items: center; overflow: hidden; border-radius: 8px; }
.admin-product-image :deep(img), .admin-product-image :deep(.photo-placeholder) { width: 100%; height: 100%; object-fit: cover; }
.admin-product-meta { display: grid; gap: .2rem; }
.admin-product-meta h2 { font-size: 1.05rem; line-height: 1.4; }
.admin-product-actions .danger { background: #f8eae6; color: #85382e; border-radius: 8px; padding: .65rem .8rem; }
.admin-product-editor {
  display: grid;
  grid-template-columns: minmax(145px, .8fr) minmax(0, 1.2fr) minmax(155px, .8fr);
  gap: 20px;
  border-top: 1px solid var(--line);
  margin-top: 14px;
  padding-top: 14px;
}
.admin-product-editor form, .admin-product-image-editor { display: grid; gap: .65rem; align-content: start; justify-items: start; }
.admin-product-editor label { font-weight: 700; }
.admin-products textarea { width: 100%; resize: vertical; }
.admin-products textarea:focus-visible { outline: 1px solid var(--focus); outline-offset: -1px; }
@media (max-width: 720px) {
  .admin-product-row { grid-template-columns: 56px minmax(0, 1fr) auto; }
  .admin-product-image { width: 56px; }
  .admin-product-row .admin-product-actions { grid-column: 1 / -1; }
  .admin-product-editor { grid-template-columns: 1fr; }
  .new-product-fields { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
