import '@unocss/reset/tailwind.css'
import 'virtual:uno.css'
import { createApp, h, Suspense } from 'vue'

import Booking from './App.vue'
import Customers from './Customers.vue'

const App = location.pathname === '/customers' ? Customers : Booking

// (App awaits the form's type)
createApp({ render: () => h(Suspense, null, { default: () => h(App) }) }).mount('#app')
