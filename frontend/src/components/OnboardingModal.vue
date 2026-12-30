<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  Bell, ChatDotRound, CollectionTag, Document, Headset, MagicStick, Service, UploadFilled, User,
} from '@element-plus/icons-vue'

const visible = defineModel<boolean>({ required: true })
const router = useRouter()
const step = ref(0)
const TOTAL = 4

watch(visible, (v) => {
  if (v) step.value = 0
})

function finish() {
  localStorage.setItem('meeting-agent:onboarded', '1')
  visible.value = false
}

function go(path: string) {
  finish()
  router.push(path)
}
</script>

<template>
  <el-dialog v-model="visible" width="660px" :close-on-click-modal="false" class="ob-dialog" @close="finish">
    <template #header>
      <div class="ob-top">
        <span class="ob-badge">快速上手 · 第 {{ step + 1 }} / {{ TOTAL }} 步</span>
        <div class="ob-dots">
          <span v-for="i in TOTAL" :key="i" class="ob-dot" :class="{ active: step === i - 1, done: step > i - 1 }"
                @click="step = i - 1" />
        </div>
      </div>
    </template>

    <!-- 第 1 步：一句话看懂这是干什么的 -->
    <div v-if="step === 0" class="ob-body">
      <div class="ob-hero">
        <h3 class="ob-title">欢迎使用「会议助手」</h3>
        <p class="ob-desc">
          把冗长的会议录音或录屏，自动整理成<b>带原声出处的纪要、结论和待办</b>，随时能查、能问、能跟进。
        </p>
      </div>
      <div class="ob-grid-3">
        <div class="ob-card">
          <div class="ob-icon-box blue"><el-icon><Document /></el-icon></div>
          <div class="ob-card-title">自动转文字与纠错</div>
          <div class="ob-card-text">自动区分发言人，修正同音错字和专有词。</div>
        </div>
        <div class="ob-card">
          <div class="ob-icon-box green"><el-icon><MagicStick /></el-icon></div>
          <div class="ob-card-title">提炼纪要与待办</div>
          <div class="ob-card-text">归纳议题、结论和负责人，一键导出分享。</div>
        </div>
        <div class="ob-card">
          <div class="ob-icon-box amber"><el-icon><Headset /></el-icon></div>
          <div class="ob-card-title">原声一键回听</div>
          <div class="ob-card-text">每条结论和回答都附带出处，点一下直达原声。</div>
        </div>
      </div>
    </div>

    <!-- 第 2 步：核心 3 步怎么用 -->
    <div v-else-if="step === 1" class="ob-body">
      <h3 class="ob-title">3 步整理一场会议</h3>
      <p class="ob-desc">不需要复杂配置，上传音视频就能直接开始：</p>
      <div class="ob-flow">
        <div class="ob-flow-item">
          <div class="ob-num">1</div>
          <div>
            <div class="ob-card-title"><el-icon style="vertical-align: -2px; color: #3b6ef5"><UploadFilled /></el-icon> 上传录音或录屏</div>
            <div class="ob-card-text">在「会议记录」点右上角上传，支持音视频大文件；填上参会人数能更准确区分不同发言人。</div>
          </div>
        </div>
        <div class="ob-flow-item">
          <div class="ob-num">2</div>
          <div>
            <div class="ob-card-title">看纪要 · 听原声 · 随时微调</div>
            <div class="ob-card-text">整理完成后直接看概述、议题和待办；任意句子可手工编辑，错字修改不满意可一键还原原文。</div>
          </div>
        </div>
        <div class="ob-flow-item">
          <div class="ob-num">3</div>
          <div>
            <div class="ob-card-title">导出分享 · 集中跟进待办</div>
            <div class="ob-card-text">一键导出 Markdown 纪要、字幕或逐字稿；待办自动汇总到「待办与提醒」方便跟踪完成状态。</div>
          </div>
        </div>
      </div>
    </div>

    <!-- 第 3 步：分清「查细节」和「AI 助理」 -->
    <div v-else-if="step === 2" class="ob-body">
      <h3 class="ob-title">想找历史会议内容？两个入口各有分工</h3>
      <p class="ob-desc">不用反复翻几小时的录音，按你的问题类型选对应入口：</p>
      <div class="ob-grid-2">
        <div class="ob-compare blue-tint">
          <div class="ob-compare-head">
            <div class="ob-icon-sm blue"><el-icon><ChatDotRound /></el-icon></div>
            <b>查细节</b>
            <el-tag size="small" effect="plain">精准找原话</el-tag>
          </div>
          <div class="ob-card-text" style="margin-top: 10px">
            适合查<b>某句话、某个数字或具体决定</b>出自哪场会议。回答附带原声片段，点编号即可直接跳回录音核对。
          </div>
          <div class="ob-eg">例：“上次会定的上线时间是什么时候？”</div>
        </div>
        <div class="ob-compare green-tint">
          <div class="ob-compare-head">
            <div class="ob-icon-sm green"><el-icon><Service /></el-icon></div>
            <b>AI 助理</b>
            <el-tag size="small" type="success" effect="plain">汇总 + 办事</el-tag>
          </div>
          <div class="ob-card-text" style="margin-top: 10px">
            适合<b>跨多场会议对比总结、查待办、建任务和定提醒</b>。默认「修改前先问我」，确认卡片后才执行。
          </div>
          <div class="ob-eg green-eg">例：“对比最近两场会，明天 9 点提醒我发周报”</div>
        </div>
      </div>
    </div>

    <!-- 第 4 步：越用越准（常用词库 / 参会人声音 / 群消息推送） -->
    <div v-else class="ob-body">
      <h3 class="ob-title">让它越用越顺手（可选增强）</h3>
      <p class="ob-desc">不需要一开始就配；遇到生僻词听错或想自动标出参会人名字时，在左侧「越用越准」里随时开启：</p>
      <div class="ob-grid-3">
        <div class="ob-card clickable" @click="go('/glossary')">
          <div class="ob-icon-box blue"><el-icon><CollectionTag /></el-icon></div>
          <div class="ob-card-title">常用词库</div>
          <div class="ob-card-text">记下团队人名、项目名和行业词，识别时自动优先匹配，少出错字。</div>
          <div class="ob-link">去看看 →</div>
        </div>
        <div class="ob-card clickable" @click="go('/voiceprints')">
          <div class="ob-icon-box green"><el-icon><User /></el-icon></div>
          <div class="ob-card-title">参会人声音</div>
          <div class="ob-card-text">记住大家的声音，下次上传会议录音自动标出是谁在说话。</div>
          <div class="ob-link">去看看 →</div>
        </div>
        <div class="ob-card clickable" @click="go('/todos')">
          <div class="ob-icon-box amber"><el-icon><Bell /></el-icon></div>
          <div class="ob-card-title">群推送与模板</div>
          <div class="ob-card-text">到点自动发飞书/钉钉/企微群消息；纪要支持按周会、评审切换模板。</div>
          <div class="ob-link">去配置 →</div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="ob-footer">
        <el-button link type="info" @click="finish">跳过引导</el-button>
        <div style="display: flex; gap: 8px">
          <el-button v-if="step > 0" @click="step--">上一步</el-button>
          <el-button v-if="step < TOTAL - 1" type="primary" @click="step++">下一步</el-button>
          <el-button v-else type="primary" @click="finish">开始使用</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.ob-top { display: flex; align-items: center; justify-content: space-between; padding-right: 26px; }
