<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, Close, Delete, Loading, Plus, Promotion, VideoPause } from '@element-plus/icons-vue'
import {
  api, openPostStream,
  type AgentConversation, type AgentReply, type AgentStep, type PendingAction,
} from '../api'
import { formatDateTime, renderMarkdown } from '../utils'

interface Turn {
  role: 'user' | 'assistant'
  text: string
  steps: AgentStep[]
  actions: PendingAction[]
  running: string | null
  meta?: string
  error?: boolean
}

const STORAGE_KEY = 'meeting-agent:conversation'
const EXAMPLES = ['最近开了哪些会？', '还有哪些未完成的待办？', '帮我对比最近两场会议的主要结论', '明天上午 9 点提醒我发周报']
const TOOL_TEXT: Record<string, string> = {
  list_meetings: '查看了会议列表',
  get_meeting_summary: '阅读了会议纪要',
  search_meeting_content: '搜索了会议内容',
  list_todos: '查看了待办事项',
  create_todo: '新建待办',
  update_todo_status: '修改待办状态',
  create_reminder: '设置提醒',
}

const conversations = ref<AgentConversation[]>([])
const turns = ref<Turn[]>([])
const input = ref('')
const busy = ref(false)
const requireApproval = ref(true)
const conversationId = ref<string | null>(localStorage.getItem(STORAGE_KEY))
const box = ref<HTMLElement | null>(null)
let close: (() => void) | null = null

const scroll = () => nextTick(() => box.value?.scrollTo({ top: box.value.scrollHeight, behavior: 'smooth' }))
const pretty = (s: string) => {
  try {
    return JSON.stringify(JSON.parse(s), null, 2)
  } catch {
    return s
  }
}

async function loadConversations() {
  try {
    conversations.value = await api.agentConversations()
  } catch {
    // 忽略
  }
}

async function selectConversation(cid: string) {
  if (busy.value) return
  conversationId.value = cid
  localStorage.setItem(STORAGE_KEY, cid)
  try {
    const [history, acts] = await Promise.all([
      api.agentHistory(cid),
      api.agentActions(cid).catch(() => []),
    ])
    turns.value = history.map((h) => ({
      role: h.role === 'user' ? 'user' : 'assistant',
      text: h.text,
      steps: [],
      actions: [],
      running: null,
    }))
    // 将未处理的待审批操作挂到最后一条助手消息上，方便继续确认
    const pending = acts.filter((a) => a.status === 'PENDING')
    if (pending.length && turns.value.length) {
      const last = turns.value[turns.value.length - 1]
      if (last.role === 'assistant') last.actions = pending
    }
    scroll()
  } catch {
    turns.value = []
  }
}

function startNewConversation() {
  if (busy.value) return
  localStorage.removeItem(STORAGE_KEY)
  conversationId.value = null
  turns.value = []
}

