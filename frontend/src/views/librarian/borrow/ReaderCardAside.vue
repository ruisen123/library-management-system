<template>
  <aside class="panel reader-panel libms-card">
    <div class="reader-panel__head">
      <span class="reader-panel__title">读者卡</span>
      <span class="reader-panel__head-right">
        <el-tag v-if="reader" :type="reader.status === 1 ? 'success' : 'danger'" size="small">
          {{ reader.status === 1 ? '正常' : '已停用' }}
        </el-tag>
        <el-button v-if="reader" link type="primary" size="small" @click="emit('clear')"
          >换人</el-button
        >
      </span>
    </div>

    <div v-if="!reader" class="reader-empty">
      <el-icon :size="30"><UserFilled /></el-icon>
      <p>扫码或查询读者后</p>
      <p>这里显示额度与在借清单</p>
    </div>

    <template v-else>
      <div class="reader-id">
        <div class="reader-avatar">{{ (reader.realName || '?').slice(0, 1) }}</div>
        <div class="reader-id__main">
          <div class="reader-id__name">{{ reader.realName }}</div>
          <div class="reader-id__no">{{ reader.readerNo }}</div>
        </div>
      </div>

      <div class="reader-stats">
        <div class="reader-stat" :class="{ 'is-warn': readerCardExpired }">
          <b
            >{{ reader.borrowedCount || 0 }}<span>/{{ readerLimit }}</span></b
          >
          <em>在借额度</em>
        </div>
        <div class="reader-stat" :class="{ 'is-warn': overdueCount > 0 }">
          <b>{{ overdueCount }}</b>
          <em>逾期</em>
        </div>
        <div class="reader-stat" :class="{ 'is-warn': unpaidAmount > readerMaxUnpaid }">
          <b>{{ unpaidCount }}</b>
          <em>未缴罚金</em>
        </div>
      </div>

      <div class="reader-status-line">
        <el-tag v-if="readerCardExpired" type="danger" size="small"
          >借阅证已过期（{{ reader.validUntil }}）</el-tag
        >
        <el-tag v-else-if="reader.validUntil" type="info" size="small"
          >有效期至 {{ reader.validUntil }}</el-tag
        >
        <el-tag v-if="unpaidAmount > readerMaxUnpaid" type="danger" size="small"
          >欠费 ¥{{ unpaidAmount.toFixed(2) }} 超过上限 ¥{{
            readerMaxUnpaid.toFixed(2)
          }}，借书会被拦截</el-tag
        >
        <el-tag v-else-if="unpaidCount > 0" type="warning" size="small"
          >欠费 ¥{{ unpaidAmount.toFixed(2) }}（上限 ¥{{
            readerMaxUnpaid.toFixed(2)
          }}，限额内可借）</el-tag
        >
        <el-tag v-else type="success" size="small">无欠费</el-tag>
        <span v-if="overdueCount > 0" class="reader-overdue">有 {{ overdueCount }} 本逾期</span>
      </div>

      <div class="reader-list-head">
        <span>在借清单</span>
        <span>{{ activeList.length }} 本</span>
      </div>
      <div v-loading="loading" class="reader-list">
        <div
          v-for="r in activeList"
          :key="r.id"
          class="reader-book"
          :class="{ 'is-overdue': overdueDays(r.dueDate) > 0 }"
        >
          <div class="reader-book__title" :title="r.bookTitle">{{ r.bookTitle }}</div>
          <div class="reader-book__meta">
            <span>{{ r.dueDate }} 到期</span>
            <span v-if="overdueDays(r.dueDate) > 0" class="reader-book__overdue"
              >逾期 {{ overdueDays(r.dueDate) }} 天</span
            >
            <span v-else-if="remainDays(r.dueDate) <= 7" class="reader-book__soon"
              >剩 {{ remainDays(r.dueDate) }} 天</span
            >
          </div>
        </div>
        <el-empty
          v-if="!loading && activeList.length === 0"
          description="该读者当前没有在借图书"
          :image-size="50"
        />
      </div>
    </template>
  </aside>
</template>

<script setup>
import { computed } from 'vue'
import { MAX_BORROW, overdueDays, readerBorrowLimit, remainDays, todayStr } from './borrowUtils'

const props = defineProps({
  reader: { type: Object, default: null },
  activeList: { type: Array, default: () => [] },
  unpaidCount: { type: Number, default: 0 },
  unpaidAmount: { type: Number, default: 0 },
  overdueCount: { type: Number, default: 0 },
  loading: { type: Boolean, default: false },
  maxBorrow: { type: Number, default: MAX_BORROW }
})
const emit = defineEmits(['clear'])

