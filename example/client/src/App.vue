<script setup lang="ts">
import { AsPresetPicker, AsTable, AsTableRoot, createDefaultCellTypes } from '@atscript/vue-table'

const types = createDefaultCellTypes()
const preset = { url: '/api/presets', app: 'shop', tableKey: 'products' }
</script>

<template>
  <main class="h-screen p-$l flex flex-col gap-$m">
    <AsTableRoot url="/api/products" :types="types" :preset="preset">
      <AsPresetPicker />
      <AsTable
        class="flex-1 min-h-0"
        row-actions-column="last"
        :column-menu="{ sort: true, filters: true, hide: true }"
      />
    </AsTableRoot>
  </main>
</template>
