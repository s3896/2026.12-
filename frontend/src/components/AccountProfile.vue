<script setup>
import AccountSettings from './AccountSettings.vue';

defineProps({
  user: { type: Object, required: true },
  details: Boolean
});
const emit = defineEmits(['updated', 'password-changed']);
</script>

<template>
  <section class="page account-page">
    <div class="page-head">
      <h1 class="page-title">{{ details ? '个人信息' : '个人中心' }}</h1>
    </div>
    <template v-if="details">
      <dl class="profile-fields">
        <div><dt>用户名</dt><dd>{{ user.username }}</dd></div>
        <div><dt>用户 ID</dt><dd>{{ user.userId }}</dd></div>
        <div><dt>账号类型</dt><dd>{{ user.role === 'ADMIN' ? '管理员' : '买家' }}</dd></div>
      </dl>
      <AccountSettings :user="user" @updated="emit('updated', $event)" @password-changed="emit('password-changed')" />
    </template>
    <template v-else>
      <div class="profile-banner">
        <img v-if="user.avatarUrl" class="profile-avatar" :src="user.avatarUrl" alt="头像">
        <span v-else class="profile-avatar" aria-hidden="true">{{ Array.from(user.username)[0] }}</span>
        <div class="profile-name">
          <h2>{{ user.username }}</h2>
          <p>{{ user.role === 'ADMIN' ? '管理员账号' : '商城买家' }}</p>
        </div>
        <a class="profile-details-link" href="#account-info">查看个人信息 <span aria-hidden="true">→</span></a>
      </div>
      <div class="account-shortcuts">
        <a href="#orders">
          <svg class="icon" aria-hidden="true"><use href="#bag"/></svg>
          <span><strong>我的订单</strong><small>查看订单详情与付款状态</small></span>
          <span class="shortcut-arrow" aria-hidden="true">→</span>
        </a>
        <a href="#refunds">
          <svg class="icon" aria-hidden="true"><use href="#history"/></svg>
          <span><strong>退款记录</strong><small>查看审核进度与退款结果</small></span>
          <span class="shortcut-arrow" aria-hidden="true">→</span>
        </a>
      </div>
    </template>
  </section>
</template>
