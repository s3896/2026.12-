<script setup>
import { computed, ref, watch } from 'vue';
import { imageOrigin } from '../media.js';
import kettle from '../../assets/kettle.jpg';
import dripper from '../../assets/dripper.jpg';
import mug from '../../assets/mug.jpg';
import grinder from '../../assets/grinder.jpg';
import scale from '../../assets/coffee-scale.jpg';
import carafe from '../../assets/coffee-carafe.jpg';

const props = defineProps({ productId: String, imageKey: String });
const photos = {
  'SKU-1001': kettle,
  'SKU-1002': dripper,
  'SKU-1003': mug,
  'SKU-1004': grinder,
  'SKU-1005': scale,
  'SKU-1006': carafe
};

const remote = computed(() => {
  const prefix = `products/${props.productId}/`;
  if (props.imageKey?.startsWith(prefix) && /^[0-9a-f-]{36}\.jpg$/.test(props.imageKey.slice(prefix.length))) {
    return `${imageOrigin}/${props.imageKey}`;
  }
  return Object.hasOwn(photos, props.productId) ? `${imageOrigin}/${prefix}cover.jpg` : '';
});
const attempts = ref(0);
watch(() => [props.productId, remote.value], () => { attempts.value = 0; });
// OSS 暂时不可用时使用本地初始封面，再失败才显示占位图。
const source = computed(() => attempts.value === 0 ? remote.value
  : attempts.value === 1 && Object.hasOwn(photos, props.productId) ? photos[props.productId] : '');
</script>

<template>
  <img v-if="source" :src="source" :class="{ 'product-photo-tall': productId === 'SKU-1004' }" alt="" @error="attempts++">
  <span v-else class="photo-placeholder" aria-hidden="true">
    <svg class="icon"><use href="#bag"/></svg>
  </span>
</template>
