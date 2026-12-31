<script setup lang="ts">
import { ElMessage } from 'element-plus'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { Calendar, Monitor } from '@element-plus/icons-vue'

const router = useRouter()
const authStore = useAuthStore()

function goScheduleSystem() {
  router.push('/schedule')
}

function showExamRoomMessage() {
  ElMessage.info('考场编排入口已预留，当前版本暂未开放')
}

function logout() {
  authStore.logout()
  router.replace('/login')
}
</script>

<template>
  <section class="dashboard-page">
    <header class="page-header">
      <div class="header-left">
        <h1>系统功能大厅</h1>
      </div>
      <div class="header-actions">
        <span class="user-chip">
          <span class="status-dot"></span>
          {{ authStore.username || 'admin' }}
        </span>
        <button class="header-btn" type="button" @click="logout">退出系统</button>
      </div>
    </header>

    <main class="bento-grid">
      <article class="bento-card highlight-card" @click="goScheduleSystem">
        <div class="card-content">
          <div class="card-icon-wrapper primary-icon">
            <el-icon><Calendar /></el-icon>
          </div>
          <h2>智能排课系统</h2>
        </div>
      </article>

      <article class="bento-card secondary-card" @click="showExamRoomMessage">
        <div class="card-content">
          <div class="card-icon-wrapper secondary-icon">
            <el-icon><Monitor /></el-icon>
          </div>
          <h2>考场编排</h2>
        </div>
      </article>
    </main>
  </section>
</template>

<style scoped>
.dashboard-page {
  min-height: 100vh;
  padding: 32px;
  background: #f1f5f9;
}

.page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 40px;
  padding: 24px 32px;
  border-radius: 12px;
  background: #ffffff;
  border: 1px solid #cbd5e1;
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.02);
}

.header-left h1 {
  margin: 0;
  color: #0f172a;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.5px;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 16px;
}

.user-chip {
  min-height: 38px;
  padding: 0 16px;
  border-radius: 999px;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: #1e293b;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  font-size: 14px;
  font-weight: 600;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #10b981;
}

.header-btn {
  min-height: 38px;
  padding: 0 16px;
  border-radius: 8px;
  border: 1px solid #cbd5e1;
  color: #475569;
  background: #ffffff;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s;
}

.header-btn:hover {
  background: #f8fafc;
  color: #0f172a;
}
.header-btn:active {
  transform: scale(0.98);
}

.bento-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  grid-auto-rows: 240px;
  gap: 24px;
}

.bento-card {
  border-radius: 12px;
  background: #ffffff;
  border: 1px solid #cbd5e1;
  padding: 40px;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: transform 0.1s, box-shadow 0.2s, border-color 0.2s;
}

.bento-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.04);
  border-color: #94a3b8;
}

.bento-card:active {
  transform: scale(0.98);
}

.card-content {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 20px;
}

.card-icon-wrapper {
  width: 64px;
  height: 64px;
  border-radius: 16px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 28px;
}

.primary-icon {
  background: #eff6ff;
  color: #3b82f6;
}

.secondary-icon {
  background: #f1f5f9;
  color: #64748b;
}

.card-content h2 {
  margin: 0;
  font-size: 20px;
  color: #0f172a;
  font-weight: 700;
}
</style>
