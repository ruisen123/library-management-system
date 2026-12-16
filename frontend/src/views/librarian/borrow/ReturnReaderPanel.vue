<template>
  <section class="panel step-block libms-card">
    <div class="step-head">
      <span class="step-no">1</span>
      <span class="step-label">选择读者</span>
      <span class="step-hint">扫码或输入后选中读者，下方列出其在借图书</span>
    </div>

    <div class="big-search">
      <el-input
        v-model="keyword"
        placeholder="读者证号 / 姓名"
        size="large"
        clearable
        data-testid="return-reader-input"
        @keyup.enter="emit('search')"
      >
        <template #prefix
          ><el-icon><Search /></el-icon
        ></template>
      </el-input>
      <el-button
        type="primary"
        size="large"
        data-testid="return-reader-search"
        @click="emit('search')"
        >查询</el-button
      >
    </div>

    <el-table
      v-if="readerList.length"
      :data="readerList"
      size="small"
      max-height="200"
      highlight-current-row
      class="pick-table"
      data-testid="return-reader-table"
      @current-change="onSelect"
    >
      <el-table-column prop="readerNo" label="读者证号" width="130" />
      <el-table-column prop="realName" label="姓名" width="100" />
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

    <div v-if="reader" class="id-card">
      <div class="id-avatar">{{ (reader.realName || '?').slice(0, 1) }}</div>
      <div class="id-main">
        <div class="id-name">
          {{ reader.realName }}
          <span class="id-no">{{ reader.readerNo }}</span>
        </div>
        <div class="id-meta">
          在借 <b>{{ returnCount }}</b> 本
        </div>
      </div>
      <el-button link type="primary" @click="emit('clear')">换人</el-button>
    </div>
  </section>
</template>

<script setup>
const keyword = defineModel('keyword', { type: String, default: '' })
defineProps({
  readerList: { type: Array, default: () => [] },
  reader: { type: Object, default: null },
  returnCount: { type: Number, default: 0 }
})
const emit = defineEmits(['search', 'select', 'clear'])

function onSelect(row) {
  if (row) emit('select', row)
}
</script>

<style scoped src="./panel-shared.css"></style>
<style scoped>
.id-card {
  max-width: none;
}
.id-avatar {
  flex-shrink: 0;
  width: 44px;
  height: 44px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  font-weight: 600;
  color: var(--libms-text-inverse);
  background: linear-gradient(140deg, var(--el-color-primary-light-3), var(--el-color-primary));
}
.id-main {
  flex: 1;
  min-width: 0;
}
.id-name {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
  font-weight: 600;
  color: var(--libms-text-primary);
}
.id-no {
  font-size: var(--libms-font-aux);
  font-weight: 400;
  color: var(--libms-text-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.id-meta {
  margin-top: 4px;
  font-size: var(--libms-font-aux);
  color: var(--libms-text-regular);
}
.id-meta b {
  color: var(--el-color-primary);
}
@keyframes idIn {
  from {
    opacity: 0;
    transform: translateY(-4px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}
.id-sep {
  margin: 0 6px;
  color: var(--libms-text-placeholder);
}
</style>
