<template>
  <section class="panel recent-panel libms-card" data-testid="recent-panel">
    <div class="recent-head">
      <span class="recent-title">近期办理</span>
      <span class="recent-hint">最近 6 条借阅记录，按借出日期倒序</span>
      <el-button link type="primary" data-testid="recent-refresh" @click="emit('refresh')"
        >刷新</el-button
      >
    </div>
    <el-table v-if="list.length" v-loading="loading" :data="list" data-testid="recent-table">
      <el-table-column label="读者" width="150">
        <template #default="{ row }">
          <div class="cell-primary">{{ row.userName }}</div>
          <div class="cell-secondary">{{ row.readerNo }}</div>
        </template>
      </el-table-column>
      <el-table-column
        prop="bookTitle"
        label="图书"
        min-width="260"
        show-overflow-tooltip
        class-name="cell-body"
      />
      <el-table-column prop="borrowDate" label="借出" width="120" class-name="cell-secondary" />
      <el-table-column prop="dueDate" label="应还" width="120" class-name="cell-secondary" />
      <el-table-column label="状态" width="96">
        <template #default="{ row }">
          <el-tag :type="borrowStatusTag(row.status)" size="small">{{
            borrowStatusText(row.status)
          }}</el-tag>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-else description="还没有借阅记录；办完第一笔后会出现在这里" :image-size="60" />
  </section>
</template>

<script setup>
import { borrowStatusTag, borrowStatusText } from '@/utils/dict'

defineProps({
  list: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false }
})
const emit = defineEmits(['refresh'])
</script>

<style scoped>
/* 「近期办理」卡片（2026-12-08 美化）：填补一屏下半区，让页面用满而不是留 200px 空白 */
.recent-panel {
  margin-top: var(--libms-page-gap);
}
.recent-head {
  display: flex;
  align-items: baseline;
  gap: var(--libms-space-sm);
  margin-bottom: var(--libms-space-md);
}
.recent-title {
  font-size: var(--libms-font-card-title);
  font-weight: 600;
  color: var(--libms-text-primary);
}
.recent-hint {
  font-size: var(--libms-font-aux);
  color: var(--libms-text-secondary);
}
.recent-head .el-button {
  margin-left: auto;
}
</style>
