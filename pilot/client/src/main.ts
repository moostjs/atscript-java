import '@unocss/reset/tailwind.css'
import 'virtual:uno.css'
import { createApp, h, Suspense } from 'vue'

import App from './App.vue'

// (App awaits the form's type)
createApp({ render: () => h(Suspense, null, { default: () => h(App) }) }).mount('#app')
