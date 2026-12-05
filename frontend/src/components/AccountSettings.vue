<script setup>
import { reactive, ref, watch } from 'vue';
import { api } from '../api.js';

const props = defineProps({ user: { type: Object, required: true } });
const emit = defineEmits(['updated', 'password-changed']);
const username = ref(props.user.username);
const namePassword = ref('');
const currentPassword = ref('');
const newPassword = ref('');
const confirmation = ref('');
const fileInput = ref(null);
const pending = ref('');
const notices = reactive({});

watch(() => props.user.username, value => { username.value = value; });

async function save(section, body, success) {
  if (pending.value) return;
  pending.value = section;
  notices[section] = null;
  try {
    const result = await api('/api/auth/' + section, { method: 'POST', body });
    if (result.ok) {
      if (section === 'password') emit('password-changed');
      else emit('updated', result.data);
      notices[section] = { ok: true, text: success };
    } else {
      notices[section] = { ok: false, text: result.status === 413 ? '头像最多 2 MB。'
        : result.data?.message || result.message || '暂时无法保存，请重试。' };
    }
  } finally {
    pending.value = '';
  }
}

async function changeUsername() {
  await save('username', { username: username.value.trim(), currentPassword: namePassword.value }, '用户名已更新。');
  namePassword.value = '';
}

async function changePassword() {
  if (Array.from(newPassword.value).length < 8 || new TextEncoder().encode(newPassword.value).length > 72) {
    notices.password = { ok: false, text: '新密码至少 8 个字符，且不能超过 72 个 UTF-8 字节。' };
    return;
  }
  if (newPassword.value !== confirmation.value) {
    notices.password = { ok: false, text: '两次输入的新密码不一致。' };
    return;
  }
  await save('password', { currentPassword: currentPassword.value, newPassword: newPassword.value });
  currentPassword.value = '';
  newPassword.value = '';
  confirmation.value = '';
}

async function uploadAvatar(event) {
  const input = event.currentTarget;
  const file = input.files?.[0];
  // 清空选择，上传失败时可以重新选择同一张图片。
  input.value = '';
  if (!file || pending.value) return;
  if (file.size > 2 * 1024 * 1024) {
    notices.avatar = { ok: false, text: '头像最多 2 MB。' };
    return;
  }
  const body = new FormData();
  body.append('file', file);
  await save('avatar', body, '头像已更新。');
}
</script>

<template>
  <div class="profile-settings">
    <form class="profile-editor" @submit.prevent="changeUsername">
      <h2>修改用户名</h2>
      <label class="account-field">新用户名
        <input v-model="username" name="username" autocomplete="username" autocapitalize="none" maxlength="8" required>
      </label>
      <p class="meta">1–8 位，可用字母、数字、下划线和连字符。</p>
      <label class="account-field">当前密码
        <input v-model="namePassword" name="current-password" type="password" autocomplete="current-password" maxlength="72" required>
      </label>
      <p v-if="notices.username" :class="notices.username.ok ? 'note' : 'form-message'"
        :role="notices.username.ok ? 'status' : 'alert'">{{ notices.username.text }}</p>
      <button type="submit" class="primary" :disabled="!!pending || username.trim() === user.username">
        {{ pending === 'username' ? '正在保存…' : '保存用户名' }}
      </button>
    </form>

    <form class="profile-editor" @submit.prevent="changePassword">
      <h2>修改密码</h2>
      <label class="account-field">当前密码
        <input v-model="currentPassword" name="current-password" type="password" autocomplete="current-password" maxlength="72" required>
      </label>
      <label class="account-field">新密码
        <input v-model="newPassword" name="new-password" type="password" autocomplete="new-password" minlength="8" maxlength="72" required>
      </label>
      <p class="meta">至少 8 个字符，最多 72 个 UTF-8 字节。修改后需重新登录。</p>
      <label class="account-field">确认新密码
        <input v-model="confirmation" name="confirmation" type="password" autocomplete="new-password" minlength="8" maxlength="72" required>
      </label>
      <p v-if="notices.password && !notices.password.ok" class="form-message" role="alert">{{ notices.password.text }}</p>
      <button type="submit" class="primary" :disabled="!!pending">
        {{ pending === 'password' ? '正在保存…' : '保存新密码' }}
      </button>
    </form>

    <section class="profile-editor profile-editor-avatar" aria-labelledby="avatar-settings-title">
      <h2 id="avatar-settings-title">头像</h2>
      <div class="avatar-field">
        <img v-if="user.avatarUrl" class="profile-avatar" :src="user.avatarUrl" alt="当前头像">
        <span v-else class="profile-avatar" aria-hidden="true">{{ Array.from(user.username)[0] }}</span>
        <div v-if="user.avatarUploadEnabled" class="avatar-input">
          <input ref="fileInput" type="file" accept="image/jpeg,image/png" hidden @change="uploadAvatar">
          <button type="button" class="primary" :disabled="!!pending" aria-describedby="avatar-upload-hint"
            @click="fileInput?.click()">
            {{ pending === 'avatar' ? '正在上传…' : user.avatarUrl ? '更换头像' : '上传头像' }}
          </button>
          <p id="avatar-upload-hint" class="meta">JPG 或 PNG，大小不超过 2 MB，最长边不超过 2048 像素。</p>
        </div>
        <p v-else class="note">头像存储暂未配置。</p>
      </div>
      <p v-if="notices.avatar" :class="notices.avatar.ok ? 'note' : 'form-message'"
        :role="notices.avatar.ok ? 'status' : 'alert'">{{ notices.avatar.text }}</p>
    </section>
  </div>
</template>
