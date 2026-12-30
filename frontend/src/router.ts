import { createRouter, createWebHistory } from 'vue-router'

// 页面按路由懒加载：首屏只下载会议列表的代码
// 这里的路径要和后端 SpaController 里的保持一致（刷新页面时由后端转给 index.html）
export default createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/meetings' },
    { path: '/meetings', component: () => import('./views/MeetingList.vue'), meta: { title: '会议记录' } },
    { path: '/meetings/:id', component: () => import('./views/MeetingDetail.vue'), meta: { title: '会议详情' } },
    { path: '/ask', component: () => import('./views/AskView.vue'), meta: { title: '查细节' } },
    { path: '/agent', component: () => import('./views/AgentView.vue'), meta: { title: 'AI 助理' } },
    { path: '/todos', component: () => import('./views/TodoView.vue'), meta: { title: '待办与提醒' } },
    { path: '/voiceprints', component: () => import('./views/VoiceprintView.vue'), meta: { title: '参会人声音' } },
    { path: '/glossary', component: () => import('./views/GlossaryView.vue'), meta: { title: '常用词库' } },
    { path: '/dashboard', component: () => import('./views/DashboardView.vue'), meta: { title: '使用统计' } },
    { path: '/:pathMatch(.*)*', redirect: '/meetings' },
  ],
})
