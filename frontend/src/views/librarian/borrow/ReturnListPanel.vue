<template>
  <section class="panel step-block libms-card">
    <div class="step-head">
      <span class="step-no">2</span>
      <span class="step-label">在借图书</span>
      <span class="step-hint">点「归还」办理；逾期会提示应缴罚金</span>
    </div>

    <el-table
      v-if="reader"
      :data="list"
      size="small"
      max-height="340"
      data-testid="return-list-table"
    >
      <el-table-column prop="bookTitle" label="书名" min-width="220" show-overflow-tooltip />
      <el-table-column prop="borrowDate" label="借出日期" width="120" />
      <el-table-column label="应还日期" width="160">
        <template #default="{ row }">
          {{ row.dueDate }}
          <el-tag
            v-if="overdueDays(row.dueDate) > 0"
            type="danger"
            size="small"
            style="margin-left: 6px"
          >
            逾期{{ overdueDays(row.dueDate) }}天
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="renewCount" label="续借次数" width="90" />
      <el-table-column label="操作" width="200">
        <template #default="{ row }">
          <el-button link type="success" data-testid="return-action" @click="emit('return', row)"
            >归还</el-button
          >
          <el-button
            link
            type="primary"
            :disabled="overdueDays(row.dueDate) > 0 || row.renewCount >= 1"
            @click="emit('renew', row)"
          >
            续借
          </el-button>
          <el-button link type="danger" @click="emit('compensate', row)">赔偿登记</el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-else description="在上方选择读者后，这里会列出其全部在借图书" :image-size="70" />
  </section>
</template>

<script setup>
import { overdueDays } from './borrowUtils'

defineProps({
  reader: { type: Object, default: null },
  list: { type: Array, default: () => [] }
})
const emit = defineEmits(['return', 'renew', 'compensate'])
</script>

<style scoped src="./panel-shared.css"></style>
