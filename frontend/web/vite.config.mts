import path from 'node:path';
import process from 'node:process';
import { defineConfig, loadEnv } from 'vite';
import plugins from './.build/plugins';

// https://vite.dev/config/
export default defineConfig((cnf) => {
  const { mode } = cnf;
  const env = loadEnv(mode, process.cwd());
  const { VITE_APP_ENV } = env;
  return {
    base: VITE_APP_ENV === 'production' ? '/' : '/',
    plugins: plugins(cnf),
    resolve: {
      alias: {
        '@': path.resolve(__dirname, './src'),
      },
    },
    css: {
      // css全局变量使用，@/styles/variable.scss文件
      preprocessorOptions: {
        scss: {
          additionalData: '@use "@/styles/var.scss" as *;',
        },
      },
    },
    // 浏览器缓存问题
    server: {
      // 绑 :: 让 localhost(::1) 和 127.0.0.1 都能访问，避免只开一种地址时 ERR_CONNECTION_REFUSED
      host: '::',
      headers: {
        'Cache-Control': 'no-store',
      },
      // 前端统一走同源 /dev-api 代理，不再让浏览器直连 6039：既躲开跨域预检，
      // 也让 localhost 与 127.0.0.1 两种地址都能正常登录
      proxy: {
        '/dev-api': {
          target: 'http://127.0.0.1:6039',
          changeOrigin: true,
          rewrite: (p: string) => p.replace(/^\/dev-api/, ''),
        },
      },
    },
  };
});
