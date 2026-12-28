<script setup lang="ts">
import {
  AsAnalyticalTable,
  AsChart,
  AsExportButton,
  AsFilters,
  AsKpis,
  AsPresetPicker,
  AsTableRoot,
  STANDARD_PRESET_ID,
  type KpiTile,
  type TableGroupingInput,
} from '@atscript/vue-table'

import Search from './Search.vue'

// Every number is asked of the server: tiles, charts and groups work with Java as with Node.
const tiles: KpiTile[] = [
  { total: 'spent', better: 'more' },
  { total: { fn: 'avg', field: 'stays' }, better: 'more' },
  { total: { fn: 'count', field: '*' }, label: 'Customers', better: 'more' },
]
const grouping: TableGroupingInput = {
  by: ['address.country', 'level', 'lastVisit'],
  totals: [{ fn: 'sum', field: 'spent' }, { fn: 'avg', field: 'stays' }],
}
// (where views are saved, the view "Standard" says how the page starts)
const systemPresets = [
  {
    id: STANDARD_PRESET_ID,
    label: 'Standard',
    content: {
      filters: ['lastVisit', 'level', 'address.country'],
      filterOps: { lastVisit: [{ type: 'bw', value: ['2025-01-01', '2025-06-30'] }] },
    },
  },
]
const preset = { url: '/api/presets', app: 'pilot', tableKey: 'customer-totals', systemPresets }
</script>

<template>
  <main class="p-$l flex flex-col gap-$m">
    <AsTableRoot
      url="/api/customers"
      :grouping="grouping"
      :query-rows="false"
      :preset="preset"
    >
      <div class="flex gap-$m">
        <AsPresetPicker />
        <Search />
        <AsExportButton format="xlsx" filename="customers" totals filters direct />
      </div>
      <AsFilters />
      <AsKpis compare="year" :tiles="tiles" />
      <div class="grid grid-cols-2 gap-$m">
        <AsChart by="lastVisit" total="spent" />
        <AsChart name="second" :by-choices="['level', 'address.country']" total="spent" />
      </div>
      <AsAnalyticalTable label="Customers by group" />
    </AsTableRoot>
  </main>
</template>
