import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  server: {
    // While developing, the page runs on 5173 and the Java app on 8080.
    proxy: { '/api': 'http://127.0.0.1:8080' },
  },
  build: {
    // Spring Boot serves the finished page from here.
    outDir: '../backend/src/main/resources/static',
    emptyOutDir: true,
  },
});
