<template>
  <!-- 数据总览：页头 + 统计卡片 + 借阅趋势/分类占比 + 数据健康诊断 + 热度榜（2026-12-07 P3 重排） -->
  <div v-loading="loading" class="dashboard-page">
    <!-- 页头：标题 + 副标题 + 右侧操作（报表导出与巡检从页尾上移到此处） -->
    <PageHeader title="数据总览">
      <template #extra>
        <DashboardToolbar />
      </template>
    </PageHeader>
    <div class="page-hint">不选日期默认近 30 天，单次最多 20000 行</div>

    <!-- 统计卡片：标签在上、数字在下、配副标题（2026-12-07 P3：图标左数字右 → 上下结构） -->
    <StatCards :cards="statCards" />

    <!-- 图表区：趋势 3fr + 占比 1fr（占比只有 3 个分类，信息量小，不占一半宽） -->
    <DashboardCharts ref="chartsRef" />

    <!-- 数据健康诊断（巡检是本项目创新点①，管理员最该先看到，上移到 TOP10 之前） -->
    <AuditPanel
      :audit="audit"
      :auditing="auditing"
      :scanning="scanning"
      @audit="doAudit"
      @scan="doScanNotifications"
    />

    <!-- 热度榜：主次列分层（书名加粗一级色、作者次级色、分类用标签、数字等宽右对齐） -->
    <TopBooksPanel :top-books="topBooks" />
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import PageHeader from '@/components/layout/PageHeader.vue'
import DashboardToolbar from './dashboard/DashboardToolbar.vue'
import StatCards from './dashboard/StatCards.vue'
import DashboardCharts from './dashboard/DashboardCharts.vue'
import AuditPanel from './dashboard/AuditPanel.vue'
import TopBooksPanel from './dashboard/TopBooksPanel.vue'
import { useOverview } from './dashboard/useOverview'
import { useAudit } from './dashboard/useAudit'

const chartsRef = ref(null)
const { loading, statCards, topBooks, loadData } = useOverview(chartsRef)
const { audit, auditing, scanning, doAudit, doScanNotifications } = useAudit()

onMounted(() => {
  loadData()
})
</script>

<style scoped>
/* 2026-12-07 P3：统计卡改「标签在上、数字在下」+ 副标题；图表 3fr+1fr；巡检指标块化 */
/* 底部留白：助理浮动按钮固定在内容区左下（距视口底 24px、高 52px），
   滚到底时避免盖住最后的卡片/表格（实测原遮挡 1926~1939 px²）。 */
.dashboard-page {
  padding-bottom: 96px;
}

/* 页头下方的报表说明小字 */
.page-hint {
  margin: -8px 0 var(--libms-page-gap);
  font-size: var(--libms-font-aux);
  line-height: 18px;
  color: var(--libms-text-secondary);
}
</style>
