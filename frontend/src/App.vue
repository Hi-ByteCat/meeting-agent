<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import {
  ChatDotRound, CollectionTag, DataAnalysis, Document, Expand, Fold,
  List, QuestionFilled, Service, SwitchButton, User,
} from '@element-plus/icons-vue'
import { api, TOKEN_KEY, withAuthQuery, type Reminder, type UserInfo } from './api'
import OnboardingModal from './components/OnboardingModal.vue'

const route = useRoute()
const authEnabled = ref(false)
const currentUser = ref<UserInfo | null>(null)
const loginVisible = ref(false)
const showOnboarding = ref(false)
const collapsed = ref(localStorage.getItem('meeting-agent:aside-collapsed') === '1')
const authMode = ref<'login' | 'register'>('login')
const authForm = reactive({ username: '', password: '', displayName: '', loading: false })
let es: EventSource | null = null

const isDetailWorkspace = computed(() => /^\/meetings\/\d+/.test(route.path))

function toggleCollapse() {
  collapsed.value = !collapsed.value
  localStorage.setItem('meeting-agent:aside-collapsed', collapsed.value ? '1' : '0')
}

function maybeShowOnboarding() {
  if (localStorage.getItem('meeting-agent:onboarded') !== '1') {
    showOnboarding.value = true
  }
}

function connectNotifications() {
  es?.close()
  es = new EventSource(withAuthQuery('/api/notifications'))
  es.addEventListener('reminder', (e) => {
    let r: Partial<Reminder> = {}
    try {
      r = JSON.parse((e as MessageEvent).data)
    } catch {
      r = { content: (e as MessageEvent).data }
    }
    ElNotification({ title: '⏰ 提醒', message: r.content ?? '', type: 'warning', duration: 0 })
    window.dispatchEvent(new CustomEvent('reminder-sent'))
  })
}

async function checkAuth() {
  try {
    const st = await api.authStatus()
    authEnabled.value = st.enabled
    currentUser.value = st.user
    if (st.enabled && !st.user) {
      loginVisible.value = true
    } else {
      connectNotifications()
      maybeShowOnboarding()
    }
  } catch {
    connectNotifications()
    maybeShowOnboarding()
  }
}

