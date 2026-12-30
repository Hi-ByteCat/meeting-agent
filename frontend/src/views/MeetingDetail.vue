<script setup lang="ts">
import { computed, nextTick, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowDown, ArrowLeft, ArrowUp, CollectionTag, Download, Edit, MagicStick,
  MoreFilled, Picture, Refresh, RefreshLeft, Search, VideoCamera,
} from '@element-plus/icons-vue'
import {
  api, ApiError, withAuthQuery,
  type Correction, type Keyframe, type Meeting, type MeetingSpeaker, type Ref, type Segment, type Summary,
  type SummaryTemplate, type Voiceprint,
} from '../api'
import {
  STATUS_TEXT, charDiff, formatMs, isProcessing, speakerColor, speakerLabel, stageStep,
} from '../utils'

const route = useRoute()
const router = useRouter()
const id = computed(() => Number(route.params.id))

const meeting = ref<Meeting | null>(null)
const segments = ref<Segment[]>([])
const corrections = ref<Correction[]>([])
const meetingSpeakers = ref<MeetingSpeaker[]>([])
const voiceprints = ref<Voiceprint[]>([])
const keyframes = ref<Keyframe[]>([])
const templates = ref<SummaryTemplate[]>([])
const extractingKeyframes = ref(false)
const summary = ref<Summary | null>(null)
const summaryError = ref('')
const rightTab = ref<'transcript' | 'corrections' | 'keyframes'>('transcript')
const showVideo = ref(true)
const showAllTerms = ref(false)
const progress = reactive({ stage: '', message: '' })
const elapsedSec = ref(0)
let elapsedTimer: number | undefined

function startElapsedTimer(m: Meeting) {
  stopElapsedTimer()
  const baseMs = m.updatedAt ? new Date(m.updatedAt).getTime() : Date.now()
  const startAt = Number.isFinite(baseMs) && Date.now() - baseMs >= 0 && Date.now() - baseMs < 3600_000
    ? baseMs : Date.now()
  const tick = () => {
    elapsedSec.value = Math.max(0, Math.floor((Date.now() - startAt) / 1000))
  }
  tick()
  elapsedTimer = window.setInterval(tick, 1000)
}

function stopElapsedTimer() {
  if (elapsedTimer !== undefined) {
    clearInterval(elapsedTimer)
    elapsedTimer = undefined
  }
}

const estimatedWaitText = computed(() => {
  const sec = meeting.value?.durationSec
  if (!sec || sec <= 0) return '通常几十秒到 2 分钟内完成，可放心等待'
  const min = Math.max(1, Math.round(sec / 60))
  const lo = Math.max(20, Math.round(sec * 0.08) + 15)
  const hi = Math.max(45, Math.round(sec * 0.16) + 30)
  const fmt = (s: number) => (s >= 60 ? `${(s / 60).toFixed(1)} 分钟` : `${s} 秒`)
  return `${min} 分钟音视频预计共需约 ${fmt(lo)} ~ ${fmt(hi)}`
})

// 播放器状态（同时驱动音频与视频）
const player = ref<HTMLMediaElement | null>(null)
const playing = ref(false)
const currentMs = ref(0)
const mediaDurationMs = ref(0)
const playbackRate = ref(1)
const muted = ref(false)
const RATES = [1, 1.25, 1.5, 2, 0.75]

const activeSeq = ref<number | null>(null)
const follow = ref(true)
const speakerFilter = ref<number | 'all'>('all')
const transcriptQuery = ref('')
const matchCursor = ref(0)
let closeEvents: (() => void) | null = null

const totalDurationMs = computed(() =>
  mediaDurationMs.value > 0 ? mediaDurationMs.value : (meeting.value?.durationSec ?? 0) * 1000)
const progressPct = computed(() =>
  totalDurationMs.value > 0 ? Math.min(100, (currentMs.value / totalDurationMs.value) * 100) : 0)

const speakerNameMap = computed(() => {
  const m = new Map<number, string>()
  for (const sp of meetingSpeakers.value) {
    if (sp.displayName) m.set(sp.speakerIndex, sp.displayName)
  }
  return m
})
const speakerObjMap = computed(() => {
  const m = new Map<number, MeetingSpeaker>()
  for (const sp of meetingSpeakers.value) m.set(sp.speakerIndex, sp)
  return m
})
const displaySpeaker = (speaker: number | null | undefined, explicitName?: string | null) =>
  speakerLabel(speaker, explicitName ?? (speaker != null ? speakerNameMap.value.get(speaker) : null))

function speakerInitial(speaker: number | null | undefined, explicitName?: string | null) {
  const label = displaySpeaker(speaker, explicitName)
  if (label.startsWith('说话人')) return label.replace('说话人', '') || '?'
  return label.slice(0, 1).toUpperCase()
}

const speakerStats = computed(() => {
  const m = new Map<number | null, { count: number; ms: number }>()
  for (const s of segments.value) {
    const cur = m.get(s.speaker) ?? { count: 0, ms: 0 }
    cur.count++
    cur.ms += Math.max(0, s.endMs - s.startMs)
    m.set(s.speaker, cur)
  }
  return m
})

const speakers = computed(() => [...new Set(segments.value.map((s) => s.speaker))].sort((a, b) => (a ?? -1) - (b ?? -1)))
const shownSegments = computed(() =>
  speakerFilter.value === 'all' ? segments.value : segments.value.filter((s) => s.speaker === speakerFilter.value))

interface SegmentGroup {
  key: string
  speaker: number | null
  speakerName: string | null
  startMs: number
  items: Segment[]
}

/** 将同一发言人连续的话合并为一段对话气泡，保留每句独立点击与高亮 */
const groupedSegments = computed<SegmentGroup[]>(() => {
  const groups: SegmentGroup[] = []
  for (const seg of shownSegments.value) {
    const prev = groups[groups.length - 1]
    if (prev && prev.speaker === seg.speaker && seg.startMs - prev.items[prev.items.length - 1].endMs < 20000) {
      prev.items.push(seg)
    } else {
      groups.push({
        key: `${seg.seq}-${seg.speaker ?? 'none'}`,
        speaker: seg.speaker,
        speakerName: seg.speakerName,
        startMs: seg.startMs,
        items: [seg],
      })
    }
  }
  return groups
})

const activeSegment = computed(() =>
  activeSeq.value != null ? segments.value.find((s) => s.seq === activeSeq.value) ?? null : null)

const matchedSeqs = computed(() => {
  const q = transcriptQuery.value.trim().toLowerCase()
  if (!q) return []
  return shownSegments.value.filter((s) => s.text.toLowerCase().includes(q)).map((s) => s.seq)
})

function jumpMatch(delta: number) {
  const list = matchedSeqs.value
  if (!list.length) return
  matchCursor.value = (matchCursor.value + delta + list.length) % list.length
  const seq = list[matchCursor.value]
  activeSeq.value = seq
  nextTick(() => document.getElementById(`seg-${seq}`)?.scrollIntoView({ block: 'center', behavior: 'smooth' }))
}

function splitHighlight(text: string): { text: string; hit: boolean }[] {
  const q = transcriptQuery.value.trim()
  if (!q) return [{ text, hit: false }]
  const lower = text.toLowerCase()
  const qLower = q.toLowerCase()
  const out: { text: string; hit: boolean }[] = []
  let idx = 0
  while (idx < text.length) {
    const pos = lower.indexOf(qLower, idx)
    if (pos < 0) {
      out.push({ text: text.slice(idx), hit: false })
      break
    }
    if (pos > idx) out.push({ text: text.slice(idx, pos), hit: false })
    out.push({ text: text.slice(pos, pos + q.length), hit: true })
    idx = pos + q.length
  }
  return out
}

watch(transcriptQuery, () => {
  matchCursor.value = 0
  if (matchedSeqs.value.length) {
    const seq = matchedSeqs.value[0]
    activeSeq.value = seq
    nextTick(() => document.getElementById(`seg-${seq}`)?.scrollIntoView({ block: 'center', behavior: 'smooth' }))
  }
})

const terms = computed(() => meeting.value?.terms?.split(/\s+/).filter(Boolean) ?? [])
const visibleTerms = computed(() => (showAllTerms.value ? terms.value : terms.value.slice(0, 8)))

function statusDotClass(s: Meeting['status']) {
  if (s === 'DONE') return 'dot-done'
  if (s === 'FAILED') return 'dot-fail'
  return 'dot-run'
}

