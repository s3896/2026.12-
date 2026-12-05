<script setup>
import { onMounted, ref } from 'vue';
import StorefrontImage from './StorefrontImage.vue';

const props = defineProps({ error: String, notice: String, signIn: { type: Function, required: true } });
const username = ref('');
const password = ref('');
const busy = ref(false);
const showPassword = ref(false);
const title = ref(null);

// 路由切换后把焦点交给标题，手机端不会立即弹出键盘。
onMounted(() => title.value?.focus({ preventScroll: true }));

async function submit() {
  if (busy.value) return;
  busy.value = true;
  try {
    await props.signIn({ username: username.value.trim(), password: password.value });
  } finally {
    password.value = '';
    showPassword.value = false;
    busy.value = false;
  }
}
</script>

<template>
  <section class="login-page" aria-labelledby="login-title">
    <StorefrontImage class="login-art" />
    <div class="login-panel">
      <h1 id="login-title" ref="title" class="page-title" tabindex="-1">登录商城</h1>
      <p class="login-intro">使用商城账号查看订单或进入订单管理。</p>
      <p v-if="notice" class="login-message" role="status">{{ notice }}</p>
      <form class="account-form" @submit.prevent="submit">
        <div class="account-field">
          <label for="login-username">用户名</label>
          <input id="login-username" v-model="username" name="username" autocomplete="username"
            autocapitalize="none" spellcheck="false" maxlength="64" required>
        </div>
        <div class="account-field">
          <label for="login-password">密码</label>
          <div class="password-control">
            <input id="login-password" v-model="password" name="password" :type="showPassword ? 'text' : 'password'"
              autocomplete="current-password" maxlength="72" required>
            <button type="button" aria-controls="login-password" @click="showPassword = !showPassword">
              {{ showPassword ? '隐藏密码' : '显示密码' }}
            </button>
          </div>
        </div>
        <p v-if="error" class="form-message" role="alert">{{ error }}</p>
        <button class="primary" :disabled="busy" type="submit">{{ busy ? '正在登录…' : '登录' }}</button>
      </form>
      <a class="browse-link" href="#shop">先浏览商品 <span aria-hidden="true">→</span></a>
    </div>
  </section>
</template>
