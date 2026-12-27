import { defineConfig } from 'vite';
const proxy = { '/api': process.env.AGENT_BACKEND_URL || 'http://127.0.0.1:8080' };
export default defineConfig({ server: { proxy, strictPort: true }, preview: { proxy } });
