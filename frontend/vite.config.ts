import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'

const proxy = {
  '^/(?:api|actuator/health|\\.well-known|oauth2|login/oauth2/code|userinfo|connect/logout)(?:[/?]|$)': {
    target: process.env.JAUTH_DEV_BACKEND ?? 'http://127.0.0.1:8080',
  },
}

export default defineConfig({
  plugins: [vue()],
  server: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy,
  },
  preview: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy,
  },
})