async function loadAll() {
  try {
    meeting.value = await api.meeting(id.value)
  } catch (e) {
    ElMessage.error((e as Error).message)
    return
  }
  const m = meeting.value
  const [segs, corr, spks, vps, kfs, tpls] = await Promise.all([
    api.transcript(id.value).catch(() => []),
    api.corrections(id.value).catch(() => []),
    api.meetingSpeakers(id.value).catch(() => []),
    api.voiceprints().catch(() => []),
    m.mediaKind === 'VIDEO' ? api.keyframes(id.value).catch(() => []) : Promise.resolve([]),
    api.summaryTemplates().catch(() => []),
  ])
  segments.value = segs
  corrections.value = corr
  meetingSpeakers.value = spks
  voiceprints.value = vps
  keyframes.value = kfs
  templates.value = tpls
  if (m.status !== 'DONE' && m.status !== 'FAILED') {
    summary.value = null
    summaryError.value = '纪要生成后显示'
  } else try {
    summary.value = await api.summary(id.value)
    summaryError.value = ''
  } catch (e) {
    summary.value = null
    summaryError.value = e instanceof ApiError && e.status === 404 ? '纪要还没有生成' : (e as Error).message
  }
  if (isProcessing(m.status)) {
    startElapsedTimer(m)
    subscribe()
  } else {
    stopElapsedTimer()
  }
  applyQuery()
}

function subscribe() {
  closeEvents?.()
  const es = new EventSource(withAuthQuery(`/api/meetings/${id.value}/events`))
  closeEvents = () => es.close()
  es.addEventListener('progress', (e) => {
    const p = JSON.parse((e as MessageEvent).data) as { stage: string; message: string; terminal: boolean }
    progress.stage = p.stage
    progress.message = p.stage in STATUS_TEXT && p.message === '当前状态'
      ? STATUS_TEXT[p.stage as Meeting['status']] + '…' : p.message
    if (p.terminal) {
      es.close()
      loadAll()
    }
  })
  es.addEventListener('error', () => {
    es.close()
    setTimeout(loadAll, 3000)
  })
}

function applyQuery() {
  const t = Number(route.query.t)
  const seq = route.query.seq !== undefined ? Number(route.query.seq) : null
  if (!Number.isNaN(t) && route.query.t !== undefined) {
    rightTab.value = 'transcript'
    nextTick(() => seek(t, seq ?? undefined, false))
  }
}

/** 跳到第 ms 毫秒：播放器定位 + 右栏文字稿高亮滚动，左侧纪要保持不动 */
function seek(ms: number, seq?: number, play = true) {
  const target = seq ?? segmentAt(ms)?.seq
  if (target !== undefined && target !== null) {
    activeSeq.value = target
    rightTab.value = 'transcript'
    nextTick(() => document.getElementById(`seg-${target}`)?.scrollIntoView({ block: 'center', behavior: 'smooth' }))
  }
  currentMs.value = Math.max(0, ms)
  if (player.value) {
    player.value.currentTime = Math.max(0, ms) / 1000
    if (play) player.value.play().catch(() => {})
  }
}

function togglePlay() {
  if (!player.value) return
  if (player.value.paused) player.value.play().catch(() => {})
  else player.value.pause()
}

function nudge(deltaSec: number) {
  if (!player.value) return
  const next = Math.max(0, Math.min((totalDurationMs.value || Infinity) / 1000, player.value.currentTime + deltaSec))
  player.value.currentTime = next
  currentMs.value = next * 1000
}

function onScrub(e: Event) {
  const val = Number((e.target as HTMLInputElement).value)
  currentMs.value = val
  if (player.value) player.value.currentTime = val / 1000
}

function cycleRate() {
  const idx = RATES.indexOf(playbackRate.value)
  const next = RATES[(idx + 1) % RATES.length]
  playbackRate.value = next
  if (player.value) player.value.playbackRate = next
}

function toggleMute() {
  muted.value = !muted.value
  if (player.value) player.value.muted = muted.value
}

function onLoadedMeta() {
  if (!player.value) return
  if (Number.isFinite(player.value.duration) && player.value.duration > 0) {
    mediaDurationMs.value = player.value.duration * 1000
  }
  player.value.playbackRate = playbackRate.value
  player.value.muted = muted.value
}

function scrollToActive() {
  if (activeSeq.value == null) return
  rightTab.value = 'transcript'
  nextTick(() => document.getElementById(`seg-${activeSeq.value}`)?.scrollIntoView({ block: 'center', behavior: 'smooth' }))
}

function segmentAt(ms: number): Segment | undefined {
  const list = segments.value
  let lo = 0
  let hi = list.length - 1
  let found: Segment | undefined
  while (lo <= hi) {
    const mid = (lo + hi) >> 1
    if (list[mid].startMs <= ms) {
      found = list[mid]
      lo = mid + 1
    } else hi = mid - 1
  }
  return found && ms <= found.endMs + 1500 ? found : undefined
}

