<script setup>
import { ref } from 'vue';
import bundledImage from '../../assets/hero.jpg';
import { imageOrigin } from '../media.js';

const attempts = ref(0);
</script>

<template>
  <img v-if="attempts < 2" :src="attempts === 0 ? imageOrigin + '/storefront/hero.jpg' : bundledImage"
    alt="" @error="attempts++">
</template>
