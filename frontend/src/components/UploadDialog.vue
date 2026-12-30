<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Document, UploadFilled } from '@element-plus/icons-vue'
import type { UploadFile } from 'element-plus'
import { api, uploadMeeting, uploadMeetingChunked, type Meeting } from '../api'

const visible = defineModel<boolean>({ required: true })
const props = defineProps<{ initialFile?: File | null }>()
const emit = defineEmits<{ uploaded: [meeting: Meeting]; 'clear-initial': [] }>()
const router = useRouter()

const ACCEPT = '.mp3,.wav,.m4a,.aac,.flac,.ogg,.mp4,.mov,.mkv,.webm,.avi'
const todayStr = () => new Date().toISOString().slice(0, 10)
const form = reactive({
  title: '',
  meetingDate: todayStr(),
  project: '',
  tags: '',
  hotwords: '',
  speakerNum: undefined as number | undefined,
})
const file = ref<File | null>(null)
const uploading = ref(false)
const percent = ref(0)
const glossaryCount = ref<number | null>(null)

function formatSize(bytes: number) {
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${bytes} B`
}

watch(visible, async (open) => {
  if (!open) {
    emit('clear-initial')
    return
  }
  if (props.initialFile) {
    file.value = props.initialFile
    if (!form.title) form.title = props.initialFile.name.replace(/\.[^.]+$/, '')
  }
  try {
    glossaryCount.value = (await api.glossary()).length
  } catch {
    glossaryCount.value = null
  }
})

function openGlossary() {
  visible.value = false
  router.push('/glossary')
}

function onChange(f: UploadFile) {
  file.value = f.raw ?? null
  if (f.raw && !form.title) form.title = f.name.replace(/\.[^.]+$/, '')
}

function clearFile() {
  file.value = null
  emit('clear-initial')
}

const CHUNK_THRESHOLD = 20 * 1024 * 1024 // 大于 20 MB 自动走分片上传（单片 5 MB + 失败自动重试）

async function submit() {
  if (!file.value) {
    ElMessage.warning('请选择会议录音或视频')
    return
  }
  uploading.value = true
  percent.value = 0
  try {
    let m: Meeting
    if (file.value.size > CHUNK_THRESHOLD) {
      m = await uploadMeetingChunked(file.value, {
        title: form.title.trim() || undefined,
        meetingDate: form.meetingDate || undefined,
        project: form.project.trim() || undefined,
        tags: form.tags.trim() || undefined,
        hotwords: form.hotwords.trim() || undefined,
        speakerNum: form.speakerNum,
      }, (p) => (percent.value = p))
    } else {
      const data = new FormData()
      data.append('file', file.value)
      if (form.title.trim()) data.append('title', form.title.trim())
      if (form.meetingDate) data.append('meetingDate', form.meetingDate)
      if (form.project.trim()) data.append('project', form.project.trim())
      if (form.tags.trim()) data.append('tags', form.tags.trim())
      if (form.hotwords.trim()) data.append('hotwords', form.hotwords.trim())
      if (form.speakerNum) data.append('speakerNum', String(form.speakerNum))
      m = await uploadMeeting(data, (p) => (percent.value = p))
    }
    ElMessage.success('上传成功，开始转写')
    visible.value = false
    emit('uploaded', m)
    file.value = null
    Object.assign(form, { title: '', meetingDate: todayStr(), project: '', tags: '', hotwords: '', speakerNum: undefined })
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    uploading.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" title="上传会议" width="560px" :close-on-click-modal="!uploading">
    <div v-if="file" class="selected-file">
      <div class="sf-icon"><el-icon><Document /></el-icon></div>
      <div class="sf-meta">
        <div class="sf-name">{{ file.name }}</div>
        <div class="muted" style="font-size: 12px">{{ formatSize(file.size) }}</div>
      </div>
      <el-button link type="danger" :disabled="uploading" @click="clearFile">更换文件</el-button>
    </div>
    <el-upload v-else drag :auto-upload="false" :limit="1" :accept="ACCEPT" :on-change="onChange"
               :on-remove="clearFile" :disabled="uploading">
      <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
      <div class="el-upload__text">拖拽文件到这里，或 <em>点击选择</em></div>
      <template #tip><div class="muted">支持常见音频 / 视频格式，大文件自动分段稳传（最大 2 GB）</div></template>
    </el-upload>
    <el-form label-width="96px" style="margin-top: 16px">
      <el-form-item label="标题">
        <el-input v-model="form.title" maxlength="200" placeholder="默认用文件名" />
      </el-form-item>
      <el-form-item label="开会日期">
        <div style="display: flex; gap: 10px; width: 100%">
          <el-date-picker v-model="form.meetingDate" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="flex: 1" />
          <el-input v-model="form.project" maxlength="64" placeholder="所属项目（可选）" style="flex: 1" />
        </div>
      </el-form-item>
      <el-form-item label="标签">
        <el-input v-model="form.tags" maxlength="255" placeholder="可选，逗号或空格分隔，如：周会,技术评审" />
      </el-form-item>
      <el-form-item label="参会人数">
        <el-input-number v-model="form.speakerNum" :min="1" :max="20" placeholder="可选" controls-position="right" />
        <span class="muted" style="margin-left: 12px">填写实际人数，能更准确区分不同发言人</span>
      </el-form-item>
      <el-form-item label="常用词/人名">
        <el-input v-model="form.hotwords" maxlength="500" placeholder="可选，本场临时要重点识别的人名或缩写（空格隔开）" />
        <div class="muted" style="font-size: 12px; margin-top: 4px; line-height: 1.4">
          <template v-if="glossaryCount && glossaryCount > 0">
            已自动启用团队常用词库（{{ glossaryCount }} 个词），无需重复填写 ·
          </template>
          <template v-else>
            有经常用到的人名、项目名？可放进团队常用词库长期生效 ·
          </template>
          <el-link type="primary" :underline="false" style="font-size: 12px; vertical-align: 0" @click="openGlossary">
            管理常用词库 →
          </el-link>
        </div>
      </el-form-item>
    </el-form>
    <el-progress v-if="uploading" :percentage="percent" />
    <template #footer>
      <el-button :disabled="uploading" @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="uploading" @click="submit">上传并转写</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.selected-file {
  display: flex; align-items: center; gap: 12px;
  padding: 12px 14px; border-radius: 10px;
  background: #f3f7ff; border: 1px solid #c5d6fc;
}
.sf-icon {
  width: 38px; height: 38px; border-radius: 9px;
  background: #3b6ef5; color: #fff; font-size: 18px;
  display: flex; align-items: center; justify-content: center; flex-shrink: 0;
}
.sf-meta { flex: 1; min-width: 0; }
.sf-name { font-size: 14px; font-weight: 600; color: #0f172a; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
