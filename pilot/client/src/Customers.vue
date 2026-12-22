<script setup lang="ts">
import {
  AsFilters,
  AsTable,
  AsTableRoot,
  createDefaultCellTypes,
} from '@atscript/vue-table'

// The table as it is used with a Node server; only the address is Java's.
const types = createDefaultCellTypes()
</script>

<template>
  <main class="h-screen p-$l flex flex-col gap-$m">
    <AsTableRoot v-slot="state" url="/api/customers" :types="types" :limit="25" class="flex-1 min-h-0 flex flex-col gap-$m">
      <AsFilters :filter-fields="['name', 'level', 'stays']" />
      <AsTable class="flex-1 min-h-0" sticky-header :column-menu="{ sort: true, filters: true, hide: true }" />
      <footer class="flex items-center gap-$m" data-testid="pager">
        <button type="button" :disabled="state.pagination.page === 1" @click="state.pagination = { ...state.pagination, page: state.pagination.page - 1 }">Previous</button>
        <span data-testid="total">{{ state.totalCount }}</span>
        <button type="button" @click="state.pagination = { ...state.pagination, page: state.pagination.page + 1 }">Next</button>
      </footer>
    </AsTableRoot>
  </main>
</template>
