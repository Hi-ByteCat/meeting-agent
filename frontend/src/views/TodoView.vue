<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlarmClock, ArrowRight, Bell, Calendar, Delete, Edit, Plus, Search, Setting, User,
} from '@element-plus/icons-vue'
import { api, type Meeting, type Ref, type Reminder, type Todo, type WebhookChannel } from '../api'
import { formatDateTime, formatMs, speakerLabel } from '../utils'

const router = useRouter()
const tab = ref<'todos' | 'reminders'>('todos')
const groupByMeeting = ref(true)
const drawerOpen = ref(false)
const filter = reactive({ status: 'OPEN', owner: '', meetingId: null as number | null })
const todos = ref<Todo[]>([])
const reminders = ref<Reminder[]>([])
const webhooks = ref<WebhookChannel[]>([])
const meetings = ref<Meeting[]>([])
const loading = ref(false)

const REMINDER_TEXT = { PENDING: '待发送', SENT: '已发送', CANCELLED: '已取消' } as const
const PROVIDER_TEXT: Record<WebhookChannel['provider'], string> = {
  FEISHU: '飞书', DINGTALK: '钉钉', WECOM: '企业微信', CUSTOM: '自定义',
}

const pendingReminderCount = computed(() => reminders.value.filter((r) => r.status === 'PENDING').length)
const enabledWebhookCount = computed(() => webhooks.value.filter((w) => w.enabled).length)

interface TodoGroup {
  key: string
  meetingId: number | null
  title: string
  items: Todo[]
  openCount: number
}

const todoGroups = computed<TodoGroup[]>(() => {
  const map = new Map<string, TodoGroup>()
  for (const t of todos.value) {
    const key = t.meetingId != null ? `m-${t.meetingId}` : 'standalone'
    let g = map.get(key)
    if (!g) {
      g = {
        key,
        meetingId: t.meetingId,
        title: t.meetingTitle || '日常待办（未关联会议）',
        items: [],
        openCount: 0,
      }
      map.set(key, g)
    }
    g.items.push(t)
    if (t.status !== 'DONE') g.openCount++
  }
  return [...map.values()]
})

async function loadTodos() {
  loading.value = true
  try {
    todos.value = await api.todos({ status: filter.status, owner: filter.owner.trim(), meetingId: filter.meetingId })
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    loading.value = false
  }
}

