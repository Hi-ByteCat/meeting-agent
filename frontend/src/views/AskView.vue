<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Promotion, VideoPause } from '@element-plus/icons-vue'
import { api, openPostStream, type Citation, type Meeting, type MeetingFacets } from '../api'
import { formatMs, speakerLabel, splitCitations } from '../utils'

/** 和后端 RagChatService.NOT_FOUND 保持一致 */
const NOT_FOUND = '会议记录中没有找到相关内容。'
const KIND_TEXT: Record<Citation['kind'], string> = {
  TRANSCRIPT: '原话记录', TOPIC: '纪要议题', TODO: '待办事项', KEYFRAME: '屏幕画面',
}
const EXAMPLES = ['上次会定的上线时间是什么时候？', '关于预算或成本有哪些结论？', '有哪些待办还没确定负责人？']

const router = useRouter()
const question = ref('')
const meetingId = ref<number | null>(null)
const project = ref('')
const tag = ref('')
const dateRange = ref<[string, string] | null>(null)
const meetings = ref<Meeting[]>([])
const facets = ref<MeetingFacets>({ projects: [], tags: [] })
const asked = ref('')
const answer = ref('')
const citations = ref<Citation[]>([])
const loading = ref(false)
const highlight = ref<number | null>(null)
let close: (() => void) | null = null

// 流式时要等回答全部出来才知道是不是拒答：拒答时不显示出处，避免"没找到"下面还挂着一排片段
const refused = computed(() => !loading.value && answer.value.trim().startsWith('会议记录中没有找到') &&
  !/\[\d+]/.test(answer.value))
const parts = computed(() => splitCitations(answer.value))

onMounted(async () => {
  const [mRes, fRes] = await Promise.allSettled([api.meetings(1, 100), api.meetingFacets()])
  if (mRes.status === 'fulfilled') {
    meetings.value = mRes.value.records.filter((m) => m.status === 'DONE')
  }
  if (fRes.status === 'fulfilled') {
    facets.value = fRes.value
  }
})
onUnmounted(() => close?.())

function ask(q?: string) {
  const text = (q ?? question.value).trim()
  if (!text || loading.value) return
  question.value = text
  asked.value = text
  answer.value = ''
  citations.value = []
  highlight.value = null
  loading.value = true
  const payload = {
    question: text,
    meetingId: meetingId.value,
    project: project.value || null,
    tag: tag.value || null,
    fromDate: dateRange.value?.[0] ?? null,
    toDate: dateRange.value?.[1] ?? null,
  }
  close = openPostStream('/api/rag/ask/stream', payload, {
    citations: (d) => (citations.value = JSON.parse(d)),
    message: (d) => (answer.value += d),
    error: (m) => {
      loading.value = false
      ElMessage.error(m)
    },
    done: () => {
      loading.value = false
      if (!citations.value.length && !answer.value) answer.value = NOT_FOUND
    },
  }, (m) => {
    loading.value = false
    ElMessage.error(m)
  })
}

function stopAsk() {
  close?.()
  loading.value = false
}

