<!-- 账号密码登录表单 -->
<script lang="ts" setup>
import type { FormInstance, FormRules } from 'element-plus';
import type { LoginDTO } from '@/api/auth/types';
import { reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { login } from '@/api';
import { useUserStore } from '@/stores';
import { useLoginFormStore } from '@/stores/modules/loginForm';
import { useSessionStore } from '@/stores/modules/session';

const userStore = useUserStore();
const sessionStore = useSessionStore();
const loginFromStore = useLoginFormStore();

const formRef = ref<FormInstance>();
const isSubmitting = ref(false);

const formModel = reactive<LoginDTO>({
  username: '',
  password: '',
  clientId: import.meta.env.VITE_CLIENT_ID,
  grantType: 'password',
  tenantId: '000000',
  uuid: 'a5705def96be468f80e4b8bde3127c31',
});

const rules = reactive<FormRules<LoginDTO>>({
  username: [{ required: true, message: '请输入账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入登录密码', trigger: 'blur' }],
});

const router = useRouter();
async function handleSubmit() {
  if (isSubmitting.value)
    return;

  try {
    isSubmitting.value = true;
    await formRef.value?.validate();
    const res = await login(formModel);
    const loginData = res?.data ?? res;
    const token = loginData?.access_token || loginData?.token;
    if (!token)
      throw new Error('登录响应中缺少访问令牌');
    userStore.setToken(token);
    if (loginData?.userInfo) {
      userStore.setUserInfo(loginData.userInfo);
    }
    else {
      // 密码登录接口只返回 access_token，从 JWT 载荷补齐 userId/username，保证会话历史按用户隔离与入库
      try {
        const base64 = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
        const payload = JSON.parse(atob(base64.padEnd(Math.ceil(base64.length / 4) * 4, '=')));
        if (payload?.userId) {
          userStore.setUserInfo({
            userId: Number(payload.userId),
            username: payload.userName || formModel.username,
            tenantId: payload.tenantId,
            deptId: payload.deptId,
          });
        }
      }
      catch { /* 令牌不是标准 JWT 时忽略，保持原有登录流程 */ }
    }
    userStore.resetAuthExpiredHandling();
    ElMessage.success('登录成功');
    userStore.closeLoginDialog();
    // 立刻获取回话列表
    await sessionStore.requestSessionList(1, true);
    const redirectPath = userStore.consumeLoginRedirectPath();
    // 只有在首页登录才回首页（首页会再重定向到对话页）；
    // 在高考真题、拍题判分这类功能页登录时留在原地，别把用户踢走
    const here = router.currentRoute.value;
    if (redirectPath)
      router.replace(redirectPath);
    else if (here.path === '/' || here.name === 'home')
      router.replace('/');
  }
  catch (error) {
    console.error('请求错误:', error);
    ElMessage.error(error instanceof Error ? error.message : '登录失败，请稍后重试');
  }
  finally {
    isSubmitting.value = false;
  }
}
</script>

<template>
  <div class="custom-form">
    <el-form
      ref="formRef"
      :model="formModel"
      :rules="rules"
      class="login-form"
      @submit.prevent="handleSubmit"
    >
      <el-form-item prop="username">
        <el-input v-model="formModel.username" placeholder="请输入账号">
          <template #prefix>
            <el-icon>
              <User />
            </el-icon>
          </template>
        </el-input>
      </el-form-item>
      <el-form-item prop="password">
        <el-input
          v-model="formModel.password"
          placeholder="请输入登录密码"
          type="password"
          show-password
        >
          <template #prefix>
            <el-icon>
              <Lock />
            </el-icon>
          </template>
        </el-input>
      </el-form-item>
      <el-form-item>
        <el-button
          class="submit-btn"
          type="primary"
          native-type="submit"
          :loading="isSubmitting"
          :disabled="isSubmitting"
        >
          立即登录
        </el-button>
      </el-form-item>
    </el-form>

    <!-- 注册登录 -->
    <div class="form-tip font-size-12px flex items-center">
      <span>没有账号，</span>
      <span class="link-action" @click="loginFromStore.setLoginFormType('RegistrationForm')">
        立即注册
      </span>
    </div>
    <p class="security-tip">
      登录即代表你同意平台服务条款，我们会妥善保护你的账号信息。
    </p>
  </div>
</template>

<style scoped lang="scss">
.custom-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.login-form {
  width: 100%;
}

/* 主按钮走深墨色，和右侧视觉同一色系；悬停只微提亮度，不做花哨渐变 */
.submit-btn.el-button {
  width: 100%;
  height: 44px;
  color: #f8fafc;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0.02em;
  background: #0b1220;
  border: none;
  border-radius: 11px;
  box-shadow: 0 8px 20px rgb(11 18 32 / 16%);
  transition: background 0.18s ease, box-shadow 0.18s ease, transform 0.18s ease;
}

.submit-btn.el-button:hover,
.submit-btn.el-button:focus {
  background: #16203a;
  box-shadow: 0 10px 26px rgb(11 18 32 / 26%);
  transform: translateY(-1px);
}

.submit-btn.el-button.is-loading,
.submit-btn.el-button.is-disabled {
  background: #334155;
  box-shadow: none;
  transform: none;
}

.link-action {
  color: #0b1220;
  cursor: pointer;
  font-weight: 600;
  text-decoration: underline;
  text-decoration-color: #cbd5e1;
  text-underline-offset: 3px;
  transition: text-decoration-color 0.18s ease;
}

.link-action:hover {
  text-decoration-color: #0b1220;
}

.security-tip {
  margin: 0;
  color: #94a3b8;
  font-size: 11px;
  line-height: 1.6;
}

:deep(.el-input__wrapper) {
  min-height: 46px;
  padding: 0 14px;
  background: #f8fafc;
  border-radius: 11px;
  box-shadow: 0 0 0 1px rgb(15 23 42 / 8%);
  transition: background 0.18s ease, box-shadow 0.18s ease;
}

:deep(.el-input__wrapper:hover) {
  background: #fff;
  box-shadow: 0 0 0 1px rgb(15 23 42 / 14%);
}

:deep(.el-input__inner) {
  font-size: 13px;
}

:deep(.el-input__inner::placeholder) {
  color: #a3aec0;
}

:deep(.el-input__wrapper.is-focus) {
  background: #fff;
  box-shadow: 0 0 0 1.5px rgb(11 18 32 / 52%);
}

:deep(.el-form-item) {
  margin-bottom: 20px;
}

:deep(.el-form-item:last-child) {
  margin-bottom: 0;
}

:deep(.el-form-item__error) {
  padding-top: 5px;
  font-size: 12px;
  line-height: 1.25;
}
</style>
