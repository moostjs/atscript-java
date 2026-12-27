import '@unocss/reset/tailwind.css'
import 'virtual:uno.css'
import { createApp, h, Suspense } from 'vue'

import Booking from './App.vue'
import Customers from './Customers.vue'
import Stay from './Stay.vue'
import Totals from './Totals.vue'

const App = { '/customers': Customers, '/stay': Stay, '/totals': Totals }[location.pathname] ?? Booking

// (App awaits the form's type)
createApp({ render: () => h(Suspense, null, { default: () => h(App) }) }).mount('#app')
