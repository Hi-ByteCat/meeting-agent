<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, User } from '@element-plus/icons-vue'
import { api, type Voiceprint } from '../api'
import { formatDateTime } from '../utils'

const router = useRouter()
const list = ref<Voiceprint[]>([])
const loading = ref(false)
const enrollDlg = reactive({ visible: false, name: '', file: null as File | null, loading: false })

const AVATAR_COLORS = ['#3b6ef5', '#059669', '#d97706', '#7c3aed', '#db2777', '#0891b2']
const avatarColor = (id: number) => AVATAR_COLORS[id % AVATAR_COLORS.length]

async function load() {
  loading.value = true
  try {
    list.value = await api.voiceprints()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    loading.value = false
  }
}

function onFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  enrollDlg.file = input.files?.[0] ?? null
}

async function submitEnroll() {
  if (!enrollDlg.name.trim() || !enrollDlg.file) {
    ElMessage.warning('请填写姓名并选择单人音频文件')
    return
  }
  enrollDlg.loading = true
  try {
    await api.enrollVoiceprint(enrollDlg.name.trim(), enrollDlg.file)
    enrollDlg.visible = false
    enrollDlg.name = ''
    enrollDlg.file = null
    ElMessage.success('声音档案已保存，新会议将自动识别')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    enrollDlg.loading = false
  }
}

async function rename(vp: Voiceprint) {
  try {
    const { value } = await ElMessageBox.prompt('输入新的参会人姓名', '重命名声音档案', {
      inputValue: vp.name,
      inputPattern: /\S+/,
      inputErrorMessage: '姓名不能为空',
    })
    await api.renameVoiceprint(vp.id, value.trim())
    ElMessage.success('已重命名')
    await load()
  } catch {
    // 取消
  }
}

async function remove(vp: Voiceprint) {
  try {
    await ElMessageBox.confirm(`删除「${vp.name}」的声音档案后，后续会议将不再自动识别该说话人。`, '删除声音档案', {
      type: 'warning',
    })
    await api.deleteVoiceprint(vp.id)
    ElMessage.success('已删除')
    await load()
  } catch {
    // 取消
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>参会人声音</h2>
        <div class="muted" style="margin-top: 4px">
          记住团队成员的声音后，以后上传会议录音就会自动标出是谁在说话；在会议里给发言人起名时勾选「记住声音」最省事。
        </div>
      </div>
      <el-button type="primary" :icon="Plus" @click="enrollDlg.visible = true">录入声音</el-button>
    </div>

    <div v-if="loading && !list.length" class="empty-card" style="padding: 24px">
      <el-skeleton animated :rows="2" />
    </div>

    <!-- 有引导的空状态，替代宽空表格 -->
    <div v-else-if="!list.length" class="empty-card">
      <div class="empty-icon"><el-icon><User /></el-icon></div>
      <div class="empty-title">还没有录入参会人声音</div>
      <div class="empty-desc">
        两种方式都能建立声音档案：上传 5~15 秒清晰单人录音，或在任意已完成的会议详情页点发言人起名并勾选「记住声音」。
      </div>
      <div class="empty-actions">
        <el-button type="primary" :icon="Plus" @click="enrollDlg.visible = true">上传单人录音录入</el-button>
        <el-button plain @click="router.push('/meetings')">去会议里直接命名发言人</el-button>
      </div>
    </div>

    <!-- 现代卡片网格（替代失衡的宽表） -->
    <div v-else class="vp-grid" v-loading="loading">
      <div v-for="vp in list" :key="vp.id" class="vp-card">
        <div class="vp-top">
          <div class="vp-avatar" :style="{ background: avatarColor(vp.id) }">
            {{ vp.name.slice(0, 1).toUpperCase() }}
          </div>
          <div class="vp-info">
            <div class="vp-name">{{ vp.name }}</div>
            <div class="vp-meta">
              已学习 {{ vp.sampleCount }} 次 ·
              <router-link v-if="vp.sourceMeetingId" :to="`/meetings/${vp.sourceMeetingId}`" class="vp-link">
                来自会议 #{{ vp.sourceMeetingId }}
              </router-link>
              <span v-else>来自单人音频</span>
            </div>
          </div>
        </div>
        <div class="vp-foot">
          <span class="muted" style="font-size: 12px">更新于 {{ formatDateTime(vp.updatedAt) }}</span>
          <div class="vp-actions">
            <el-button link type="primary" size="small" :icon="Edit" @click="rename(vp)">重命名</el-button>
            <el-button link type="danger" size="small" :icon="Delete" @click="remove(vp)">删除</el-button>
          </div>
        </div>
      </div>
    </div>

    <el-dialog v-model="enrollDlg.visible" title="上传单人录音录入声音" width="460px">
      <el-form label-width="76px">
        <el-form-item label="姓名" required>
          <el-input v-model="enrollDlg.name" maxlength="64" placeholder="如：张三（若已存在则自动合并提升准确度）" />
        </el-form-item>
        <el-form-item label="单人录音" required>
          <input type="file" accept="audio/*,video/*" @change="onFileChange" />
        </el-form-item>
      </el-form>
      <div class="muted" style="line-height: 1.6">
        请上传 <b>5~15 秒清晰单人说话录音</b>（不要混入他人声音），保存后立即生效，系统提取特征后会自动删除临时音频。
      </div>
      <template #footer>
        <el-button @click="enrollDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="enrollDlg.loading" @click="submitEnroll">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.empty-card {
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 12px;
  padding: 48px 24px; text-align: center; box-shadow: var(--shadow-card);
}
.empty-icon {
  width: 50px; height: 50px; border-radius: 14px; margin: 0 auto 12px;
  background: #eff4ff; color: #3b6ef5; font-size: 24px;
  display: flex; align-items: center; justify-content: center;
}
.empty-title { font-size: 16px; font-weight: 700; color: #0f172a; margin-bottom: 6px; }
.empty-desc { max-width: 520px; margin: 0 auto 20px; font-size: 13px; color: #64748b; line-height: 1.65; }
.empty-actions { display: flex; justify-content: center; gap: 10px; flex-wrap: wrap; }

.vp-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 14px; }
.vp-card {
  background: #ffffff; border: 1px solid #e6ecf5; border-radius: 12px; padding: 16px 18px;
  box-shadow: var(--shadow-card); transition: border-color 0.15s, box-shadow 0.15s;
}
.vp-card:hover { border-color: #c5d6fc; box-shadow: var(--shadow-hover); }
.vp-top { display: flex; align-items: center; gap: 12px; margin-bottom: 14px; }
.vp-avatar {
  width: 40px; height: 40px; border-radius: 11px; color: #fff;
  font-size: 16px; font-weight: 700; display: flex; align-items: center; justify-content: center; flex-shrink: 0;
}
.vp-info { flex: 1; min-width: 0; }
.vp-name { font-size: 15px; font-weight: 700; color: #0f172a; margin-bottom: 3px; }
.vp-meta { font-size: 12.5px; color: #64748b; }
.vp-link { color: #3b6ef5; text-decoration: none; }
.vp-link:hover { text-decoration: underline; }
.vp-foot {
  display: flex; align-items: center; justify-content: space-between;
  border-top: 1px solid #f1f5f9; padding-top: 10px;
}
.vp-actions { display: flex; gap: 4px; }
</style>
