<script setup lang="ts">
import { useTableContext } from '@atscript/vue-table'

const { state } = useTableContext()
const go = (by: number) => {
  const { page, itemsPerPage } = state.pagination.value
  state.pagination.value = { page: page + by, itemsPerPage }
}
</script>

<template>
  <footer class="flex items-center gap-$m">
    <button type="button" :disabled="state.pagination.value.page === 1" @click="go(-1)">Previous</button>
    <span data-testid="page">page {{ state.pagination.value.page }} of {{ state.totalCount.value }} rows</span>
    <button type="button" @click="go(1)">Next</button>
  </footer>
</template>
