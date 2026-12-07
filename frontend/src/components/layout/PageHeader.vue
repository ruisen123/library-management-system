<template>
  <!-- 页面页头：左=标题+副标题，右=操作区插槽（2026-12-07 P2 新增） -->
  <header class="page-header">
    <div class="page-header__main">
      <h1 class="page-header__title">{{ title }}</h1>
      <p v-if="subtitle" class="page-header__sub">{{ subtitle }}</p>
    </div>
    <div v-if="$slots.extra" class="page-header__extra">
      <slot name="extra" />
    </div>
  </header>
</template>

<script setup>
/**
 * 页面页头。
 * 用法：<PageHeader title="数据总览" subtitle="馆藏与借阅实时概览"><template #extra>按钮</template></PageHeader>
 * 约束：纯展示组件，不引入任何业务逻辑。
 */
defineProps({
  title: { type: String, required: true },
  subtitle: { type: String, default: '' }
})
</script>

<style scoped>
.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--libms-space-lg);
  margin-bottom: var(--libms-page-gap);
}
.page-header__title {
  margin: 0;
  font-size: var(--libms-font-page-title);
  line-height: 28px;
  font-weight: 600;
  color: var(--libms-text-primary);
}
.page-header__sub {
  margin: 4px 0 0;
  font-size: var(--libms-font-secondary);
  line-height: 20px;
  color: var(--libms-text-secondary);
}
.page-header__extra {
  display: flex;
  align-items: center;
  gap: var(--libms-space-sm);
  flex-shrink: 0;
}
</style>
