<script setup>
defineProps({ view: { type: String, required: true } });

const links = [
  { section: '个人中心', text: '账户概览', view: 'account' },
  { section: '订单中心', text: '我的订单', view: 'orders' },
  { section: '售后服务', text: '退款记录', view: 'refunds' },
  { section: '账户管理', text: '个人信息', view: 'account-info' },
  { section: '项目资料', text: '实训手册', view: 'guide' }
];
</script>

<template>
  <nav class="account-sidebar" aria-label="个人中心导航">
    <div v-for="link in links" :key="link.view" class="account-nav-group">
      <p>{{ link.section }}</p>
      <a :href="'#' + link.view" :aria-current="view === link.view ? 'page' : undefined">{{ link.text }}</a>
    </div>
  </nav>
</template>
