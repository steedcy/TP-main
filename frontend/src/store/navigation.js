import { defineStore } from 'pinia'

export const MAX_HISTORY_DEPTH = 30
const STORAGE_KEY = 'tip_nav_history'

export function resolveRouteTitle(route) {
  if (!route) return ''
  if (route.name === 'DeviceCapabilities') {
    const code = route.params?.deviceCode
    return code ? `能力管理（${code}）` : '能力管理'
  }
  if (route.name === 'TaskDetail') {
    const id = route.params?.taskId
    return id ? `任务详情 #${id}` : '任务详情'
  }
  return route.meta?.title || String(route.name || route.path || '')
}

function loadInitialStack() {
  try {
    if (typeof sessionStorage === 'undefined') return []
    const raw = sessionStorage.getItem(STORAGE_KEY)
    if (!raw) return []
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) return []
    return parsed
      .filter((item) => item && typeof item.fullPath === 'string' && typeof item.title === 'string')
      .slice(-MAX_HISTORY_DEPTH)
  } catch {
    return []
  }
}

function saveStack(stack) {
  try {
    if (typeof sessionStorage === 'undefined') return
    if (!stack.length) {
      sessionStorage.removeItem(STORAGE_KEY)
    } else {
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify(stack))
    }
  } catch {
    // 忽略浏览器存储受限时的异常
  }
}

export const useNavigationStore = defineStore('navigation', {
  state: () => ({
    stack: loadInitialStack(),
    navigatingBack: false
  }),
  getters: {
    hasHistory: (state) => state.stack.length > 1,
    previousEntry: (state) => (state.stack.length > 1 ? state.stack[state.stack.length - 2] : null)
  },
  actions: {
    recordRoute(route) {
      if (!route || route.meta?.public || route.path === '/login') {
        return
      }
      const entry = {
        fullPath: route.fullPath || route.path,
        path: route.path,
        name: String(route.name || ''),
        title: resolveRouteTitle(route)
      }

      if (this.navigatingBack) {
        this.navigatingBack = false
        if (this.stack.length === 0) {
          this.stack.push(entry)
        } else if (this.stack[this.stack.length - 1].fullPath === entry.fullPath) {
          this.stack[this.stack.length - 1] = entry
        } else {
          this.stack.push(entry)
        }
        saveStack(this.stack)
        return
      }

      if (this.stack.length === 0) {
        this.stack.push(entry)
      } else if (this.stack[this.stack.length - 1].fullPath === entry.fullPath) {
        this.stack[this.stack.length - 1] = entry
      } else if (this.stack.length >= 2 && this.stack[this.stack.length - 2].fullPath === entry.fullPath) {
        // 兼容浏览器原生后退按钮，同步弹出栈顶
        this.stack.pop()
        this.stack[this.stack.length - 1] = entry
      } else {
        this.stack.push(entry)
        if (this.stack.length > MAX_HISTORY_DEPTH) {
          this.stack.splice(0, this.stack.length - MAX_HISTORY_DEPTH)
        }
      }
      saveStack(this.stack)
    },

    canGoBack(route) {
      return this.stack.length > 1 || Boolean(route?.meta?.parentPath) || Boolean(route?.meta?.isSecondary)
    },

    getBreadcrumbs(route, maxItems = 4) {
      if (this.stack.length > 1) {
        const start = Math.max(0, this.stack.length - maxItems)
        return this.stack.slice(start).map((item, offset) => ({
          ...item,
          stackIndex: start + offset,
          isCurrent: start + offset === this.stack.length - 1
        }))
      }
      if (route?.meta?.parentPath) {
        return [
          {
            fullPath: route.meta.parentPath,
            title: route.meta.parentTitle || '上一级',
            isFallbackParent: true,
            isCurrent: false
          },
          {
            fullPath: route.fullPath || route.path,
            title: resolveRouteTitle(route),
            isCurrent: true
          }
        ]
      }
      return route
        ? [{ fullPath: route.fullPath || route.path, title: resolveRouteTitle(route), isCurrent: true }]
        : []
    },

    goBack(router, fallbackPath = '/overview', options = {}) {
      const { replace = false } = options
      if (this.stack.length > 1) {
        this.stack.pop()
        const target = this.stack[this.stack.length - 1]
        saveStack(this.stack)
        this.navigatingBack = true
        const nav = replace ? router.replace(target.fullPath) : router.push(target.fullPath)
        Promise.resolve(nav).catch(() => {
          this.navigatingBack = false
        })
        return true
      }

      const targetPath = fallbackPath || '/overview'
      this.stack = []
      saveStack(this.stack)
      const nav = replace ? router.replace(targetPath) : router.push(targetPath)
      Promise.resolve(nav).catch(() => {})
      return true
    },

    navigateToIndex(router, stackIndex) {
      if (stackIndex < 0 || stackIndex >= this.stack.length - 1) {
        return false
      }
      const target = this.stack[stackIndex]
      this.stack = this.stack.slice(0, stackIndex + 1)
      saveStack(this.stack)
      this.navigatingBack = true
      Promise.resolve(router.push(target.fullPath)).catch(() => {
        this.navigatingBack = false
      })
      return true
    },

    clear() {
      this.stack = []
      this.navigatingBack = false
      saveStack(this.stack)
    }
  }
})