async function submitAuth() {
  if (!authForm.username.trim() || !authForm.password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  authForm.loading = true
  try {
    const res = authMode.value === 'login'
      ? await api.login(authForm.username.trim(), authForm.password)
      : await api.register(authForm.username.trim(), authForm.password, authForm.displayName.trim() || undefined)
    localStorage.setItem(TOKEN_KEY, res.token)
    currentUser.value = res.user
    loginVisible.value = false
    authForm.password = ''
    ElMessage.success(authMode.value === 'login' ? '登录成功' : '注册并登录成功')
    connectNotifications()
    window.location.reload()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    authForm.loading = false
  }
}

function logout() {
  localStorage.removeItem(TOKEN_KEY)
  currentUser.value = null
  es?.close()
  loginVisible.value = true
}

const onAuthRequired = () => {
  if (authEnabled.value) loginVisible.value = true
}
const onOpenOnboarding = () => {
  showOnboarding.value = true
}

onMounted(() => {
  window.addEventListener('auth-required', onAuthRequired)
  window.addEventListener('open-onboarding', onOpenOnboarding)
  checkAuth()
})
onUnmounted(() => {
  window.removeEventListener('auth-required', onAuthRequired)
  window.removeEventListener('open-onboarding', onOpenOnboarding)
  es?.close()
})
</script>

<template>
  <el-container class="layout">
    <el-aside :width="collapsed ? '68px' : '220px'" class="aside" :class="{ collapsed }">
      <div class="brand">
        <div class="brand-mark">M</div>
        <div v-if="!collapsed" class="brand-info">
          <div class="brand-name">会议助手</div>
          <div class="brand-sub">录音转纪要 · 随时问</div>
        </div>
        <button v-if="!collapsed" type="button" class="collapse-btn" title="收起侧边栏" @click="toggleCollapse">
          <el-icon><Fold /></el-icon>
        </button>
      </div>
      <div v-if="collapsed" class="expand-row">
        <button type="button" class="collapse-btn" title="展开侧边栏" @click="toggleCollapse">
          <el-icon><Expand /></el-icon>
        </button>
      </div>

      <el-menu router :collapse="collapsed" :collapse-transition="false" :default-active="'/' + route.path.split('/')[1]" class="nav-menu">
        <div v-if="!collapsed" class="nav-group">工作台</div>
        <el-menu-item index="/meetings">
          <el-icon><Document /></el-icon>
          <template #title>会议记录</template>
        </el-menu-item>
        <el-menu-item index="/ask">
          <el-icon><ChatDotRound /></el-icon>
          <template #title>查细节</template>
        </el-menu-item>
        <el-menu-item index="/agent">
          <el-icon><Service /></el-icon>
          <template #title>AI 助理</template>
        </el-menu-item>
        <el-menu-item index="/todos">
          <el-icon><List /></el-icon>
          <template #title>待办与提醒</template>
        </el-menu-item>
        <div class="nav-divider" />
        <div v-if="!collapsed" class="nav-group">越用越准</div>
        <el-menu-item index="/glossary">
          <el-icon><CollectionTag /></el-icon>
          <template #title>常用词库</template>
        </el-menu-item>
        <el-menu-item index="/voiceprints">
          <el-icon><User /></el-icon>
          <template #title>参会人声音</template>
        </el-menu-item>
        <el-menu-item index="/dashboard">
          <el-icon><DataAnalysis /></el-icon>
          <template #title>使用统计</template>
        </el-menu-item>
      </el-menu>

      <div class="aside-foot">
        <el-tooltip :disabled="!collapsed" content="新手引导" placement="right">
          <button type="button" class="guide-btn" :class="{ iconOnly: collapsed }" @click="showOnboarding = true">
            <el-icon><QuestionFilled /></el-icon>
            <span v-if="!collapsed">新手引导</span>
          </button>
        </el-tooltip>
      </div>
      <div v-if="authEnabled && currentUser" class="user-box">
        <span v-if="!collapsed" class="user-name">{{ currentUser.displayName }}</span>
        <el-button link type="danger" :icon="SwitchButton" title="退出登录" @click="logout" />
      </div>
    </el-aside>
    <el-main class="main" :class="{ 'main-workspace': isDetailWorkspace }">
      <router-view />
    </el-main>

    <OnboardingModal v-model="showOnboarding" />

    <el-dialog v-model="loginVisible" :title="authMode === 'login' ? '登录会议助手' : '注册新账号'"
               width="380px" :close-on-click-modal="false" :show-close="false">
      <el-form label-position="top" @submit.prevent="submitAuth">
        <el-form-item label="用户名"><el-input v-model="authForm.username" autocomplete="username" /></el-form-item>
        <el-form-item v-if="authMode === 'register'" label="显示名称">
          <el-input v-model="authForm.displayName" placeholder="如：张三" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="authForm.password" type="password" show-password autocomplete="current-password"
                    @keyup.enter="submitAuth" />
        </el-form-item>
      </el-form>
      <template #footer>
        <div style="display: flex; justify-content: space-between; width: 100%; align-items: center">
          <el-button link type="primary" @click="authMode = authMode === 'login' ? 'register' : 'login'">
            {{ authMode === 'login' ? '没有账号？注册' : '已有账号？登录' }}
          </el-button>
          <el-button type="primary" :loading="authForm.loading" @click="submitAuth">
            {{ authMode === 'login' ? '登录' : '注册' }}
          </el-button>
        </div>
      </template>
    </el-dialog>
  </el-container>
</template>

<style scoped>
.layout { height: 100%; }
.aside {
  background: #ffffff;
  border-right: 1px solid #e6ecf5;
  display: flex;
  flex-direction: column;
  transition: width 0.2s ease;
  overflow: hidden;
  flex-shrink: 0;
}
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 16px 14px 12px 16px;
}
.aside.collapsed .brand {
  justify-content: center;
  padding: 16px 0 6px;
}
.brand-mark {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: linear-gradient(135deg, #3b6ef5 0%, #6366f1 100%);
  color: #fff;
  font-weight: 800;
  font-size: 16px;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 10px rgba(59, 110, 245, 0.28);
  flex-shrink: 0;
}
.brand-info { min-width: 0; flex: 1; }
.brand-name { font-size: 15.5px; font-weight: 700; color: #0f172a; line-height: 1.25; white-space: nowrap; }
.brand-sub { font-size: 11px; color: #64748b; margin-top: 2px; white-space: nowrap; }
.expand-row { display: flex; justify-content: center; padding-bottom: 6px; }
.collapse-btn {
  width: 28px;
  height: 28px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: #94a3b8;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.15s;
  flex-shrink: 0;
}
.collapse-btn:hover { background: #f1f5f9; color: #334155; }
.nav-menu { flex: 1; border-right: none !important; padding: 4px 0; width: 100% !important; }
.nav-menu :deep(.el-menu-item) {
  height: 38px;
  line-height: 38px;
  margin: 2px 10px;
  padding: 0 12px !important;
  border-radius: 8px;
  color: #475569;
  font-size: 13.5px;
  font-weight: 500;
  transition: background 0.15s, color 0.15s;
}
.aside.collapsed .nav-menu :deep(.el-menu-item) {
  margin: 3px 10px;
  padding: 0 !important;
  justify-content: center;
}
.aside.collapsed .nav-menu :deep(.el-menu-tooltip__trigger) {
  padding: 0 !important;
  justify-content: center;
}
.nav-menu :deep(.el-menu-item:hover) {
  background: #f1f5f9;
  color: #0f172a;
}
.nav-menu :deep(.el-menu-item.is-active) {
  background: #eff4ff;
  color: #2554d9;
  font-weight: 600;
}
.nav-menu :deep(.el-icon) {
  font-size: 16px;
  margin-right: 9px;
}
.aside.collapsed .nav-menu :deep(.el-icon) {
  margin-right: 0;
}
.nav-group {
  padding: 10px 22px 4px;
  font-size: 11px;
  font-weight: 600;
  color: #94a3b8;
  letter-spacing: 0.6px;
  white-space: nowrap;
}
.nav-divider { height: 1px; background: #f1f5f9; margin: 10px 14px 4px; }
.aside-foot { padding: 10px 12px; border-top: 1px solid #f1f5f9; }
.guide-btn {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border: 1px solid #e6ecf5;
  border-radius: 8px;
  background: #f8fafc;
  color: #475569;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.15s;
}
.guide-btn.iconOnly {
  justify-content: center;
  padding: 8px 0;
}
.guide-btn:hover {
  border-color: #c5d6fc;
  background: #eff4ff;
  color: #2554d9;
}
.user-box { padding: 10px 16px; border-top: 1px solid #f1f5f9; display: flex; align-items: center; justify-content: space-between; }
.aside.collapsed .user-box { justify-content: center; padding: 10px 0; }
.user-name { font-size: 13px; color: #475569; font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.main { padding: 24px 32px; overflow-y: auto; }
.main-workspace { padding: 16px 24px 0; overflow: hidden; display: flex; flex-direction: column; }
@media (max-width: 1024px) {
  .main-workspace { padding: 16px; overflow-y: auto; display: block; }
}
</style>
