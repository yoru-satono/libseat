import { fileURLToPath, URL } from 'node:url'

import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import vueDevTools from 'vite-plugin-vue-devtools'
import site from './src/i18n/zh-CN/site.json'
import { defaultLocale } from './src/i18n/locale'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig({
  plugins: [
    tailwindcss(),
    vue(),
    {
      name: 'libseat-html-locale',
      transformIndexHtml(html: string) {
        return html.replace('%APP_LOCALE%', defaultLocale)
          .replace('%APP_TITLE%', site.title)
          .replace('%APP_DESCRIPTION%', site.description)
      },
    },
    ...(process.env.VITE_DISABLE_DEVTOOLS === 'true' ? [] : [vueDevTools()]),
  ],
  server: { proxy: { "/api": process.env.VITE_API_PROXY_TARGET || "http://localhost:8080" } },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.spec.ts'],
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    },
  },
})