function focusCitation(n: number) {
  highlight.value = n
  document.getElementById(`cite-${n}`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
}

function open(c: Citation) {
  router.push({ path: `/meetings/${c.meetingId}`, query: c.startMs !== null ? { t: c.startMs } : {} })
}
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2 style="margin: 0">查细节</h2>
        <div class="muted" style="margin-top: 2px">快速查某句话、具体数字或结论出自哪场会议，每条回答都带出处，点击即可回听录音</div>
      </div>
    </div>
    <el-card shadow="never">
      <div class="ask-filters">
        <el-select v-model="meetingId" placeholder="全部会议" clearable style="width: 220px" size="small">
          <el-option v-for="m in meetings" :key="m.id" :label="m.title" :value="m.id" />
        </el-select>
        <el-select v-model="project" placeholder="全部项目" clearable style="width: 140px" size="small">
          <el-option v-for="p in facets.projects" :key="p" :label="p" :value="p" />
        </el-select>
        <el-select v-model="tag" placeholder="全部标签" clearable style="width: 130px" size="small">
          <el-option v-for="t in facets.tags" :key="t" :label="t" :value="t" />
        </el-select>
        <el-date-picker v-model="dateRange" type="daterange" size="small" value-format="YYYY-MM-DD"
                        range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" style="width: 230px" />
      </div>
      <div class="ask-bar">
        <el-input v-model="question" placeholder="输入你想查的问题，例如：上次会定的上线时间是什么时候？" maxlength="500"
                  @keyup.enter="ask()" />
        <el-button v-if="loading" type="danger" plain :icon="VideoPause" @click="stopAsk">停止</el-button>
        <el-button v-else type="primary" :icon="Promotion" @click="ask()">提问</el-button>
      </div>
      <div class="examples">
        <span class="muted">试试：</span>
        <el-link v-for="e in EXAMPLES" :key="e" type="primary" :underline="false" @click="ask(e)">{{ e }}</el-link>
      </div>
    </el-card>

    <el-card v-if="asked" shadow="never" style="margin-top: 12px">
      <div class="q">{{ asked }}</div>
      <div class="answer pre-wrap">
        <template v-for="(p, i) in parts" :key="i">
          <span v-if="'text' in p">{{ p.text }}</span>
          <span v-else class="cite" @click="focusCitation(p.cite)">{{ p.cite }}</span>
        </template>
        <span v-if="loading" class="cursor">▍</span>
      </div>
      <div class="muted" style="margin-top: 8px">回答只依据真实会议内容，点数字编号可定位下方原话出处；会议里没聊过的会直接告知没找到</div>
    </el-card>

    <template v-if="citations.length && !refused">
      <h3 class="cite-title">参考出处（共 {{ citations.length }} 条，点击右侧可跳回录音）</h3>
      <el-card v-for="c in citations" :id="`cite-${c.index}`" :key="c.index" shadow="never" class="citation"
               :class="{ hl: highlight === c.index }">
        <div class="cite-head">
          <span class="cite">{{ c.index }}</span>
          <b>{{ c.meetingTitle }}</b>
          <el-tag size="small" :type="c.kind === 'TRANSCRIPT' ? 'info' : 'success'">{{ KIND_TEXT[c.kind] }}</el-tag>
          <span v-if="c.startMs !== null" class="muted">{{ formatMs(c.startMs) }}</span>
          <span v-if="c.speakerNames?.length" class="muted">{{ c.speakerNames.join('、') }}</span>
          <span v-else-if="c.speakers?.length" class="muted">{{ c.speakers.map((s) => speakerLabel(s)).join('、') }}</span>
          <span class="muted">匹配度 {{ Math.min(100, Math.round(c.score * 100)) }}%</span>
          <el-link type="primary" :underline="false" style="margin-left: auto" @click="open(c)">在会议中查看 →</el-link>
        </div>
        <div class="cite-text pre-wrap">{{ c.text }}</div>
      </el-card>
    </template>
  </div>
</template>

<style scoped>
.ask-filters { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 12px; }
.ask-bar { display: flex; gap: 10px; }
.examples { display: flex; gap: 8px; align-items: center; margin-top: 12px; flex-wrap: wrap; }
.examples :deep(.el-link) { background: #f8fafc; border: 1px solid #e6ecf5; padding: 3px 10px; border-radius: 999px; font-size: 12.5px; }
.examples :deep(.el-link:hover) { background: #eff4ff; border-color: #c5d6fc; }
.q { font-weight: 700; font-size: 16px; color: #0f172a; margin-bottom: 10px; }
.answer { line-height: 1.85; color: #1e293b; font-size: 14.5px; }
.cursor { animation: blink 1s step-end infinite; color: #3b6ef5; }
@keyframes blink { 50% { opacity: 0; } }
.cite-title { font-size: 15px; font-weight: 600; color: #0f172a; margin: 20px 0 10px; }
.citation { margin-bottom: 10px; transition: box-shadow 0.2s, border-color 0.2s; }
.citation.hl { box-shadow: 0 0 0 2px #3b6ef5 inset !important; border-color: #3b6ef5 !important; }
.cite-head { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; margin-bottom: 8px; }
.cite-text { color: #475569; font-size: 13px; line-height: 1.7; max-height: 140px; overflow-y: auto;
  background: #f8fafc; padding: 10px 12px; border-radius: 8px; }
</style>
