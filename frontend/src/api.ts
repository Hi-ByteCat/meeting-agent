/**
 * 后端接口：类型定义 + 请求封装。
 * 后端统一返回 {code, message, data}，code 为 0 表示成功；这里统一解包，失败抛 ApiError。
 */

export interface Result<T> {
  code: number
  message: string
  data: T
}

export interface PageResult<T> {
  total: number
  page: number
  size: number
  records: T[]
}

export type MeetingStatus = 'UPLOADED' | 'QUEUED' | 'TRANSCRIBING' | 'TRANSCRIBED' | 'SUMMARIZING' | 'DONE' | 'FAILED'

export interface Meeting {
  id: number
  title: string
  meetingDate: string | null
  project: string | null
  tags: string[]
  originalFilename: string
  fileSize: number
  mediaKind: 'AUDIO' | 'VIDEO'
  hotwords: string | null
  speakerNum: number | null
  terms: string | null
  durationSec: number | null
  asrElapsedMs: number | null
  status: MeetingStatus
  errorMsg: string | null
  createdAt: string
  updatedAt: string
}

export interface MeetingFacets {
  projects: string[]
  tags: string[]
}

export interface Segment {
  seq: number
  startMs: number
  endMs: number
  speaker: number | null
  speakerName: string | null
  text: string
  /** 被大模型校对过的句子的识别原文，没改过为 null */
  rawText: string | null
}

export interface Correction {
  seq: number
  startMs: number
  speaker: number | null
  speakerName: string | null
  before: string
  after: string
}

export interface Ref {
  seq: number
  startMs: number
  speaker: number | null
  speakerName: string | null
  text: string
}

export interface MeetingSpeaker {
  speakerIndex: number
  displayName: string | null
  voiceprintId: number | null
  matchScore: number | null
  autoMatched: boolean
  hasEmbedding: boolean
  segmentCount: number
}

export interface Voiceprint {
  id: number
  name: string
  sampleCount: number
  sourceMeetingId: number | null
  createdAt: string
  updatedAt: string
}

export interface GlossaryTerm {
  id: number
  term: string
  category: string | null
  aliases: string | null
  createdAt: string
  updatedAt: string
}

export interface WebhookChannel {
  id: number
  name: string
  provider: 'FEISHU' | 'DINGTALK' | 'WECOM' | 'CUSTOM'
  url: string
  hasSecret: boolean
  enabled: boolean
  createdAt: string
  updatedAt: string
}

export interface Summary {
  meetingId: number
  overview: string
  topics: { title: string; summary: string; conclusions: string[]; refs: Ref[] }[]
  todos: { id: number; task: string; owner: string | null; due: string | null; status: string; refs: Ref[] }[]
  stats: { model: string; templateCode?: string | null; chunks: number; promptTokens: number; completionTokens: number; elapsedMs: number; invalidRefs: number }
  updatedAt: string
}

export interface SummaryTemplate {
  id: number
  code: string
  name: string
  description: string | null
  instruction: string
  builtin: boolean
}

export interface Todo {
  id: number
  meetingId: number | null
  meetingTitle: string | null
  task: string
  owner: string | null
  due: string | null
  status: 'OPEN' | 'DONE'
  source: 'SUMMARY' | 'AGENT'
  createdAt: string
  refs?: Ref[]
}

export interface Reminder {
  id: number
  content: string
  remindAt: string
  todoId: number | null
  status: 'PENDING' | 'SENT' | 'CANCELLED'
  sentAt: string | null
}

export interface Citation {
  index: number
  meetingId: number
  meetingTitle: string
  kind: 'TRANSCRIPT' | 'TOPIC' | 'TODO' | 'KEYFRAME'
  startMs: number | null
  speakers: number[] | null
  speakerNames?: string[] | null
  text: string
  score: number
}

export interface Keyframe {
  id: number
  seq: number
  timestampMs: number
  imageUrl: string
  caption: string | null
}

export interface UserInfo {
  id: number
  username: string
  displayName: string
  role: string
}

export interface AuthStatus {
  enabled: boolean
  user: UserInfo | null
}

