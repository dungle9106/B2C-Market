import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// Dev server proxies /api to the Spring Boot backend so the frontend can call
// relative paths ("/api/...") in both dev and prod (prod uses VITE_API_BASE_URL instead).
// BACKEND_URL: where the Spring Boot backend runs in dev (default http://localhost:8081)
const backend = process.env.BACKEND_URL || 'http://localhost:8081'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    // the public ngrok domain (scripts/chay-ngrok.bat) reaches this dev server: web + app on one address
    allowedHosts: ['.ngrok-free.dev', '.ngrok-free.app', '.ngrok.app'],
    proxy: {
      '/api': {
        target: backend,
        changeOrigin: true
      },
      // realtime chat / notifications (STOMP over WebSocket)
      '/ws': {
        target: backend.replace(/^http/, 'ws'),
        ws: true
      },
      // uploaded product/review media served by Spring Boot
      '/uploads': {
        target: backend,
        changeOrigin: true
      },
      // social sign-in and API docs, also served by Spring Boot (xfwd: it sees the public https address)
      '/oauth2': { target: backend, xfwd: true },
      '/login/oauth2': { target: backend, xfwd: true },
      '/swagger-ui': { target: backend, changeOrigin: true },
      '/v3/api-docs': { target: backend, changeOrigin: true }
    }
  }
})
