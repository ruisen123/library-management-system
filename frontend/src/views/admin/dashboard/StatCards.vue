<template>
  <!-- 统计卡片：标签在上、数字在下、配副标题（2026-12-07 P3：图标左数字右 → 上下结构） -->
  <div class="stat-row">
    <div v-for="s in cards" :key="s.label" class="stat-card libms-card">
      <div class="stat-card__head">
        <span class="stat-label">{{ s.label }}</span>
        <span class="stat-icon" :style="{ background: s.bg, color: s.color }">
          <el-icon :size="18"><component :is="s.icon" /></el-icon>
        </span>
      </div>
      <div class="stat-num">{{ s.value }}</div>
      <div class="stat-sub">{{ s.sub }}</div>
    </div>
  </div>
</template>

<script setup>
defineProps({
  cards: { type: Array, default: () => [] }
})
</script>

<style scoped>
/* —— 统计卡 —— */
.stat-row {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: var(--libms-page-gap);
  margin-bottom: var(--libms-page-gap);
}
/* 统计卡：视觉（背景/圆角/阴影/内边距/过渡/hover）全部由全局 .libms-card 承担，
   这里只留本页布局。原来本文件另写了一份完整卡片视觉 + translateY(-2px) 上浮，
   与全站卡片并成两套实现（docs/06_UI风格设计文档.md §4.5 要求全站只有一处卡片定义）；
   上浮已按规范移除——卡片不是可点对象，上浮会误导「整块能点」。 */
.stat-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.stat-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.stat-label {
  font-size: var(--libms-font-secondary);
  line-height: 20px;
  color: var(--libms-text-secondary);
}
.stat-icon {
  flex-shrink: 0;
  width: 36px;
  height: 36px;
  border-radius: var(--libms-radius-control);
  display: flex;
  align-items: center;
  justify-content: center;
}
.stat-num {
  font-size: var(--libms-font-stat);
  font-weight: 680;
  letter-spacing: -1px;
  line-height: 38px;
  color: var(--libms-text-primary);
  font-variant-numeric: tabular-nums;
}
.stat-sub {
  font-size: var(--libms-font-aux);
  line-height: 18px;
  color: var(--libms-text-secondary);
}

@media (max-width: 1280px) {
  .stat-row {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>