export interface MetricsOverview {
  totalMeetings: number
  doneMeetings: number
  failedMeetings: number
  totalDurationSec: number
  avgRtf: number
  totalSegments: number
  correctedSegments: number
  correctionRate: number
  totalPromptTokens: number
  totalCompletionTokens: number
  estimatedCostCny: number
  totalInvalidRefs: number
  totalTodos: number
  doneTodos: number
  pendingReminders: number
  voiceprintCount: number
  glossaryCount: number
  keyframeCount: number
  asrProvider: string
  recentMeetings: {
    id: number
    title: string
    status: MeetingStatus
    durationSec: number | null
    asrElapsedMs: number | null
    rtf: number | null
    promptTokens: number | null
    completionTokens: number | null
    invalidRefs: number | null
    createdAt: string
  }[]
}

export interface AgentStep {
  round: number
  tool: string
  arguments: string
  result: string
  elapsedMs: number
  error: boolean
}

export interface AgentConversation {
  id: string
  title: string
  lastMessage: string | null
  updatedAt: string
}

export interface PendingAction {
  id: number
  conversationId: string
  toolName: string
  argumentsJson: string
  summary: string
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'FAILED'
  resultText: string | null
  createdAt: string
  resolvedAt: string | null
}

export interface AgentReply {
  conversationId: string
  answer: string
  steps: AgentStep[]
  pendingActions?: PendingAction[]
  rounds: number
  stepLimitReached: boolean
  promptTokens: number
  completionTokens: number
  elapsedMs: number
}

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message)
  }
}

export const TOKEN_KEY = 'meeting-agent:token'

export function withAuthQuery(url: string): string {
  const token = localStorage.getItem(TOKEN_KEY)
  if (!token) return url
  return `${url}${url.includes('?') ? '&' : '?'}token=${encodeURIComponent(token)}`
}

async function request<T>(method: string, url: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {}
  const token = localStorage.getItem(TOKEN_KEY)
  if (token) headers.Authorization = `Bearer ${token}`

  const init: RequestInit = { method, headers }
  if (body instanceof FormData) {
    init.body = body
  } else if (body !== undefined) {
    init.body = JSON.stringify(body)
    headers['Content-Type'] = 'application/json'
  }
  const res = await fetch(url, init)
  if (res.status === 401) {
    window.dispatchEvent(new CustomEvent('auth-required'))
  }
  let json: Result<T> | null = null
  try {
    json = await res.json()
  } catch {
    // 不是 JSON（比如服务没启动时代理返回的错误页）
  }
  if (!res.ok || !json || json.code !== 0) {
    throw new ApiError(res.status, json?.message || `请求失败（HTTP ${res.status}）`)
  }
  return json.data
}

const qs = (params: Record<string, string | number | null | undefined>) => {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) {
    if (v !== null && v !== undefined && v !== '') p.set(k, String(v))
  }
  const s = p.toString()
  return s ? `?${s}` : ''
}

