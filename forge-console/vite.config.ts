import { fileURLToPath, URL } from 'node:url';
import react from '@vitejs/plugin-react';
import { defineConfig, loadEnv } from 'vite';

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const apiTarget = env.VITE_FORGE_API_TARGET || 'http://localhost:8081';
  const runtimeTarget = env.VITE_FORGE_RUNTIME_TARGET || 'http://localhost:8082';
  const channelTarget = env.VITE_FORGE_CHANNEL_TARGET || 'http://localhost:8084';

  return {
    plugins: [react()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      host: '0.0.0.0',
      port: 5173,
      proxy: {
        // 会话、知识库、问答属于数据面 forge-runtime，必须先于通用 /api 匹配
        '/api/v1/sessions': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/messages': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/knowledge-bases': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/documents': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/ask': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/tickets': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/analytics': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/reports': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/runs': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/workflow-runs': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/approvals': { target: runtimeTarget, changeOrigin: true },
        '/api/v1/tool-invocations': { target: runtimeTarget, changeOrigin: true },
        // 渠道配置与测试由 forge-channel-gateway 提供，必须先于通用 /api 匹配
        '/api/v1/channel-apps': { target: channelTarget, changeOrigin: true },
        '/api': { target: apiTarget, changeOrigin: true },
        '/actuator': { target: apiTarget, changeOrigin: true },
        '/channels': { target: channelTarget, changeOrigin: true },
      },
    },
    preview: {
      host: '0.0.0.0',
      port: 4173,
    },
    build: {
      chunkSizeWarningLimit: 1200,
      rollupOptions: {
        output: {
          manualChunks(id) {
            if (!id.includes('node_modules')) {
              return undefined;
            }
            if (id.includes('echarts') || id.includes('zrender')) {
              return 'vendor-echarts';
            }
            if (
              id.includes('antd') ||
              id.includes('@ant-design') ||
              id.includes('@rc-component') ||
              id.includes('/rc-')
            ) {
              return 'vendor-antd';
            }
            if (id.includes('react')) {
              return 'vendor-react';
            }
            return undefined;
          },
        },
      },
    },
  };
});
