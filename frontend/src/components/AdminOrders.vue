<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { api, isPage, validate } from '../api.js';

defineProps({
  formatStatus: { type: Function, required: true },
  statusClass: { type: Function, required: true }
});
const result = ref(null);
const busy = ref(true);
const currentPage = ref(1);
const onlyPending = ref(false);
const reviewing = ref(false);
const notice = ref(null);
const size = 20;
const activeRefunds = new Set(['REFUNDING', 'REFUND_RELEASE']);
let loadVersion = 0;
let refreshTimer;
let refreshing = false;
const lastPage = computed(() => currentPage.value * size >= Math.min(result.value?.data?.total ?? 0, 10000));
const hasReviewActions = computed(() => result.value?.data?.items.some(order => order.status === 'REFUND_PENDING'));
const currency = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' });

async function load(page, silent = false) {
  const version = ++loadVersion;
  if (!silent) {
    busy.value = true;
    currentPage.value = page;
  }
  const response = validate(await api('/api/admin/orders?' + new URLSearchParams({ page, size, refundPending: onlyPending.value })),
    isPage, '管理员订单分页响应有误。');
  // 迟到的轮询结果不能覆盖切页、筛选或审核后的新列表。
  if (version !== loadVersion) return;
  if (!silent || (response.ok && !reviewing.value)) result.value = response;
  if (!silent) busy.value = false;
}

async function refreshRefunds() {
  if (document.hidden || busy.value || reviewing.value || refreshing || onlyPending.value || !result.value?.ok
    || !result.value.data.items.some(order => activeRefunds.has(order.status))) return;
  refreshing = true;
  try {
    await load(currentPage.value, true);
  } finally {
    refreshing = false;
  }
}

function filter(pending) {
  onlyPending.value = pending;
  notice.value = null;
  void load(1);
}

async function review(order, decision) {
  if (reviewing.value || order.status !== 'REFUND_PENDING') return;
  const approved = decision === 'APPROVED';
  if (!window.confirm(approved
    ? '通过此申请？后台将向支付宝发起全额原路退款。'
    : '驳回此申请？原支付和库存记录会保留。')) return;
  reviewing.value = true;
  notice.value = null;
  try {
    const response = await api('/api/admin/orders/' + encodeURIComponent(order.orderId) + '/refund-review',
      { method: 'POST', body: { decision } });
    notice.value = response.ok
      ? { ok: true, text: approved ? '已通过退款审核，可在「全部订单」查看进度。' : '已驳回退款申请。' }
      : { ok: false, text: response.data?.message || response.message || '暂时无法提交审核结果，请刷新后重试。' };
    // 列表中的申请可能已经被其他管理员处理。重新加载以当前订单状态为准。
    if (response.ok || response.status === 409) {
      await load(currentPage.value);
      if (onlyPending.value && currentPage.value > 1 && result.value?.ok && !result.value.data.items.length) await load(1);
    }
  } finally {
    reviewing.value = false;
  }
}

onMounted(() => {
  void load(1);
  refreshTimer = window.setInterval(refreshRefunds, 3000);
  document.addEventListener('visibilitychange', refreshRefunds);
});
onUnmounted(() => {
  loadVersion++;
  window.clearInterval(refreshTimer);
  document.removeEventListener('visibilitychange', refreshRefunds);
});
</script>

<template>
  <section class="page">
    <div class="page-head"><h1 id="admin-title" class="page-title">管理订单</h1></div>
    <div class="tabs" role="group" aria-label="管理订单筛选">
      <button class="chip" :class="{ selected: !onlyPending }" :aria-pressed="!onlyPending"
        :disabled="busy || reviewing" @click="filter(false)">全部订单</button>
      <button class="chip" :class="{ selected: onlyPending }" :aria-pressed="onlyPending"
        :disabled="busy || reviewing" @click="filter(true)">待审核退款</button>
    </div>
    <p v-if="notice" :class="notice.ok ? 'note' : 'form-message'" :role="notice.ok ? 'status' : 'alert'">{{ notice.text }}</p>
    <p v-if="busy" class="empty" role="status">正在读取订单…</p>
    <div v-else-if="!result?.ok" class="empty">
      <p role="alert">{{ result?.message || result?.data?.message || '无法读取订单。' }}</p>
      <button class="secondary" @click="load(currentPage)">重试</button>
    </div>
    <template v-else>
      <div v-if="result.data.items.length" class="admin-orders-table">
        <!-- 窄屏用 CSS 把每行排成卡片，显式角色保留表格的辅助技术语义。 -->
        <table role="table" aria-labelledby="admin-title">
          <thead role="rowgroup"><tr role="row">
            <th scope="col" role="columnheader">订单号</th>
            <th scope="col" role="columnheader">买家</th>
            <th scope="col" role="columnheader">金额</th>
            <th scope="col" role="columnheader">状态</th>
            <th scope="col" role="columnheader">创建时间</th>
            <th v-if="hasReviewActions" scope="col" role="columnheader">退款审核</th>
          </tr></thead>
          <tbody role="rowgroup">
            <tr v-for="order in result.data.items" :key="order.orderId" role="row">
              <td class="admin-id" role="cell"><span class="admin-cell-label" aria-hidden="true">订单号</span><code>{{ order.orderId }}</code></td>
              <td class="admin-buyer" role="cell"><span class="admin-cell-label" aria-hidden="true">买家</span>{{ order.buyerId }}</td>
              <td class="admin-amount" role="cell"><span class="admin-cell-label" aria-hidden="true">金额</span><strong>{{ currency.format(order.amountCents / 100) }}</strong></td>
              <td class="admin-status" role="cell"><span class="status" :class="statusClass(order.status)">{{ formatStatus(order.status) }}</span></td>
              <td class="admin-time" role="cell"><span class="admin-cell-label" aria-hidden="true">创建时间</span>{{ new Date(order.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</td>
              <td v-if="hasReviewActions" class="admin-review" role="cell"><div v-if="order.status === 'REFUND_PENDING'">
                <button class="primary" :disabled="reviewing" @click="review(order, 'APPROVED')">通过退款</button>
                <button class="secondary" :disabled="reviewing" @click="review(order, 'REJECTED')">驳回</button>
              </div></td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else class="empty">{{ onlyPending ? '暂无待审核的退款申请。' : '暂无订单。' }}</p>
      <div class="list-toolbar">
        <span role="status">
          <template v-if="currentPage > 1 || !lastPage">第 {{ currentPage }} 页 · </template>
          共 {{ result.data.total }} 笔订单
        </span>
        <div class="list-actions">
          <template v-if="currentPage > 1 || !lastPage">
            <button class="secondary" :disabled="reviewing || currentPage <= 1" @click="load(currentPage - 1)">上一页</button>
            <button class="secondary" :disabled="reviewing || lastPage" @click="load(currentPage + 1)">下一页</button>
          </template>
          <button class="secondary" :disabled="reviewing" @click="load(currentPage)">刷新</button>
        </div>
      </div>
    </template>
  </section>
</template>
