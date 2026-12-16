<template>
  <section class="panel step-block libms-card">
    <div class="step-head">
      <span class="step-no">1</span>
      <span class="step-label">选择读者</span>
      <span class="step-hint">扫码枪可直接扫读者证，回车即查</span>
    </div>

    <div class="big-search">
      <el-input
        ref="inputRef"
        v-model="keyword"
        placeholder="读者证号 / 姓名"
        size="large"
        clearable
        data-testid="borrow-reader-input"
        @keyup.enter="emit('search')"
      >
        <template #prefix
          ><el-icon><Search /></el-icon
        ></template>
      </el-input>
      <el-button
        type="primary"
        size="large"
        data-testid="borrow-reader-search"
        @click="emit('search')"
        >查询</el-button
      >
    </div>

    <!-- 候选读者：选中后自动收起，避免占屏 -->
    <el-table
      v-if="readerList.length"
      :data="readerList"
      size="small"
      max-height="200"
      highlight-current-row
      class="pick-table"
      data-testid="borrow-reader-table"
      @current-change="onSelect"
    >
      <el-table-column prop="readerNo" label="读者证号" width="130" />
      <el-table-column prop="realName" label="姓名" width="100" />
      <el-table-column label="性别" width="70">
        <template #default="{ row }">{{ genderText(row.gender) }}</template>
      </el-table-column>
      <el-table-column prop="phone" label="联系电话" width="140" />
      <el-table-column label="在借" width="80">
        <template #default="{ row }">{{ row.borrowedCount || 0 }}</template>
      </el-table-column>
      <el-table-column label="" min-width="70" align="right">
        <template #default>
          <span class="pick-hint">点此行选中 ›</span>
        </template>
      </el-table-column>
    </el-table>
  </section>
</template>

<script setup>
import { ref, nextTick } from 'vue'
import { genderText } from '@/utils/dict'

const keyword = defineModel('keyword', { type: String, default: '' })
defineProps({
  readerList: { type: Array, default: () => [] }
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
