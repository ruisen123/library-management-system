<template>
  <!-- 图书检索：读者找书。输入即搜 + 卡片墙（封面优先），点卡片进详情 -->
  <div v-loading="loading" class="booksearch-page">
    <PageHeader title="找书" />

    <!-- 读者个人摘要：进门先知道自己欠什么、几本快到期 -->
    <ReaderHero
      :real-name="realName"
      :on-borrow="onBorrow"
      :unpaid-fines="unpaidFines"
      :due-soon="dueSoon"
      :ready-reservations="readyReservations"
      @go="goMyBorrow"
    />

    <HotBooks v-if="showHot" :hot-books="hotBooks" @open="openDetail" />

    <SearchBar
      v-model:keyword="query.keyword"
      v-model:category="query.categoryId"
      v-model:sort="query.sort"
      :categories="categories"
      @search="searchNow"
    />

    <ResultHead :total="total" :keyword="query.keyword" :typing="typing" />

    <BookGrid
      v-if="list.length"
      :list="list"
      :reservation-map="myReservationMap"
      :reserving-id="reservingId"
      @open="openDetail"
      @reserve="toggleReserve"
    />

    <!-- 2026-12-08 外部审查 P3-04：原空态只有文案没有动作，读者得手动清空搜索框和下拉。
         对照 docs/06 §4.4「搜索无结果 → 说明可以怎么改 + 清空按钮」，项目内 MyBorrow 已有先例。 -->
    <el-empty v-else description="没有找到符合条件的图书，换个关键词试试">
      <el-button v-if="hasFilter" data-testid="search-clear" @click="clearFilters">
        清空筛选
      </el-button>
    </el-empty>

    <PagerBar
      v-model:page="query.page"
      v-model:size="query.size"
      :total="total"
      @current-change="loadList"
      @size-change="onSizeChange"
    />

    <BookDetailDialog
      v-model:visible="detailVisible"
      :detail="detail"
      :detail-loading="detailLoading"
      :reservation-map="myReservationMap"
      :reserving-id="reservingId"
      @reserve="toggleReserve"
    />
  </div>
</template>

<script setup>
import { onMounted } from 'vue'
import { useRouter } from 'vue-router'
import PageHeader from '@/components/layout/PageHeader.vue'
import ReaderHero from './booksearch/ReaderHero.vue'
import HotBooks from './booksearch/HotBooks.vue'
import SearchBar from './booksearch/SearchBar.vue'
import ResultHead from './booksearch/ResultHead.vue'
import BookGrid from './booksearch/BookGrid.vue'
import PagerBar from './booksearch/PagerBar.vue'
import BookDetailDialog from './booksearch/BookDetailDialog.vue'
import { useBookList } from './booksearch/useBookList'
import { useReaderSummary } from './booksearch/useReaderSummary'
import { useReservation } from './booksearch/useReservation'
import { useBookDetail } from './booksearch/useBookDetail'

const router = useRouter()

/** 跳到我的书架并直达对应页签：在借 / 历史 / 罚金 */
function goMyBorrow(tabName) {
  router.push({ path: '/my-borrow', query: { tab: tabName || 'borrowing' } })
}

const { realName, onBorrow, unpaidFines, dueSoon, readyReservations, loadMySummary } =
  useReaderSummary()

const {
  loading,
  typing,
  list,
  total,
  categories,
  query,
  hotBooks,
  showHot,
  hasFilter,
  loadList,
  loadHot,
  loadCategories,
  searchNow,
  onSizeChange,
  clearFilters
} = useBookList()

const { reservingId, myReservationMap, loadMyReservations, toggleReserve } = useReservation({
  loadList,
  loadMySummary
})

const { detailVisible, detailLoading, detail, openDetail } = useBookDetail()

onMounted(async () => {
  loadList()
  loadHot()
  loadMySummary()
  loadMyReservations()
  await loadCategories()
})
</script>

<style scoped>
.booksearch-page {
  min-height: 320px;
  /* 底部留白：助理浮动按钮固定在内容区左下（距视口底 24px、高 52px）。
     2026-12-07 P3 实测：.layout-main padding 32→20px 使书卡列宽 314→325，
     卡片底边下移压到按钮（1280 视口重叠 120px²），加留白让滚到底时最后一行不被遮。 */
  padding-bottom: 96px;
}
</style>
