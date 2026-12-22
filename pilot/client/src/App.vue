<script setup lang="ts">
import { deserializeServedType } from '@atscript/ui'
import { AsForm, createAsFormDef, createDefaultTypes } from '@atscript/vue-form'
import { ref } from 'vue'

// Nothing here knows the model: the form is built from the type the Java server sends.
const type = deserializeServedType(await (await fetch('/api/bookings/form')).json())
const { def, formData } = createAsFormDef(type)
const types = createDefaultTypes()
const errors = ref<Record<string, string>>({})
const saved = ref<unknown>()

async function send(data: unknown) {
  const response = await fetch('/api/bookings', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data),
  })
  const body = await response.json()
  errors.value = response.ok
    ? {}
    : Object.fromEntries(
        body.errors.map((e: { path: string; message: string }) => [e.path || '__form', e.message])
      )
  saved.value = response.ok ? body : undefined
}
</script>

<template>
  <main class="max-w-[620px] mx-auto p-$l flex flex-col gap-$m">
    <AsForm
      :def="def"
      :form-data="formData"
      :types="types"
      :errors="errors"
      first-validation="on-submit"
      data-testid="form"
      @submit="send"
    />
    <pre v-if="saved" data-testid="saved">{{ JSON.stringify(saved, null, 2) }}</pre>
  </main>
</template>
