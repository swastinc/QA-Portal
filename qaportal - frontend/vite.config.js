import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react-swc'
import tailwindcss from '@tailwindcss/vite'
import { env } from 'node:process'

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    proxy: {
      '/api': { target: env.BACKEND_PROXY_TARGET || 'http://localhost:8080', changeOrigin: true },
      '/oauth2': { target: env.BACKEND_PROXY_TARGET || 'http://localhost:8080', changeOrigin: true },
      '/login/oauth2': { target: env.BACKEND_PROXY_TARGET || 'http://localhost:8080', changeOrigin: true },
    },
  },

  esbuild: {
    drop: ['debugger'],
    pure: [
      'console.log',
      'console.debug',
      'console.info'
    ],
  },
})