/** 读者级可借上限（后端按读者返回；读者未单独设置时用 /rule/config 的 maxBorrow，缺省来自 libms.rules.max-borrow；接口失败才回落到 MAX_BORROW） */
const readerLimit = computed(() => readerBorrowLimit(props.reader, props.maxBorrow))
/** 借阅证是否已过期（valid_until 为空表示长期有效；必须用本地日期，避免 toISOString 的 UTC 偏移） */
const readerCardExpired = computed(() => {
  const until = props.reader?.validUntil
  return !!until && until < todayStr()
})
const readerMaxUnpaid = computed(() => Number(props.reader?.maxUnpaid ?? 0))
</script>

<style scoped>
.reader-panel__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--libms-page-gap);
}
.reader-panel__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--libms-text-primary);
}
.reader-panel__head-right {
  display: flex;
  align-items: center;
  gap: 6px;
}
/* 空态容器：docs/06_UI风格设计文档.md §4.5 允许 dashed 边框表示「这里还没有内容」，
   但圆角与内边距必须与卡片同一套（原 8px 圆角 + padding 0，看上去像个贴边的破框）。
   —— 故意不加 hover：它是不可点的占位，浮起来会误导「这个空框能点」，属有意例外。 */
.reader-empty {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  /* 2026-12-08：原 min-height 200px 会把读者卡的 max-content 顶到 319px，
     高于左侧两卡的 292px，于是 .borrow-layout 的行高由右侧决定、两栏底部差 27px。
     降到 120px 后右侧可压缩，行高改由左侧决定，底部自然齐平（实测 263+292=555 两侧一致）。*/
  min-height: 120px;
  padding: 20px;
  border: 1px dashed var(--libms-border);
  border-radius: var(--libms-radius-card);
  background: var(--libms-bg-subtle);
  color: var(--libms-text-secondary);
  text-align: center;
  line-height: 1.9;
  font-size: var(--libms-font-secondary);
}
.reader-empty p {
  margin: 0;
}
.reader-id {
  display: flex;
  align-items: center;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: 1px dashed var(--libms-border-light);
}
.reader-avatar {
  flex-shrink: 0;
  width: 42px;
  height: 42px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 17px;
  font-weight: 600;
  color: var(--libms-text-inverse);
  background: linear-gradient(140deg, var(--el-color-primary-light-3), var(--el-color-primary));
}
.reader-id__main {
  min-width: 0;
}
.reader-id__name {
  font-size: 16px;
  font-weight: 600;
  color: var(--libms-text-primary);
  line-height: 1.35;
}
.reader-id__no {
  margin-top: 2px;
  font-size: 12px;
  color: var(--libms-text-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.reader-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin: 13px 0 10px;
}
.reader-stat {
  padding: 8px 4px;
  border-radius: var(--libms-radius-control);
  background: var(--libms-bg-subtle);
  border: 1px solid var(--libms-border-light);
  text-align: center;
}
.reader-stat b {
  display: block;
  font-size: 17px;
  line-height: 1.25;
  color: var(--el-color-primary);
}
.reader-stat b span {
  font-size: 11px;
  font-weight: 400;
  color: var(--libms-text-secondary);
}
.reader-stat em {
  display: block;
  margin-top: 2px;
  font-style: normal;
  font-size: 11px;
  color: var(--libms-text-secondary);
}
.reader-stat.is-warn b {
  color: var(--libms-accent);
}
.reader-status-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-height: 22px;
  margin-bottom: 8px;
}
.reader-overdue {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--libms-accent);
}
.reader-list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 4px;
  padding-top: 10px;
  border-top: 1px dashed var(--libms-border-light);
  font-size: 12px;
  color: var(--libms-text-secondary);
}
.reader-list {
  flex: 1;
  min-height: 100px;
  max-height: 46vh;
  overflow-y: auto;
}
.reader-book {
  padding: 9px 0;
  border-bottom: 1px dashed var(--libms-border-light);
}
.reader-book:last-child {
  border-bottom: none;
}
.reader-book__title {
  font-size: 13px;
  font-weight: 500;
  color: var(--libms-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.reader-book__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 3px;
  font-size: 11.5px;
  color: var(--libms-text-secondary);
}
.reader-book__overdue {
  color: var(--libms-accent);
  font-weight: 600;
}
.reader-book__soon {
  color: var(--el-color-warning);
}
@media (max-width: 1200px) {
  .reader-list {
    max-height: 300px;
  }
}
</style>
