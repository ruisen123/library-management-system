<template>
  <!-- 图书详情：二级界面（弹窗），不跳页，看完直接关掉回到列表 -->
  <el-dialog
    v-model="visible"
    width="780px"
    top="6vh"
    class="book-detail-dialog"
    data-testid="book-detail-dialog"
    destroy-on-close
  >
    <template #header>
      <span class="dlg-title">图书详情</span>
    </template>

    <div v-loading="detailLoading">
      <div class="dlg-body">
        <template v-if="detail">
          <div class="dlg-cover">
            <BookCover :book="detail" size="xl" />
          </div>

          <div class="dlg-info">
            <h2 class="dlg-book-title">{{ detail.title }}</h2>
            <p class="dlg-author">{{ detail.author || '佚名' }}</p>

            <div class="dlg-tags">
              <span class="tag-cat">{{ detail.categoryName || '未分类' }}</span>
              <span class="dlg-pub">{{ detail.publisherName || '—' }}</span>
            </div>

            <div class="dlg-stats">
              <div class="stat">
                <span class="stat-num">{{ availableStock(detail) }}</span>
                <span class="stat-lbl">可借册数</span>
              </div>
              <div class="stat">
                <span class="stat-num">{{ detail.totalStock }}</span>
                <span class="stat-lbl">馆藏总册数</span>
              </div>
              <div class="stat">
                <span class="stat-num">{{ detail.borrowCount || 0 }}</span>
                <span class="stat-lbl">累计借阅</span>
              </div>
            </div>

            <dl class="dlg-meta">
              <div class="meta-row">
                <dt>ISBN</dt>
                <dd>{{ detail.isbn }}</dd>
              </div>
              <div class="meta-row">
                <dt>出版日期</dt>
                <dd>{{ detail.publishDate || '—' }}</dd>
              </div>
              <div class="meta-row">
                <dt>定价</dt>
                <dd>{{ detail.price == null ? '—' : '¥' + Number(detail.price).toFixed(2) }}</dd>
              </div>
              <div class="meta-row">
                <dt>馆藏位置</dt>
                <dd class="meta-loc">
                  <el-icon><Location /></el-icon>{{ detail.location || '—' }}
                </dd>
              </div>
            </dl>
          </div>
        </template>
        <el-empty
          v-else-if="!detailLoading"
          description="图书信息加载失败，关闭后重试"
          :image-size="80"
        />
      </div>

      <div v-if="detail && detail.description" class="dlg-desc">
        <div class="dlg-desc-title">内容简介</div>
        <p class="dlg-desc-text">{{ detail.description }}</p>
      </div>

      <!-- 2026-10-25：给 BookDetail.vue 补 UI 入口 —— 该页此前「有路由、无入口」，只能手输 URL 打开。
           用新标签打开以保留弹窗的快速查看体验（history 模式 + nginx try_files 已支持直接访问该路径）。 -->
      <a
        v-if="detail && detail.id"
        class="dlg-open-full"
        :href="'/book-detail/' + detail.id"
        target="_blank"
        rel="noopener"
        data-testid="detail-open-full"
        >在新标签页打开图书详情页</a
      >
    </div>

    <template #footer>
      <el-button
        v-if="detail"
        :type="reservationOf(detail, reservationMap) ? 'danger' : 'primary'"
        :loading="reservingId === detail.id"
        :data-testid="reservationOf(detail, reservationMap) ? 'detail-cancel' : 'detail-reserve'"
        @click="emit('reserve', detail)"
        >{{ reservationOf(detail, reservationMap) ? '取消预约' : '预约' }}</el-button
      >
      <el-button data-testid="detail-close" @click="close">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import BookCover from '@/components/BookCover.vue'
import { availableStock, reservationOf } from './booksearchUtils'

const visible = defineModel('visible', { type: Boolean, default: false })
defineProps({
  detail: { type: Object, default: null },
  detailLoading: { type: Boolean, default: false },
  reservationMap: { type: Object, default: () => ({}) },
  reservingId: { type: [Number, String], default: null }
})
const emit = defineEmits(['reserve'])

function close() {
  visible.value = false
}
</script>

<style scoped src="./booksearch-shared.css"></style>
<style scoped>
/* ============ 详情弹窗 ============ */
.dlg-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--libms-text-primary);
}
.dlg-body {
  display: flex;
  gap: 24px;
  min-height: 260px;
}
.dlg-cover {
  flex-shrink: 0;
}
.dlg-info {
  flex: 1;
  min-width: 0;
}
.dlg-book-title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  line-height: 1.35;
  color: var(--libms-text-primary);
}
.dlg-author {
  margin: 8px 0 0;
  font-size: 14px;
  color: var(--libms-text-regular);
}
.dlg-tags {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 12px 0 0;
}
.dlg-pub {
  font-size: 13px;
  color: var(--libms-text-secondary);
}
/* 三个数字块：可借 / 馆藏 / 累计借阅 */
.dlg-stats {
  display: flex;
  gap: 10px;
  margin: 18px 0 0;
}
.stat {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 10px 6px;
  border-radius: var(--libms-radius-control);
  background: var(--libms-bg-subtle);
  border: 1px solid var(--libms-border-light);
}
.stat-num {
  font-size: 19px;
  font-weight: 700;
  color: var(--el-color-primary);
  line-height: 1.2;
}
.stat-lbl {
  font-size: 11.5px;
  color: var(--libms-text-secondary);
}
.dlg-meta {
  margin: 16px 0 0;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px 18px;
}
.meta-row {
  display: flex;
  gap: 8px;
  font-size: 13px;
  line-height: 1.6;
}
.meta-row dt {
  flex-shrink: 0;
  width: 62px;
  color: var(--libms-text-secondary);
}
.meta-row dd {
  margin: 0;
  min-width: 0;
  color: var(--libms-text-regular);
  /* 只在放不下时按词断，禁止逐字换行（ISBN 曾被挤成一行一个字） */
  overflow-wrap: anywhere;
}
.meta-loc {
  display: flex;
  align-items: center;
  gap: 4px;
  color: var(--el-color-primary) !important;
}
.dlg-desc {
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px dashed var(--libms-border-light);
}
/* 2026-10-25：给「完整详情页」入口用的链接样式（该页此前无入口） */
.dlg-open-full {
  display: inline-block;
  margin-top: 12px;
  font-size: 13px;
  color: var(--el-color-primary);
  text-decoration: none;
}
.dlg-open-full:hover {
  text-decoration: underline;
}
.dlg-desc-title {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--libms-text-primary);
}
.dlg-desc-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--libms-text-regular);
}
@media (max-width: 820px) {
  .dlg-body {
    flex-direction: column;
    align-items: center;
  }
  .dlg-meta {
    grid-template-columns: 1fr;
  }
}
</style>
