<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import { api, type MetricsOverview } from '../api'
import { STATUS_TEXT, STATUS_TYPE, formatDateTime, formatMs } from '../utils'

const router = useRouter()
const data = ref<MetricsOverview | null>(null)
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    data.value = await api.metricsOverview()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    loading.value = false
  }
}

const fmtDurationHours = (sec: number) => {
  if (sec < 3600) return `${Math.round(sec / 60)} 分钟`
  return `${(sec / 3600).toFixed(1)} 小时`
}

const fmtSpeedTime = (rtf: number | null) => {
  if (!rtf || rtf <= 0) return '-'
  const secFor10Min = Math.max(1, Math.round(600 * rtf))
  if (secFor10Min < 60) return `约 ${secFor10Min} 秒`
  return `约 ${(secFor10Min / 60).toFixed(1)} 分钟`
}

const fmtSpeedRatio = (rtf: number | null) => {
  if (!rtf || rtf <= 0) return '-'
  return `约 ${Math.max(1, Math.round(1 / rtf))} 倍实时`
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2 style="margin: 0">使用统计</h2>
        <div class="muted" style="margin-top: 4px">
          查看累计整理的会议时长、处理速度、待办完成进度和 AI 费用估算
        </div>
      </div>
      <div style="display: flex; align-items: center; gap: 10px">
        <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <template v-if="data">
      <div class="kpi-grid">
        <el-card shadow="never" class="kpi">
          <div class="kpi-label">已整理会议</div>
          <div class="kpi-val">{{ data.doneMeetings }} <span class="kpi-sub">/ 共 {{ data.totalMeetings }} 场</span></div>
          <div class="muted">累计整理 {{ fmtDurationHours(data.totalDurationSec) }}<span v-if="data.failedMeetings"> · 失败 {{ data.failedMeetings }} 场</span></div>
        </el-card>
        <el-card shadow="never" class="kpi">
          <div class="kpi-label">语音转文字效率</div>
          <el-tooltip :content="`相对录音时长的处理倍速：${fmtSpeedRatio(data.avgRtf)}（实时率 RTF = ${data.avgRtf.toFixed(3)} · 引擎：${data.asrProvider}）`" placement="top">
            <div class="kpi-val">
              {{ data.avgRtf > 0 ? fmtSpeedTime(data.avgRtf) : '-' }}
              <span v-if="data.avgRtf > 0" class="kpi-sub">/ 转 10 分钟录音</span>
            </div>
          </el-tooltip>
          <div class="muted">共转出 {{ data.totalSegments }} 句 · 自动修正错字 {{ data.correctedSegments }} 句</div>
        </el-card>
        <el-card shadow="never" class="kpi">
          <div class="kpi-label">待办跟进进度</div>
          <div class="kpi-val">{{ data.doneTodos }}/{{ data.totalTodos }} <span class="kpi-sub">项已完成</span></div>
          <div class="muted">待发送提醒 {{ data.pendingReminders }} 条</div>
        </el-card>
        <el-card shadow="never" class="kpi">
          <div class="kpi-label">AI 纪要预估费用</div>
          <el-tooltip :content="`仅统计大模型接口 Token 费用：输入 ${(data.totalPromptTokens / 1000).toFixed(1)}K · 输出 ${(data.totalCompletionTokens / 1000).toFixed(1)}K · 过滤无效引用 ${data.totalInvalidRefs} 处`" placement="top">
            <div class="kpi-val">¥{{ data.estimatedCostCny.toFixed(2) }}</div>
          </el-tooltip>
          <div class="muted">仅大模型接口用量 · 语音识别与截帧均本地免费</div>
        </el-card>
      </div>

      <div class="asset-strip">
        <span class="asset-label">团队知识沉淀（本地免费）：</span>
        <span>常用词 <b>{{ data.glossaryCount }}</b> 个</span>
        <span class="sep">·</span>
        <span>已记住参会人声音 <b>{{ data.voiceprintCount }}</b> 位</span>
        <span class="sep">·</span>
        <span>已截取屏幕画面 <b>{{ data.keyframeCount }}</b> 张</span>
      </div>

      <el-card shadow="never" style="margin-top: 14px">
        <template #header><b>最近整理的会议</b></template>
        <el-table :data="data.recentMeetings" empty-text="还没有会议记录"
                  @row-click="(r: MetricsOverview['recentMeetings'][number]) => router.push(`/meetings/${r.id}`)"
                  row-class-name="clickable">
          <el-table-column prop="title" label="会议标题" min-width="220" show-overflow-tooltip />
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="STATUS_TYPE[row.status as keyof typeof STATUS_TYPE]">
                {{ STATUS_TEXT[row.status as keyof typeof STATUS_TEXT] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="会议时长" width="100">
            <template #default="{ row }">{{ row.durationSec ? formatMs(row.durationSec * 1000) : '-' }}</template>
          </el-table-column>
          <el-table-column label="转写效率" width="130">
            <template #default="{ row }">{{ fmtSpeedRatio(row.rtf) }}</template>
          </el-table-column>
          <el-table-column label="整理耗时" width="100">
            <template #default="{ row }">{{ row.asrElapsedMs != null ? `${(row.asrElapsedMs / 1000).toFixed(0)} 秒` : '-' }}</template>
          </el-table-column>
          <el-table-column label="上传时间" width="150">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
        </el-table>
      </el-card>
    </template>
  </div>
</template>

<style scoped>
.kpi-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 14px; }
.kpi { position: relative; overflow: hidden; }
.kpi::before { content: ''; position: absolute; top: 0; left: 0; right: 0; height: 3px; background: linear-gradient(90deg, #3b6ef5, #6366f1); opacity: 0.85; }
.kpi-label { font-size: 13px; font-weight: 500; color: #64748b; }
.kpi-val { font-size: 28px; font-weight: 700; color: #0f172a; margin: 8px 0 6px; font-variant-numeric: tabular-nums; letter-spacing: -0.02em; }
.kpi-sub { font-size: 13px; font-weight: 500; color: #64748b; }
.asset-strip {
  display: flex; align-items: center; gap: 10px; flex-wrap: wrap;
  margin-top: 12px; padding: 10px 16px; border-radius: 10px;
  background: #ffffff; border: 1px solid #e6ecf5; font-size: 13px; color: #475569;
}
.asset-label { font-weight: 600; color: #0f172a; }
.asset-strip b { color: #2554d9; font-weight: 700; }
.sep { color: #cbd5e1; }
:deep(.clickable) { cursor: pointer; }
</style>