export const api = {
  meetings: (page: number, size: number, keyword?: string,
             filter?: { project?: string; tag?: string; fromDate?: string; toDate?: string }) =>
    request<PageResult<Meeting>>('GET', `/api/meetings${qs({ page, size, keyword, ...filter })}`),
  meetingFacets: () => request<MeetingFacets>('GET', '/api/meetings/facets'),
  meeting: (id: number) => request<Meeting>('GET', `/api/meetings/${id}`),
  transcript: (id: number) => request<Segment[]>('GET', `/api/meetings/${id}/transcript`),
  corrections: (id: number) => request<Correction[]>('GET', `/api/meetings/${id}/corrections`),
  summary: (id: number) => request<Summary>('GET', `/api/meetings/${id}/summary`),
  /** 热词和参会人数都显式传：热词传空字符串 = 清空，参会人数传 0 = 清空（改回自动估计） */
  retranscribe: (id: number, hotwords: string, speakerNum: number) =>
    request<Meeting>('POST',
      `/api/meetings/${id}/transcribe?hotwords=${encodeURIComponent(hotwords)}&speakerNum=${speakerNum}`),
  summarize: (id: number, templateCode?: string) =>
    request<Meeting>('POST', `/api/meetings/${id}/summarize${qs({ templateCode })}`),
  summaryTemplates: () => request<SummaryTemplate[]>('GET', '/api/summary-templates'),
  createSummaryTemplate: (body: { name: string; description?: string; instruction: string }) =>
    request<SummaryTemplate>('POST', '/api/summary-templates', body),
  deleteSummaryTemplate: (id: number) => request<void>('DELETE', `/api/summary-templates/${id}`),
  updateMeeting: (id: number, body: { title?: string; meetingDate?: string | null; clearMeetingDate?: boolean; project?: string; tags?: string[] }) =>
    request<Meeting>('PATCH', `/api/meetings/${id}`, body),
  editSegment: (id: number, seq: number, text: string) =>
    request<Segment>('PATCH', `/api/meetings/${id}/transcript/${seq}`, { text }),
  revertSegment: (id: number, seq: number) =>
    request<Segment>('POST', `/api/meetings/${id}/transcript/${seq}/revert`),
  updateSummary: (id: number, body: { overview: string; topics: { title: string; summary: string; conclusions: string[]; refs: number[] }[] }) =>
    request<Summary>('PUT', `/api/meetings/${id}/summary`, body),
  deleteMeeting: (id: number) => request<void>('DELETE', `/api/meetings/${id}`),
  mediaUrl: (id: number) => withAuthQuery(`/api/meetings/${id}/media`),
  exportUrl: (id: number, format: 'md' | 'srt' | 'txt') => withAuthQuery(`/api/meetings/${id}/export?format=${format}`),

  todos: (filter: { owner?: string; status?: string; meetingId?: number | null }) =>
    request<Todo[]>('GET', `/api/todos${qs(filter)}`),
  createTodo: (body: { task: string; owner?: string; due?: string; meetingId?: number | null }) =>
    request<Todo>('POST', '/api/todos', body),
  setTodoStatus: (id: number, status: string) => request<Todo>('PATCH', `/api/todos/${id}`, { status }),
  updateTodo: (id: number, body: { status?: string; task?: string; owner?: string; due?: string }) =>
    request<Todo>('PATCH', `/api/todos/${id}`, body),
  deleteTodo: (id: number) => request<void>('DELETE', `/api/todos/${id}`),

  reminders: () => request<Reminder[]>('GET', '/api/reminders'),
  createReminder: (body: { content: string; remindAt: string; todoId?: number | null }) =>
    request<Reminder>('POST', '/api/reminders', body),
  cancelReminder: (id: number) => request<void>('DELETE', `/api/reminders/${id}`),
  reminderIcsUrl: (id: number) => withAuthQuery(`/api/reminders/${id}/ics`),

  webhooks: () => request<WebhookChannel[]>('GET', '/api/webhooks'),
  createWebhook: (body: { name: string; provider: WebhookChannel['provider']; url: string; secret?: string }) =>
    request<WebhookChannel>('POST', '/api/webhooks', body),
  updateWebhook: (id: number, body: { name?: string; provider?: WebhookChannel['provider']; url?: string; secret?: string; enabled?: boolean }) =>
    request<WebhookChannel>('PATCH', `/api/webhooks/${id}`, body),
  deleteWebhook: (id: number) => request<void>('DELETE', `/api/webhooks/${id}`),
  testWebhook: (id: number) => request<void>('POST', `/api/webhooks/${id}/test`),

  agentConversations: () => request<AgentConversation[]>('GET', '/api/agent/conversations'),
  agentHistory: (cid: string) => request<{ role: string; text: string }[]>('GET', `/api/agent/conversations/${cid}`),
  agentClear: (cid: string) => request<void>('DELETE', `/api/agent/conversations/${cid}`),
  agentActions: (cid: string) => request<PendingAction[]>('GET', `/api/agent/conversations/${cid}/actions`),
  approveAction: (id: number) => request<PendingAction>('POST', `/api/agent/actions/${id}/approve`),
  rejectAction: (id: number) => request<PendingAction>('POST', `/api/agent/actions/${id}/reject`),

  meetingSpeakers: (id: number) => request<MeetingSpeaker[]>('GET', `/api/meetings/${id}/speakers`),
  renameSpeaker: (id: number, speakerIndex: number, displayName: string, saveVoiceprint: boolean) =>
    request<MeetingSpeaker>('PUT', `/api/meetings/${id}/speakers/${speakerIndex}`, { displayName, saveVoiceprint }),
  rematchSpeakers: (id: number, force = false) =>
    request<MeetingSpeaker[]>('POST', `/api/meetings/${id}/speakers/match?force=${force}`),

  voiceprints: () => request<Voiceprint[]>('GET', '/api/voiceprints'),
  enrollVoiceprint: (name: string, file: File) => {
    const fd = new FormData()
    fd.append('name', name)
    fd.append('file', file)
    return request<Voiceprint>('POST', '/api/voiceprints/enroll', fd)
  },
  renameVoiceprint: (id: number, name: string) => request<Voiceprint>('PATCH', `/api/voiceprints/${id}`, { name }),
  deleteVoiceprint: (id: number) => request<void>('DELETE', `/api/voiceprints/${id}`),

  glossary: (keyword?: string) => request<GlossaryTerm[]>('GET', `/api/glossary${qs({ keyword })}`),
  upsertGlossary: (body: { term: string; category?: string; aliases?: string }) =>
    request<GlossaryTerm>('POST', '/api/glossary', body),
  updateGlossary: (id: number, body: { term: string; category?: string; aliases?: string }) =>
    request<GlossaryTerm>('PUT', `/api/glossary/${id}`, body),
  batchAddGlossary: (terms: string[], category?: string) =>
    request<{ added: number }>('POST', '/api/glossary/batch', { terms, category }),
  deleteGlossary: (id: number) => request<void>('DELETE', `/api/glossary/${id}`),

  keyframes: (id: number) => request<Keyframe[]>('GET', `/api/meetings/${id}/keyframes`),
  extractKeyframes: (id: number) => request<Keyframe[]>('POST', `/api/meetings/${id}/keyframes/extract`),
  updateKeyframeCaption: (id: number, seq: number, caption: string) =>
    request<Keyframe>('PATCH', `/api/meetings/${id}/keyframes/${seq}`, { caption }),

  authStatus: () => request<AuthStatus>('GET', '/api/auth/status'),
  login: (username: string, password: string) =>
    request<{ token: string; user: UserInfo }>('POST', '/api/auth/login', { username, password }),
  register: (username: string, password: string, displayName?: string) =>
    request<{ token: string; user: UserInfo }>('POST', '/api/auth/register', { username, password, displayName }),

  metricsOverview: () => request<MetricsOverview>('GET', '/api/metrics/overview'),
}

