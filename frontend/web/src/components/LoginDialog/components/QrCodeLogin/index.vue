<script lang="ts" setup>
import type { LoginUser } from '@/api/auth/types';
import { Picture as IconPicture, Loading, Refresh } from '@element-plus/icons-vue';
import { useCountdown } from '@vueuse/core';
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { useUserStore } from '@/stores';
import { get } from '@/utils/request';

// 微信二维码响应类型
interface WeixinQrCode {
  ticket: string;
  qrCodeUrl: string;
}

// 用户 Store
const userStore = useUserStore();

// 响应式状态
const qrCodeUrl = shallowRef('');
const currentTicket = shallowRef('');
const isExpired = ref(false);
const isLoading = ref(true); // 是否正在加载
const loadError = ref(false); // 二维码接口不可用（未配置开放平台凭证）

// 二维码倒计时实例（10分钟 = 600秒）
const { start: qrStart, stop: qrStop } = useCountdown(shallowRef(600), {
  interval: 1000,
  onComplete: () => {
    isExpired.value = true;
    stopPolling();
  },
});

// 轮询相关
let loginPolling: number | null = null;

/** 获取二维码 */
async function fetchQrCode() {
  try {
    isLoading.value = true;
    isExpired.value = false;
    loadError.value = false;

    const response = await get<WeixinQrCode>('/user/qrcode').json();
    console.log('二维码响应:', response);

    // hook-fetch 返回的 data 字段就是后端的 data 内容
    if (response.data) {
      currentTicket.value = response.data.ticket;
      qrCodeUrl.value = response.data.qrCodeUrl;

      // 开始倒计时和轮询
      qrStart(shallowRef(600));
      startLoginPolling();
    }
  }
  catch (error) {
    console.error('获取二维码失败:', error);
    loadError.value = true;
    isExpired.value = false;
  }
  finally {
    isLoading.value = false;
  }
}

/** 停止轮询 */
function stopPolling() {
  if (loginPolling) {
    clearInterval(loginPolling);
    loginPolling = null;
  }
}

/** 刷新二维码 */
async function handleRefresh() {
  stopPolling();
  qrStop();
  await fetchQrCode();
}

/** 启动登录状态轮询 */
function startLoginPolling() {
  stopPolling();
  loginPolling = setInterval(async () => {
    if (!currentTicket.value || isExpired.value)
      return;

    try {
      const clientId = import.meta.env.VITE_CLIENT_ID || 'pc';
      const response = await get<LoginUser>('/user/login/qrcode', {
        ticket: currentTicket.value,
        clientId,
      }).json();

      if (response.data) {
        // 登录成功，停止轮询
        loginSuccess(response.data);
      }
    }
    catch (error) {
      // 接口返回非200状态码，继续轮询（等待扫码）
      // 只有网络错误等才打印日志
      if (error && typeof error === 'object' && 'result' in error) {
        // 业务失败（未扫码），静默处理
      }
      else {
        console.error('检查登录状态失败:', error);
      }
    }
  }, 5000); // 每5秒轮询一次
}

/** 登录成功处理 */
function loginSuccess(userInfo: LoginUser) {
  stopPolling();
  qrStop();

  // 设置用户信息
  if (userInfo.token) {
    userStore.setToken(userInfo.token);
  }
  userStore.setUserInfo(userInfo);

  // 关闭登录弹框
  userStore.closeLoginDialog();
}

/** 组件初始化 */
onMounted(async () => {
  await fetchQrCode();
});

/** 组件卸载清理 */
onBeforeUnmount(() => {
  qrStop();
  stopPolling();
});
</script>

