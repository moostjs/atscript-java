<script setup lang="ts">
import { AsFilters, AsPresetPicker, AsTable, AsTableActions, AsTableRoot, createDefaultCellTypes } from '@atscript/vue-table'

import Pager from './Pager.vue'
import Search from './Search.vue'

// The table as it is used with a Node server: only the address is Java's.
const types = createDefaultCellTypes()
const preset = { url: '/api/presets', app: 'pilot', tableKey: 'customers' }
</script>

<template>
  <main class="h-screen p-$l flex flex-col gap-$m">
    <AsTableRoot url="/api/customers" :types="types" :limit="25" :preset="preset">
      <AsPresetPicker />
      <Search />
      <AsFilters :filter-fields="['name', 'level', 'stays']" />
      <AsTableActions />
      <AsTable
        class="flex-1 min-h-0"
        sticky-header
        select="multi"
        row-actions-column="last"
        :column-menu="{ sort: true, filters: true, hide: true }"
      />
      <Pager />
    </AsTableRoot>
  </main>
</template>
