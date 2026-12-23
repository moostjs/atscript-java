import vue from '@vitejs/plugin-vue'
import UnoCSS from 'unocss/vite'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [UnoCSS({ configFile: `${import.meta.dirname}/uno.config.ts` }), vue()],
  server: { proxy: { '/api': process.env.SERVER_URL ?? 'http://localhost:8080' } },
})
