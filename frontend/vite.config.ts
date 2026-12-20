import { defineConfig, type Connect, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

const appPaths = /^\/(app|login|register|invite)(\/|$|\?)/

const sendToApp: Connect.NextHandleFunction = (request, _response, next) => {
  if (request.method === 'GET' && request.url && appPaths.test(request.url)) request.url = '/app.html'
  next()
}

const appEntry: Plugin = {
  name: 'payflow-app-entry',
  configureServer: (server) => void server.middlewares.use(sendToApp),
  configurePreviewServer: (server) => void server.middlewares.use(sendToApp),
}

export default defineConfig({
  plugins: [appEntry, react(), tailwindcss()],
  build: {
    assetsDir: 'static',
    rollupOptions: { input: { landing: 'index.html', app: 'app.html' } },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': { target: 'http://localhost:8080', changeOrigin: false },
    },
  },
})
