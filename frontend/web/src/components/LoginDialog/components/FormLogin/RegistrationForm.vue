<!-- 注册表单 -->
<script lang="ts" setup>
import type { FormInstance, FormRules } from 'element-plus';
import type { RegisterDTO } from '@/api/auth/types';
import { reactive, ref } from 'vue';
import { register } from '@/api';
import { useLoginFormStore } from '@/stores/modules/loginForm';

const loginFromStore = useLoginFormStore();
const formRef = ref<FormInstance>();

const formModel = ref<RegisterDTO>({
  username: '',
  phonenumber: '',
  password: '',
  confirmPassword: '',
});

const rules = reactive<FormRules<RegisterDTO>>({
  phonenumber: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    {
      validator: (_, value) => {
        if (!/^1[3-9]\d{9}$/.test(value)) {
          return new Error('请输入正确的手机号');
        }
        return true;
      },
      trigger: 'blur',
    },
  ],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
  confirmPassword: [
    { required: true, message: '请输入确认密码', trigger: 'blur' },
    {
      validator: (_, value) => {
        if (value !== formModel.value.password) {
          return new Error('两次输入的密码不一致');
        }
        return true;
      },
      trigger: 'change',
    },
  ],
});

async function handleSubmit() {
  try {
    await formRef.value?.validate();
    const params: RegisterDTO = {
      username: formModel.value.phonenumber,
      phonenumber: formModel.value.phonenumber,
      password: formModel.value.password,
      // 后端 RegisterBody 继承自 LoginBody，clientId / grantType 为必填项，
      // 且需指定租户，否则注册会被 @Validated 拦截或落到空租户。
      clientId: import.meta.env.VITE_CLIENT_ID,
      grantType: 'password',
      tenantId: '000000',
      userType: 'sys_user',
    };
    await register(params);
    ElMessage.success('注册成功');
    formRef.value?.resetFields();
  }
  catch (error) {
    console.error('请求错误:', error);
    ElMessage.error('注册失败，请稍后重试');
  }
}

</script>

<template>
  <div class="custom-form">
    <el-form
      ref="formRef"
      :model="formModel"
      :rules="rules"
      class="register-form"
      @submit.prevent="handleSubmit"
    >
      <el-form-item prop="phonenumber">
        <el-input v-model="formModel.phonenumber" placeholder="请输入手机号" autocomplete="off">
          <template #prefix>
            <el-icon>
              <Message />
            </el-icon>
          </template>
        </el-input>
      </el-form-item>

      <el-form-item prop="password">
        <el-input v-model="formModel.password" placeholder="请输入密码" autocomplete="off">
          <template #prefix>
            <el-icon>
              <Unlock />
            </el-icon>
          </template>
        </el-input>
      </el-form-item>

      <el-form-item prop="confirmPassword">
        <el-input v-model="formModel.confirmPassword" placeholder="请确认密码" autocomplete="off">
          <template #prefix>
            <el-icon>
              <Lock />
            </el-icon>
          </template>
        </el-input>
      </el-form-item>

      <el-form-item>
        <el-button class="submit-btn" type="primary" native-type="submit">
          注册
        </el-button>
      </el-form-item>
    </el-form>

    <!-- 返回登录 -->
    <div class="form-tip font-size-12px flex items-center">
      <span>已有账号，</span>
      <span
        class="link-action"
        @click="loginFromStore.setLoginFormType('AccountPassword')"
      >
        返回登录
      </span>
    </div>
    <p class="security-tip">
      注册即代表你同意平台服务条款，手机号将作为你的登录账号。
    </p>
  </div>
</template>

<style scoped lang="scss">
.custom-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.register-form {
  width: 100%;
}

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
  min-height: 44px;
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
  margin-bottom: 16px;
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