/**
 * 上传会议文件。用 XMLHttpRequest 而不是 fetch：fetch 拿不到上传进度，几百 MB 的视频需要进度条
 */
export function uploadMeeting(form: FormData, onProgress: (percent: number) => void): Promise<Meeting> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('POST', '/api/meetings')
    const token = localStorage.getItem(TOKEN_KEY)
    if (token) xhr.setRequestHeader('Authorization', `Bearer ${token}`)
    xhr.upload.onprogress = (e) => e.lengthComputable && onProgress(Math.round((e.loaded / e.total) * 100))
    xhr.onload = () => {
      try {
        const json = JSON.parse(xhr.responseText) as Result<Meeting>
        if (xhr.status < 300 && json.code === 0) resolve(json.data)
        else reject(new ApiError(xhr.status, json.message))
      } catch {
        reject(new ApiError(xhr.status, `上传失败（HTTP ${xhr.status}）`))
      }
    }
    xhr.onerror = () => reject(new ApiError(0, '网络错误，上传失败'))
    xhr.send(form)
  })
}

/**
 * 大文件分片上传（默认 5 MB / 片，单片失败自动重试 3 次，支持断点续传查询）
 */
export async function uploadMeetingChunked(
  file: File,
  meta: { title?: string; hotwords?: string; speakerNum?: number; meetingDate?: string; project?: string; tags?: string },
  onProgress: (percent: number) => void,
): Promise<Meeting> {
  const chunkSize = 5 * 1024 * 1024
  const init = await request<{ uploadId: string; chunkSize: number; totalChunks: number }>(
    'POST', '/api/uploads/init', { filename: file.name, fileSize: file.size, chunkSize },
  )
  const token = localStorage.getItem(TOKEN_KEY)
  const headers: Record<string, string> = { 'Content-Type': 'application/octet-stream' }
  if (token) headers.Authorization = `Bearer ${token}`

  try {
    for (let i = 0; i < init.totalChunks; i++) {
      const slice = file.slice(i * init.chunkSize, Math.min(file.size, (i + 1) * init.chunkSize))
      let lastErr: unknown = null
      for (let attempt = 1; attempt <= 3; attempt++) {
        try {
          const res = await fetch(`/api/uploads/${init.uploadId}/chunks/${i}`, {
            method: 'PUT',
            headers,
            body: slice,
          })
          if (!res.ok) throw new ApiError(res.status, `第 ${i + 1} 片上传失败（HTTP ${res.status}）`)
          lastErr = null
          break
        } catch (e) {
          lastErr = e
          if (attempt < 3) await new Promise((r) => setTimeout(r, attempt * 800))
        }
      }
      if (lastErr) throw lastErr
      onProgress(Math.min(99, Math.round(((i + 1) / init.totalChunks) * 100)))
    }
    const meeting = await request<Meeting>('POST', `/api/uploads/${init.uploadId}/complete`, meta)
    onProgress(100)
    return meeting
  } catch (e) {
    request('DELETE', `/api/uploads/${init.uploadId}`).catch(() => {})
    throw e
  }
}