async function loadReminders() {
  try {
    reminders.value = await api.reminders()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

async function loadWebhooks() {
  try {
    webhooks.value = await api.webhooks()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

// 待办操作
async function toggle(t: Todo, done: boolean) {
  try {
    const updated = await api.setTodoStatus(t.id, done ? 'DONE' : 'OPEN')
    t.status = updated.status
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

async function remove(t: Todo) {
  await ElMessageBox.confirm(`删除待办「${t.task}」？`, '确认删除', { type: 'warning' })
  try {
    await api.deleteTodo(t.id)
    loadTodos()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

const form = reactive({ visible: false, task: '', owner: '', due: '', meetingId: null as number | null, loading: false })
async function create() {
  if (!form.task.trim()) {
    ElMessage.warning('请填写待办事项')
    return
  }
  form.loading = true
  try {
    await api.createTodo({
      task: form.task.trim(),
      owner: form.owner.trim() || undefined,
      due: form.due.trim() || undefined,
      meetingId: form.meetingId,
    })
    form.visible = false
    Object.assign(form, { task: '', owner: '', due: '', meetingId: null })
    ElMessage.success('已新建待办')
    loadTodos()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    form.loading = false
  }
}

const editDlg = reactive({ visible: false, id: 0, task: '', owner: '', due: '', loading: false })
function openEdit(t: Todo) {
  editDlg.id = t.id
  editDlg.task = t.task
  editDlg.owner = t.owner ?? ''
  editDlg.due = t.due ?? ''
  editDlg.visible = true
}
async function saveEdit() {
  if (!editDlg.task.trim()) {
    ElMessage.warning('请填写待办事项')
    return
  }
  editDlg.loading = true
  try {
    await api.updateTodo(editDlg.id, { task: editDlg.task.trim(), owner: editDlg.owner.trim(), due: editDlg.due.trim() })
    editDlg.visible = false
    ElMessage.success('待办已更新')
    loadTodos()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    editDlg.loading = false
  }
}

// 手动新建提醒（也支持从某条待办一键定时）
const remDlg = reactive({ visible: false, content: '', remindAt: '', todoId: null as number | null, loading: false })

function fmtLocalDateTime(d: Date) {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function setPresetTime(kind: '10m' | '1h' | 'tom9') {
  const d = new Date()
  if (kind === '10m') d.setMinutes(d.getMinutes() + 10)
  else if (kind === '1h') d.setHours(d.getHours() + 1)
  else {
    d.setDate(d.getDate() + 1)
    d.setHours(9, 0, 0, 0)
  }
  remDlg.remindAt = fmtLocalDateTime(d)
}

function openCreateReminder(fromTodo?: Todo) {
  remDlg.content = fromTodo ? fromTodo.task : ''
  remDlg.todoId = fromTodo ? fromTodo.id : null
  setPresetTime('1h')
  remDlg.visible = true
}

async function submitReminder() {
  if (!remDlg.content.trim() || !remDlg.remindAt.trim()) {
    ElMessage.warning('请填写提醒内容和提醒时间')
    return
  }
  remDlg.loading = true
  try {
    await api.createReminder({
      content: remDlg.content.trim(),
      remindAt: remDlg.remindAt.trim(),
      todoId: remDlg.todoId,
    })
    remDlg.visible = false
    ElMessage.success('已设置提醒')
    await loadReminders()
    tab.value = 'reminders'
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    remDlg.loading = false
  }
}

async function cancel(r: Reminder) {
  try {
    await api.cancelReminder(r.id)
    ElMessage.success('已取消提醒')
    loadReminders()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

function exportIcs(r: Reminder) {
  window.open(api.reminderIcsUrl(r.id), '_blank')
}

function reminderDotClass(s: Reminder['status']) {
  if (s === 'PENDING') return 'dot-wait'
  if (s === 'SENT') return 'dot-sent'
  return 'dot-cancel'
}

function formatRefSpeakers(refs?: Ref[]) {
  if (!refs?.length) return ''
  const names = [...new Set(refs.map((r) => speakerLabel(r.speaker, r.speakerName)))]
  return names.join('、')
}

function formatRefQuote(refs?: Ref[]) {
  if (!refs?.length) return ''
  const joined = refs.map((r) => r.text.trim()).filter(Boolean).join(' ')
  return joined.length > 96 ? joined.slice(0, 96) + '…' : joined
}

function openRef(meetingId: number | null, ref: Ref) {
  if (meetingId == null) return
  router.push({ path: `/meetings/${meetingId}`, query: { t: ref.startMs, seq: ref.seq } })
}

// 群消息推送（抽屉）
const whDlg = reactive({
  visible: false, name: '', provider: 'FEISHU' as WebhookChannel['provider'], url: '', secret: '', loading: false,
})
async function createWebhook() {
  if (!whDlg.name.trim() || !whDlg.url.trim()) {
    ElMessage.warning('请填写名称和群机器人地址')
    return
  }
  whDlg.loading = true
  try {
    await api.createWebhook({
      name: whDlg.name.trim(),
      provider: whDlg.provider,
      url: whDlg.url.trim(),
      secret: whDlg.secret.trim() || undefined,
    })
    whDlg.visible = false
    Object.assign(whDlg, { name: '', provider: 'FEISHU', url: '', secret: '' })
    ElMessage.success('已添加群消息推送')
    loadWebhooks()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    whDlg.loading = false
  }
}
async function toggleWebhook(w: WebhookChannel, enabled: boolean) {
  try {
    await api.updateWebhook(w.id, { enabled })
    w.enabled = enabled
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}
async function testWebhook(w: WebhookChannel) {
  try {
    await api.testWebhook(w.id)
    ElMessage.success(`已向「${w.name}」发送测试消息`)
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}
async function deleteWebhook(w: WebhookChannel) {
  await ElMessageBox.confirm(`删除群推送「${w.name}」？`, '确认删除', { type: 'warning' })
  try {
    await api.deleteWebhook(w.id)
    loadWebhooks()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

onMounted(async () => {
  window.addEventListener('reminder-sent', loadReminders)
  loadTodos()
  loadReminders()
  loadWebhooks()
  try {
    meetings.value = (await api.meetings(1, 100)).records
  } catch {
    // 忽略
  }
})
onUnmounted(() => window.removeEventListener('reminder-sent', loadReminders))
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>待办与提醒</h2>
        <div class="muted" style="margin-top: 4px">集中跟进各场会议分配的任务与定时提醒，到期自动弹窗或发群消息</div>
      </div>
      <div class="head-actions">
        <el-button plain :icon="Setting" @click="drawerOpen = true">
          群推送设置
          <span v-if="enabledWebhookCount" class="wh-badge">{{ enabledWebhookCount }}</span>
        </el-button>
        <el-button v-if="tab === 'todos'" type="primary" :icon="Plus" @click="form.visible = true">新建待办</el-button>
        <el-button v-else type="primary" :icon="Plus" @click="openCreateReminder()">新建提醒</el-button>
      </div>
    </div>

    <!-- 胶囊主切换条 -->
    <div class="top-bar">
      <div class="seg-tabs">
        <button type="button" class="seg-tab" :class="{ active: tab === 'todos' }" @click="tab = 'todos'">
          待办事项 <span>{{ todos.length }}</span>
        </button>
        <button type="button" class="seg-tab" :class="{ active: tab === 'reminders' }" @click="tab = 'reminders'">
          日程提醒 <span>{{ pendingReminderCount }}</span>
        </button>
      </div>

      <!-- 待办筛选条（与切换条齐平，清爽单行） -->
      <div v-if="tab === 'todos'" class="todo-filters">
        <el-radio-group v-model="filter.status" size="small" @change="loadTodos">
          <el-radio-button value="OPEN">未完成</el-radio-button>
          <el-radio-button value="DONE">已完成</el-radio-button>
          <el-radio-button value="">全部</el-radio-button>
        </el-radio-group>
        <el-input v-model="filter.owner" size="small" placeholder="搜负责人…" clearable :prefix-icon="Search"
                  style="width: 140px" @keyup.enter="loadTodos" @clear="loadTodos" />
        <el-select v-model="filter.meetingId" size="small" placeholder="全部会议" clearable style="width: 200px" @change="loadTodos">
          <el-option v-for="m in meetings" :key="m.id" :label="m.title" :value="m.id" />
        </el-select>
        <el-switch v-model="groupByMeeting" size="small" active-text="按会议分组" />
      </div>
    </div>

    <!-- 视图 1：待办事项 -->
    <template v-if="tab === 'todos'">
      <div v-if="loading && !todos.length" class="list-card" style="padding: 20px">
        <el-skeleton animated :rows="3" />
      </div>
      <div v-else-if="!todos.length" class="empty-card">
        <div class="muted" style="font-size: 14px; margin-bottom: 12px">
          {{ filter.status === 'OPEN' ? '当前没有未完成的待办事项' : '没有符合条件的待办事项' }}
        </div>
        <el-button type="primary" plain :icon="Plus" @click="form.visible = true">新建一条待办</el-button>
      </div>

      <!-- 按会议分组视图 -->
      <div v-else-if="groupByMeeting" class="group-stack" v-loading="loading">
        <div v-for="g in todoGroups" :key="g.key" class="list-card">
          <div class="group-head">
            <div class="group-title-wrap">
              <span class="group-title" :class="{ clickable: g.meetingId != null }"
                    @click="g.meetingId != null && router.push(`/meetings/${g.meetingId}`)">
                {{ g.title }}
              </span>
              <el-icon v-if="g.meetingId != null" class="group-arrow"><ArrowRight /></el-icon>
            </div>
            <span class="group-count">{{ g.items.length }} 项</span>
          </div>

          <div v-for="row in g.items" :key="row.id" class="task-row" :class="{ isDone: row.status === 'DONE' }">
            <el-checkbox :model-value="row.status === 'DONE'" @change="(v: unknown) => toggle(row, !!v)" />
            <div class="task-main">
              <div class="task-title">{{ row.task }}</div>
              <div v-if="row.refs?.length" class="task-context">
                <span class="ctx-who">{{ formatRefSpeakers(row.refs) }}</span>
                <span class="ctx-quote">「{{ formatRefQuote(row.refs) }}」</span>
                <button v-if="row.meetingId != null" type="button" class="ctx-play"
                        @click="openRef(row.meetingId, row.refs[0])">
                  ▶ {{ formatMs(row.refs[0].startMs) }} 回听原声
                </button>
              </div>
              <div class="task-meta">
                <span v-if="row.owner" class="meta-pill"><el-icon><User /></el-icon>{{ row.owner }}</span>
                <span v-if="row.due" class="meta-pill due"><el-icon><Calendar /></el-icon>截止 {{ row.due }}</span>
                <span v-if="row.source !== 'SUMMARY'" class="meta-pill manual">手动/助理</span>
                <button v-if="!row.owner && !row.due && row.status !== 'DONE'" type="button" class="assign-hint"
                        @click="openEdit(row)">
                  + 补充负责人/截止时间
                </button>
              </div>
            </div>
            <div class="task-actions">
              <el-tooltip content="为这条待办定个定时提醒" placement="top">
                <el-button link size="small" type="primary" :icon="AlarmClock" @click="openCreateReminder(row)" />
              </el-tooltip>
              <el-button link size="small" type="primary" :icon="Edit" title="编辑" @click="openEdit(row)" />
              <el-button link size="small" type="danger" :icon="Delete" title="删除" @click="remove(row)" />
            </div>
          </div>
        </div>
      </div>

      <!-- 平铺视图 -->
      <div v-else class="list-card" v-loading="loading">
        <div v-for="row in todos" :key="row.id" class="task-row" :class="{ isDone: row.status === 'DONE' }">
          <el-checkbox :model-value="row.status === 'DONE'" @change="(v: unknown) => toggle(row, !!v)" />
          <div class="task-main">
            <div class="task-title">{{ row.task }}</div>
            <div v-if="row.refs?.length" class="task-context">
              <span class="ctx-who">{{ formatRefSpeakers(row.refs) }}</span>
              <span class="ctx-quote">「{{ formatRefQuote(row.refs) }}」</span>
              <button v-if="row.meetingId != null" type="button" class="ctx-play"
                      @click="openRef(row.meetingId, row.refs[0])">
                ▶ {{ formatMs(row.refs[0].startMs) }} 回听原声
              </button>
            </div>
            <div class="task-meta">
              <span v-if="row.owner" class="meta-pill"><el-icon><User /></el-icon>{{ row.owner }}</span>
              <span v-if="row.due" class="meta-pill due"><el-icon><Calendar /></el-icon>截止 {{ row.due }}</span>
              <button v-if="row.meetingId" type="button" class="meeting-link" @click="router.push(`/meetings/${row.meetingId}`)">
                来自：{{ row.meetingTitle }}
              </button>
              <span v-if="row.source !== 'SUMMARY'" class="meta-pill manual">手动/助理</span>
            </div>
          </div>
          <div class="task-actions">
            <el-tooltip content="为这条待办定个定时提醒" placement="top">
              <el-button link size="small" type="primary" :icon="AlarmClock" @click="openCreateReminder(row)" />
            </el-tooltip>
            <el-button link size="small" type="primary" :icon="Edit" title="编辑" @click="openEdit(row)" />
            <el-button link size="small" type="danger" :icon="Delete" title="删除" @click="remove(row)" />
          </div>
        </div>
      </div>
    </template>

    <!-- 视图 2：日程提醒 -->
    <template v-else>
      <div v-if="!reminders.length" class="empty-card">
        <div class="empty-icon"><el-icon><Bell /></el-icon></div>
        <div class="empty-title">还没有设置定时提醒</div>
        <div class="muted" style="margin-bottom: 16px">可以点下方按钮直接新建，或在「AI 助理」里直接说“明天上午 9 点提醒我……”</div>
        <div style="display: flex; gap: 10px; justify-content: center">
          <el-button type="primary" :icon="Plus" @click="openCreateReminder()">新建提醒</el-button>
          <el-button plain @click="router.push('/agent')">去 AI 助理说话定提醒</el-button>
        </div>
      </div>
      <div v-else class="list-card">
        <div v-for="r in reminders" :key="r.id" class="rem-row" :class="{ mutedRow: r.status !== 'PENDING' }">
          <div class="rem-time-box">
            <div class="rem-date">{{ r.remindAt.slice(5, 10) }}</div>
            <div class="rem-clock">{{ r.remindAt.slice(11, 16) }}</div>
          </div>
          <div class="rem-main">
            <div class="rem-content">{{ r.content }}</div>
            <div class="rem-sub">
              <span class="status-pill" :class="reminderDotClass(r.status)">
                <i class="s-dot" />{{ REMINDER_TEXT[r.status] }}
              </span>
              <span v-if="r.sentAt" class="muted" style="font-size: 12px">发送于 {{ formatDateTime(r.sentAt) }}</span>
            </div>
          </div>
          <div class="rem-actions">
            <el-button link type="primary" size="small" @click="exportIcs(r)">加入日历 (.ics)</el-button>
            <el-button v-if="r.status === 'PENDING'" link type="danger" size="small" @click="cancel(r)">取消</el-button>
          </div>
        </div>
      </div>
    </template>

    <!-- 群消息推送设置抽屉 -->
    <el-drawer v-model="drawerOpen" title="群消息推送设置" size="480px">
      <div class="muted" style="margin-bottom: 14px; line-height: 1.6">
        配置飞书、钉钉或企业微信群机器人后，定时提醒到点会自动推送到对应工作群，关掉网页也能收到。
      </div>
      <el-button type="primary" :icon="Plus" style="margin-bottom: 14px" @click="whDlg.visible = true">添加工作群机器人</el-button>

      <div v-if="!webhooks.length" class="empty-card" style="padding: 28px 16px">
        <div class="muted">还没有配置工作群推送</div>
      </div>
      <div v-else class="wh-list">
        <div v-for="w in webhooks" :key="w.id" class="wh-card">
          <div class="wh-top">
            <div style="display: flex; align-items: center; gap: 8px; min-width: 0">
              <b>{{ w.name }}</b>
              <el-tag size="small" type="primary" effect="light">{{ PROVIDER_TEXT[w.provider] }}</el-tag>
            </div>
            <el-switch :model-value="w.enabled" size="small" @change="(v: unknown) => toggleWebhook(w, !!v)" />
          </div>
          <div class="wh-url">{{ w.url }}</div>
          <div class="wh-foot">
            <el-button link type="primary" size="small" @click="testWebhook(w)">发测试消息</el-button>
            <el-button link type="danger" size="small" @click="deleteWebhook(w)">删除</el-button>
          </div>
        </div>
      </div>
    </el-drawer>

    <!-- 新建待办 -->
    <el-dialog v-model="form.visible" title="新建待办" width="480px">
      <el-form label-width="80px">
        <el-form-item label="事项" required><el-input v-model="form.task" maxlength="500" placeholder="写清具体要做的事情" /></el-form-item>
        <el-form-item label="负责人"><el-input v-model="form.owner" maxlength="100" placeholder="如：小王、行政部" /></el-form-item>
        <el-form-item label="截止时间"><el-input v-model="form.due" maxlength="100" placeholder="如：下周五、1 月 5 日前" /></el-form-item>
        <el-form-item label="关联会议">
          <el-select v-model="form.meetingId" placeholder="不关联（归入日常待办）" clearable style="width: 100%">
            <el-option v-for="m in meetings" :key="m.id" :label="m.title" :value="m.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="form.visible = false">取消</el-button>
        <el-button type="primary" :loading="form.loading" @click="create">保存</el-button>
      </template>
    </el-dialog>

    <!-- 编辑待办 -->
    <el-dialog v-model="editDlg.visible" title="编辑待办" width="480px">
      <el-form label-width="80px">
        <el-form-item label="事项" required><el-input v-model="editDlg.task" maxlength="500" /></el-form-item>
        <el-form-item label="负责人"><el-input v-model="editDlg.owner" maxlength="100" placeholder="如：小王、行政部" /></el-form-item>
        <el-form-item label="截止时间"><el-input v-model="editDlg.due" maxlength="100" placeholder="如：下周五" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="editDlg.loading" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 新建提醒 -->
    <el-dialog v-model="remDlg.visible" title="新建定时提醒" width="480px">
      <el-form label-width="80px">
        <el-form-item label="提醒内容" required>
          <el-input v-model="remDlg.content" maxlength="500" placeholder="例如：确认新办公室考察清单并反馈给领导" />
        </el-form-item>
        <el-form-item label="提醒时间" required>
          <el-date-picker v-model="remDlg.remindAt" type="datetime" format="YYYY-MM-DD HH:mm"
                          value-format="YYYY-MM-DD HH:mm" placeholder="选择日期和时间" style="width: 100%" />
          <div class="preset-row">
            <span class="muted" style="font-size: 12px">快捷：</span>
            <button type="button" class="preset-chip" @click="setPresetTime('10m')">10 分钟后</button>
            <button type="button" class="preset-chip" @click="setPresetTime('1h')">1 小时后</button>
            <button type="button" class="preset-chip" @click="setPresetTime('tom9')">明天上午 9 点</button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="remDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="remDlg.loading" @click="submitReminder">保存提醒</el-button>
      </template>
    </el-dialog>

    <!-- 添加群消息推送 -->
    <el-dialog v-model="whDlg.visible" title="添加群消息推送" width="500px">
      <el-form label-width="96px">
        <el-form-item label="名称" required><el-input v-model="whDlg.name" maxlength="64" placeholder="如：项目群飞书机器人" /></el-form-item>
        <el-form-item label="平台">
          <el-select v-model="whDlg.provider" style="width: 100%">
            <el-option label="飞书群机器人" value="FEISHU" />
            <el-option label="钉钉群机器人" value="DINGTALK" />
            <el-option label="企业微信群机器人" value="WECOM" />
            <el-option label="自定义接口（Webhook）" value="CUSTOM" />
          </el-select>
        </el-form-item>
        <el-form-item label="机器人地址" required><el-input v-model="whDlg.url" maxlength="500" placeholder="粘贴群机器人提供的推送地址" /></el-form-item>
        <el-form-item label="安全密钥"><el-input v-model="whDlg.secret" maxlength="200" placeholder="可选（机器人开启加签校验时填写）" show-password /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="whDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="whDlg.loading" @click="createWebhook">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.head-actions { display: flex; align-items: center; gap: 8px; }
.wh-badge {
  display: inline-flex; align-items: center; justify-content: center;
  min-width: 17px; height: 17px; padding: 0 5px; margin-left: 6px;
  border-radius: 999px; background: #10b981; color: #fff; font-size: 11px; font-weight: 700;
}

.top-bar {
  display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap;
  margin-bottom: 14px;
}
.seg-tabs { display: inline-flex; background: #e9eef7; padding: 3px; border-radius: 9px; gap: 2px; }
.seg-tab {
  border: none; background: transparent; padding: 6px 14px; border-radius: 7px;
  font-size: 13.5px; font-weight: 600; color: #64748b; cursor: pointer;
  display: inline-flex; align-items: center; gap: 6px; transition: all 0.14s;
}
.seg-tab span { font-size: 11.5px; color: #94a3b8; font-weight: 600; }
.seg-tab.active { background: #ffffff; color: #0f172a; box-shadow: 0 1px 3px rgba(15, 23, 42, 0.08); }
.seg-tab.active span { color: #3b6ef5; }

.todo-filters { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }

.group-stack { display: flex; flex-direction: column; gap: 14px; }
.list-card {
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 12px;
  box-shadow: var(--shadow-card); overflow: hidden;
}
.group-head {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  padding: 11px 18px; background: #f8fafc; border-bottom: 1px solid #eef2f7;
}
.group-title-wrap { display: inline-flex; align-items: center; gap: 6px; min-width: 0; }
.group-title {
  font-size: 13.5px; font-weight: 700; color: #1e293b;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.group-title.clickable { cursor: pointer; }
.group-title.clickable:hover { color: #3b6ef5; }
.group-arrow { color: #94a3b8; font-size: 13px; flex-shrink: 0; }
.group-count { font-size: 12px; color: #64748b; background: #eef2f7; padding: 1px 8px; border-radius: 999px; flex-shrink: 0; }

.task-row {
  display: flex; align-items: flex-start; gap: 12px;
  padding: 13px 18px; border-bottom: 1px solid #f1f5f9; transition: background 0.14s;
}
.task-row:last-child { border-bottom: none; }
.task-row:hover { background: #f8faff; }
.task-row.isDone { opacity: 0.6; }
.task-row.isDone .task-title { text-decoration: line-through; color: #94a3b8; }

.task-main { flex: 1; min-width: 0; }
.task-title { font-size: 14.5px; color: #0f172a; line-height: 1.5; font-weight: 500; }
.task-context {
  display: flex; align-items: baseline; gap: 6px; flex-wrap: wrap;
  margin-top: 6px; padding: 6px 10px; border-radius: 7px;
  background: #f8fafc; border-left: 2.5px solid #cbd5e1;
  font-size: 12.5px; line-height: 1.55; color: #64748b;
}
.ctx-who { font-weight: 600; color: #475569; flex-shrink: 0; }
.ctx-quote { color: #64748b; }
.ctx-play {
  border: none; background: #eff4ff; color: #2554d9; font-size: 11.5px; font-weight: 600;
  padding: 1px 8px; border-radius: 999px; cursor: pointer; white-space: nowrap; transition: all 0.14s;
}
.ctx-play:hover { background: #3b6ef5; color: #fff; }
.task-meta { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-top: 6px; }
.meta-pill {
  display: inline-flex; align-items: center; gap: 4px;
  font-size: 12px; color: #475569; background: #f1f5f9; padding: 2px 8px; border-radius: 999px;
}
.meta-pill.due { background: #fef3c7; color: #92400e; }
.meta-pill.manual { background: #eff4ff; color: #2554d9; }
.meeting-link {
  border: none; background: transparent; padding: 0; color: #3b6ef5; font-size: 12px; cursor: pointer;
}
.meeting-link:hover { text-decoration: underline; }
.assign-hint {
  border: 1px dashed #cbd5e1; background: transparent; color: #94a3b8;
  font-size: 11.5px; padding: 1px 8px; border-radius: 999px; cursor: pointer;
  opacity: 0; transition: all 0.14s;
}
.task-row:hover .assign-hint { opacity: 1; }
.assign-hint:hover { border-color: #3b6ef5; color: #3b6ef5; background: #eff4ff; }

.task-actions {
  display: inline-flex; align-items: center; gap: 2px; flex-shrink: 0;
  opacity: 0.25; transition: opacity 0.14s;
}
.task-row:hover .task-actions { opacity: 1; }

.empty-card {
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 12px;
  padding: 46px 24px; text-align: center; box-shadow: var(--shadow-card);
}
.empty-icon {
  width: 48px; height: 48px; border-radius: 14px; margin: 0 auto 12px;
  background: #eff4ff; color: #3b6ef5; font-size: 22px;
  display: flex; align-items: center; justify-content: center;
}
.empty-title { font-size: 15.5px; font-weight: 700; color: #0f172a; margin-bottom: 6px; }

/* 日程提醒行 */
.rem-row {
  display: flex; align-items: center; gap: 14px;
  padding: 14px 18px; border-bottom: 1px solid #f1f5f9; transition: background 0.14s;
}
.rem-row:last-child { border-bottom: none; }
.rem-row:hover { background: #f8faff; }
.rem-row.mutedRow { opacity: 0.65; }
.rem-time-box {
  width: 68px; padding: 6px 8px; border-radius: 9px; text-align: center; flex-shrink: 0;
  background: #eff4ff; border: 1px solid #dce6fe; font-variant-numeric: tabular-nums;
}
.rem-date { font-size: 11px; color: #64748b; font-weight: 600; }
.rem-clock { font-size: 15px; color: #2554d9; font-weight: 700; line-height: 1.3; }
.rem-main { flex: 1; min-width: 0; }
.rem-content { font-size: 14.5px; font-weight: 500; color: #0f172a; margin-bottom: 5px; }
.rem-sub { display: flex; align-items: center; gap: 10px; }
.rem-actions { display: flex; align-items: center; gap: 4px; flex-shrink: 0; }

.status-pill {
  display: inline-flex; align-items: center; gap: 5px;
  font-size: 11.5px; font-weight: 500; padding: 2px 8px; border-radius: 999px;
}
.s-dot { width: 6px; height: 6px; border-radius: 50%; display: inline-block; }
.dot-wait { background: #fffbeb; color: #b45309; }
.dot-wait .s-dot { background: #f59e0b; }
.dot-sent { background: #ecfdf5; color: #047857; }
.dot-sent .s-dot { background: #10b981; }
.dot-cancel { background: #f1f5f9; color: #64748b; }
.dot-cancel .s-dot { background: #94a3b8; }

.preset-row { display: flex; align-items: center; gap: 6px; margin-top: 8px; flex-wrap: wrap; }
.preset-chip {
  border: 1px solid #e2e8f0; background: #f8fafc; color: #475569;
  font-size: 12px; padding: 2px 9px; border-radius: 999px; cursor: pointer;
}
.preset-chip:hover { border-color: #3b6ef5; background: #eff4ff; color: #2554d9; }

.wh-list { display: flex; flex-direction: column; gap: 10px; }
.wh-card { border: 1px solid #e6ecf5; border-radius: 10px; padding: 12px 14px; background: #fafcff; }
.wh-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 6px; }
.wh-url { font-size: 12px; color: #64748b; word-break: break-all; margin-bottom: 8px; }
.wh-foot { display: flex; justify-content: flex-end; gap: 8px; border-top: 1px solid #f1f5f9; padding-top: 6px; }
</style>
