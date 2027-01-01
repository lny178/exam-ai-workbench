<script lang="ts" setup>
import { computed, ref, watch } from 'vue';
import logoPng from '@/assets/images/logo.png';
import SvgIcon from '@/components/SvgIcon/index.vue';
import { useUserStore } from '@/stores';
import { useLoginFormStore } from '@/stores/modules/loginForm';
import AccountPassword from './components/FormLogin/AccountPassword.vue';
import RegistrationForm from './components/FormLogin/RegistrationForm.vue';
import QrCodeLogin from './components/QrCodeLogin/index.vue';

const userStore = useUserStore();
const loginFromStore = useLoginFormStore();

const loginFormType = computed(() => loginFromStore.LoginFormType);

// 使用 defineModel 定义双向绑定的 visible（需 Vue 3.4+）
const visible = defineModel<boolean>('visible');
const showMask = ref(false); // 控制遮罩层显示的独立状态
const isQrMode = ref(false);

// 监听 visible 变化，控制遮罩层显示时机
watch(
  visible,
  (newVal) => {
    if (newVal) {
      // 恢复默认
      isQrMode.value = false;
      // 显示时立即展示遮罩
      showMask.value = true;
    }
  },
  { immediate: true },
);

// 切换二维码登录
function toggleLoginMode() {
  isQrMode.value = !isQrMode.value;
}

// 点击遮罩层关闭对话框（触发过渡动画）
function handleMaskClick() {
  // 触发离开动画
  userStore.closeLoginDialog();
}

// 过渡动画结束回调
function onAfterLeave() {
  if (!visible.value) {
    showMask.value = false; // 动画结束后隐藏遮罩
  }
}
</script>

<template>
  <!-- 使用 Teleport 将内容传送至 body -->
  <Teleport to="body">
    <div v-show="showMask" class="mask" @click.self="handleMaskClick">
      <!-- 仅对弹框应用过渡动画 -->
      <Transition name="dialog-zoom" @after-leave="onAfterLeave">
        <div
          v-show="visible"
          class="glass-dialog"
          :class="{ 'register-dialog': loginFormType === 'RegistrationForm' }"
        >
          <section class="login-section">
            <div class="login-header">
              <div class="logo-wrap">
                <span class="logo-mark">
                  <img :src="logoPng" class="logo-img" alt="Lumen">
                </span>
                <span class="logo-text">Lumen</span>
              </div>

              <button
                class="mode-toggle"
                type="button"
                :title="isQrMode ? '切换到账号登录' : '切换到扫码登录'"
                :aria-label="isQrMode ? '切换到账号登录' : '切换到扫码登录'"
                @click.stop="toggleLoginMode"
              >
                <SvgIcon :name="isQrMode ? 'zhanghaodenglu' : 'erweimadenglu'" />
              </button>
            </div>

            <div class="login-content" :class="{ 'register-content': loginFormType === 'RegistrationForm' }">
              <div v-if="!isQrMode" class="welcome-block">
                <p class="welcome-eyebrow">
                  {{ loginFormType === 'RegistrationForm' ? '创建一个新账号' : '欢迎回来' }}
                </p>
                <h2 class="welcome-title">
                  {{ loginFormType === 'RegistrationForm' ? '开启你的学习空间' : '登录 Lumen' }}
                </h2>
                <p class="welcome-desc">
                  {{ loginFormType === 'RegistrationForm' ? '填写邮箱即可注册，注册后立即开始练习。' : '对话、真题、批改记录都在这里，接着上次继续。' }}
                </p>
              </div>

              <div v-if="!isQrMode" class="form-box">
                <slot name="form">
                  <div v-if="loginFormType === 'AccountPassword'" class="form-container">
                    <AccountPassword />
                  </div>

                  <div v-if="loginFormType === 'RegistrationForm'" class="form-container">
                    <RegistrationForm />
                  </div>
                </slot>
              </div>

              <div v-else class="qr-container">
                <QrCodeLogin />
              </div>
            </div>

            <footer class="login-footer">
              <span class="footer-line" />
              <span>北京高考智能助教 · Lumen</span>
            </footer>
          </section>

          <section class="visual-section" aria-label="登录主视觉">
            <div class="visual-grid" aria-hidden="true" />
            <div class="visual-glow visual-glow--a" aria-hidden="true" />
            <div class="visual-glow visual-glow--b" aria-hidden="true" />

            <div class="visual-content">
              <p class="visual-badge">
                北京高考 · 智能助教
              </p>
              <h1 class="visual-title">
                一道题
                <br>
                问到底
              </h1>
              <p class="visual-sub">
                真题检索、拍题批改、政策问答，都在一次对话里完成。
              </p>

              <ul class="visual-stats">
                <li>
                  <b>2023</b>
                  <span>道真题入库</span>
                </li>
                <li>
                  <b>24</b>
                  <span>篇官方文件</span>
                </li>
                <li>
                  <b>9</b>
                  <span>个学科覆盖</span>
                </li>
              </ul>
            </div>

            <div class="visual-bottom" aria-hidden="true">
              <span class="visual-bottom__dot" />
              <span>每天 06:00 自动同步官方文件</span>
            </div>
          </section>
        </div>
      </Transition>
    </div>
  </Teleport>
