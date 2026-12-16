<template>
  <section class="hot-strip" data-testid="hot-books">
    <div class="hot-head">
      <span class="hot-title">热门借阅</span>
      <span class="hot-sub">按累计借阅次数</span>
    </div>
    <div class="hot-list">
      <article
        v-for="(row, idx) in hotBooks"
        :key="row.id"
        class="hot-card"
        role="button"
        tabindex="0"
        data-testid="hot-book-card"
        @click="emit('open', row)"
        @keydown.enter.prevent="emit('open', row)"
        @keydown.space.prevent="emit('open', row)"
      >
        <span class="hot-rank" :class="'hot-rank--' + (idx + 1)">{{ idx + 1 }}</span>
        <BookCover :book="row" size="sm" class="hot-cover" />
        <div class="hot-info">
          <h4 :title="row.title">{{ row.title }}</h4>
          <p>{{ row.author || '佚名' }}</p>
          <span class="hot-count">借阅 {{ row.borrowCount || 0 }} 次</span>
        </div>
      </article>
    </div>
  </section>
</template>

<script setup>
import BookCover from '@/components/BookCover.vue'

defineProps({
  hotBooks: { type: Array, default: () => [] }
})
const emit = defineEmits(['open'])
</script>

<style scoped>
/* ============ 热门借阅 ============ */
.hot-strip {
  margin-bottom: 18px;
  padding: 14px 16px;
  border-radius: 12px;
  background: linear-gradient(
    100deg,
    var(--el-color-warning-light-9) 0%,
    var(--libms-bg-card) 55%,
    var(--libms-bg-card) 100%
  );
  border: 1px solid var(--el-color-warning-light-7);
}
.hot-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
}
.hot-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--libms-text-primary);
}
.hot-sub {
  font-size: 12px;
  color: var(--libms-text-secondary);
}
.hot-list {
  display: flex;
  gap: 10px;
  /* 2026-11-18 P4（G-07）：保留横向可滚（内容必须全部可达，禁止用 overflow:hidden 截断）；
     只改进观感与可访问性：细滑块 + 透明轨道 + 惯性滚动 + 键盘可聚焦 */
  overflow-x: auto;
  overflow-y: hidden;
  padding-bottom: 6px;
  scroll-behavior: smooth;
  -webkit-overflow-scrolling: touch;
  overscroll-behavior-x: contain;
  scrollbar-width: thin;
  scrollbar-color: var(--el-color-warning-light-3) transparent;
}
.hot-list::-webkit-scrollbar {
  height: 6px;
}
.hot-list::-webkit-scrollbar-track {
  background: transparent;
}
.hot-list::-webkit-scrollbar-thumb {
  border-radius: 999px;
  background: var(--el-color-warning-light-3);
}
.hot-list::-webkit-scrollbar-thumb:hover {
  background: var(--el-color-warning);
}
/* 键盘可访问：卡片可 Tab 聚焦并显示焦点环 */
.hot-card:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
.hot-card {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: 1 1 0;
  min-width: 210px;
  padding: 10px 12px;
  border-radius: var(--libms-radius-card);
  background: var(--libms-bg-card);
  border: 1px solid var(--el-color-warning-light-7);
  cursor: pointer;
  transition:
    border-color 0.15s,
    box-shadow 0.15s;
}
.hot-card:hover {
  border-color: var(--el-color-warning-light-3);
  box-shadow: var(--libms-shadow-card-hover);
}
.hot-rank {
  flex-shrink: 0;
  width: 20px;
  height: 20px;
  border-radius: var(--libms-radius-control);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 700;
  color: var(--libms-text-inverse);
  background: var(--libms-text-secondary);
}
.hot-rank--1 {
  background: var(--el-color-warning);
}
.hot-rank--2 {
  background: var(--el-color-info);
}
.hot-rank--3 {
  background: var(--libms-accent);
}
.hot-cover {
  flex-shrink: 0;
}
.hot-info {
  min-width: 0;
}
.hot-info h4 {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.35;
  color: var(--libms-text-primary);
  /* 两行截断：hot-card 只有约 257px，单行 nowrap 时 7 个汉字就看不全书名 */
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}
.hot-info p {
  margin: 2px 0;
  font-size: 11.5px;
  color: var(--libms-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.hot-count {
  font-size: 11px;
  color: var(--el-color-primary);
}

@media (max-width: 820px) {
  .hot-list {
    flex-wrap: wrap;
  }
  .hot-card {
    flex: 1 1 45%;
    min-width: 0;
  }
}

@media (max-width: 640px) {
  .hot-card {
    flex-basis: 100%;
  }
}
</style>
