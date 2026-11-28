import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// In development the app talks to the gateway through /gw (same origin, so no CORS needed).
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/gw': { target: process.env.GATEWAY_URL || 'http://localhost:8080', changeOrigin: true, rewrite: (p) => p.replace(/^\/gw/, '') }
    }
  }
});
