<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Calendar, Clock, Close, Delete, Filter, Headset, MoreFilled, Plus,
  QuestionFilled, Search, UploadFilled, User, VideoCamera,
} from '@element-plus/icons-vue'
import { api, type Meeting, type MeetingFacets } from '../api'
import { STATUS_TEXT, formatDateTime, formatMs, isProcessing } from '../utils'
import UploadDialog from '../components/UploadDialog.vue'

const router = useRouter()
const rows = ref<Meeting[]>([])
const facets = ref<MeetingFacets>({ projects: [], tags: [] })
const total = ref(0)
const page = ref(1)
const size = 12
const keyword = ref('')
const projectFilter = ref('')
const tagFilter = ref('')
const dateRange = ref<[string, string] | null>(null)
const loading = ref(false)
const showUpload = ref(false)
const droppedFile = ref<File | null>(null)
const dragging = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)
const GUIDE_KEY = 'meeting-agent:hide-guide'
const showGuide = ref(localStorage.getItem(GUIDE_KEY) !== '1')
let timer: number | undefined

const activeFilterCount = computed(() =>
  (projectFilter.value ? 1 : 0) + (tagFilter.value ? 1 : 0) + (dateRange.value ? 1 : 0))
const hasAnyQuery = computed(() => !!keyword.value.trim() || activeFilterCount.value > 0)

function toggleGuide(visible: boolean) {
  showGuide.value = visible
  if (visible) localStorage.removeItem(GUIDE_KEY)
  else localStorage.setItem(GUIDE_KEY, '1')
}

function openFullGuide() {
  window.dispatchEvent(new CustomEvent('open-onboarding'))
}

function openUploadWithFile(f?: File | null) {
  droppedFile.value = f ?? null
  showUpload.value = true
}

function onDropFile(e: DragEvent) {
  dragging.value = false
  const f = e.dataTransfer?.files?.[0]
  if (f) openUploadWithFile(f)
}

function onPickFile(e: Event) {
  const input = e.target as HTMLInputElement
  const f = input.files?.[0]
  if (f) openUploadWithFile(f)
  input.value = ''
}

function clearFilters() {
  keyword.value = ''
  projectFilter.value = ''
  tagFilter.value = ''
  dateRange.value = null
  search()
}

function statusDotClass(s: Meeting['status']) {
  if (s === 'DONE') return 'dot-done'
  if (s === 'FAILED') return 'dot-fail'
  return 'dot-run'
}

async function load() {
  loading.value = true
  try {
    const r = await api.meetings(page.value, size, keyword.value.trim(), {
      project: projectFilter.value || undefined,
      tag: tagFilter.value || undefined,
      fromDate: dateRange.value?.[0],
      toDate: dateRange.value?.[1],
    })
    rows.value = r.records
    total.value = r.total
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    loading.value = false
  }
}

async function loadFacets() {
  try {
    facets.value = await api.meetingFacets()
  } catch {
    // 忽略
  }
}

function search() {
  page.value = 1
  load()
}

