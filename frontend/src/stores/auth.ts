import { defineStore } from 'pinia'
import { clearTokens, getAccessToken } from '@/api/token'
import { authApi } from '@/api'

export const useAuthStore = defineStore('auth', {
  state: () => ({
    isLoggedIn: false,
    username: '',
    roles: [] as string[],
    initialized: false,
  }),
  actions: {
    logout() {
      clearTokens()
      this.isLoggedIn = false
      this.username = ''
      this.roles = []
      this.initialized = true
    },
    setSession(username: string, roles: string[] = []) {
      this.isLoggedIn = true
      this.username = username
      this.roles = roles
      this.initialized = true
    },
    async bootstrapSession() {
      if (this.initialized) {
        return
      }

      const token = getAccessToken()
      if (!token) {
        this.initialized = true
        return
      }

      try {
        const res = await authApi.getCurrentUser()
        if (res?.code === 0 && res.data?.username) {
          this.setSession(res.data.username, res.data.roles || [])
          return
        }
      } catch {
        // ignore and clear local auth state
      }

      this.logout()
    },
  },
})
