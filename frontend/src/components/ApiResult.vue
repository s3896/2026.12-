<script setup>
import { computed } from 'vue';

const props = defineProps({
  result: { type: Object, required: true },
  collapsible: Boolean
});
const status = computed(() => props.result.status ? 'HTTP ' + props.result.status : '网络错误');
const message = computed(() => {
  const { data, ok, message } = props.result;
  return [data?.code, message || (ok ? '' : data?.message)].filter(Boolean).join(' · ');
});
const requestId = computed(() => props.result.requestId || props.result.data?.requestId);
</script>

<template>
  <component :is="collapsible ? 'details' : 'section'" class="api-result"
    :class="{ 'api-error': !result.ok }" :role="collapsible ? undefined : 'status'">
    <summary v-if="collapsible">查看接口详情</summary>
    <div><code>{{ result.method }} {{ result.path }}</code> <strong>{{ status }}</strong></div>
    <p v-if="message">{{ message }}</p>
    <p v-if="requestId">请求 ID <code>{{ requestId }}</code></p>
    <pre v-if="collapsible && result.raw">{{ result.raw }}</pre>
    <details v-else-if="result.raw">
      <summary>查看原始响应体</summary>
      <pre>{{ result.raw }}</pre>
    </details>
  </component>
</template>