async function remove(m: Meeting) {
  await ElMessageBox.confirm(`删除会议「${m.title}」？文件、转写、纪要和检索索引都会删除。`, '确认删除', { type: 'warning' })
  try {
    await api.deleteMeeting(m.id)
    ElMessage.success('已删除')
    load()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

onMounted(() => {
  load()
  loadFacets()
  timer = window.setInterval(() => rows.value.some((m) => isProcessing(m.status)) && load(), 5000)
})
onUnmounted(() => clearInterval(timer))
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>会议记录</h2>
        <div class="muted" style="margin-top: 4px">上传会议录音或录屏，自动转文字、整理纪要并提取待办</div>
      </div>
      <div style="display: flex; gap: 8px; align-items: center">
        <el-button v-if="!showGuide" plain :icon="QuestionFilled" @click="toggleGuide(true)">使用说明</el-button>
        <el-button type="primary" :icon="Plus" @click="openUploadWithFile(null)">上传会议</el-button>
      </div>
    </div>

    <div v-if="showGuide" class="guide-strip">
      <div class="strip-steps">
        <button type="button" class="strip-step" @click="openUploadWithFile(null)">
          <i class="dot">1</i> <b>上传录音/录屏</b> <span class="muted">自动分人转文字</span>
        </button>
        <span class="arrow">→</span>
        <button type="button" class="strip-step" @click="rows.length ? router.push(`/meetings/${rows[0].id}`) : router.push('/todos')">
          <i class="dot">2</i> <b>纪要与待办</b> <span class="muted">原声联动核对</span>
        </button>
        <span class="arrow">→</span>
        <button type="button" class="strip-step" @click="router.push('/ask')">
          <i class="dot">3</i> <b>查细节 · 找助理</b> <span class="muted">跨会问答与提醒</span>
        </button>
        <span class="arrow">→</span>
        <button type="button" class="strip-step" @click="router.push('/glossary')">
          <i class="dot">4</i> <b>词库与声音</b> <span class="muted">越用识别越准</span>
        </button>
      </div>
      <div class="strip-actions">
        <el-button link type="primary" size="small" @click="openFullGuide">完整引导</el-button>
        <el-button link type="info" size="small" :icon="Close" title="收起" @click="toggleGuide(false)" />
      </div>
    </div>

    <!-- 轻量化搜索与收拢筛选条 -->
    <div class="list-toolbar">
      <div class="toolbar-left">
        <el-input v-model="keyword" placeholder="搜索会议标题…" clearable :prefix-icon="Search" class="search-input"
                  @keyup.enter="search" @clear="search" />
        <el-popover placement="bottom-start" :width="320" trigger="click">
          <template #reference>
            <el-button :type="activeFilterCount ? 'primary' : undefined" :plain="activeFilterCount > 0" :icon="Filter">
              筛选<span v-if="activeFilterCount" class="filter-count">{{ activeFilterCount }}</span>
            </el-button>
          </template>
          <div class="filter-pop">
            <div class="fp-item">
              <label>所属项目</label>
              <el-select v-model="projectFilter" placeholder="全部项目" clearable style="width: 100%" @change="search">
                <el-option v-for="p in facets.projects" :key="p" :label="p" :value="p" />
              </el-select>
            </div>
            <div class="fp-item">
              <label>标签</label>
              <el-select v-model="tagFilter" placeholder="全部标签" clearable style="width: 100%" @change="search">
                <el-option v-for="t in facets.tags" :key="t" :label="t" :value="t" />
              </el-select>
            </div>
            <div class="fp-item">
              <label>开会日期</label>
              <el-date-picker v-model="dateRange" type="daterange" value-format="YYYY-MM-DD" range-separator="至"
                              start-placeholder="开始日期" end-placeholder="结束日期" style="width: 100%" @change="search" />
            </div>
            <div v-if="activeFilterCount" class="fp-foot">
              <el-button link type="primary" size="small" @click="clearFilters">清空所有筛选</el-button>
            </div>
          </div>
        </el-popover>

        <!-- 已激活的筛选标签，随时点 x 移除 -->
        <div v-if="activeFilterCount" class="active-chips">
          <el-tag v-if="projectFilter" size="small" closable type="primary" effect="light" @close="projectFilter = ''; search()">
            项目：{{ projectFilter }}
          </el-tag>
          <el-tag v-if="tagFilter" size="small" closable type="info" effect="plain" @close="tagFilter = ''; search()">
            标签：{{ tagFilter }}
          </el-tag>
          <el-tag v-if="dateRange" size="small" closable type="info" effect="plain" @close="dateRange = null; search()">
            {{ dateRange[0] }} ~ {{ dateRange[1] }}
          </el-tag>
        </div>
      </div>
      <div class="muted" style="font-size: 12.5px">共 {{ total }} 场会议</div>
    </div>

    <!-- 骨架屏加载态 -->
    <div v-if="loading && !rows.length" class="meeting-list-card">
      <div v-for="n in 4" :key="n" class="skeleton-row">
        <el-skeleton animated :rows="1" />
      </div>
    </div>

    <!-- 空状态：无会议时直接提供拖拽上传区 -->
    <div v-else-if="!rows.length && !hasAnyQuery" class="drop-empty" :class="{ dragging }"
         @dragover.prevent="dragging = true" @dragleave.prevent="dragging = false" @drop.prevent="onDropFile"
         @click="fileInput?.click()">
      <input ref="fileInput" type="file" hidden accept=".mp3,.wav,.m4a,.aac,.flac,.ogg,.mp4,.mov,.mkv,.webm,.avi"
             @change="onPickFile" />
      <div class="drop-icon"><el-icon><UploadFilled /></el-icon></div>
      <div class="drop-title">拖入第一场会议录音或录屏，或点击选择文件</div>
      <div class="drop-sub">支持 MP3、WAV、M4A、MP4、MOV 等格式，大文件自动分段上传（最大 2 GB）</div>
      <div class="drop-actions" @click.stop>
        <el-button type="primary" :icon="Plus" @click="openUploadWithFile(null)">选择会议文件</el-button>
        <el-button plain @click="router.push('/glossary')">先去配置常用词库</el-button>
      </div>
    </div>

    <!-- 筛选无结果空状态 -->
    <div v-else-if="!rows.length" class="meeting-list-card empty-filtered">
      <div class="muted" style="font-size: 14px; margin-bottom: 10px">没有找到符合条件的会议</div>
      <el-button size="small" plain @click="clearFilters">清空搜索与筛选</el-button>
    </div>

    <!-- 现代轻列表视图 -->
    <div v-else class="meeting-list-card" v-loading="loading">
      <div v-for="m in rows" :key="m.id" class="meeting-row" @click="router.push(`/meetings/${m.id}`)">
        <div class="media-badge" :class="m.mediaKind === 'VIDEO' ? 'is-video' : 'is-audio'">
          <el-icon><VideoCamera v-if="m.mediaKind === 'VIDEO'" /><Headset v-else /></el-icon>
        </div>

        <div class="row-main">
          <div class="row-top">
            <span class="row-title">{{ m.title }}</span>
            <span class="status-pill" :class="statusDotClass(m.status)">
              <i class="s-dot" />{{ STATUS_TEXT[m.status] }}
            </span>
          </div>
          <div class="row-meta">
            <span class="meta-item"><el-icon><Calendar /></el-icon>{{ m.meetingDate || formatDateTime(m.createdAt).slice(0, 10) }}</span>
            <span v-if="m.durationSec" class="meta-item"><el-icon><Clock /></el-icon>{{ formatMs(m.durationSec * 1000) }}</span>
            <span v-if="m.speakerNum" class="meta-item"><el-icon><User /></el-icon>{{ m.speakerNum }} 人</span>
            <span v-if="m.project" class="pill-project">{{ m.project }}</span>
            <span v-for="t in (m.tags || [])" :key="t" class="pill-tag"># {{ t }}</span>
          </div>
        </div>

        <div class="row-right" @click.stop>
          <span class="row-time">{{ formatDateTime(m.createdAt).slice(5) }}</span>
          <el-dropdown trigger="click" @command="(cmd: string) => cmd === 'open' ? router.push(`/meetings/${m.id}`) : remove(m)">
            <button type="button" class="more-btn" title="更多操作">
              <el-icon><MoreFilled /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="open">打开会议详情</el-dropdown-item>
                <el-dropdown-item command="delete" divided>
                  <span style="color: #dc2626; display: inline-flex; align-items: center; gap: 4px">
                    <el-icon><Delete /></el-icon>删除会议
                  </span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </div>

    <el-pagination v-if="total > size" v-model:current-page="page" :page-size="size" :total="total"
                   layout="total, prev, pager, next" style="margin-top: 16px; justify-content: flex-end" @current-change="load" />

    <UploadDialog v-model="showUpload" :initial-file="droppedFile" @clear-initial="droppedFile = null"
                  @uploaded="(m) => router.push(`/meetings/${m.id}`)" />
  </div>
</template>

<style scoped>
.guide-strip {
  display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap;
  background: linear-gradient(90deg, #f3f7ff 0%, #f6f4ff 100%);
  border: 1px solid #dce6fe; border-radius: 10px; padding: 9px 16px; margin-bottom: 16px; font-size: 13px;
}
.strip-steps { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.strip-step {
  display: inline-flex; align-items: center; gap: 6px; color: #0f172a;
  border: none; background: transparent; padding: 3px 7px; border-radius: 7px;
  cursor: pointer; font-size: 13px; transition: background 0.14s;
}
.strip-step:hover { background: rgba(59, 110, 245, 0.09); }
.dot {
  display: inline-flex; width: 20px; height: 20px; border-radius: 6px;
  background: linear-gradient(135deg, #3b6ef5, #6366f1); color: #fff;
  font-style: normal; font-size: 11px; font-weight: 700; align-items: center; justify-content: center;
}
.arrow { color: #9db6fa; font-weight: 700; }
.strip-actions { display: flex; align-items: center; gap: 4px; }

.list-toolbar {
  display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap;
  margin-bottom: 12px;
}
.toolbar-left { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.search-input { width: 280px; }
.filter-count {
  display: inline-flex; align-items: center; justify-content: center;
  min-width: 17px; height: 17px; padding: 0 4px; margin-left: 5px;
  border-radius: 999px; background: #3b6ef5; color: #fff; font-size: 11px; font-weight: 700;
}
.active-chips { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.filter-pop { display: flex; flex-direction: column; gap: 12px; }
.fp-item label { display: block; font-size: 12px; font-weight: 600; color: #475569; margin-bottom: 5px; }
.fp-foot { display: flex; justify-content: flex-end; border-top: 1px solid #f1f5f9; padding-top: 8px; }

.meeting-list-card {
  background: #ffffff;
  border: 1px solid #e6ecf5;
  border-radius: 12px;
  box-shadow: var(--shadow-card);
  overflow: hidden;
}
.skeleton-row { padding: 18px 20px; border-bottom: 1px solid #f1f5f9; }
.skeleton-row:last-child { border-bottom: none; }
.empty-filtered { padding: 48px 20px; text-align: center; }

.drop-empty {
  background: #ffffff;
  border: 2px dashed #cbd5e1;
  border-radius: 16px;
  padding: 54px 24px;
  text-align: center;
  cursor: pointer;
  transition: all 0.2s;
}
.drop-empty:hover, .drop-empty.dragging {
  border-color: #3b6ef5;
  background: #f5f8ff;
}
.drop-icon {
  width: 56px; height: 56px; margin: 0 auto 14px; border-radius: 16px;
  background: linear-gradient(135deg, #eff4ff 0%, #e0e7ff 100%);
  color: #3b6ef5; font-size: 28px;
  display: flex; align-items: center; justify-content: center;
}
.drop-title { font-size: 16px; font-weight: 700; color: #0f172a; margin-bottom: 6px; }
.drop-sub { font-size: 13px; color: #64748b; margin-bottom: 20px; }
.drop-actions { display: flex; justify-content: center; gap: 10px; flex-wrap: wrap; }

.meeting-row {
  display: flex; align-items: center; gap: 14px;
  padding: 15px 20px;
  border-bottom: 1px solid #f1f5f9;
  cursor: pointer;
  transition: background 0.14s;
}
.meeting-row:last-child { border-bottom: none; }
.meeting-row:hover { background: #f8faff; }

.media-badge {
  width: 40px; height: 40px; border-radius: 10px;
  display: flex; align-items: center; justify-content: center;
  font-size: 19px; flex-shrink: 0;
}
.media-badge.is-audio { background: #eff4ff; color: #3b6ef5; }
.media-badge.is-video { background: #f3e8ff; color: #7c3aed; }

.row-main { flex: 1; min-width: 0; }
.row-top { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 6px; }
.row-title {
  font-size: 15px; font-weight: 600; color: #0f172a;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 560px;
}
.status-pill {
  display: inline-flex; align-items: center; gap: 5px;
  font-size: 11.5px; font-weight: 500; padding: 2px 8px; border-radius: 999px;
  flex-shrink: 0;
}
.s-dot { width: 6px; height: 6px; border-radius: 50%; display: inline-block; }
.dot-done { background: #ecfdf5; color: #047857; }
.dot-done .s-dot { background: #10b981; }
.dot-run { background: #eff4ff; color: #2554d9; }
.dot-run .s-dot { background: #3b6ef5; animation: pulse 1.2s ease-in-out infinite; }
.dot-fail { background: #fef2f2; color: #b91c1c; }
.dot-fail .s-dot { background: #ef4444; }
@keyframes pulse { 0%, 100% { opacity: 1; } 50% { opacity: 0.35; } }

.row-meta {
  display: flex; align-items: center; gap: 12px; flex-wrap: wrap;
  font-size: 12.5px; color: #64748b;
}
.meta-item { display: inline-flex; align-items: center; gap: 4px; font-variant-numeric: tabular-nums; }
.pill-project {
  background: #eff4ff; color: #2554d9; font-weight: 500;
  padding: 1px 8px; border-radius: 5px; font-size: 12px;
}
.pill-tag { color: #64748b; background: #f1f5f9; padding: 1px 7px; border-radius: 5px; font-size: 12px; }

.row-right { display: flex; align-items: center; gap: 12px; flex-shrink: 0; }
.row-time { font-size: 12px; color: #94a3b8; font-variant-numeric: tabular-nums; }
.more-btn {
  width: 30px; height: 30px; border: none; border-radius: 7px;
  background: transparent; color: #94a3b8; cursor: pointer;
  display: inline-flex; align-items: center; justify-content: center;
  opacity: 0.35; transition: all 0.15s;
}
.meeting-row:hover .more-btn { opacity: 1; }
.more-btn:hover { background: #e2e8f0; color: #0f172a; }
</style>