</template>

<style scoped lang="scss">
.dialog-zoom-enter-active,
.dialog-zoom-leave-active {
  transform-origin: center;
  transition: all 0.26s cubic-bezier(0.22, 1, 0.36, 1);
}

.dialog-zoom-enter-from,
.dialog-zoom-leave-to {
  opacity: 0;
  transform: scale(0.97) translateY(6px);
}

.dialog-zoom-enter-to,
.dialog-zoom-leave-from {
  opacity: 1;
  transform: scale(1) translateY(0);
}

.mask {
  position: fixed;
  inset: 0;
  z-index: 2000;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  user-select: none;
  background:
    radial-gradient(circle at 22% 16%, rgb(12 74 110 / 32%), transparent 42%),
    radial-gradient(circle at 84% 88%, rgb(56 189 248 / 16%), transparent 40%),
    rgb(6 11 20 / 76%);
  opacity: 1;
  backdrop-filter: blur(14px) saturate(120%);
  transition: opacity 0.26s;
}

.mask[hidden] {
  opacity: 0;
}

.glass-dialog {
  z-index: 1000;
  display: flex;
  width: min(880px, calc(100vw - 48px));
  height: min(552px, calc(100vh - 48px));
  min-height: 0;
  overflow: hidden;
  background: #fff;
  border: 1px solid rgb(255 255 255 / 6%);
  border-radius: 20px;
  box-shadow:
    0 1px 0 rgb(255 255 255 / 60%) inset,
    0 32px 80px rgb(2 6 16 / 48%),
    0 8px 24px rgb(2 6 16 / 24%);
}

/* ---------- 左侧表单区 ---------- */

