<template>
  <a-layout style="min-height: 100vh">
    <a-layout-sider>
      <div class="logo">智慧机场AI协同平台</div>
      <a-menu theme="dark" mode="inline" :selectedKeys="[$route.meta?.menuKey || $route.name]">
        <a-menu-item key="Overview" @click="$router.push('/overview')">运行总览</a-menu-item>
        <a-menu-item key="TaskBoard" v-if="isOperator || isSystemAdmin" @click="$router.push('/task-board')">任务看板</a-menu-item>
        <a-menu-item key="Tasks" v-if="isOperator" @click="$router.push('/tasks')">任务管理</a-menu-item>
        <a-menu-item key="TaskExceptions" v-if="isOperator || isSystemAdmin" @click="$router.push('/task-exceptions')">异常处置</a-menu-item>
        <a-menu-item key="TaskTrace" v-if="isOperator || isSystemAdmin" @click="$router.push('/task-trace')">过程追溯</a-menu-item>
        <a-menu-item key="Situation" @click="$router.push('/situation')">二维态势</a-menu-item>
        <a-menu-item key="Devices" v-if="isConfigAdmin" @click="$router.push('/devices')">设备管理</a-menu-item>
        <a-menu-item key="Simulators" v-if="isConfigAdmin || isOperator || isSystemAdmin" @click="$router.push('/simulators')">仿真控制</a-menu-item>
        <a-menu-item key="DeviceAgents" @click="$router.push('/device-agents')">设备代理</a-menu-item>
        <a-menu-item key="DeviceTypes" v-if="isConfigAdmin" @click="$router.push('/device-types')">能力边界配置</a-menu-item>
        <a-menu-item key="BaselineTemplates" v-if="isConfigAdmin" @click="$router.push('/baseline-templates')">基线模板</a-menu-item>
        <a-menu-item key="TaskDefinitions" v-if="isConfigAdmin" @click="$router.push('/task-definitions')">任务定义</a-menu-item>
        <a-menu-item key="RiskRules" v-if="isConfigAdmin" @click="$router.push('/risk-rules')">风险规则配置</a-menu-item>
        <a-menu-item key="Users" v-if="isSystemAdmin" @click="$router.push('/users')">账号管理</a-menu-item>
        <a-menu-item key="PlanningModelConfig" v-if="isConfigAdmin || isSystemAdmin || isOperator" @click="$router.push('/planning-model-config')">规划模型配置</a-menu-item>
        <a-menu-item key="DemoDataReset" v-if="isSystemAdmin" @click="$router.push('/demo-data-reset')">标准演示数据复位</a-menu-item>
        <a-menu-item key="OperationLogs" @click="$router.push('/operation-logs')">操作记录</a-menu-item>
      </a-menu>
    </a-layout-sider>
    <a-layout>
      <a-layout-header style="background: #fff; display: flex; justify-content: flex-end; align-items: center; padding: 0 24px">
        <span style="margin-right: 16px" data-testid="current-user">{{ authStore.username }}（{{ authStore.realName }}，{{ roleLabel }}）</span>
        <a-button @click="handleLogout">退出登录</a-button>
      </a-layout-header>
      <a-layout-content style="margin: 16px; background: #fff; padding: 16px">
        <div v-if="showNavBar" class="global-nav-bar" data-testid="global-nav-bar">
          <a-button size="small" data-testid="global-back-btn" @click="handleGoBack">
            <template #icon><arrow-left-outlined /></template>
            返回上一级
          </a-button>
          <a-divider type="vertical" />
          <a-breadcrumb class="global-nav-breadcrumb">
            <a-breadcrumb-item v-for="(crumb, idx) in breadcrumbs" :key="`${crumb.fullPath}-${idx}`">
              <a v-if="!crumb.isCurrent" @click.prevent="handleBreadcrumbClick(crumb)">{{ crumb.title }}</a>
              <span v-else>{{ crumb.title }}</span>
            </a-breadcrumb-item>
          </a-breadcrumb>
        </div>
        <router-view />
      </a-layout-content>
    </a-layout>
  </a-layout>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeftOutlined } from '@ant-design/icons-vue'
import { useAuthStore } from '../store/auth'
import { useNavigationStore } from '../store/navigation'
import { logout } from '../api/auth'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const navigationStore = useNavigationStore()

const isSystemAdmin = computed(() => authStore.role === 'SYSTEM_ADMIN')
const isOperator = computed(() => authStore.role === 'OPERATOR')
const isConfigAdmin = computed(() => authStore.role === 'CONFIG_ADMIN')

const roleLabelMap = { SYSTEM_ADMIN: '系统管理员', OPERATOR: '运行操作员', CONFIG_ADMIN: '配置管理员' }
const roleLabel = computed(() => roleLabelMap[authStore.role] || authStore.role)

const showNavBar = computed(() => navigationStore.canGoBack(route))
const breadcrumbs = computed(() => navigationStore.getBreadcrumbs(route))

function handleGoBack() {
  navigationStore.goBack(router, route.meta?.parentPath || '/overview')
}

function handleBreadcrumbClick(crumb) {
  if (typeof crumb.stackIndex === 'number') {
    navigationStore.navigateToIndex(router, crumb.stackIndex)
    return
  }
  if (crumb.fullPath) {
    router.push(crumb.fullPath)
  }
}

async function handleLogout() {
  await logout()
  navigationStore.clear()
  authStore.clear()
  router.push('/login')
}
</script>

<style scoped>
.logo {
  color: #fff;
  padding: 16px;
  font-weight: bold;
  text-align: center;
}
.global-nav-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-bottom: 12px;
  margin-bottom: 12px;
  border-bottom: 1px solid #f0f0f0;
}
.global-nav-breadcrumb {
  font-size: 13px;
}
</style>
