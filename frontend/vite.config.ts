import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发：npm run dev，接口代理到本机 Java 服务
// 打包：npm run build，输出到 Spring Boot 的静态资源目录，和后端打成一个 jar，同端口访问（不需要跨域配置）
export default defineConfig({
  plugins: [vue()],
  server: {
    host: '127.0.0.1',
    port: 18680,
    proxy: { '/api': 'http://127.0.0.1:18600' },
  },
  build: {
    outDir: '../backend/src/main/resources/static',
    emptyOutDir: true,
    chunkSizeWarningLimit: 1500,
    rolldownOptions: {
      // Element Plus 单独打一个包：业务代码改了，浏览器还能用缓存的组件库（Vite 8 用 Rolldown 打包）
      output: {
        codeSplitting: { groups: [{ name: 'element-plus', test: /node_modules[\\/](element-plus|@element-plus)/ }] },
      },
    },
  },
})
