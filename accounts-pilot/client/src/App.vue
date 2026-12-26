<script setup lang="ts">
import { AsConsentArray, AsCopy, AsPasskey, AsPasswordRules, AsQrCode, AsSsoProviders } from '@atscript/vue-aooth'
import { createDefaultTypes } from '@atscript/vue-form'
import { AsWfForm } from '@atscript/vue-wf'
import { ref } from 'vue'

// The components as they are: they ask the Java server as they would ask the one of TypeScript.
const types = createDefaultTypes()
const components = { AsConsentArray, AsCopy, AsPasskey, AsPasswordRules, AsQrCode, AsSsoProviders }
const PAGES: Record<string, [string, string]> = {
  '/login': ['trigger', 'auth/login/flow'],
  '/recover': ['trigger', 'auth/recovery/flow'],
  '/signup': ['trigger', 'auth/signup/flow'],
  '/invitation': ['trigger', 'auth/invite/start'],
  '/invite': ['trigger', 'auth/invite/start'],
  '/password': ['change-password', 'auth/change-password/flow'],
  '/factors': ['add-mfa', 'auth/add-mfa/flow'],
}
const page = PAGES[location.pathname]
const query = new URLSearchParams(location.search)
const username = query.get('username')
// (of a link in a message)
const token = query.get('wfs') ?? undefined
const answer = ref<unknown>()
const user = ref<unknown>()

async function status() {
  const response = await fetch('/api/auth/status')
  user.value = response.ok ? (await response.json()).userId : 'nobody'
}
if (!page) void status()
</script>

<template>
  <main class="max-w-[520px] mx-auto p-$l flex flex-col gap-$m">
    <AsWfForm
      v-if="page"
      :path="`/api/auth/${page[0]}${username ? `?username=${encodeURIComponent(username)}` : ''}`"
      :name="page[1]"
      :types="types"
      :components="components"
      token-transport="body"
      :initial-token="token"
      first-validation="on-submit"
      @finished="(response: unknown) => (answer = response)"
    />
    <p v-else data-testid="user">{{ user }}</p>
    <pre v-if="answer" data-testid="answer">{{ JSON.stringify(answer) }}</pre>
  </main>
</template>
