<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Search } from '@element-plus/icons-vue'
import { api, type GlossaryTerm } from '../api'
import { formatDateTime } from '../utils'

const list = ref<GlossaryTerm[]>([])
const keyword = ref('')
const loading = ref(false)
const dlg = reactive({ visible: false, id: null as number | null, term: '', category: '专有词', aliases: '', loading: false })

async function load() {
  loading.value = true
  try {
    list.value = await api.glossary(keyword.value.trim())
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    loading.value = false
  }
}

function openAdd() {
  Object.assign(dlg, { visible: true, id: null, term: '', category: '专有词', aliases: '' })
}

function openEdit(row: GlossaryTerm) {
  Object.assign(dlg, {
    visible: true,
    id: row.id,
    term: row.term,
    category: row.category || '专有词',
    aliases: row.aliases || '',
  })
}

async function submit() {
  if (!dlg.term.trim()) {
    ElMessage.warning('请填写正确写法')
    return
  }
  dlg.loading = true
  try {
    const payload = {
      term: dlg.term.trim(),
      category: dlg.category.trim() || undefined,
      aliases: dlg.aliases.trim(),
    }
    if (dlg.id != null) {
      await api.updateGlossary(dlg.id, payload)
      ElMessage.success('已修改常用词')
    } else {
      await api.upsertGlossary(payload)
      ElMessage.success('已保存到常用词库')
    }
    dlg.visible = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    dlg.loading = false
  }
}

async function remove(row: GlossaryTerm) {
  try {
    await ElMessageBox.confirm(`删除常用词「${row.term}」？`, '确认删除', { type: 'warning' })
    await api.deleteGlossary(row.id)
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
        <h2 style="margin: 0">常用词库</h2>
        <div class="muted" style="margin-top: 4px">
          提前记下团队常用的人名、项目名和行业专有词，系统把录音转文字时会自动优先识别，大幅减少同音错字。
        </div>
      </div>
      <div style="display: flex; gap: 8px">
        <el-input v-model="keyword" placeholder="搜索词语或容易听错的字" clearable :prefix-icon="Search" style="width: 220px"
                  @keyup.enter="load" @clear="load" />
        <el-button type="primary" :icon="Plus" @click="openAdd">添加词语</el-button>
      </div>
    </div>

    <el-card shadow="never">
      <el-table v-loading="loading" :data="list" empty-text="还没有添加常用词，可在此添加或从会议详情一键加入">
        <el-table-column prop="term" label="正确写法" min-width="150" />
        <el-table-column prop="category" label="分类" width="120">
          <template #default="{ row }">
            <el-tag v-if="row.category" size="small" type="info">{{ row.category }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="aliases" label="容易听错成（可选）" min-width="220">
          <template #default="{ row }">
            <span v-if="row.aliases">{{ row.aliases }}</span>
            <span v-else class="muted">未填，点右侧「编辑」可补充常见同音误写</span>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="160">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template #default="{ row }">
            <el-button link type="primary" :icon="Edit" @click="openEdit(row)">编辑</el-button>
            <el-button link type="danger" :icon="Delete" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dlg.visible" :title="dlg.id != null ? '编辑常用词' : '添加常用词'" width="460px">
      <el-form label-width="92px">
        <el-form-item label="正确写法" required>
          <el-input v-model="dlg.term" maxlength="64" placeholder="如：邓郁松、星火项目" />
        </el-form-item>
        <el-form-item label="分类">
          <el-select v-model="dlg.category" allow-create filterable style="width: 100%">
            <el-option label="人名" value="人名" />
            <el-option label="产品/项目" value="产品/项目" />
            <el-option label="专有词" value="专有词" />
            <el-option label="机构/客户" value="机构/客户" />
            <el-option label="会议术语" value="会议术语" />
          </el-select>
        </el-form-item>
        <el-form-item label="容易听错成">
          <el-input v-model="dlg.aliases" maxlength="255" placeholder="可选，如：邓玉松 邓育松（空格隔开）" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="dlg.loading" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>
