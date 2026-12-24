import '@unocss/reset/tailwind.css'
import 'virtual:uno.css'
import { installDynamicResolver } from '@atscript/ui-fns'
import { createApp } from 'vue'

import App from './App.vue'

// (the forms have functions in them, as for the list of methods)
installDynamicResolver()
createApp(App).mount('#app')
