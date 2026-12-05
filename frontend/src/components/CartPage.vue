<script setup>
import { computed } from 'vue';
import ProductPhoto from './ProductPhoto.vue';

const props = defineProps({
  cart: { type: Object, required: true },
  formatPrice: { type: Function, required: true }
});
const emit = defineEmits(['checkout']);
const { items, selected, total, error, busy, pending, setQuantity, select, selectAll, remove } = props.cart;
const selectable = computed(() => items.value.filter(row => row.quantity <= row.availableStock));
const allSelected = computed(() => selectable.value.length > 0 && selected.value.length === selectable.value.length);
const locked = computed(() => busy.value || Boolean(pending.value));
</script>

<template>
  <section class="page cart-page">
    <div class="page-head">
      <h1 class="page-title">购物车</h1>
    </div>
    <div v-if="!items.length && !pending" class="empty">
      <svg class="icon" aria-hidden="true"><use href="#cart"/></svg>
      <h2>购物车是空的</h2>
      <p><a class="primary" href="#shop">浏览商品</a></p>
      <a class="browse-link" href="#orders">查看我的订单</a>
    </div>
    <template v-else>
      <p v-if="error" class="form-message" role="alert">{{ error }}</p>
      <p v-if="pending && !busy" class="note">上次结算结果暂未确认，请重试同一笔结算。</p>
      <div class="cart-table">
        <div class="cart-columns">
          <label>
            <input type="checkbox" :disabled="locked || !selectable.length" :checked="allSelected"
              :indeterminate="!allSelected && selected.length > 0" @change="selectAll($event.target.checked)">全选
          </label>
          <span>商品</span><span>单价</span><span>数量</span><span>小计</span><span>操作</span>
        </div>
        <div v-for="row in items" :key="row.productId" class="cart-row">
          <input type="checkbox" :aria-label="'选择' + row.name" :checked="row.selected && row.quantity <= row.availableStock"
            :disabled="locked || row.quantity > row.availableStock" @change="select(row.productId, $event.target.checked)">
          <div class="cart-item">
            <ProductPhoto :product-id="row.productId" :image-key="row.imageKey" />
            <div>
              <strong>{{ row.name }}</strong>
              <small v-if="row.quantity > row.availableStock" class="cart-stock-warning">
                {{ row.unavailable ? '商品已下架或删除' : row.availableStock ? '仅剩 ' + row.availableStock + ' 件，请减少数量' : '暂无库存' }}
              </small>
              <small v-else class="meta">可售 {{ row.availableStock }} 件</small>
            </div>
          </div>
          <div class="cart-unit"><span class="cart-mobile-label">单价 </span>{{ formatPrice(row.priceCents) }}</div>
          <div class="cart-quantity">
            <button type="button" :aria-label="'减少' + row.name + '数量'" :disabled="locked || row.quantity <= 1"
              @click="setQuantity(row.productId, row.quantity - 1)">−</button>
            <span>{{ row.quantity }}</span>
            <button type="button" :aria-label="'增加' + row.name + '数量'" :disabled="locked || row.quantity >= row.availableStock"
              @click="setQuantity(row.productId, row.quantity + 1)">+</button>
          </div>
          <strong class="cart-subtotal">{{ formatPrice(row.priceCents * row.quantity) }}</strong>
          <button type="button" :aria-label="'移除' + row.name" class="cart-remove" :disabled="locked"
            @click="remove(row.productId)">移除</button>
        </div>
      </div>
      <div class="cart-bar">
        <a href="#shop">继续购物</a>
        <div class="cart-bar-total">
          <p>{{ pending ? '本次结算 ' + pending.items.length : '已选 ' + selected.length }} 种商品</p>
          <p>合计 <strong>{{ formatPrice(total) }}</strong></p>
        </div>
        <button v-if="pending" type="button" class="primary" :disabled="busy" @click="emit('checkout')">
          {{ busy ? '正在结算…' : '重试本次结算' }}
        </button>
        <button v-else type="button" class="primary" :disabled="busy || !selected.length" @click="emit('checkout')">
          {{ selected.length > 1 ? '合并结算' : '去结算' }}
        </button>
      </div>
    </template>
  </section>
</template>
