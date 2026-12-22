<script setup lang="ts">
import { useTableSearch } from '@atscript/vue-table'

const { searchTerm, onSearchInput } = useTableSearch()
</script>

<template>
  <input type="search" aria-label="Search" placeholder="Name, city or number" :value="searchTerm" @input="onSearchInput" />
</template>
