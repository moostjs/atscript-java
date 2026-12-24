import vue from '@vitejs/plugin-vue'
import UnoCSS from 'unocss/vite'
import { defineConfig } from 'vite'

const server = process.env.SERVER_URL ?? 'http://localhost:8093'

export default defineConfig({
  plugins: [UnoCSS({ configFile: `${import.meta.dirname}/uno.config.ts` }), vue()],
  server: { port: 5193, strictPort: true, proxy: { '/api': server } },
})
