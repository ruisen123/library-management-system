<template>
  <section class="panel confirm-bar libms-card">
    <div class="confirm-summary">
      <template v-if="selectedReader && selectedBook">
        <span class="confirm-reader">{{ selectedReader.realName }}</span>
        <el-icon class="confirm-arrow"><Right /></el-icon>
        <span class="confirm-book">《{{ selectedBook.title }}》</span>
        <span class="confirm-due">应还 {{ borrowDueDate(borrowDays) }}</span>
      </template>
      <template v-else>请依次选择读者与图书</template>
    </div>
    <el-button
      type="primary"
      size="large"
      :disabled="!selectedReader || !selectedBook || submitting"
      data-testid="borrow-confirm"
      @click="emit('confirm')"
      >确认借出</el-button
    >
  </section>
</template>

<script setup>
import { borrowDueDate, DEFAULT_BORROW_DAYS } from './borrowUtils'

defineProps({
  selectedReader: { type: Object, default: null },
  selectedBook: { type: Object, default: null },
  submitting: { type: Boolean, default: false },
  borrowDays: { type: Number, default: DEFAULT_BORROW_DAYS }
})
const emit = defineEmits(['confirm'])
</script>

<style scoped>
/* ===== 底部确认条：统一卡片 + 按钮右对齐 =====
   —— 原来静置就用 shadow-card-hover（比全站卡片重一档）+ 1px 描边 + 14px 纵向内边距，
      是第三套卡片形态（与全站卡片唯一定义不一致）。现只留布局，视觉交给 .libms-card；
      强调感由主色按钮本身承担，不再靠特殊阴影。 */
.confirm-bar {
  /* 2026-12-07：原缺 display:flex，「确认借出」按钮掉到第二行左对齐 */
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--libms-space-lg);
  max-width: none;
  margin-top: var(--libms-page-gap);
}
.confirm-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-width: 0;
  overflow: visible;
  white-space: normal;
}
.confirm-reader {
  font-size: 14px;
  font-weight: 600;
  color: var(--libms-text-primary);
}
.confirm-arrow {
  color: var(--libms-text-placeholder);
}
.confirm-book {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-color-primary);
}
.confirm-due {
  font-size: var(--libms-font-aux);
  color: var(--libms-text-secondary);
}
.confirm-bar .el-button {
  flex-shrink: 0;
  min-width: 112px;
}
</style>
