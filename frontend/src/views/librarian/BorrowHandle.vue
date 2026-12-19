<template>
  <!-- 借还办理：馆员日常主战场 —— 大输入框扫码/输入 → 选中 → 确认，一屏内完成 -->
  <div class="borrow-page">
    <PageHeader title="借还办理">
      <template #extra>
        <el-button link type="primary" data-testid="borrow-refresh" @click="loadToday"
          >刷新数据</el-button
        >
      </template>
    </PageHeader>

    <!-- 今日概览：上班第一眼知道今天的盘子 -->
    <div class="today-bar">
      <div class="today-item">
        <span class="today-num">{{ todayBorrow }}</span>
        <span class="today-lbl">今日借出</span>
      </div>
      <div class="today-item">
        <span class="today-num">{{ onBorrowCount }}</span>
        <span class="today-lbl">当前在借</span>
      </div>
      <div class="today-item" :class="{ 'is-warn': dueToday > 0 }">
        <span class="today-num">
          {{ dueToday }}<span v-if="dueTodayTruncated" class="today-plus">+</span>
        </span>
        <span class="today-lbl">
          今日到期
          <span
            v-if="dueTodayTruncated"
            class="today-trunc"
            title="在借记录超过 1000 条：此处只统计已加载的前 1000 条，实际到期的可能更多"
            >（仅前 1000 条）</span
          >
        </span>
      </div>
    </div>

    <el-tabs v-model="tab" data-testid="borrow-tabs">
      <!-- ==================== 借书 ==================== -->
      <el-tab-pane label="借书" name="borrow">
        <div class="borrow-layout">
          <div class="borrow-main">
            <BorrowReaderPanel
              ref="readerPanelRef"
              v-model:keyword="readerKeyword"
              :reader-list="readerList"
              @search="queryReaders"
              @select="onSelectReader"
            />
            <BorrowBookPanel
              ref="bookPanelRef"
              v-model:keyword="bookKeyword"
              :book-list="bookList"
              :selected-reader="selectedReader"
              @search="searchBooks"
              @select="onSelectBook"
            />
          </div>

          <ReaderCardAside
            :reader="selectedReader"
            :active-list="readerActiveList"
            :unpaid-count="readerUnpaidCount"
            :unpaid-amount="readerUnpaidAmount"
            :overdue-count="readerOverdueCount"
            :loading="readerCardLoading"
            :max-borrow="ruleConfig.maxBorrow"
            @clear="clearReader"
          />
        </div>

        <BorrowConfirmBar
          :selected-reader="selectedReader"
          :selected-book="selectedBook"
          :submitting="submitting"
          :borrow-days="ruleConfig.borrowDays"
          @confirm="doBorrow"
        />
      </el-tab-pane>

      <!-- ==================== 还书 ==================== -->
      <el-tab-pane label="还书" name="return">
        <ReturnReaderPanel
          v-model:keyword="returnReaderKeyword"
          :reader-list="returnReaderList"
          :reader="returnReader"
          :return-count="returnList.length"
          @search="queryReturnReaders"
          @select="onSelectReturnReader"
          @clear="clearReturnReader"
        />
        <ReturnListPanel
          :reader="returnReader"
          :list="returnList"
          @return="doReturn"
          @renew="doRenew"
          @compensate="openCompensate"
        />
      </el-tab-pane>
    </el-tabs>

    <!-- 近期办理（2026-12-08 美化）：填补借还页下半区。复用借阅记录接口，零后端改动 -->
    <RecentPanel :list="recentList" :loading="recentLoading" @refresh="loadRecent" />

    <CompensateDialog ref="compensateDialogRef" @save="saveCompensate" />
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import PageHeader from '@/components/layout/PageHeader.vue'
import BorrowReaderPanel from './borrow/BorrowReaderPanel.vue'
import BorrowBookPanel from './borrow/BorrowBookPanel.vue'
import ReaderCardAside from './borrow/ReaderCardAside.vue'
import BorrowConfirmBar from './borrow/BorrowConfirmBar.vue'
import ReturnReaderPanel from './borrow/ReturnReaderPanel.vue'
import ReturnListPanel from './borrow/ReturnListPanel.vue'
import RecentPanel from './borrow/RecentPanel.vue'
import CompensateDialog from './borrow/CompensateDialog.vue'
import { useTodayOverview } from './borrow/useTodayOverview'
import { useReaderCard } from './borrow/useReaderCard'
import { useBorrowFlow } from './borrow/useBorrowFlow'
import { useReturnFlow } from './borrow/useReturnFlow'
import { useCompensate } from './borrow/useCompensate'
import { useRuleConfig } from '@/composables/useRuleConfig'

const tab = ref('borrow')
const loading = ref(false)
/** 业务规则配置（借期 / 续借天数 / 默认可借上限）：初始化取一次，失败静默回落默认值 */
const ruleConfig = useRuleConfig()
/** 提交防重：借/还/续借/赔偿提交期间置位，防止快速连点产生重复请求 */
const submitting = ref(false)
/** 跨区块共享的当前读者（借书页签、右栏读者卡与还书/赔偿后的刷新共用） */
const selectedReader = ref(null)

const readerPanelRef = ref(null)
const bookPanelRef = ref(null)
const compensateDialogRef = ref(null)

const {
  todayBorrow,
  onBorrowCount,
  dueToday,
  dueTodayTruncated,
  recentList,
  recentLoading,
  loadToday,
  loadRecent
} = useTodayOverview()