<template>
  <div class="qr-wrapper">
    <div class="tip">
      请使用微信扫码登录
    </div>

    <div class="qr-img-wrapper">
      <!-- 加载中 -->
      <div v-if="isLoading" class="loading-wrapper">
        <el-icon class="loading-icon is-loading">
          <Loading />
        </el-icon>
        <span>加载中...</span>
      </div>

      <!-- 二维码图片 -->
      <el-image v-else-if="qrCodeUrl" :src="qrCodeUrl" alt="登录二维码" class="qr-img">
        <template #error>
          <el-icon><IconPicture /></el-icon>
        </template>
      </el-image>

      <!-- 接口不可用：给出明确状态，不留空白方块 -->
      <div v-else-if="loadError" class="unavailable-wrapper">
        <div class="unavailable-mark">
          <el-icon><IconPicture /></el-icon>
        </div>
        <p class="unavailable-title">
          扫码登录未开通
        </p>
        <p class="unavailable-desc">
          需在微信开放平台配置网站应用凭证后才能启用。
        </p>
        <span class="unavailable-action" @click.stop="handleRefresh">
          重新尝试
        </span>
      </div>

      <!-- 过期覆盖层 -->
      <div v-if="isExpired && qrCodeUrl" class="expired-overlay" @click.stop="handleRefresh">
        <div class="expired-content">
          <p class="expired-text">
            二维码失效
          </p>
          <el-button class="refresh-btn" link>
            <el-icon><Refresh /></el-icon>
            点击刷新
          </el-button>
        </div>
      </div>
    </div>

    <div class="login-tips">
      <p>{{ loadError ? '可以先用账号密码登录' : '打开微信扫一扫，快速登录' }}</p>
    </div>
  </div>
</template>

<style scoped lang="scss">
.qr-wrapper {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: center;

  .tip {
    font-size: 16px;
    font-weight: 500;
    color: #303133;
  }

  .qr-img-wrapper {
    position: relative;
    width: 180px;
    height: 180px;
    padding: 12px;
    overflow: hidden;
    border: 1px solid #f0f2f5;
    border-radius: var(--lm-radius-lg);
    box-shadow: 0 2px 12px 0 rgb(0 0 0 / 8%);

    .loading-wrapper {
      display: flex;
      flex-direction: column;
      gap: 8px;
      align-items: center;
      justify-content: center;
      width: 100%;
      height: 100%;
      color: #909399;
      font-size: 14px;

      .loading-icon {
        font-size: 24px;
        color: #409eff;
      }
    }

    .qr-img {
      display: flex;
      align-items: center;
      justify-content: center;
      width: 100%;
      height: 100%;

      .el-icon {
        font-size: 18px;
        color: #909399;
      }
    }

    .expired-overlay {
      position: absolute;
      top: 0;
      left: 0;
      display: flex;
      align-items: center;
      justify-content: center;
      width: 100%;
      height: 100%;
      cursor: pointer;
      background: hsl(0deg 0% 100% / 95%);
      border-radius: var(--lm-radius-lg);

      .expired-content {
        display: flex;
        flex-direction: column;
        gap: 8px;
        text-align: center;

        .expired-text {
          font-size: 14px;
          color: #909399;
        }
      }
    }
  }

  .unavailable-wrapper {
    display: flex;
    flex-direction: column;
    gap: 6px;
    align-items: center;
    justify-content: center;
    width: 100%;
    height: 100%;
    padding: 0 8px;
    text-align: center;

    .unavailable-mark {
      display: grid;
      width: 34px;
      height: 34px;
      margin-bottom: 2px;
      place-items: center;
      color: #94a3b8;
      background: #f1f5f9;
      border-radius: 10px;
    }

    .unavailable-title {
      margin: 0;
      color: #475569;
      font-size: 13px;
      font-weight: 600;
    }

    .unavailable-desc {
      margin: 0;
      color: #94a3b8;
      font-size: 11px;
      line-height: 1.55;
    }

    .unavailable-action {
      margin-top: 2px;
      color: #0b1220;
      font-size: 11px;
      font-weight: 600;
      cursor: pointer;
      text-decoration: underline;
      text-decoration-color: #cbd5e1;
      text-underline-offset: 3px;
    }
  }

  .login-tips {
    font-size: 12px;
    color: #909399;
    text-align: center;
  }
}
</style>