.ob-badge { font-size: 12px; color: #2554d9; background: #eff4ff; padding: 4px 11px; border-radius: 999px; font-weight: 600; }
.ob-dots { display: flex; gap: 6px; align-items: center; }
.ob-dot { width: 8px; height: 8px; border-radius: 999px; background: #e2e8f0; cursor: pointer; transition: all 0.2s; }
.ob-dot.done { background: #9db6fa; }
.ob-dot.active { width: 24px; background: #3b6ef5; }
.ob-body { padding: 4px 2px 6px; min-height: 244px; }
.ob-hero {
  background: linear-gradient(135deg, #f4f7ff 0%, #eef2ff 100%);
  border: 1px solid #dce6fe;
  border-radius: 12px;
  padding: 16px 18px;
  margin-bottom: 16px;
}
.ob-hero .ob-desc { margin-bottom: 0; }
.ob-title { margin: 0 0 6px; font-size: 20px; font-weight: 700; color: #0f172a; letter-spacing: -0.01em; }
.ob-desc { margin: 0 0 16px; color: #475569; font-size: 13.5px; line-height: 1.65; }
.ob-grid-3 { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; }
.ob-grid-2 { display: grid; grid-template-columns: repeat(2, 1fr); gap: 14px; }
.ob-card {
  background: #ffffff;
  border: 1px solid #e6ecf5;
  border-radius: 10px;
  padding: 15px;
  display: flex;
  flex-direction: column;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.03);
}
.ob-card.clickable { cursor: pointer; transition: all 0.18s ease; }
.ob-card.clickable:hover { border-color: #9db6fa; transform: translateY(-2px); box-shadow: 0 6px 16px rgba(59, 110, 245, 0.10); }
.ob-icon-box {
  width: 38px; height: 38px; border-radius: 10px;
  display: flex; align-items: center; justify-content: center;
  font-size: 19px; margin-bottom: 10px;
}
.ob-icon-sm {
  width: 30px; height: 30px; border-radius: 8px;
  display: flex; align-items: center; justify-content: center; font-size: 16px;
}
.ob-icon-box.blue, .ob-icon-sm.blue { background: #eff4ff; color: #3b6ef5; }
.ob-icon-box.green, .ob-icon-sm.green { background: #ecfdf5; color: #10b981; }
.ob-icon-box.amber, .ob-icon-sm.amber { background: #fffbeb; color: #f59e0b; }
.ob-card-title { font-weight: 600; font-size: 14px; color: #0f172a; margin-bottom: 4px; }
.ob-card-text { font-size: 12.5px; color: #64748b; line-height: 1.65; }
.ob-link { margin-top: auto; padding-top: 10px; font-size: 12.5px; color: #3b6ef5; font-weight: 600; }
.ob-flow { display: flex; flex-direction: column; gap: 10px; }
.ob-flow-item {
  display: flex; gap: 12px; align-items: flex-start;
  background: #f8fafc; border: 1px solid #e6ecf5; border-radius: 10px; padding: 12px 14px;
}
.ob-num {
  width: 26px; height: 26px; border-radius: 8px;
  background: linear-gradient(135deg, #3b6ef5, #6366f1); color: #fff; font-weight: 700;
  display: flex; align-items: center; justify-content: center; flex-shrink: 0; font-size: 13px; margin-top: 1px;
}
.ob-compare { border-radius: 12px; padding: 16px; border: 1px solid #e6ecf5; background: #fff; }
.ob-compare.blue-tint { background: linear-gradient(180deg, #f8faff 0%, #ffffff 60%); border-color: #dce6fe; }
.ob-compare.green-tint { background: linear-gradient(180deg, #f3fdf8 0%, #ffffff 60%); border-color: #d1fae5; }
.ob-compare-head { display: flex; align-items: center; gap: 8px; font-size: 15px; color: #0f172a; }
.ob-eg { margin-top: 12px; font-size: 12px; color: #2554d9; background: #eff4ff; padding: 7px 10px; border-radius: 6px; }
.ob-eg.green-eg { color: #047857; background: #ecfdf5; }
.ob-footer { display: flex; justify-content: space-between; align-items: center; width: 100%; }
</style>
