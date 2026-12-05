<script setup>
import { onMounted, ref } from 'vue';
import StorefrontImage from './StorefrontImage.vue';

const props = defineProps({
  error: String, notice: String, registering: Boolean, authenticate: { type: Function, required: true }
});
const username = ref('');
const password = ref('');
const confirmation = ref('');
const formError = ref('');
const busy = ref(false);
const showPassword = ref(false);
const title = ref(null);

// 路由切换后把焦点交给标题，手机端不会立即弹出键盘。
onMounted(() => title.value?.focus({ preventScroll: true }));

async function submit() {
  if (busy.value) return;
  formError.value = '';
  if (props.registering && (
    [...password.value].length < 8 || new TextEncoder().encode(password.value).length > 72
  )) {
    formError.value = '密码至少 8 个字符，且不能超过 72 个 UTF-8 字节。';
    return;
  }
  if (props.registering && confirmation.value !== password.value) {
    formError.value = '两次输入的密码不一致。';
    return;
  }
  busy.value = true;
  try {
    await props.authenticate({ username: username.value.trim(), password: password.value }, props.registering);
  } finally {
    password.value = '';
    confirmation.value = '';
    showPassword.value = false;
    busy.value = false;
  }
}
</script>

<template>
  <section class="login-page" aria-labelledby="login-title">
    <StorefrontImage class="login-art" />
    <div class="login-panel">
      <h1 id="login-title" ref="title" class="page-title" tabindex="-1">{{ registering ? '注册买家账号' : '登录商城' }}</h1>
      <p v-if="!registering" class="login-intro">使用商城账号查看订单或进入订单管理。</p>
      <p v-if="!registering && notice" class="login-message" role="status">{{ notice }}</p>
      <form class="account-form" @submit.prevent="submit">
        <div class="account-field">
          <label for="login-username">用户名</label>
          <input id="login-username" v-model="username" name="username" autocomplete="username"
            autocapitalize="none" spellcheck="false" :maxlength="registering ? 8 : 64"
            :pattern="registering ? '[A-Za-z0-9_\\-]{1,8}' : undefined"
            :aria-describedby="registering ? 'registration-username-hint' : undefined" required>
          <small v-if="registering" id="registration-username-hint">最多 8 字符，可用字母、数字、下划线和连字符。</small>
        </div>
        <div class="account-field">
          <label for="login-password">密码</label>
          <div class="password-control">
            <input id="login-password" v-model="password" name="password" :type="showPassword ? 'text' : 'password'"
              :autocomplete="registering ? 'new-password' : 'current-password'" maxlength="72"
              :aria-describedby="registering ? 'registration-password-hint' : undefined" required>
            <button type="button" aria-controls="login-password" @click="showPassword = !showPassword">
              {{ showPassword ? '隐藏密码' : '显示密码' }}
            </button>
          </div>
          <small v-if="registering" id="registration-password-hint">至少 8 字符，最多 72 个 UTF-8 字节。</small>
        </div>
        <div v-if="registering" class="account-field">
          <label for="register-confirmation">确认密码</label>
          <input id="register-confirmation" v-model="confirmation" name="passwordConfirmation" type="password"
            autocomplete="new-password" maxlength="72" required>
        </div>
        <p v-if="formError || error" class="form-message" role="alert">{{ formError || error }}</p>
        <button class="primary" :disabled="busy" type="submit">
          {{ registering ? (busy ? '正在注册…' : '注册并登录') : (busy ? '正在登录…' : '登录') }}
        </button>
      </form>
      <nav class="auth-links" aria-label="账号入口">
        <a v-if="registering" class="browse-link" href="#login">已有账号，去登录</a>
        <a v-else class="browse-link" href="#register">注册账号</a>
        <a class="browse-link" href="#shop">先浏览商品 <span aria-hidden="true">→</span></a>
      </nav>
    </div>
  </section>
</template>
