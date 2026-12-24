<script setup lang="ts">
import { createDefaultTypes } from '@atscript/vue-form'
import { AsWfForm } from '@atscript/vue-wf'
import { ref } from 'vue'

// The component as it is: it asks the Java server as it would ask the one of TypeScript.
const types = createDefaultTypes()
const step = ref<unknown>()
const answer = ref<unknown>()
</script>

<template>
  <main class="max-w-[620px] mx-auto p-$l flex flex-col gap-$m">
    <p v-if="step" data-testid="step">Step {{ step }} of 3</p>
    <AsWfForm
      path="/api/workflows"
      name="stays/new"
      token-transport="query"
      persist-token="session"
      :types="types"
      first-validation="on-submit"
      @form="(_def: unknown, context: any) => (step = context?.step)"
      @finished="(response: unknown) => (answer = response)"
    />
    <pre v-if="answer" data-testid="answer">{{ JSON.stringify(answer) }}</pre>
  </main>
</template>
