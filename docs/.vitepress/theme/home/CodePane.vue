<script setup lang="ts">
/** An example under the name of its file. */
defineProps<{ file: string }>()
</script>

<template>
  <figure>
    <figcaption>{{ file }}</figcaption>
    <slot />
  </figure>
</template>

<style scoped>
figure {
  min-width: 0;
  margin: 0;
  border: 1px solid var(--vp-c-divider);
  border-radius: 10px;
  background: var(--vp-c-bg);
  overflow: hidden;
}
figcaption {
  height: 42px;
  padding: 0 16px;
  border-bottom: 1px solid var(--vp-c-divider);
  color: var(--vp-c-text-1);
  font-family: var(--vp-font-family-mono);
  font-size: 13px;
  line-height: 42px;
}
</style>
