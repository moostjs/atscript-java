import vue from '@vitejs/plugin-vue'
import UnoCSS from 'unocss/vite'
import { defineConfig } from 'vite'

const server = process.env.SERVER_URL ?? 'http://localhost:8091'

export default defineConfig({
  plugins: [UnoCSS({ configFile: `${import.meta.dirname}/uno.config.ts` }), vue()],
  server: { port: 5191, strictPort: true, proxy: { '/api': server } },
})