async function deleteConversation(cid: string) {
  await ElMessageBox.confirm('删除这个对话及其记忆？', '删除对话', { type: 'warning' })
  try {
    await api.agentClear(cid)
    if (conversationId.value === cid) {
      startNewConversation()
    }
    await loadConversations()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

function send(text?: string) {
  const message = (text ?? input.value).trim()
  if (!message || busy.value) return
  input.value = ''
  turns.value.push({ role: 'user', text: message, steps: [], actions: [], running: null })
  const turn: Turn = { role: 'assistant', text: '', steps: [], actions: [], running: null }
  turns.value.push(turn)
  const t = turns.value[turns.value.length - 1]
  busy.value = true
  scroll()

  close = openPostStream('/api/agent/chat/stream', {
    conversationId: conversationId.value,
    message,
    requireApproval: requireApproval.value,
  }, {
    tool_start: (d) => {
      t.running = JSON.parse(d).tool
      scroll()
    },
    tool_end: (d) => {
      t.steps.push(JSON.parse(d))
      t.running = null
      scroll()
    },
    pending_action: (d) => {
      const act = JSON.parse(d) as PendingAction
      if (!t.actions.some((x) => x.id === act.id)) {
        t.actions.push(act)
      }
      scroll()
    },
    answer: (d) => {
      const r = JSON.parse(d) as AgentReply
      t.text = r.answer
      if (r.pendingActions?.length) {
        for (const a of r.pendingActions) {
          if (!t.actions.some((x) => x.id === a.id)) t.actions.push(a)
        }
      }
      t.meta = `用时 ${(r.elapsedMs / 1000).toFixed(1)} 秒` +
        (r.steps.length ? ` · 查阅了 ${r.steps.length} 项资料` : '') +
        (r.stepLimitReached ? ' · 已达查阅上限' : '')
      conversationId.value = r.conversationId
      localStorage.setItem(STORAGE_KEY, r.conversationId)
      loadConversations()
      scroll()
    },
    error: (m) => {
      t.text = m
      t.error = true
      t.running = null
      busy.value = false
    },
    done: () => {
      busy.value = false
      t.running = null
    },
  }, (m) => {
    t.text = m
    t.error = true
    t.running = null
    busy.value = false
  })
}

function stopSend() {
  close?.()
  busy.value = false
  const last = turns.value[turns.value.length - 1]
  if (last && last.role === 'assistant') {
    last.running = null
    if (!last.text) last.text = '（已停止生成）'
  }
}

async function handleApprove(action: PendingAction) {
  try {
    const updated = await api.approveAction(action.id)
    Object.assign(action, updated)
    ElMessage.success(updated.resultText || '操作已执行')
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

async function handleReject(action: PendingAction) {
  try {
    const updated = await api.rejectAction(action.id)
    Object.assign(action, updated)
    ElMessage.info('已拒绝执行')
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

onMounted(async () => {
  await loadConversations()
  if (conversationId.value) {
    await selectConversation(conversationId.value)
  }
})
onUnmounted(() => close?.())
</script>

<template>
  <div class="agent-shell">
    <aside class="conv-sidebar">
      <el-button type="primary" :icon="Plus" style="width: 100%; margin-bottom: 10px" :disabled="busy"
                 @click="startNewConversation">
        新建对话
      </el-button>
      <div class="conv-list">
        <div v-for="c in conversations" :key="c.id" class="conv-item" :class="{ active: c.id === conversationId }"
             @click="selectConversation(c.id)">
          <div class="conv-title">{{ c.title }}</div>
          <div class="conv-foot">
            <span class="muted" style="font-size: 11px">{{ formatDateTime(c.updatedAt) }}</span>
            <el-button link size="small" type="danger" :icon="Delete" class="conv-del"
                       @click.stop="deleteConversation(c.id)" />
          </div>
        </div>
        <div v-if="!conversations.length" class="muted" style="text-align: center; padding: 20px 0; font-size: 12px">
          暂无历史对话
        </div>
      </div>
    </aside>

    <div class="page agent">
      <div class="page-header">
        <div>
          <h2 style="margin: 0">AI 助理</h2>
          <div class="muted" style="margin-top: 2px">像助理一样帮你跨会议总结对比、查待办、建任务和定提醒</div>
        </div>
        <div style="display: flex; align-items: center; gap: 12px">
          <el-tooltip content="开启后，新建待办、标记完成或定提醒前，会先弹出确认卡片，由你点击确认后再执行" placement="bottom">
            <el-switch v-model="requireApproval" active-text="修改前先问我" />
          </el-tooltip>
        </div>
      </div>

      <div ref="box" class="chat">
        <div v-if="!turns.length" class="welcome">
          <p>直接告诉我你想了解或安排什么，比如：</p>
          <el-button v-for="e in EXAMPLES" :key="e" round @click="send(e)">{{ e }}</el-button>
        </div>
        <div v-for="(t, i) in turns" :key="i" class="turn" :class="t.role">
          <div class="bubble">
            <el-collapse v-if="t.steps.length" class="steps">
              <el-collapse-item :name="0">
                <template #title>
                  <span class="muted" style="font-size: 12px">
                    已查阅 {{ t.steps.length }} 项资料：{{ t.steps.map((s) => TOOL_TEXT[s.tool] ?? s.tool).join(' → ') }}
                  </span>
                </template>
                <div v-for="(s, j) in t.steps" :key="j" style="margin-bottom: 8px">
                  <div style="display: flex; gap: 8px; align-items: center; margin-bottom: 4px">
                    <el-tag size="small" :type="s.error ? 'danger' : 'success'" effect="plain">
                      {{ TOOL_TEXT[s.tool] ?? s.tool }}
                    </el-tag>
                    <span class="muted" style="font-size: 12px">{{ s.elapsedMs }} ms</span>
                  </div>
                  <pre>{{ pretty(s.arguments) }}</pre>
                  <pre>{{ s.result }}</pre>
                </div>
              </el-collapse-item>
            </el-collapse>

            <div v-if="t.actions.length" class="actions-box">
              <div v-for="act in t.actions" :key="act.id" class="action-card">
                <div class="action-head">
                  <el-tag size="small"
                          :type="act.status === 'PENDING' ? 'warning' : act.status === 'APPROVED' ? 'success' : 'info'">
                    {{ act.status === 'PENDING' ? '待你确认' : act.status === 'APPROVED' ? '已执行' : act.status === 'REJECTED' ? '已取消' : '执行失败' }}
                  </el-tag>
                  <span class="action-summary">{{ act.summary }}</span>
                </div>
                <div v-if="act.resultText" class="muted" style="font-size: 12px; margin-top: 4px">{{ act.resultText }}</div>
                <div v-if="act.status === 'PENDING'" class="action-btns">
                  <el-button size="small" type="primary" :icon="Check" @click="handleApprove(act)">确认执行</el-button>
                  <el-button size="small" :icon="Close" @click="handleReject(act)">取消</el-button>
                </div>
              </div>
            </div>

            <div v-if="t.running" class="muted running">
              <el-icon class="is-loading"><Loading /></el-icon> 正在处理：{{ TOOL_TEXT[t.running] ?? '查阅资料' }}…
            </div>
            <div v-if="t.text && t.role === 'user'" class="pre-wrap">{{ t.text }}</div>
            <div v-else-if="t.text && !t.error" class="md" v-html="renderMarkdown(t.text)" />
            <div v-else-if="t.text" class="pre-wrap err">{{ t.text }}</div>
            <div v-else-if="t.role === 'assistant' && !t.running && busy && i === turns.length - 1" class="muted">思考中…</div>
            <div v-if="t.meta" class="muted meta">{{ t.meta }}</div>
          </div>
        </div>
      </div>

      <div class="input">
        <el-input v-model="input" type="textarea" :autosize="{ minRows: 1, maxRows: 4 }" resize="none" maxlength="2000"
                  placeholder="输入消息，Enter 发送，Shift + Enter 换行" :disabled="busy"
                  @keydown.enter.exact.prevent="send()" />
        <el-button v-if="busy" type="danger" plain :icon="VideoPause" @click="stopSend">停止</el-button>
        <el-button v-else type="primary" :icon="Promotion" @click="send()">发送</el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.agent-shell { display: flex; gap: 18px; height: calc(100vh - 48px); max-width: 1200px; margin: 0 auto; }
.conv-sidebar {
  width: 230px; flex-shrink: 0; display: flex; flex-direction: column;
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 12px;
  padding: 12px; box-shadow: var(--shadow-card);
}
.conv-list { flex: 1; overflow-y: auto; display: flex; flex-direction: column; gap: 4px; }
.conv-item { padding: 9px 11px; border-radius: 8px; cursor: pointer; border: 1px solid transparent; transition: all 0.15s; }
.conv-item:hover { background: #f8fafc; }
.conv-item.active { background: #eff4ff; border-color: #c5d6fc; }
.conv-title { font-size: 13px; font-weight: 500; color: #0f172a; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.conv-foot { display: flex; justify-content: space-between; align-items: center; margin-top: 3px; }
.conv-del { opacity: 0; transition: opacity 0.15s; }
.conv-item:hover .conv-del { opacity: 1; }
.agent { flex: 1; min-width: 0; display: flex; flex-direction: column; height: 100%; }
.chat { flex: 1; overflow-y: auto; padding: 6px 6px 14px; }
.welcome {
  text-align: center; color: #475569; margin: 48px auto 0; max-width: 600px;
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 14px; padding: 28px 24px;
  box-shadow: var(--shadow-card);
}
.welcome p { margin: 0 0 14px; font-size: 15px; font-weight: 500; color: #0f172a; }
.welcome .el-button { margin: 5px; }
.turn { display: flex; margin: 12px 0; }
.turn.user { justify-content: flex-end; }
.bubble {
  max-width: 82%; padding: 12px 16px; border-radius: 14px;
  background: #ffffff; border: 1px solid #e6ecf5; box-shadow: 0 1px 3px rgba(15, 23, 42, 0.04);
  line-height: 1.7; color: #1e293b;
}
.user .bubble {
  background: linear-gradient(135deg, #3b6ef5 0%, #4f46e5 100%);
  color: #fff; border: none; box-shadow: 0 4px 12px rgba(59, 110, 245, 0.22);
}
.steps { margin-bottom: 10px; border: none; background: #f8fafc; border-radius: 8px; padding: 0 10px; }
.steps :deep(.el-collapse-item__header) { gap: 8px; height: 34px; background: transparent; border: none; }
.steps :deep(.el-collapse-item__wrap) { background: transparent; border: none; }
.actions-box { display: flex; flex-direction: column; gap: 8px; margin-bottom: 10px; }
.action-card { border: 1px solid #fcd34d; background: #fffbeb; border-radius: 10px; padding: 10px 12px; }
.action-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.action-summary { font-weight: 600; font-size: 13.5px; color: #0f172a; }
.action-btns { display: flex; gap: 8px; margin-top: 10px; }
.md :deep(p) { margin: 0 0 6px; }
.md :deep(h4) { margin: 10px 0 4px; font-size: 15px; color: #0f172a; }
.md :deep(ul), .md :deep(ol) { margin: 2px 0 8px; padding-left: 22px; }
.md :deep(code) { background: #f1f5f9; padding: 1px 5px; border-radius: 4px; font-size: 13px; color: #2554d9; }
.md > :deep(:last-child) { margin-bottom: 0; }
pre {
  background: #f1f5f9; padding: 8px 10px; border-radius: 6px; font-size: 12px; white-space: pre-wrap; word-break: break-all;
  max-height: 200px; overflow-y: auto; margin: 4px 0 8px; color: #334155;
}
.running { display: flex; align-items: center; gap: 6px; margin-bottom: 6px; color: #3b6ef5; }
.err { color: #dc2626; }
.meta { margin-top: 8px; font-size: 12px; color: #94a3b8; }
.input {
  display: flex; gap: 10px; align-items: flex-end;
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 12px;
  padding: 10px 12px; box-shadow: var(--shadow-card);
}
</style>