.login-section {
  box-sizing: border-box;
  display: flex;
  flex: 0 0 49%;
  flex-direction: column;
  min-width: 0;
  padding: 30px 38px 24px;
  background: linear-gradient(168deg, #ffffff 0%, #fbfcfe 58%, #f5f8fc 100%);
}

.login-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.logo-wrap {
  display: flex;
  gap: 10px;
  align-items: center;
  min-width: 0;
}

.logo-mark {
  display: grid;
  width: 32px;
  height: 32px;
  place-items: center;
  background: #0b1220;
  border-radius: 9px;
}

.logo-img {
  width: 20px;
  height: 20px;
  object-fit: contain;
  filter: brightness(0) invert(1);
}

.logo-text {
  color: #0b1220;
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 0.01em;
  white-space: nowrap;
}

.mode-toggle {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  padding: 0;
  color: #334155;
  cursor: pointer;
  background: #f1f5f9;
  border: 1px solid rgb(15 23 42 / 6%);
  border-radius: 10px;
  transition: background 0.18s ease, color 0.18s ease, transform 0.18s ease;
}

.mode-toggle:hover {
  color: #0b1220;
  background: #e2e8f0;
  transform: translateY(-1px);
}

.mode-toggle :deep(svg) {
  width: 17px;
  height: 17px;
}

.login-content {
  display: flex;
  flex: 1;
  flex-direction: column;
  justify-content: flex-start;
  width: 100%;
  margin: 0 auto;
  padding-top: 34px;
}

.welcome-block {
  margin-bottom: 22px;
}

.register-content {
  padding-top: 22px;
  overflow-y: auto;
}

.register-content::-webkit-scrollbar {
  width: 4px;
}

.register-content::-webkit-scrollbar-thumb {
  background: #dbe3ee;
  border-radius: 2px;
}

.register-content .welcome-block {
  margin-bottom: 16px;
}

.register-content .welcome-title {
  font-size: 22px;
  line-height: 1.2;
}

.welcome-eyebrow {
  margin: 0 0 8px;
  color: #64748b;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.16em;
  text-transform: uppercase;
}

.welcome-title {
  margin: 0;
  color: #0b1220;
  font-size: 27px;
  font-weight: 700;
  letter-spacing: -0.01em;
  line-height: 1.25;
}

.welcome-desc {
  margin: 9px 0 0;
  color: #64748b;
  font-size: 13px;
  line-height: 1.65;
}

.form-box,
.qr-container {
  width: 100%;
}

.form-container {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  width: 100%;
}

.qr-container {
  display: flex;
  justify-content: center;
  padding: 6px 0 0;
}

.login-footer {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-top: auto;
  padding-top: 18px;
  color: #94a3b8;
  font-size: 11px;
  letter-spacing: 0.02em;
}

.footer-line {
  width: 22px;
  height: 1px;
  background: #cbd5e1;
}

/* ---------- 右侧视觉区：纯 CSS 构建 ---------- */

.visual-section {
  box-sizing: border-box;
  position: relative;
  display: flex;
  flex: 1 1 51%;
  flex-direction: column;
  justify-content: center;
  min-width: 0;
  padding: 46px 44px;
  overflow: hidden;
  background:
    radial-gradient(circle at 78% 12%, rgb(56 189 248 / 22%), transparent 46%),
    radial-gradient(circle at 8% 92%, rgb(45 212 191 / 14%), transparent 42%),
    linear-gradient(150deg, #0a1120 0%, #0d1a2f 52%, #0a1526 100%);
}

.visual-grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgb(255 255 255 / 5%) 1px, transparent 1px),
    linear-gradient(90deg, rgb(255 255 255 / 5%) 1px, transparent 1px);
  background-size: 34px 34px;
  mask-image: radial-gradient(circle at 52% 46%, #000 0%, transparent 76%);
}

.visual-glow {
  position: absolute;
  border-radius: 50%;
  filter: blur(48px);
  pointer-events: none;
}

.visual-glow--a {
  top: -14%;
  right: -10%;
  width: 260px;
  height: 260px;
  background: rgb(56 189 248 / 30%);
  animation: glow-drift 12s ease-in-out infinite;
}

.visual-glow--b {
  bottom: -18%;
  left: -12%;
  width: 220px;
  height: 220px;
  background: rgb(45 212 191 / 20%);
  animation: glow-drift 15s ease-in-out infinite reverse;
}

.visual-content {
  position: relative;
  z-index: 2;
}

.visual-badge {
  display: inline-block;
  margin: 0 0 22px;
  padding: 5px 11px;
  color: #7dd3fc;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.1em;
  background: rgb(56 189 248 / 10%);
  border: 1px solid rgb(125 211 252 / 22%);
  border-radius: 999px;
}

.visual-title {
  margin: 0;
  color: #f8fafc;
  font-size: 42px;
  font-weight: 700;
  letter-spacing: -0.02em;
  line-height: 1.18;
}

.visual-sub {
  max-width: 300px;
  margin: 16px 0 0;
  color: #94a3b8;
  font-size: 13px;
  line-height: 1.7;
}

.visual-stats {
  display: flex;
  gap: 26px;
  margin: 34px 0 0;
  padding: 0;
  list-style: none;
}

.visual-stats li {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.visual-stats b {
  color: #e2f5ff;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.01em;
}

.visual-stats span {
  color: #7c8da6;
  font-size: 11px;
  letter-spacing: 0.04em;
}

.visual-bottom {
  position: absolute;
  bottom: 26px;
  left: 44px;
  display: flex;
  gap: 8px;
  align-items: center;
  color: #64748b;
  font-size: 11px;
}

.visual-bottom__dot {
  width: 5px;
  height: 5px;
  background: #2dd4bf;
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgb(45 212 191 / 16%);
}

@keyframes glow-drift {
  0%,
  100% {
    transform: translate3d(0, 0, 0) scale(1);
  }

  50% {
    transform: translate3d(-14px, 18px, 0) scale(1.08);
  }
}

/* ---------- 响应式 ---------- */

@media (width <= 860px) {
  .glass-dialog {
    width: min(392px, calc(100vw - 24px));
    height: auto;
    min-height: auto;
  }

  .login-section {
    flex: 1 1 auto;
    width: 100%;
    min-width: 0;
    padding: 26px 22px 22px;
  }

  .visual-section {
    display: none;
  }

  .login-content {
    max-width: 100%;
    padding-top: 28px;
  }

  .register-content {
    padding-top: 20px;
  }

  .welcome-title {
    font-size: 23px;
  }
}

@media (width <= 420px) {
  .mask {
    align-items: flex-end;
  }

  .glass-dialog {
    width: 100%;
    border-radius: 20px 20px 0 0;
  }

  .login-section {
    padding: 24px 20px 20px;
  }
}
</style>
