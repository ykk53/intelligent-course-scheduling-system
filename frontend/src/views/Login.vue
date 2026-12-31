<script setup lang="ts">
defineOptions({
  name: 'LoginPage',
})

import { reactive } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { authApi, setAccessToken, setRefreshToken } from '@/api'

const router = useRouter()
const authStore = useAuthStore()

const form = reactive({
  username: '',
  password: '',
})

async function onLogin() {
  try {
    const res = await authApi.login({
      username: form.username,
      password: form.password,
    })

    if (res?.code !== 0 || !res?.data?.accessToken) {
      ElMessage.error(res?.message || '登录失败')
      return
    }

    setAccessToken(res.data.accessToken)
    if (res.data.refreshToken) {
      setRefreshToken(res.data.refreshToken)
    }

    const current = await authApi.getCurrentUser()
    if (current.code !== 0 || !current.data?.username) {
      authStore.logout()
      ElMessage.error(current.message || '无法读取当前用户权限，请重新登录')
      return
    }
    authStore.setSession(current.data.username, current.data.roles || [])
    ElMessage.success('登录成功')
    router.replace('/')
  } catch (error) {
    authStore.logout()
    console.error('Login failed', error)
    ElMessage.error('登录失败，请稍后重试')
  }
}
</script>

<template>
  <div class="login-page">
    <section class="login-shell">
      <header class="login-header">
        <h1>智能排课系统</h1>
      </header>

      <main class="login-panel">
        <el-form class="login-form" label-position="top" @submit.prevent="onLogin">
          <el-form-item label="账号">
            <el-input v-model="form.username" placeholder="请输入账号" class="custom-input" />
          </el-form-item>

          <el-form-item label="密码">
            <el-input
              v-model="form.password"
              type="password"
              show-password
              placeholder="请输入密码"
              class="custom-input"
              @keyup.enter="onLogin"
            />
          </el-form-item>

          <el-button type="primary" class="login-btn" @click="onLogin">
            登录
          </el-button>
        </el-form>
      </main>
    </section>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: #f1f5f9;
}

.login-shell {
  width: 400px;
  background: #ffffff;
  border-radius: 12px;
  border: 1px solid #cbd5e1;
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.04);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.login-header {
  padding: 40px 32px 16px;
  text-align: center;
}

.login-header h1 {
  margin: 0;
  font-size: 22px;
  color: #0f172a;
  font-weight: 700;
  letter-spacing: 1px;
}

.login-panel {
  padding: 16px 32px 40px;
}

.login-form {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

:deep(.el-form-item) {
  margin-bottom: 0;
}

:deep(.el-form-item__label) {
  padding-bottom: 8px;
  color: #475569;
  font-weight: 600;
  font-size: 13px;
}

:deep(.custom-input .el-input__wrapper) {
  box-shadow: 0 0 0 1px #cbd5e1 inset;
  border-radius: 8px;
  padding: 0 14px;
  background: #f8fafc;
  transition: all 0.2s;
}

:deep(.custom-input .el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px #3b82f6 inset !important;
  background: #ffffff;
}

:deep(.custom-input .el-input__inner) {
  height: 44px;
  font-size: 14px;
  color: #0f172a;
}

.login-btn {
  margin-top: 16px;
  height: 44px;
  font-size: 15px;
  font-weight: 600;
  border-radius: 8px;
  background: #3b82f6;
  border: none;
  width: 100%;
  transition: transform 0.1s, background 0.2s;
}

.login-btn:hover {
  background: #2563eb;
}

.login-btn:active {
  transform: scale(0.98);
}
</style>