/**
 * 订阅一次性的 SSE 流（问答、Agent）。
 *
 * 两个坑：
 * 1. EventSource 断开后会自动重连。对 Agent 来说重连 = 把同一条消息再发一次（可能重复执行写操作），
 *    所以收到 done、出错或连接断开时必须立即 close。
 * 2. 后端自定义的 "error" 事件和浏览器的连接错误事件同名：有 data 的是后端发来的业务错误，没有的是连接断了。
 */
export function openStream(
  url: string,
  handlers: Record<string, (data: string) => void>,
  onFail: (message: string) => void,
): () => void {
  const es = new EventSource(url)
  let finished = false
  const close = () => {
    finished = true
    es.close()
  }
  for (const [name, fn] of Object.entries(handlers)) {
    if (name === 'error' || name === 'done') continue  // 这两个下面单独处理
    es.addEventListener(name, (e) => fn((e as MessageEvent).data))
  }
  es.addEventListener('done', () => {
    handlers.done?.('')
    close()
  })
  es.addEventListener('error', (e) => {
    if (finished) return
    const data = (e as MessageEvent).data
    close()
    if (data) {
      let message = data
      try {
        message = JSON.parse(data).message ?? data
      } catch {
        // 纯文本错误
      }
      handlers.error ? handlers.error(message) : onFail(message)
    } else {
      onFail('连接中断，请重试')
    }
  })
  return close
}

/**
 * 基于 fetch + ReadableStream 的 POST SSE 流：
 * 1. 不受 GET URL 长度限制，参数不暴露在 URL / 代理日志里；
 * 2. 永远不会像 EventSource 那样断线自动重连（彻底避免重复提交写操作）；
 * 3. 返回 abort() 可主动中止请求（前端「停止生成」按钮）。
 */
export function openPostStream(
  url: string,
  body: unknown,
  handlers: Record<string, (data: string) => void>,
  onFail: (message: string) => void,
): () => void {
  const controller = new AbortController()
  let finished = false
  const finish = () => {
    finished = true
  }

  ;(async () => {
    try {
      const headers: Record<string, string> = {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
      }
      const token = localStorage.getItem('meeting-agent:token')
      if (token) headers.Authorization = `Bearer ${token}`

      const res = await fetch(url, {
        method: 'POST',
        headers,
        body: JSON.stringify(body),
        signal: controller.signal,
      })
      if (!res.ok || !res.body) {
        let msg = `请求失败（HTTP ${res.status}）`
        try {
          const j = (await res.json()) as Partial<Result<unknown>>
          if (j?.message) msg = j.message
        } catch {
          // 忽略非 JSON 错误体
        }
        finish()
        handlers.error ? handlers.error(msg) : onFail(msg)
        return
      }

      const reader = res.body.getReader()
      const decoder = new TextDecoder('utf-8')
      let buffer = ''
      let eventName = 'message'
      let dataLines: string[] = []

      const dispatch = () => {
        if (!dataLines.length) return
        const data = dataLines.join('\n')
        const ev = eventName || 'message'
        eventName = 'message'
        dataLines = []
        if (ev === 'done') {
          finish()
          handlers.done?.(data)
        } else if (ev === 'error') {
          finish()
          let message = data
          try {
            message = JSON.parse(data).message ?? data
          } catch {
            // 纯文本错误
          }
          handlers.error ? handlers.error(message) : onFail(message)
        } else {
          handlers[ev]?.(data)
        }
      }

      while (true) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        let idx: number
        while ((idx = buffer.indexOf('\n')) >= 0) {
          const line = buffer.slice(0, idx).replace(/\r$/, '')
          buffer = buffer.slice(idx + 1)
          if (line === '') {
            dispatch()
          } else if (line.startsWith('event:')) {
            eventName = line.slice(6).trim()
          } else if (line.startsWith('data:')) {
            const raw = line.slice(5)
            dataLines.push(raw.startsWith(' ') ? raw.slice(1) : raw)
          }
        }
      }
      dispatch()
      if (!finished) {
        finish()
        handlers.done?.('')
      }
    } catch (e) {
      if (controller.signal.aborted || finished) return
      finish()
      onFail((e as Error).message || '连接中断，请重试')
    }
  })()

  return () => {
    finished = true
    controller.abort()
  }
}
