import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { pinia } from '@/stores'

const routes = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/Login.vue'),
    meta: { title: '登录', public: true },
  },
  {
    path: '/',
    name: 'dashboard',
    component: () => import('@/views/Dashboard.vue'),
    meta: { title: '功能入口' },
  },
  {
    path: '/import',
    name: 'import',
    component: () => import('@/views/DataImport.vue'),
    meta: { title: '数据导入' },
  },
  {
    path: '/schedule',
    name: 'schedule',
    component: () => import('@/views/ScheduleWorkbench.vue'),
    meta: { title: '智能排课工作台' },
  },
  {
    path: '/export',
    name: 'export',
    component: () => import('@/views/ReportExport.vue'),
    meta: { title: '导出课表' },
  },
  {
    path: '/history-export',
    name: 'history-export',
    component: () => import('@/views/HistoryReport.vue'),
    meta: { title: '历史课表查看' },
  },
  {
    path: '/settings',
    name: 'settings',
    component: () => import('@/views/Settings.vue'),
    meta: { title: '系统设置' },
  },
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
})

router.beforeEach(async (to) => {
  const authStore = useAuthStore(pinia)
  await authStore.bootstrapSession()

  const isPublicRoute = Boolean(to.meta.public)

  if (isPublicRoute) {
    if (to.path === '/login' && authStore.isLoggedIn) {
      return '/'
    }
    return true
  }

  if (!authStore.isLoggedIn) {
    return '/login'
  }

  return true
})

export default router