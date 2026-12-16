<template>
  <div class="book-grid" data-testid="book-search-grid">
    <article
      v-for="row in list"
      :key="row.id"
      class="book-card"
      data-testid="book-card"
      @click="emit('open', row)"
    >
      <BookCover :book="row" size="lg" class="book-card__cover" />
      <div class="book-card__info">
        <h3 class="book-card__title" :title="row.title">{{ row.title }}</h3>
        <p class="book-card__author">{{ row.author || '佚名' }}</p>
        <p class="book-card__meta">
          <span class="tag-cat">{{ row.categoryName || '未分类' }}</span>
          <span class="book-card__pub" :title="row.publisherName">{{
            row.publisherName || '—'
          }}</span>
        </p>
        <p v-if="row.location" class="book-card__loc">
          <el-icon><Location /></el-icon>
          <span>{{ row.location }}</span>
        </p>
        <!-- 库存标签保持原样；只有按钮用红/蓝两色区分：
             蓝=可预约（能做），红=取消预约（要撤），不引入第三种颜色 -->
        <div class="book-card__foot">
          <el-tag v-if="availableStock(row) === 0" type="danger" size="small" effect="light"
            >无库存</el-tag
          >
          <el-tag v-else-if="availableStock(row) <= 2" type="warning" size="small" effect="light"
            >仅剩 {{ availableStock(row) }} 本</el-tag
          >
          <el-tag v-else type="success" size="small" effect="light"
            >可借 {{ availableStock(row) }} 本</el-tag
          >
          <el-button
            class="book-card__act"
            size="small"
            :type="reservationOf(row, reservationMap) ? 'danger' : 'primary'"
            plain
            :loading="reservingId === row.id"
            :data-testid="reservationOf(row, reservationMap) ? 'book-cancel' : 'book-reserve'"
            @click.stop="emit('reserve', row)"
            >{{ reservationOf(row, reservationMap) ? '取消预约' : '预约' }}</el-button
          >
        </div>
      </div>
    </article>
  </div>
</template>

<script setup>
import BookCover from '@/components/BookCover.vue'
import { availableStock, reservationOf } from './booksearchUtils'

defineProps({
  list: { type: Array, default: () => [] },
  reservationMap: { type: Object, default: () => ({}) },
  reservingId: { type: [Number, String], default: null }
})
const emit = defineEmits(['open', 'reserve'])
</script>

<style scoped src="./booksearch-shared.css"></style>
<style scoped>
/* ============ 卡片墙 ============ */
.book-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(310px, 1fr));
  gap: 16px;
}

.book-card {
  display: flex;
  gap: 14px;
  padding: 14px;
  border: 1px solid var(--libms-border-light);
  border-radius: var(--libms-radius-card);
  background: var(--libms-bg-card);
  cursor: pointer;
  transition:
    box-shadow 0.18s ease,
    transform 0.18s ease,
    border-color 0.18s ease;
}
.book-card:hover {
  border-color: var(--el-color-primary-light-7);
  box-shadow: var(--libms-shadow-card-hover);
  transform: translateY(-2px);
}

.book-card__cover {
  align-self: flex-start;
}
/* 悬停时封面轻微放大（覆盖 BookCover 自带的上移） */
.book-card:hover .book-card__cover {
  transform: scale(1.02);
}

.book-card__info {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}
.book-card__title {
  margin: 0;
  /* 固定两行高度：书名一行/两行不齐会让同一行卡片高低不一 */
  min-height: 2.8em;
  font-size: 14.5px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--libms-text-primary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.book-card__author {
  margin: 6px 0 0;
  font-size: 12.5px;
  color: var(--libms-text-regular);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.book-card__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0 0;
  min-width: 0;
}
.book-card__pub {
  font-size: 12px;
  color: var(--libms-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.book-card__loc {
  display: flex;
  align-items: center;
  gap: 4px;
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--libms-text-secondary);
}
.book-card__foot {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  gap: 8px;
  margin-top: auto;
  padding-top: 10px;
}
/* 预约/取消同一个按钮：只靠 type 区分蓝（预约）与红（取消），不额外上色 */
.book-card__act {
  flex-shrink: 0;
  /* 2026-12-07：删掉「详情 ›」后按钮紧跟库存标签，右侧留白不均 → 推到最右 */
  margin-left: auto;
  font-weight: 500;
}

@media (max-width: 640px) {
  .book-grid {
    grid-template-columns: 1fr;
  }
}
</style>
