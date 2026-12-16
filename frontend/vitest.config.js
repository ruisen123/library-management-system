import { defineConfig } from 'vitest/config'
import { fileURLToPath, URL } from 'node:url'

// Vitest 独立配置（不改动 vite.config.js 的构建配置）：
// 默认 node 环境测纯逻辑模块；需要 DOM/localStorage 的用例在文件头加 // @vitest-environment jsdom
export default defineConfig({
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  test: {
    environment: 'node',
    include: ['src/**/__tests__/**/*.spec.js']
  }
})
