<script setup>
import kettle from '../../assets/kettle.jpg';
import dripper from '../../assets/dripper.jpg';
import mug from '../../assets/mug.jpg';
import grinder from '../../assets/grinder.jpg';

defineProps({ productId: String });
const photos = { 'SKU-1001': kettle, 'SKU-1002': dripper, 'SKU-1003': mug, 'SKU-1004': grinder };
</script>

<template>
  <img v-if="Object.hasOwn(photos, productId)" :src="photos[productId]" alt="">
  <span v-else class="photo-placeholder" aria-hidden="true">
    <svg class="icon"><use href="#bag"/></svg>
  </span>
</template>