const {
  readerActiveList,
  readerUnpaidCount,
  readerUnpaidAmount,
  readerOverdueCount,
  readerCardLoading,
  loadReaderCard,
  resetReaderCard
} = useReaderCard(selectedReader)

function focusReaderInput() {
  readerPanelRef.value?.focus()
}

function focusBookInput() {
  bookPanelRef.value?.focus()
}

const {
  readerKeyword,
  readerList,
  bookKeyword,
  bookList,
  selectedBook,
  queryReaders,
  onSelectReader,
  clearReader,
  searchBooks,
  onSelectBook,
  doBorrow
} = useBorrowFlow({
  selectedReader,
  submitting,
  loading,
  loadReaderCard,
  resetReaderCard,
  loadToday,
  focusReaderInput,
  focusBookInput
})

const {
  returnReaderKeyword,
  returnReaderList,
  returnReader,
  returnList,
  queryReturnReaders,
  onSelectReturnReader,
  clearReturnReader,
  loadReturnList,
  doReturn,
  doRenew
} = useReturnFlow({ selectedReader, submitting, loading, loadReaderCard, loadToday, ruleConfig })

const { openCompensate, saveCompensate } = useCompensate({
  selectedReader,
  submitting,
  loadReaderCard,
  loadToday,
  loadReturnList,
  dialogRef: compensateDialogRef
})

onMounted(loadToday)
</script>

<!-- 2026-10-22 借还页布局改造：卡片分组 / 左 65% 操作 + 右 35% 读者卡 / 实底确认条
     2026-11-18 重构：原第一段 style 块与本段重复的 11 个选择器已删除，本段为唯一样式来源；
     第一段独有的 14 条规则原样并入本段末尾，属性值零改动 -->
<style scoped>
.borrow-page {
  /* 底部留白：避开左下角助理浮动按钮（实测原遮挡确认条摘要 1936 px²）。 */
  padding: 0 0 96px;
}
.today-bar {
  /* 2026-12-07：原缺 display:flex，gap 对块级容器无效 → 三个指标各占一行。
     补齐后横排，并把「今日概览」作为左侧固定前缀，右侧留空给页头刷新按钮让位。 */
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 28px;
  margin-bottom: var(--libms-page-gap);
  padding: 12px 20px;
  border-radius: var(--libms-radius-card);
  background: linear-gradient(94deg, var(--el-color-primary-light-9) 0%, var(--libms-bg-card) 100%);
  border: 1px solid var(--el-color-primary-light-7);
}
.today-num {
  font-size: 20px;
  line-height: 1.15;
}
.today-lbl {
  font-size: 12px;
}
/* 截断提示：数字上的「+」与标签里的「（仅前 1000 条）」共用警示色 */
.today-plus {
  color: var(--el-color-warning);
  font-size: 13px;
}
.today-trunc {
  color: var(--el-color-warning);
  font-size: 12px;
  cursor: help;
}
.today-bar .el-button {
  margin-left: auto;
}

/* .panel：借还页的卡片容器。视觉（背景 / 圆角 / 阴影 / 内边距 / 过渡 / hover）
   全部由全局 .libms-card 承担 —— docs/06_UI风格设计文档.md §4.5 要求全站只有一处卡片定义，
   模板里已给 6 个 .panel 元素挂上 libms-card。
   —— 原来这里自建了一套卡片样式且没有 transition / :hover，正是作者说的
      「借还界面鼠标移上去没有浮动+阴影」的根源；
   —— 类名 .panel / .step-block 绑着测试选择器，只改样式不删类名。 */
.panel {
  box-sizing: border-box;
}
.borrow-layout {
  display: flex;
  align-items: stretch;
  gap: 16px;
}
.borrow-main {
  flex: 1 1 65%;
  min-width: 0;
  /* 2026-12-08：两栏底部齐平。左列改成 flex 纵向，最后一张步骤卡吃掉剩余高度——
     这样「选好读者后右侧内容变高」的情况也能对齐（否则左侧会留一段空白）。 */
  display: flex;
  flex-direction: column;
}
.borrow-main .step-block {
  margin-bottom: var(--libms-page-gap);
}
.borrow-main .step-block:last-child {
  margin-bottom: 0;
  flex: 1 1 auto;
}
.reader-panel {
  flex: 0 0 35%;
  max-width: 420px;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

/* 只保留间距：原来是 transition: none，会覆盖 .panel 的 box-shadow 过渡，
   是借还页「鼠标移上去毫无反应」的直接原因（2026-12-08 删除） */
.step-block {
  margin-bottom: var(--libms-page-gap);
}
@media (max-width: 1200px) {
  .borrow-layout {
    flex-direction: column;
  }
  .reader-panel {
    flex: none;
    width: 100%;
    max-width: none;
    min-height: 0;
  }
}
@media (max-width: 640px) {
  .today-bar {
    gap: 16px;
    flex-wrap: wrap;
  }
}

/* ===== 2026-11-18 合并：以下为原第一段 style 块中第二段未覆盖的规则，属性值零改动 ===== */

.today-item {
  display: flex;
  align-items: baseline;
  gap: 7px;
}
.today-item.is-warn .today-num {
  color: var(--libms-accent);
}
.step-block.is-disabled {
  opacity: 0.55;
}
</style>
