<template>
  <!-- 热度榜：主次列分层（书名加粗一级色、作者次级色、分类用标签、数字等宽右对齐） -->
  <div class="page-card libms-card">
    <div class="card-title">借阅热度 TOP10 图书</div>
    <el-table :data="topBooks" stripe>
      <el-table-column type="index" label="排名" width="64">
        <template #default="{ $index }">
          <span class="rank-badge" :class="{ 'is-top': $index < 3 }">{{ $index + 1 }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="title" label="书名" min-width="240">
        <template #default="{ row }">
          <span class="cell-primary">{{ row.title }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="author" label="作者" min-width="160">
        <template #default="{ row }">
          <span class="cell-secondary">{{ row.author }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="categoryName" label="分类" width="130">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ row.categoryName }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="borrowCount" label="累计借阅" width="120" sortable>
        <template #default="{ row }">
          <span class="cell-num">{{ row.borrowCount }}</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
defineProps({
  topBooks: { type: Array, default: () => [] }
})
</script>

<style scoped>
/* —— 热度榜排名徽标 —— */
.rank-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: var(--libms-radius-pill);
  font-size: var(--libms-font-aux);
  font-weight: 600;
  color: var(--libms-text-secondary);
  background: var(--libms-bg-subtle);
}
.rank-badge.is-top {
  color: var(--libms-text-inverse);
  background: var(--el-color-primary);
}
</style>
