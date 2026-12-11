import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '../store/auth'
import { useNavigationStore } from '../store/navigation'

const routes = [
  { path: '/login', name: 'Login', component: () => import('../views/auth/LoginView.vue'), meta: { public: true, title: '登录' } },
  {
    path: '/',
    component: () => import('../layout/MainLayout.vue'),
    redirect: '/overview',
    children: [
      { path: 'overview', name: 'Overview', component: () => import('../views/task/OverviewView.vue'), meta: { title: '运行总览' } },
      { path: 'users', name: 'Users', component: () => import('../views/auth/UserManageView.vue'), meta: { roles: ['SYSTEM_ADMIN'], title: '账号管理' } },
      { path: 'planning-model-config', name: 'PlanningModelConfig', component: () => import('../views/admin/PlanningModelConfigView.vue'), meta: { roles: ['CONFIG_ADMIN', 'SYSTEM_ADMIN', 'OPERATOR'], title: '规划模型配置' } },
      { path: 'demo-data-reset', name: 'DemoDataReset', component: () => import('../views/admin/DemoResetView.vue'), meta: { roles: ['SYSTEM_ADMIN'], title: '标准演示数据复位' } },
      { path: 'devices', name: 'Devices', component: () => import('../views/device/DeviceListView.vue'), meta: { roles: ['CONFIG_ADMIN'], title: '设备管理' } },
      { path: 'simulators', name: 'Simulators', component: () => import('../views/simulator/SimulatorConsoleView.vue'), meta: { roles: ['CONFIG_ADMIN', 'OPERATOR', 'SYSTEM_ADMIN'], title: '仿真控制' } },
      {
        path: 'devices/:deviceCode/capabilities',
        name: 'DeviceCapabilities',
        component: () => import('../views/device/DeviceCapabilityView.vue'),
        meta: { roles: ['CONFIG_ADMIN'], title: '能力管理', isSecondary: true, parentPath: '/devices', parentTitle: '设备管理', menuKey: 'Devices' }
      },
      { path: 'device-agents', name: 'DeviceAgents', component: () => import('../views/device/DeviceAgentListView.vue'), meta: { title: '设备代理' } },
      { path: 'device-types', name: 'DeviceTypes', component: () => import('../views/devicetype/DeviceTypeBoundaryView.vue'), meta: { roles: ['CONFIG_ADMIN'], title: '能力边界配置' } },
      { path: 'baseline-templates', name: 'BaselineTemplates', component: () => import('../views/baseline/BaselineTemplateView.vue'), meta: { roles: ['CONFIG_ADMIN', 'OPERATOR', 'SYSTEM_ADMIN'], title: '基线模板' } },
      { path: 'task-definitions', name: 'TaskDefinitions', component: () => import('../views/taskdef/TaskDefinitionView.vue'), meta: { roles: ['CONFIG_ADMIN'], title: '任务定义' } },
      { path: 'risk-rules', name: 'RiskRules', component: () => import('../views/risk/RiskRuleView.vue'), meta: { roles: ['CONFIG_ADMIN'], title: '风险规则配置' } },
      { path: 'tasks', name: 'Tasks', component: () => import('../views/task/TaskListView.vue'), meta: { roles: ['OPERATOR'], title: '任务管理' } },
      { path: 'task-board', name: 'TaskBoard', component: () => import('../views/task/TaskBoardView.vue'), meta: { roles: ['OPERATOR', 'SYSTEM_ADMIN'], title: '任务看板' } },
      {
        path: 'tasks/:taskId',
        name: 'TaskDetail',
        component: () => import('../views/task/TaskDetailView.vue'),
        meta: { roles: ['OPERATOR', 'SYSTEM_ADMIN'], title: '任务详情', isSecondary: true, parentPath: '/tasks', parentTitle: '任务管理', menuKey: 'Tasks' }
      },
      { path: 'task-exceptions', name: 'TaskExceptions', component: () => import('../views/task/TaskExceptionListView.vue'), meta: { roles: ['SYSTEM_ADMIN', 'OPERATOR'], title: '异常处置' } },
      { path: 'task-trace', name: 'TaskTrace', component: () => import('../views/task/TaskTraceView.vue'), meta: { roles: ['SYSTEM_ADMIN', 'OPERATOR'], title: '过程追溯' } },
      { path: 'situation', name: 'Situation', component: () => import('../views/situation/SituationView.vue'), meta: { title: '二维态势' } },
      { path: 'operation-logs', name: 'OperationLogs', component: () => import('../views/operation/OperationLogView.vue'), meta: { title: '操作记录' } }
    ]
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

// 前端路由守卫仅用于菜单/页面级体验优化，接口权限仍由后端逐接口校验（对应SRS_NF004），
// 不能把前端守卫当作唯一的权限边界。
router.beforeEach((to, from, next) => {
  const authStore = useAuthStore()
  if (to.meta.public) {
    return next()
  }
  if (!authStore.token) {
    return next('/login')
  }
  if (to.meta.roles && !to.meta.roles.includes(authStore.role)) {
    return next('/overview')
  }
  next()
})

router.afterEach((to, from, failure) => {
  if (failure) return
  const navigationStore = useNavigationStore()
  navigationStore.recordRoute(to)
})

export default router