function onTimeUpdate() {
  if (!player.value) return
  const ms = player.value.currentTime * 1000
  currentMs.value = ms
  const s = segmentAt(ms)
  if (s && s.seq !== activeSeq.value) {
    activeSeq.value = s.seq
    if (follow.value && rightTab.value === 'transcript') {
      document.getElementById(`seg-${s.seq}`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
    }
  }
}

const refLabel = (r: Ref) => `${formatMs(r.startMs)} ${displaySpeaker(r.speaker, r.speakerName)}`

// 说话人命名 & 声纹入库
const spkDlg = reactive({
  visible: false,
  speakerIndex: 0,
  displayName: '',
  saveVoiceprint: true,
  hasEmbedding: false,
  loading: false,
})
const matchingVoiceprint = ref(false)

function openRenameSpeaker(sp: MeetingSpeaker) {
  spkDlg.speakerIndex = sp.speakerIndex
  spkDlg.displayName = sp.displayName ?? ''
  spkDlg.hasEmbedding = sp.hasEmbedding
  spkDlg.saveVoiceprint = sp.hasEmbedding
  spkDlg.visible = true
}

function openRenameSpeakerIndex(idx: number | null) {
  if (idx == null) return
  const sp = speakerObjMap.value.get(idx)
  if (sp) openRenameSpeaker(sp)
}

async function submitRenameSpeaker() {
  spkDlg.loading = true
  try {
    await api.renameSpeaker(id.value, spkDlg.speakerIndex, spkDlg.displayName.trim(), spkDlg.saveVoiceprint && spkDlg.hasEmbedding)
    spkDlg.visible = false
    ElMessage.success('已更新说话人名称')
    await loadAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    spkDlg.loading = false
  }
}

async function rematchVoiceprints() {
  matchingVoiceprint.value = true
  try {
    const res = await api.rematchSpeakers(id.value, false)
    meetingSpeakers.value = res
    const matched = res.filter((s) => s.autoMatched).length
    ElMessage.success(matched ? `已自动认出 ${matched} 位参会人` : '未匹配到已有声音档案')
    await loadAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    matchingVoiceprint.value = false
  }
}

async function toggleTodo(todoId: number, done: boolean) {
  try {
    await api.setTodoStatus(todoId, done ? 'DONE' : 'OPEN')
    const t = summary.value?.todos.find((x) => x.id === todoId)
    if (t) t.status = done ? 'DONE' : 'OPEN'
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

// 编辑会议元数据
const metaEdit = reactive({ visible: false, title: '', meetingDate: '', project: '', tagsText: '', loading: false })
function openMetaEdit() {
  if (!meeting.value) return
  metaEdit.title = meeting.value.title
  metaEdit.meetingDate = meeting.value.meetingDate ?? ''
  metaEdit.project = meeting.value.project ?? ''
  metaEdit.tagsText = (meeting.value.tags ?? []).join(', ')
  metaEdit.visible = true
}
async function submitMetaEdit() {
  if (!metaEdit.title.trim()) {
    ElMessage.warning('标题不能为空')
    return
  }
  metaEdit.loading = true
  try {
    const tags = metaEdit.tagsText.split(/[,，\s]+/).map((s) => s.trim()).filter(Boolean)
    meeting.value = await api.updateMeeting(id.value, {
      title: metaEdit.title.trim(),
      meetingDate: metaEdit.meetingDate || null,
      clearMeetingDate: !metaEdit.meetingDate,
      project: metaEdit.project.trim(),
      tags,
    })
    metaEdit.visible = false
    ElMessage.success('会议信息已更新')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    metaEdit.loading = false
  }
}

// 单句编辑与还原原文
const segEdit = reactive({ visible: false, seq: 0, text: '', rawText: null as string | null, loading: false })
function openEditSegment(s: Segment) {
  segEdit.seq = s.seq
  segEdit.text = s.text
  segEdit.rawText = s.rawText
  segEdit.visible = true
}
async function submitEditSegment() {
  if (!segEdit.text.trim()) {
    ElMessage.warning('内容不能为空')
    return
  }
  segEdit.loading = true
  try {
    const updated = await api.editSegment(id.value, segEdit.seq, segEdit.text.trim())
    const idx = segments.value.findIndex((x) => x.seq === updated.seq)
    if (idx >= 0) segments.value[idx] = updated
    corrections.value = await api.corrections(id.value).catch(() => corrections.value)
    segEdit.visible = false
    ElMessage.success('已保存修改')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    segEdit.loading = false
  }
}
async function revertSeg(seq: number) {
  try {
    const updated = await api.revertSegment(id.value, seq)
    const idx = segments.value.findIndex((x) => x.seq === updated.seq)
    if (idx >= 0) segments.value[idx] = updated
    corrections.value = await api.corrections(id.value).catch(() => corrections.value)
    ElMessage.success('已还原为识别原文')
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

// 术语入库
async function saveTermToGlossary(term: string) {
  try {
    await api.upsertGlossary({ term, category: '会议术语' })
    ElMessage.success(`已将「${term}」加入常用词库`)
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}
async function saveAllTermsToGlossary() {
  if (!terms.value.length) return
  try {
    const res = await api.batchAddGlossary(terms.value, '会议术语')
    ElMessage.success(res.added ? `已新增 ${res.added} 个词到常用词库` : '这些词都已在常用词库中')
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

// 编辑纪要
const sumEdit = reactive({
  visible: false,
  overview: '',
  topics: [] as { title: string; summary: string; conclusionsText: string; refs: number[] }[],
  loading: false,
})
function openEditSummary() {
  if (!summary.value) return
  sumEdit.overview = summary.value.overview
  sumEdit.topics = summary.value.topics.map((t) => ({
    title: t.title,
    summary: t.summary,
    conclusionsText: (t.conclusions ?? []).join('\n'),
    refs: t.refs.map((r) => r.seq),
  }))
  sumEdit.visible = true
}
async function submitEditSummary() {
  sumEdit.loading = true
  try {
    summary.value = await api.updateSummary(id.value, {
      overview: sumEdit.overview.trim(),
      topics: sumEdit.topics.map((t) => ({
        title: t.title.trim(),
        summary: t.summary.trim(),
        conclusions: t.conclusionsText.split('\n').map((s) => s.trim()).filter(Boolean),
        refs: t.refs,
      })),
    })
    sumEdit.visible = false
    ElMessage.success('纪要已更新')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    sumEdit.loading = false
  }
}

// 编辑待办
const todoEdit = reactive({ visible: false, id: 0, task: '', owner: '', due: '', loading: false })
function openEditTodo(row: Summary['todos'][number]) {
  todoEdit.id = row.id
  todoEdit.task = row.task
  todoEdit.owner = row.owner ?? ''
  todoEdit.due = row.due ?? ''
  todoEdit.visible = true
}
async function submitEditTodo() {
  todoEdit.loading = true
  try {
    const updated = await api.updateTodo(todoEdit.id, {
      task: todoEdit.task.trim(),
      owner: todoEdit.owner.trim(),
      due: todoEdit.due.trim(),
    })
    const target = summary.value?.todos.find((x) => x.id === updated.id)
    if (target) {
      target.task = updated.task
      target.owner = updated.owner
      target.due = updated.due
    }
    todoEdit.visible = false
    ElMessage.success('待办已更新')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    todoEdit.loading = false
  }
}

// 重新转写
const redo = reactive({ visible: false, hotwords: '', speakerNum: undefined as number | undefined, loading: false })
function openRedo() {
  redo.hotwords = meeting.value?.hotwords ?? ''
  redo.speakerNum = meeting.value?.speakerNum ?? undefined
  redo.visible = true
}
async function submitRedo() {
  redo.loading = true
  try {
    meeting.value = await api.retranscribe(id.value, redo.hotwords.trim(), redo.speakerNum ?? 0)
    redo.visible = false
    progress.stage = 'QUEUED'
    progress.message = '已加入转写队列'
    subscribe()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    redo.loading = false
  }
}

function exportMeeting(format: 'md' | 'srt' | 'txt') {
  window.open(api.exportUrl(id.value, format), '_blank')
}

async function runExtractKeyframes() {
  extractingKeyframes.value = true
  try {
    keyframes.value = await api.extractKeyframes(id.value)
    ElMessage.success(`已截取 ${keyframes.value.length} 张关键画面`)
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    extractingKeyframes.value = false
  }
}

const kfEdit = reactive({ visible: false, seq: 0, caption: '', loading: false })
function openEditKeyframe(kf: Keyframe) {
  kfEdit.seq = kf.seq
  kfEdit.caption = kf.caption ?? ''
  kfEdit.visible = true
}
async function submitEditKeyframe() {
  kfEdit.loading = true
  try {
    const updated = await api.updateKeyframeCaption(id.value, kfEdit.seq, kfEdit.caption.trim())
    const idx = keyframes.value.findIndex((x) => x.seq === updated.seq)
    if (idx >= 0) keyframes.value[idx] = updated
    kfEdit.visible = false
    ElMessage.success('画面说明已保存')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    kfEdit.loading = false
  }
}

const tplDlg = reactive({
  visible: false,
  selectedCode: 'default',
  creating: false,
  newName: '',
  newDesc: '',
  newInstruction: '',
  loading: false,
})
function openSummarizeDialog() {
  tplDlg.selectedCode = summary.value?.stats.templateCode || 'default'
  tplDlg.creating = false
  tplDlg.visible = true
}
async function createCustomTemplate() {
  if (!tplDlg.newName.trim() || !tplDlg.newInstruction.trim()) {
    ElMessage.warning('请填写模板名称和整理侧重点')
    return
  }
  try {
    const created = await api.createSummaryTemplate({
      name: tplDlg.newName.trim(),
      description: tplDlg.newDesc.trim() || undefined,
      instruction: tplDlg.newInstruction.trim(),
    })
    templates.value.push(created)
    tplDlg.selectedCode = created.code
    tplDlg.creating = false
    Object.assign(tplDlg, { newName: '', newDesc: '', newInstruction: '' })
    ElMessage.success('自定义模板已保存')
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}
async function resummarize(templateCode?: string) {
  tplDlg.loading = true
  try {
    meeting.value = await api.summarize(id.value, templateCode ?? tplDlg.selectedCode)
    tplDlg.visible = false
    progress.stage = 'SUMMARIZING'
    progress.message = '正在生成纪要'
    subscribe()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    tplDlg.loading = false
  }
}

function handleMoreCmd(cmd: string) {
  if (cmd === 'edit') openMetaEdit()
  else if (cmd === 'redo') openRedo()
}

watch(id, () => {
  closeEvents?.()
  playing.value = false
  currentMs.value = 0
  mediaDurationMs.value = 0
  Object.assign(progress, { stage: '', message: '' })
  loadAll()
}, { immediate: true })
onUnmounted(() => {
  closeEvents?.()
  stopElapsedTimer()
})
</script>

<template>
  <div v-if="meeting" class="ws-shell page-wide">
    <!-- 顶部清爽工作台栏 -->
    <header class="ws-header">
      <div class="ws-head-left">
        <button type="button" class="back-btn" title="返回会议列表" @click="router.push('/meetings')">
          <el-icon><ArrowLeft /></el-icon>
        </button>
        <div class="title-block">
          <div class="title-row">
            <h2 class="title" :title="meeting.title">{{ meeting.title }}</h2>
            <span class="status-pill" :class="statusDotClass(meeting.status)">
              <i class="s-dot" />{{ STATUS_TEXT[meeting.status] }}
            </span>
          </div>
          <div class="quiet-meta">
            <span v-if="meeting.meetingDate">{{ meeting.meetingDate }}</span>
            <span v-if="totalDurationMs">{{ formatMs(totalDurationMs) }}</span>
            <span v-if="speakers.length">{{ speakers.length }} 位发言人</span>
            <span v-if="meeting.project" class="pill-project">{{ meeting.project }}</span>
            <span v-for="t in (meeting.tags || [])" :key="t" class="pill-tag"># {{ t }}</span>
            <el-tooltip v-if="meeting.asrElapsedMs || corrections.length" placement="bottom"
                        :content="`识别耗时 ${meeting.asrElapsedMs ? (meeting.asrElapsedMs / 1000).toFixed(0) + ' 秒' : '-'} · 智能纠错 ${corrections.length} 句`">
              <span class="meta-more">识别详情</span>
            </el-tooltip>
          </div>
        </div>
      </div>

      <div class="ws-head-actions">
        <el-dropdown v-if="segments.length" @command="(fmt: 'md' | 'srt' | 'txt') => exportMeeting(fmt)">
          <el-button size="default" :icon="Download">导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="md">导出纪要 Markdown (.md)</el-dropdown-item>
              <el-dropdown-item command="srt">导出字幕文件 (.srt)</el-dropdown-item>
              <el-dropdown-item command="txt">导出文字稿 (.txt)</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button size="default" :disabled="isProcessing(meeting.status) || !segments.length" @click="openSummarizeDialog">
          切换模板
        </el-button>
        <el-dropdown trigger="click" @command="handleMoreCmd">
          <el-button size="default" :icon="MoreFilled" title="更多操作" />
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="edit" :icon="Edit">编辑会议信息</el-dropdown-item>
              <el-dropdown-item command="redo" :icon="Refresh" :disabled="isProcessing(meeting.status)">重新识别</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </header>

    <!-- 异常 / 处理中进度条 -->
    <el-alert v-if="meeting.status === 'FAILED'" type="error" :title="'处理失败：' + (meeting.errorMsg ?? '未知原因')"
              :closable="false" show-icon style="margin-bottom: 10px; flex-shrink: 0" />

    <div v-if="isProcessing(meeting.status)" class="progress-banner">
      <el-steps :active="stageStep(progress.stage || meeting.status)" finish-status="success" align-center>
        <el-step title="排队" /><el-step title="语音转文字" /><el-step title="智能纠错" />
        <el-step title="整理纪要" /><el-step title="完成" />
      </el-steps>
      <div class="progress-meta">
        <span>{{ progress.message || '处理中…' }}</span>
        <span class="progress-sep">·</span>
        <span class="progress-timer">已等待 {{ formatMs(elapsedSec * 1000) }}</span>
        <span class="progress-sep">·</span>
        <span>{{ estimatedWaitText }}</span>
      </div>
    </div>

    <!-- 紧凑发言人 & 关键词条 -->
    <div v-if="meetingSpeakers.length || terms.length" class="context-bar">
      <div v-if="meetingSpeakers.length" class="ctx-group">
        <span class="ctx-label">发言人</span>
        <button v-for="sp in meetingSpeakers" :key="sp.speakerIndex" type="button" class="spk-pill"
                @click="openRenameSpeaker(sp)">
          <span class="spk-dot" :style="{ background: speakerColor(sp.speakerIndex) }">
            {{ speakerInitial(sp.speakerIndex, sp.displayName) }}
          </span>
          <span class="spk-name">{{ sp.displayName || `说话人${sp.speakerIndex}` }}</span>
          <el-tooltip v-if="sp.autoMatched && sp.matchScore" :content="`声音匹配度 ${Math.round(sp.matchScore * 100)}%`" placement="top">
            <span class="vp-ok">✓</span>
          </el-tooltip>
        </button>
        <el-button v-if="meetingSpeakers.some((s) => s.hasEmbedding)" size="small" link type="primary"
                   :icon="MagicStick" :loading="matchingVoiceprint" @click="rematchVoiceprints">
          自动认人
        </el-button>
      </div>

      <div v-if="terms.length" class="ctx-group">
        <span class="ctx-label">关键词</span>
        <el-tooltip v-for="t in visibleTerms" :key="t" content="点击加入常用词库，下次识别更准" placement="top">
          <button type="button" class="term-pill" @click="saveTermToGlossary(t)">{{ t }}</button>
        </el-tooltip>
        <el-button v-if="terms.length > 8" size="small" link type="info" @click="showAllTerms = !showAllTerms">
          {{ showAllTerms ? '收起' : `+${terms.length - 8}` }}
        </el-button>
        <el-button size="small" link type="primary" :icon="CollectionTag" @click="saveAllTermsToGlossary">
          全部入库
        </el-button>
      </div>
    </div>

    <!-- 核心双栏对照工作台 -->
    <div class="split-body">
      <!-- 左栏：沉浸式文档风会议纪要 -->
      <section class="pane pane-summary">
        <div class="pane-head">
          <div class="pane-title">会议纪要</div>
          <div class="pane-head-right">
            <span v-if="summary?.stats.templateCode && summary.stats.templateCode !== 'default'" class="tpl-badge">
              {{ templates.find((x) => x.code === summary?.stats.templateCode)?.name || summary.stats.templateCode }}
            </span>
            <el-button v-if="summary" size="small" link type="primary" :icon="Edit" @click="openEditSummary">编辑纪要</el-button>
          </div>
        </div>

        <div class="pane-scroll doc-body">
          <el-empty v-if="!summary" :description="summaryError || '纪要生成后显示'" :image-size="72" />
          <template v-else>
            <!-- 概述 -->
            <div class="doc-section">
              <div class="sec-label">会议概述</div>
              <div class="overview-text pre-wrap">{{ summary.overview }}</div>
              <div class="ai-foot">
                由 AI 整理 · 用时 {{ (summary.stats.elapsedMs / 1000).toFixed(1) }} 秒
                <el-tooltip :content="`模型：${summary.stats.model}，Token：${summary.stats.promptTokens} + ${summary.stats.completionTokens}`" placement="top">
                  <span class="meta-more" style="margin-left: 6px">技术详情</span>
                </el-tooltip>
              </div>
            </div>

            <!-- 议题 -->
            <div class="doc-section">
              <div class="sec-label">核心议题 <span class="sec-count">{{ summary.topics.length }}</span></div>
              <div v-for="(t, i) in summary.topics" :key="i" class="topic-item">
                <div class="topic-head">
                  <span class="topic-idx">{{ String(i + 1).padStart(2, '0') }}</span>
                  <span class="topic-title">{{ t.title }}</span>
                </div>
                <div class="topic-summary pre-wrap">{{ t.summary }}</div>
                <ul v-if="t.conclusions?.length" class="conclusions">
                  <li v-for="(c, j) in t.conclusions" :key="j">{{ c }}</li>
                </ul>
                <div v-if="t.refs?.length" class="refs">
                  <el-tooltip v-for="r in t.refs" :key="r.seq" :content="r.text" placement="top">
                    <span class="ref" @click="seek(r.startMs, r.seq)">▶ {{ refLabel(r) }}</span>
                  </el-tooltip>
                </div>
              </div>
            </div>

            <!-- 待办事项（现代交互任务行，替代沉重表格） -->
            <div class="doc-section">
              <div class="sec-label">待办事项 <span class="sec-count">{{ summary.todos.length }}</span></div>
              <div v-if="!summary.todos.length" class="muted" style="padding: 8px 0">本场会议未提取到待办事项</div>
              <div v-else class="todo-list">
                <div v-for="row in summary.todos" :key="row.id" class="todo-row" :class="{ isDone: row.status === 'DONE' }">
                  <el-checkbox :model-value="row.status === 'DONE'" @change="(v: unknown) => toggleTodo(row.id, !!v)" />
                  <div class="todo-main">
                    <div class="todo-task">{{ row.task }}</div>
                    <div class="todo-meta">
                      <span v-if="row.owner" class="todo-pill">{{ row.owner }}</span>
                      <span v-if="row.due" class="todo-pill due">截止 {{ row.due }}</span>
                      <el-tooltip v-for="r in row.refs" :key="r.seq" :content="r.text" placement="top">
                        <span class="ref" @click="seek(r.startMs, r.seq)">▶ {{ formatMs(r.startMs) }}</span>
                      </el-tooltip>
                    </div>
                  </div>
                  <el-button link type="primary" size="small" class="todo-edit-btn" :icon="Edit" @click="openEditTodo(row)" />
                </div>
              </div>
            </div>
          </template>
        </div>
      </section>

      <!-- 右栏：同步原声文字稿 / 错字修正 / 视频画面 -->
      <section class="pane pane-right">
        <!-- 视频预览（仅 VIDEO 会议显示，可收起，底部播放条同步控制） -->
        <div v-if="meeting.mediaKind === 'VIDEO'" class="video-box" :class="{ collapsed: !showVideo }">
          <div class="video-bar">
            <span class="video-label"><el-icon><VideoCamera /></el-icon>会议视频</span>
            <el-button link size="small" type="primary" @click="showVideo = !showVideo">
              {{ showVideo ? '收起画面' : '展开画面' }}
            </el-button>
          </div>
          <video v-show="showVideo" ref="player" :src="api.mediaUrl(meeting.id)" controls preload="metadata" class="video-el"
                 @timeupdate="onTimeUpdate" @play="playing = true" @pause="playing = false" @ended="playing = false"
                 @loadedmetadata="onLoadedMeta" @durationchange="onLoadedMeta" />
        </div>
        <!-- 纯音频使用隐藏元素，由底部定制播放条统一控制 -->
        <audio v-else ref="player" :src="api.mediaUrl(meeting.id)" preload="metadata"
               @timeupdate="onTimeUpdate" @play="playing = true" @pause="playing = false" @ended="playing = false"
               @loadedmetadata="onLoadedMeta" @durationchange="onLoadedMeta" />

        <!-- 右栏分段切换器 -->
        <div class="pane-head right-head">
          <div class="seg-tabs">
            <button type="button" class="seg-tab" :class="{ active: rightTab === 'transcript' }" @click="rightTab = 'transcript'">
              文字稿 <span>{{ segments.length }}</span>
            </button>
            <button type="button" class="seg-tab" :class="{ active: rightTab === 'corrections' }" @click="rightTab = 'corrections'">
              错字修正 <span>{{ corrections.length }}</span>
            </button>
            <button v-if="meeting.mediaKind === 'VIDEO'" type="button" class="seg-tab"
                    :class="{ active: rightTab === 'keyframes' }" @click="rightTab = 'keyframes'">
              屏幕画面 <span>{{ keyframes.length }}</span>
            </button>
          </div>
          <el-switch v-if="rightTab === 'transcript'" v-model="follow" size="small" active-text="跟随" />
        </div>

        <!-- 文字稿筛选与搜索 -->
        <div v-if="rightTab === 'transcript'" class="transcript-tools">
          <el-select v-model="speakerFilter" size="small" style="width: 155px">
            <el-option :label="`全部发言人 (${segments.length})`" value="all" />
            <el-option v-for="s in speakers" :key="String(s)"
                       :label="`${displaySpeaker(s)} (${speakerStats.get(s)?.count ?? 0})`"
                       :value="s as number" />
          </el-select>
          <el-input v-model="transcriptQuery" size="small" clearable :prefix-icon="Search"
                    placeholder="搜原话关键词…" style="flex: 1; min-width: 120px" @keyup.enter="jumpMatch(1)" />
          <template v-if="transcriptQuery.trim()">
            <span class="muted" style="font-size: 11.5px; white-space: nowrap">
              {{ matchedSeqs.length ? `${matchCursor + 1}/${matchedSeqs.length}` : '0 处' }}
            </span>
            <el-button-group v-if="matchedSeqs.length">
              <el-button size="small" :icon="ArrowUp" @click="jumpMatch(-1)" />
              <el-button size="small" :icon="ArrowDown" @click="jumpMatch(1)" />
            </el-button-group>
          </template>
        </div>

        <!-- 右栏滚动内容 -->
        <div class="pane-scroll right-scroll">
          <!-- Tab 1: 分段对话式文字稿 -->
          <template v-if="rightTab === 'transcript'">
            <el-empty v-if="!segments.length" description="转写完成后显示" :image-size="68" />
            <div v-else class="transcript-groups">
              <div v-for="g in groupedSegments" :key="g.key" class="spk-group">
                <div class="grp-head">
                  <span class="grp-avatar" :style="{ background: speakerColor(g.speaker) }">
                    {{ speakerInitial(g.speaker, g.speakerName) }}
                  </span>
                  <span class="grp-name" :title="g.speaker != null ? '点击修改发言人姓名' : ''"
                        @click="openRenameSpeakerIndex(g.speaker)">
                    {{ displaySpeaker(g.speaker, g.speakerName) }}
                  </span>
                  <span class="grp-time">{{ formatMs(g.startMs) }}</span>
                </div>
                <div class="grp-lines">
                  <div v-for="s in g.items" :id="`seg-${s.seq}`" :key="s.seq" class="seg-line"
                       :class="{ active: s.seq === activeSeq }" @click="seek(s.startMs, s.seq)">
                    <span class="seg-text">
                      <template v-for="(part, pi) in splitHighlight(s.text)" :key="pi">
                        <mark v-if="part.hit" class="hl-kw">{{ part.text }}</mark>
                        <template v-else>{{ part.text }}</template>
                      </template>
                    </span>
                    <el-tooltip v-if="s.rawText" :content="'识别原文：' + s.rawText" placement="top">
                      <span class="fixed-badge">已改</span>
                    </el-tooltip>
                    <span class="seg-actions" @click.stop>
                      <el-button link size="small" type="primary" :icon="Edit" title="编辑此句" @click="openEditSegment(s)" />
                      <el-button v-if="s.rawText" link size="small" type="warning" :icon="RefreshLeft" title="还原原文" @click="revertSeg(s.seq)" />
                    </span>
                  </div>
                </div>
              </div>
            </div>
          </template>

          <!-- Tab 2: 错字修正卡片 -->
          <template v-else-if="rightTab === 'corrections'">
            <div class="corr-tip">
              自动修正同音错字和专有名词：<span class="del">删除</span> / <span class="add">改为</span>，不合适可点右侧还原。
            </div>
            <el-empty v-if="!corrections.length" description="没有自动修正记录" :image-size="68" />
            <div v-else class="corr-list">
              <div v-for="row in corrections" :key="row.seq" class="corr-card">
                <div class="corr-head">
                  <span class="ref" @click="seek(row.startMs, row.seq)">▶ {{ formatMs(row.startMs) }}</span>
                  <span class="corr-spk" :style="{ color: speakerColor(row.speaker) }">
                    {{ displaySpeaker(row.speaker, row.speakerName) }}
                  </span>
                  <el-button link type="warning" size="small" style="margin-left: auto" @click="revertSeg(row.seq)">还原原文</el-button>
                </div>
                <div class="corr-diff">
                  <span v-for="(p, i) in charDiff(row.before, row.after)" :key="i" :class="p.type">{{ p.text }}</span>
                </div>
              </div>
            </div>
          </template>

          <!-- Tab 3: 屏幕画面 -->
          <template v-else>
            <div class="kf-bar">
              <span class="muted" style="font-size: 12px">自动截取 PPT / 共享屏幕翻页，点图跳到对应时刻</span>
              <el-button size="small" type="primary" :icon="Picture" :loading="extractingKeyframes" @click="runExtractKeyframes">
                {{ keyframes.length ? '重新截取' : '截取关键画面' }}
              </el-button>
            </div>
            <el-empty v-if="!keyframes.length" description="点右上角截取视频画面" :image-size="68" />
            <div v-else class="kf-grid">
              <div v-for="kf in keyframes" :key="kf.seq" class="kf-card">
                <img :src="withAuthQuery(kf.imageUrl)" class="kf-img" loading="lazy" @click="seek(kf.timestampMs)" />
                <div class="kf-foot">
                  <span class="ref" @click="seek(kf.timestampMs)">▶ {{ formatMs(kf.timestampMs) }}</span>
                  <el-button link type="primary" size="small" :icon="Edit" @click="openEditKeyframe(kf)">编辑说明</el-button>
                </div>
                <div class="kf-cap">{{ kf.caption || '暂无说明，可补充这页 PPT 要点便于搜索' }}</div>
              </div>
            </div>
          </template>
        </div>
      </section>
    </div>

    <!-- 底部常驻定制播放条（音频/视频统一同步） -->
    <footer class="player-dock">
      <div class="dock-controls">
        <button type="button" class="nudge-btn" title="快退 15 秒" @click="nudge(-15)">-15s</button>
        <button type="button" class="play-btn" :title="playing ? '暂停' : '播放'" @click="togglePlay">
          <svg v-if="playing" viewBox="0 0 24 24" width="16" height="16" fill="currentColor">
            <rect x="6" y="5" width="4" height="14" rx="1.2" /><rect x="14" y="5" width="4" height="14" rx="1.2" />
          </svg>
          <svg v-else viewBox="0 0 24 24" width="16" height="16" fill="currentColor" style="margin-left: 2px">
            <path d="M7 5.2v13.6a1 1 0 0 0 1.52.85l11-6.8a1 1 0 0 0 0-1.7l-11-6.8A1 1 0 0 0 7 5.2Z" />
          </svg>
        </button>
        <button type="button" class="nudge-btn" title="快进 15 秒" @click="nudge(15)">+15s</button>
      </div>

      <div class="dock-timeline">
        <span class="dock-time">{{ formatMs(currentMs) }}</span>
        <div class="scrub-wrap">
          <input type="range" class="scrub" :min="0" :max="totalDurationMs || 1" :value="currentMs"
                 :style="{ '--pct': `${progressPct}%` }" @input="onScrub" />
        </div>
        <span class="dock-time">{{ formatMs(totalDurationMs) }}</span>
      </div>

      <div v-if="activeSegment" class="dock-now" title="点击定位到正在播放的这句话" @click="scrollToActive">
        <span class="now-spk" :style="{ color: speakerColor(activeSegment.speaker) }">
          {{ displaySpeaker(activeSegment.speaker, activeSegment.speakerName) }}
        </span>
        <span class="now-text">{{ activeSegment.text }}</span>
      </div>

      <div class="dock-right">
        <button type="button" class="rate-btn" title="切换播放倍速" @click="cycleRate">{{ playbackRate }}x</button>
        <button type="button" class="mute-btn" :title="muted ? '取消静音' : '静音'" @click="toggleMute">
          <svg v-if="muted" viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
            <path d="M11 5 6 9H2v6h4l5 4V5Z" /><path d="m22 9-6 6" /><path d="m16 9 6 6" />
          </svg>
          <svg v-else viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
            <path d="M11 5 6 9H2v6h4l5 4V5Z" /><path d="M15.5 8.5a5 5 0 0 1 0 7" /><path d="M18.5 5.5a9 9 0 0 1 0 13" />
          </svg>
        </button>
      </div>
    </footer>

    <!-- 弹窗组 -->
    <el-dialog v-model="tplDlg.visible" title="选择纪要模板重新生成" width="540px">
      <div v-if="!tplDlg.creating">
        <el-radio-group v-model="tplDlg.selectedCode" style="display: flex; flex-direction: column; gap: 8px; width: 100%">
          <el-radio v-for="t in templates" :key="t.code" :value="t.code" border style="margin: 0; height: auto; padding: 8px 12px; width: 100%">
            <div><b>{{ t.name }}</b> <el-tag v-if="!t.builtin" size="small" type="info">自定义</el-tag></div>
            <div class="muted" style="font-size: 12px; white-space: normal">{{ t.description || t.instruction }}</div>
          </el-radio>
        </el-radio-group>
        <div style="margin-top: 10px">
          <el-button link type="primary" @click="tplDlg.creating = true">+ 新建自定义模板</el-button>
        </div>
      </div>
      <el-form v-else label-position="top">
        <el-form-item label="模板名称" required><el-input v-model="tplDlg.newName" maxlength="64" placeholder="如：招聘面试评估" /></el-form-item>
        <el-form-item label="场景简介"><el-input v-model="tplDlg.newDesc" maxlength="200" placeholder="简短说明适用会议类型" /></el-form-item>
        <el-form-item label="整理侧重点" required>
          <el-input v-model="tplDlg.newInstruction" type="textarea" :rows="4"
                    placeholder="告诉 AI 重点关注哪些方面（例如：候选人优势、风险点、录用建议）" />
        </el-form-item>
        <el-button size="small" @click="tplDlg.creating = false">返回列表</el-button>
        <el-button size="small" type="primary" @click="createCustomTemplate">保存模板</el-button>
      </el-form>
      <template #footer>
        <el-button @click="tplDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="tplDlg.loading" :disabled="tplDlg.creating" @click="resummarize()">开始生成</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="kfEdit.visible" :title="`编辑画面 #${kfEdit.seq + 1} 说明`" width="500px">
      <el-input v-model="kfEdit.caption" type="textarea" :rows="4" placeholder="记录这页 PPT / 屏幕展示的关键内容、数字或结论，保存后提问时也能搜到" />
      <template #footer>
        <el-button @click="kfEdit.visible = false">取消</el-button>
        <el-button type="primary" :loading="kfEdit.loading" @click="submitEditKeyframe">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="metaEdit.visible" title="编辑会议信息" width="480px">
      <el-form label-width="80px">
        <el-form-item label="标题" required><el-input v-model="metaEdit.title" maxlength="200" /></el-form-item>
        <el-form-item label="开会日期">
          <el-date-picker v-model="metaEdit.meetingDate" type="date" value-format="YYYY-MM-DD" clearable style="width: 100%" />
        </el-form-item>
        <el-form-item label="所属项目"><el-input v-model="metaEdit.project" maxlength="64" placeholder="如：星火项目" /></el-form-item>
        <el-form-item label="标签"><el-input v-model="metaEdit.tagsText" maxlength="255" placeholder="逗号或空格分隔，如：周会,技术评审" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="metaEdit.visible = false">取消</el-button>
        <el-button type="primary" :loading="metaEdit.loading" @click="submitMetaEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="segEdit.visible" :title="`编辑第 ${segEdit.seq + 1} 句`" width="520px">
      <div v-if="segEdit.rawText" class="muted" style="margin-bottom: 8px">识别原文：{{ segEdit.rawText }}</div>
      <el-input v-model="segEdit.text" type="textarea" :rows="4" />
      <template #footer>
        <el-button @click="segEdit.visible = false">取消</el-button>
        <el-button type="primary" :loading="segEdit.loading" @click="submitEditSegment">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="sumEdit.visible" title="编辑会议纪要" width="680px">
      <el-form label-position="top">
        <el-form-item label="概述">
          <el-input v-model="sumEdit.overview" type="textarea" :rows="3" />
        </el-form-item>
        <div v-for="(t, idx) in sumEdit.topics" :key="idx" style="border: 1px solid #e6ecf5; padding: 12px; border-radius: 8px; margin-bottom: 10px">
          <el-form-item :label="`议题 ${idx + 1} 标题`">
            <el-input v-model="t.title" />
          </el-form-item>
          <el-form-item label="要点">
            <el-input v-model="t.summary" type="textarea" :rows="2" />
          </el-form-item>
          <el-form-item label="结论（每行一条）">
            <el-input v-model="t.conclusionsText" type="textarea" :rows="2" />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="sumEdit.visible = false">取消</el-button>
        <el-button type="primary" :loading="sumEdit.loading" @click="submitEditSummary">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="todoEdit.visible" title="编辑待办" width="460px">
      <el-form label-width="70px">
        <el-form-item label="事项"><el-input v-model="todoEdit.task" maxlength="500" /></el-form-item>
        <el-form-item label="负责人"><el-input v-model="todoEdit.owner" maxlength="100" /></el-form-item>
        <el-form-item label="截止"><el-input v-model="todoEdit.due" maxlength="100" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="todoEdit.visible = false">取消</el-button>
        <el-button type="primary" :loading="todoEdit.loading" @click="submitEditTodo">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="spkDlg.visible" :title="`命名 说话人${spkDlg.speakerIndex}`" width="440px">
      <el-form label-width="80px">
        <el-form-item label="姓名">
          <el-input v-model="spkDlg.displayName" maxlength="64" placeholder="如：张三（留空清除）" clearable
                    @keyup.enter="submitRenameSpeaker" />
        </el-form-item>
        <el-form-item v-if="voiceprints.length" label="已有参会人">
          <div style="display: flex; gap: 6px; flex-wrap: wrap">
            <el-tag v-for="vp in voiceprints" :key="vp.id" size="small" style="cursor: pointer"
                    @click="spkDlg.displayName = vp.name">{{ vp.name }}</el-tag>
          </div>
        </el-form-item>
        <el-form-item v-if="spkDlg.hasEmbedding" label="记住声音">
          <el-checkbox v-model="spkDlg.saveVoiceprint">记住 TA 的声音（以后开会自动标出名字）</el-checkbox>
        </el-form-item>
      </el-form>
      <div class="muted">保存后会自动更新本场会议的待办负责人，方便后续按人名搜索。</div>
      <template #footer>
        <el-button @click="spkDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="spkDlg.loading" @click="submitRenameSpeaker">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="redo.visible" title="重新识别" width="480px">
      <el-form label-width="90px">
        <el-form-item label="参会人数">
          <el-input-number v-model="redo.speakerNum" :min="1" :max="20" placeholder="自动判断" controls-position="right" />
        </el-form-item>
        <el-form-item label="常用词/人名">
          <el-input v-model="redo.hotwords" maxlength="500" placeholder="空格隔开，帮助更准识别生僻词" />
        </el-form-item>
      </el-form>
      <div class="muted">重新识别会覆盖现有的文字稿、错字修正和纪要（手动添加的待办会保留）。</div>
      <template #footer>
        <el-button @click="redo.visible = false">取消</el-button>
        <el-button type="primary" :loading="redo.loading" @click="submitRedo">开始</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.ws-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

/* 顶部工作台栏 */
.ws-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 12px;
  flex-shrink: 0;
}
.ws-head-left { display: flex; align-items: center; gap: 12px; min-width: 0; flex: 1; }
.back-btn {
  width: 34px; height: 34px; border-radius: 9px;
  border: 1px solid #e2e8f0; background: #fff; color: #475569;
  display: inline-flex; align-items: center; justify-content: center;
  cursor: pointer; flex-shrink: 0; transition: all 0.15s;
}
.back-btn:hover { border-color: #cbd5e1; background: #f8fafc; color: #0f172a; }
.title-block { min-width: 0; flex: 1; }
.title-row { display: flex; align-items: center; gap: 10px; }
.title {
  margin: 0; font-size: 19px; font-weight: 700; color: #0f172a;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis; letter-spacing: -0.01em;
}
.status-pill {
  display: inline-flex; align-items: center; gap: 5px;
  font-size: 11.5px; font-weight: 500; padding: 2px 8px; border-radius: 999px; flex-shrink: 0;
}
.s-dot { width: 6px; height: 6px; border-radius: 50%; display: inline-block; }
.dot-done { background: #ecfdf5; color: #047857; }
.dot-done .s-dot { background: #10b981; }
.dot-run { background: #eff4ff; color: #2554d9; }
.dot-run .s-dot { background: #3b6ef5; }
.dot-fail { background: #fef2f2; color: #b91c1c; }
.dot-fail .s-dot { background: #ef4444; }

.quiet-meta {
  display: flex; align-items: center; gap: 10px; flex-wrap: wrap;
  margin-top: 3px; font-size: 12.5px; color: #64748b;
}
.pill-project { background: #eff4ff; color: #2554d9; font-weight: 500; padding: 0 7px; border-radius: 5px; font-size: 11.5px; }
.pill-tag { background: #f1f5f9; color: #64748b; padding: 0 6px; border-radius: 5px; font-size: 11.5px; }
.meta-more { color: #94a3b8; cursor: help; text-decoration: underline dotted; font-size: 12px; }
.ws-head-actions { display: flex; align-items: center; gap: 8px; flex-shrink: 0; }

.progress-banner {
  background: #fff; border: 1px solid #e6ecf5; border-radius: 12px;
  padding: 14px 20px; margin-bottom: 12px; flex-shrink: 0;
}
.progress-meta {
  display: flex; align-items: center; justify-content: center; gap: 8px; flex-wrap: wrap;
  margin-top: 8px; font-size: 12.5px; color: #64748b;
}
.progress-timer { color: #2554d9; font-weight: 600; font-variant-numeric: tabular-nums; }
.progress-sep { color: #cbd5e1; }

/* 紧凑上下文栏（发言人 + 关键词） */
.context-bar {
  display: flex; align-items: center; justify-content: space-between; gap: 14px; flex-wrap: wrap;
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 10px;
  padding: 8px 14px; margin-bottom: 12px; flex-shrink: 0;
}
.ctx-group { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.ctx-label { font-size: 11.5px; font-weight: 600; color: #94a3b8; margin-right: 2px; }
.spk-pill {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 3px 9px 3px 4px; border-radius: 999px;
  border: 1px solid #e6ecf5; background: #f8fafc;
  cursor: pointer; font-size: 12.5px; color: #1e293b; transition: all 0.14s;
}
.spk-pill:hover { border-color: #9db6fa; background: #eff4ff; }
.spk-dot {
  width: 20px; height: 20px; border-radius: 50%; color: #fff;
  font-size: 10.5px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center;
}
.spk-name { font-weight: 500; }
.vp-ok { color: #059669; font-weight: 700; font-size: 11px; }
.term-pill {
  border: 1px solid #e6ecf5; background: #f8fafc; color: #475569;
  font-size: 12px; padding: 2px 8px; border-radius: 6px; cursor: pointer; transition: all 0.14s;
}
.term-pill:hover { border-color: #3b6ef5; background: #eff4ff; color: #2554d9; }

/* 核心双栏工作台 */
.split-body {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 0.95fr);
  gap: 14px;
  padding-bottom: 12px;
}
.pane {
  background: #ffffff;
  border: 1px solid #e6ecf5;
  border-radius: 12px;
  box-shadow: var(--shadow-card);
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}
.pane-head {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  padding: 12px 18px; border-bottom: 1px solid #f1f5f9; flex-shrink: 0;
}
.pane-title { font-size: 14.5px; font-weight: 700; color: #0f172a; }
.pane-head-right { display: flex; align-items: center; gap: 8px; }
.tpl-badge { background: #eff4ff; color: #2554d9; font-size: 11.5px; font-weight: 500; padding: 2px 8px; border-radius: 999px; }
.pane-scroll { flex: 1; min-height: 0; overflow-y: auto; }

/* 左栏文档风纪要 */
.doc-body { padding: 20px 24px 28px; }
.doc-section { padding-bottom: 22px; margin-bottom: 22px; border-bottom: 1px solid #f1f5f9; }
.doc-section:last-child { border-bottom: none; margin-bottom: 0; padding-bottom: 0; }
.sec-label {
  display: flex; align-items: center; gap: 7px;
  font-size: 13px; font-weight: 700; color: #64748b; letter-spacing: 0.3px; margin-bottom: 12px;
}
.sec-count {
  background: #f1f5f9; color: #475569; font-size: 11px; font-weight: 600;
  padding: 1px 7px; border-radius: 999px;
}
.overview-text { font-size: 14.5px; line-height: 1.85; color: #1e293b; }
.ai-foot { margin-top: 10px; font-size: 12px; color: #94a3b8; }

.topic-item { padding: 14px 0; border-bottom: 1px dashed #eef2f6; }
.topic-item:first-of-type { padding-top: 2px; }
.topic-item:last-of-type { border-bottom: none; padding-bottom: 0; }
.topic-head { display: flex; align-items: baseline; gap: 9px; margin-bottom: 6px; }
.topic-idx {
  font-size: 11px; font-weight: 700; color: #3b6ef5; background: #eff4ff;
  padding: 1px 6px; border-radius: 5px; font-variant-numeric: tabular-nums; flex-shrink: 0;
}
.topic-title { font-size: 15px; font-weight: 700; color: #0f172a; line-height: 1.45; }
.topic-summary { font-size: 14px; line-height: 1.75; color: #334155; }
.conclusions { margin: 8px 0 0; padding-left: 18px; color: #334155; font-size: 13.5px; line-height: 1.75; }
.conclusions li { margin-bottom: 3px; }
.refs { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 9px; }
.ref {
  display: inline-flex; align-items: center; gap: 3px;
  color: #2554d9; background: #eff4ff; padding: 2px 9px; border-radius: 999px;
  font-size: 12px; font-weight: 500; cursor: pointer; white-space: nowrap; transition: all 0.14s;
}
.ref:hover { background: #3b6ef5; color: #fff; }

/* 待办交互行 */
.todo-list { display: flex; flex-direction: column; gap: 6px; }
.todo-row {
  display: flex; align-items: flex-start; gap: 10px;
  padding: 10px 12px; border-radius: 9px; border: 1px solid #f1f5f9; background: #fafcff;
  transition: all 0.14s;
}
.todo-row:hover { border-color: #dce6fe; background: #f4f7ff; }
.todo-row.isDone { opacity: 0.6; background: #f8fafc; }
.todo-row.isDone .todo-task { text-decoration: line-through; color: #94a3b8; }
.todo-main { flex: 1; min-width: 0; }
.todo-task { font-size: 14px; color: #0f172a; line-height: 1.5; font-weight: 500; }
.todo-meta { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-top: 6px; }
.todo-pill { font-size: 11.5px; color: #475569; background: #eef2f7; padding: 1px 8px; border-radius: 999px; }
.todo-pill.due { background: #fef3c7; color: #92400e; }
.todo-edit-btn { opacity: 0.25; transition: opacity 0.14s; flex-shrink: 0; }
.todo-row:hover .todo-edit-btn { opacity: 1; }

/* 右栏：视频 + 分段切换 + 对话式文字稿 */
.video-box { border-bottom: 1px solid #f1f5f9; background: #f8fafc; flex-shrink: 0; }
.video-bar { display: flex; align-items: center; justify-content: space-between; padding: 6px 14px; font-size: 12px; color: #475569; }
.video-label { display: inline-flex; align-items: center; gap: 5px; font-weight: 600; }
.video-el { display: block; width: 100%; max-height: 220px; background: #0f172a; }

.right-head { padding: 9px 14px; }
.seg-tabs {
  display: inline-flex; background: #f1f5f9; padding: 3px; border-radius: 8px; gap: 2px;
}
.seg-tab {
  border: none; background: transparent; padding: 5px 11px; border-radius: 6px;
  font-size: 12.5px; font-weight: 600; color: #64748b; cursor: pointer;
  display: inline-flex; align-items: center; gap: 5px; transition: all 0.14s;
}
.seg-tab span { font-size: 11px; color: #94a3b8; font-weight: 500; }
.seg-tab.active { background: #ffffff; color: #0f172a; box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08); }
.seg-tab.active span { color: #3b6ef5; }

.transcript-tools {
  display: flex; align-items: center; gap: 8px; padding: 9px 14px;
  border-bottom: 1px solid #f1f5f9; background: #fafbfd; flex-shrink: 0;
}
.right-scroll { padding: 12px 14px 20px; }

.transcript-groups { display: flex; flex-direction: column; gap: 16px; }
.spk-group { display: flex; flex-direction: column; gap: 4px; }
.grp-head { display: flex; align-items: center; gap: 8px; padding: 0 6px; }
.grp-avatar {
  width: 24px; height: 24px; border-radius: 50%; color: #fff;
  font-size: 11px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0;
}
.grp-name { font-size: 13px; font-weight: 600; color: #0f172a; cursor: pointer; }
.grp-name:hover { color: #3b6ef5; }
.grp-time { font-size: 11.5px; color: #94a3b8; font-variant-numeric: tabular-nums; }
.grp-lines { padding-left: 28px; display: flex; flex-direction: column; gap: 2px; }
.seg-line {
  display: flex; align-items: baseline; gap: 6px;
  padding: 5px 9px; border-radius: 7px; cursor: pointer;
  font-size: 13.5px; line-height: 1.65; color: #334155; transition: background 0.12s;
}
.seg-line:hover { background: #f8fafc; }
.seg-line.active { background: #eff4ff; color: #0f172a; box-shadow: inset 3px 0 0 #3b6ef5; }
.seg-text { flex: 1; }
.fixed-badge {
  font-size: 10.5px; color: #059669; background: #ecfdf5; padding: 0 5px; border-radius: 4px; flex-shrink: 0;
}
.seg-actions { opacity: 0; display: inline-flex; gap: 2px; flex-shrink: 0; transition: opacity 0.12s; }
.seg-line:hover .seg-actions { opacity: 1; }
.hl-kw { background: #fde68a; color: #0f172a; padding: 0 3px; border-radius: 3px; }

/* 错字修正卡片 */
.corr-tip { font-size: 12px; color: #64748b; margin-bottom: 10px; line-height: 1.6; }
.corr-list { display: flex; flex-direction: column; gap: 8px; }
.corr-card { border: 1px solid #eef2f7; border-radius: 9px; padding: 10px 12px; background: #fafcff; }
.corr-head { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; }
.corr-spk { font-size: 12.5px; font-weight: 600; }
.corr-diff { font-size: 13.5px; line-height: 1.7; color: #1e293b; }
.del { color: #dc2626; text-decoration: line-through; background: #fef2f2; padding: 0 2px; border-radius: 3px; }
.add { color: #059669; font-weight: 600; background: #ecfdf5; padding: 0 2px; border-radius: 3px; }

/* 屏幕画面 */
.kf-bar { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 10px; }
.kf-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.kf-card { border: 1px solid #e6ecf5; border-radius: 10px; padding: 8px; background: #fff; }
.kf-img { width: 100%; height: 118px; object-fit: cover; border-radius: 6px; cursor: pointer; background: #0f172a; display: block; }
.kf-foot { display: flex; justify-content: space-between; align-items: center; margin-top: 6px; }
.kf-cap { font-size: 12px; color: #475569; margin-top: 4px; line-height: 1.5; white-space: pre-wrap; }

/* 底部常驻定制播放条 */
.player-dock {
  flex-shrink: 0;
  display: flex; align-items: center; gap: 14px;
  background: #ffffff;
  border: 1px solid #e6ecf5;
  border-bottom: none;
  border-radius: 14px 14px 0 0;
  padding: 10px 18px;
  box-shadow: 0 -4px 18px rgba(15, 23, 42, 0.05);
}
.dock-controls { display: flex; align-items: center; gap: 6px; flex-shrink: 0; }
.play-btn {
  width: 36px; height: 36px; border-radius: 50%; border: none;
  background: linear-gradient(135deg, #3b6ef5 0%, #6366f1 100%);
  color: #fff; cursor: pointer;
  display: inline-flex; align-items: center; justify-content: center;
  box-shadow: 0 3px 10px rgba(59, 110, 245, 0.35); transition: transform 0.12s;
}
.play-btn:hover { transform: scale(1.05); }
.nudge-btn {
  border: 1px solid #e2e8f0; background: #f8fafc; color: #475569;
  font-size: 11px; font-weight: 600; padding: 4px 7px; border-radius: 6px; cursor: pointer;
}
.nudge-btn:hover { border-color: #cbd5e1; background: #eff4ff; color: #2554d9; }

.dock-timeline { display: flex; align-items: center; gap: 10px; flex: 1; min-width: 180px; }
.dock-time { font-size: 12px; color: #64748b; font-variant-numeric: tabular-nums; min-width: 38px; text-align: center; }
.scrub-wrap { flex: 1; display: flex; align-items: center; }
.scrub {
  -webkit-appearance: none; appearance: none; width: 100%; height: 5px; border-radius: 999px; cursor: pointer; outline: none;
  background: linear-gradient(to right, #3b6ef5 0%, #3b6ef5 var(--pct, 0%), #e2e8f0 var(--pct, 0%), #e2e8f0 100%);
}
.scrub::-webkit-slider-thumb {
  -webkit-appearance: none; appearance: none; width: 13px; height: 13px; border-radius: 50%;
  background: #3b6ef5; border: 2px solid #fff; box-shadow: 0 1px 4px rgba(15, 23, 42, 0.28);
}

.dock-now {
  max-width: 280px; display: flex; align-items: center; gap: 6px;
  padding: 4px 10px; border-radius: 8px; background: #f8fafc; border: 1px solid #f1f5f9;
  font-size: 12px; cursor: pointer; overflow: hidden; flex-shrink: 1;
}
.dock-now:hover { background: #eff4ff; border-color: #dce6fe; }
.now-spk { font-weight: 600; flex-shrink: 0; }
.now-text { color: #475569; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

.dock-right { display: flex; align-items: center; gap: 6px; flex-shrink: 0; }
.rate-btn {
  min-width: 44px; height: 28px; border: 1px solid #e2e8f0; border-radius: 7px;
  background: #f8fafc; color: #334155; font-size: 12px; font-weight: 700;
  cursor: pointer; font-variant-numeric: tabular-nums;
}
.rate-btn:hover { border-color: #3b6ef5; color: #2554d9; background: #eff4ff; }
.mute-btn {
  width: 30px; height: 28px; border: 1px solid #e2e8f0; border-radius: 7px;
  background: #f8fafc; color: #475569; display: inline-flex; align-items: center; justify-content: center; cursor: pointer;
}
.mute-btn:hover { border-color: #cbd5e1; color: #0f172a; }

@media (max-width: 1024px) {
  .ws-shell { height: auto; }
  .split-body { grid-template-columns: 1fr; }
  .pane { max-height: 75vh; }
  .dock-now { display: none; }
  .player-dock { position: sticky; bottom: 0; z-index: 20; }
}
</style>
