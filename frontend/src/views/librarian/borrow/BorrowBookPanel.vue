<template>
  <section class="panel step-block libms-card">
    <div class="step-head">
      <span class="step-no">2</span>
      <span class="step-label">选择图书</span>
      <span class="step-hint">{{
        selectedReader ? '输入书名 / ISBN，选中后确认借出' : '先选读者，再查可借图书'
      }}</span>
    </div>

    <div v-if="!selectedReader" class="step-guide">
      <el-icon><InfoFilled /></el-icon>
      <span>先在上方选择读者；选好后这里会显示可借图书</span>
    </div>

    <div class="big-search">
      <el-input
        ref="inputRef"
        v-model="keyword"
        placeholder="书名 / 作者 / ISBN"
        size="large"
        clearable
        data-testid="borrow-book-input"
        @keyup.enter="emit('search')"
      >
        <template #prefix
          ><el-icon><Search /></el-icon
        ></template>
      </el-input>
      <el-button
        type="primary"
        size="large"
        data-testid="borrow-book-search"
        @click="emit('search')"
        >查询</el-button
      >
    </div>

    <el-table
      v-if="bookList.length"
      :data="bookList"
      size="small"
      max-height="260"
      highlight-current-row
      class="pick-table"
      data-testid="borrow-book-table"
      @current-change="onSelect"
    >
      <el-table-column label="封面" width="58">
        <template #default="{ row }">
          <BookCover :book="row" size="sm" />
        </template>
      </el-table-column>
      <el-table-column prop="title" label="书名" min-width="230" show-overflow-tooltip />
      <el-table-column prop="isbn" label="ISBN" width="130" />
      <el-table-column label="可借" width="70">
        <template #default="{ row }">
          <!-- 与读者端同口径：待取预约占用副本，真实可借数 = stock - reservedCount -->
          <el-tag :type="stockTagType(row)" size="small">{{ availableStock(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="location" label="馆藏位置" width="120" />
    </el-table>
  </section>
</template>

<script setup>
import { ref, nextTick } from 'vue'
import BookCover from '@/components/BookCover.vue'
import { availableStock, stockTagType } from './borrowUtils'

const keyword = defineModel('keyword', { type: String, default: '' })
defineProps({
  bookList: { type: Array, default: () => [] },
  selectedReader: { type: Object, default: null }
})
const emit = defineEmits(['search', 'select'])

const inputRef = ref(null)

function onSelect(row) {
  if (row) emit('select', row)
}

function focus() {
  nextTick(() => {
    const el = inputRef.value
    if (el && el.focus) el.focus()
  })
}

defineExpose({ focus })
</script>

<style scoped src="./panel-shared.css"></style>
<style scoped>
.step-guide {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 12px;
  padding: 8px 12px;
  border-radius: var(--libms-radius-control);
  background: var(--libms-bg-subtle);
  border: 1px solid var(--el-color-primary-light-8);
  color: var(--libms-text-regular);
  font-size: var(--libms-font-secondary);
}
</style>
