import type { MeetingStatus } from './api'

/** 毫秒 → 12:05 或 1:02:05 */
export function formatMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) return '--:--'
  const t = Math.floor(ms / 1000)
  const h = Math.floor(t / 3600)
  const m = Math.floor((t % 3600) / 60)
  const s = t % 60
  const mm = String(m).padStart(2, '0')
  const ss = String(s).padStart(2, '0')
  return h ? `${h}:${mm}:${ss}` : `${mm}:${ss}`
}

export function formatSize(bytes: number): string {
  if (bytes >= 1 << 30) return (bytes / (1 << 30)).toFixed(1) + ' GB'
  if (bytes >= 1 << 20) return (bytes / (1 << 20)).toFixed(1) + ' MB'
  return Math.max(1, Math.round(bytes / 1024)) + ' KB'
}

export function formatDateTime(s: string | null | undefined): string {
  return s ? s.replace('T', ' ').slice(0, 16) : ''
}

const SPEAKER_COLORS = ['#409eff', '#e6a23c', '#67c23a', '#f56c6c', '#9b59b6', '#16a085', '#d35400', '#7f8c8d']

export function speakerColor(speaker: number | null | undefined): string {
  return speaker === null || speaker === undefined ? '#909399' : SPEAKER_COLORS[speaker % SPEAKER_COLORS.length]
}

export function speakerLabel(speaker: number | null | undefined, customName?: string | null): string {
  if (customName && customName.trim()) return customName.trim()
  return speaker === null || speaker === undefined ? '未知' : `说话人${speaker}`
}

export const STATUS_TEXT: Record<MeetingStatus, string> = {
  UPLOADED: '已上传',
  QUEUED: '排队中',
  TRANSCRIBING: '语音识别中',
  TRANSCRIBED: '转写完成',
  SUMMARIZING: '生成纪要中',
  DONE: '已完成',
  FAILED: '失败',
}

export const STATUS_TYPE: Record<MeetingStatus, 'success' | 'warning' | 'danger' | 'info' | 'primary'> = {
  UPLOADED: 'info',
  QUEUED: 'info',
  TRANSCRIBING: 'warning',
  TRANSCRIBED: 'warning',
  SUMMARIZING: 'warning',
  DONE: 'success',
  FAILED: 'danger',
}

/** 处理中的状态：详情页要订阅进度 */
export const isProcessing = (s: MeetingStatus) => ['QUEUED', 'TRANSCRIBING', 'TRANSCRIBED', 'SUMMARIZING'].includes(s)

/** 进度事件的 stage → 进度条第几步（排队、识别、校对、纪要、完成） */
export function stageStep(stage: string): number {
  if (stage === 'QUEUED' || stage === 'UPLOADED') return 0
  if (stage === 'TRANSCRIBING') return 1
  if (stage === 'CORRECTING' || stage === 'CORRECTED') return 2
  if (stage === 'DONE') return 5
  return 3 // TRANSCRIBED、SUMMARIZING、GENERATING、MAP、REDUCE
}

export type DiffPart = { text: string; type: 'same' | 'del' | 'add' }

/**
 * 逐字对比（最长公共子序列）：校对对照页把删掉的字标红、加上的字标绿。
 * 句子一般几十个字，O(n·m) 足够
 */
export function charDiff(before: string, after: string): DiffPart[] {
  const a = Array.from(before)
  const b = Array.from(after)
  const n = a.length
  const m = b.length
  const dp: number[][] = Array.from({ length: n + 1 }, () => new Array<number>(m + 1).fill(0))
  for (let i = n - 1; i >= 0; i--) {
    for (let j = m - 1; j >= 0; j--) {
      dp[i][j] = a[i] === b[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1])
    }
  }
  const parts: DiffPart[] = []
  const push = (text: string, type: DiffPart['type']) => {
    const last = parts[parts.length - 1]
    if (last && last.type === type) last.text += text
    else parts.push({ text, type })
  }
  let i = 0
  let j = 0
  while (i < n && j < m) {
    if (a[i] === b[j]) {
      push(a[i], 'same')
      i++
      j++
    } else if (dp[i + 1][j] >= dp[i][j + 1]) {
      push(a[i++], 'del')
    } else {
      push(b[j++], 'add')
    }
  }
  while (i < n) push(a[i++], 'del')
  while (j < m) push(b[j++], 'add')
  return parts
}

/** 把回答里的 [2] 这样的引用拆出来，渲染成可点击的标记 */
export function splitCitations(text: string): ({ text: string } | { cite: number })[] {
  const out: ({ text: string } | { cite: number })[] = []
  const re = /\[(\d+)]/g
  let last = 0
  let m: RegExpExecArray | null
  while ((m = re.exec(text))) {
    if (m.index > last) out.push({ text: text.slice(last, m.index) })
    out.push({ cite: Number(m[1]) })
    last = m.index + m[0].length
  }
  if (last < text.length) out.push({ text: text.slice(last) })
  return out
}

const escapeHtml = (s: string) =>
  s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;')

const inline = (s: string) =>
  s.replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>').replace(/`([^`]+)`/g, '<code>$1</code>')

/**
 * 极简 Markdown → HTML：只支持助手回答里常见的标题、加粗、行内代码、列表。
 * 先整体转义再加标签，模型输出里的任何 HTML 都会原样显示成文字，不会被浏览器执行（防 XSS）
 */
export function renderMarkdown(md: string): string {
  const out: string[] = []
  let list: 'ul' | 'ol' | null = null
  const closeList = () => {
    if (list) out.push(`</${list}>`)
    list = null
  }
  for (const raw of escapeHtml(md).split('\n')) {
    const line = raw.trimEnd()
    const h = /^(#{1,4})\s+(.*)$/.exec(line)
    const ul = /^\s*[-*]\s+(.*)$/.exec(line)
    const ol = /^\s*\d+[.、)]\s+(.*)$/.exec(line)
    if (h) {
      closeList()
      out.push(`<h4>${inline(h[2])}</h4>`)
    } else if (ul || ol) {
      const type = ul ? 'ul' : 'ol'
      if (list !== type) {
        closeList()
        out.push(`<${type}>`)
        list = type
      }
      out.push(`<li>${inline((ul ?? ol)![1])}</li>`)
    } else if (!line.trim()) {
      closeList()
    } else {
      closeList()
      out.push(`<p>${inline(line)}</p>`)
    }
  }
  closeList()
  return out.join('')
}
