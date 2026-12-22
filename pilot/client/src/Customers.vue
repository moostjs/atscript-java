<script setup lang="ts">
import { AsFilters, AsTable, AsTableRoot, createDefaultCellTypes } from '@atscript/vue-table'

import Pager from './Pager.vue'

// The table as it is used with a Node server: only the address is Java's.
const types = createDefaultCellTypes()
</script>

<template>
  <main class="h-screen p-$l flex flex-col gap-$m">
    <AsTableRoot url="/api/customers" :types="types" :limit="25">
      <AsFilters :filter-fields="['name', 'level', 'stays']" />
      <AsTable class="flex-1 min-h-0" sticky-header :column-menu="{ sort: true, filters: true, hide: true }" />
      <Pager />
    </AsTableRoot>
  </main>
</template>
