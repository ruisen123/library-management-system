<template>
  <!-- 数据健康诊断（巡检是本项目创新点①，管理员最该先看到，上移到 TOP10 之前） -->
  <div class="page-card libms-card">
    <div class="audit-title">
      <span class="card-title" style="margin-bottom: 0">数据健康诊断</span>
      <span class="audit-actions">
        <el-tag
          v-if="audit"
          :type="audit.anomalyItemCount ? 'danger' : 'success'"
          size="small"
          style="margin-right: 8px"
        >
          {{ audit.anomalyItemCount ? '发现 ' + audit.anomalyItemCount + ' 项异常' : '全部通过' }}
        </el-tag>
        <el-button type="primary" :loading="auditing" @click="emit('audit')">开始巡检</el-button>
        <el-button :loading="scanning" @click="emit('scan')">补扫通知</el-button>
      </span>
    </div>

    <div v-if="!audit" class="audit-hint">
      <!-- 2026-12-08：原还罗列检查项（库存、在借数、借阅状态…），执行后报告里本来就会列，属重复；
           只留「只读」——它是用户敢不敢点「开始巡检」的前提。 -->
      只读诊断，不会修改任何业务数据。
    </div>

    <template v-else>
      <div class="audit-metrics">
        <div class="audit-metric">
          <span class="audit-metric__label">规则数</span>
          <span class="audit-metric__num">{{ audit.ruleCount }}</span>
        </div>
        <div class="audit-metric">
          <span class="audit-metric__label">检查项</span>
          <span class="audit-metric__num">{{ audit.checkCount }}</span>
        </div>
        <div class="audit-metric">
          <span class="audit-metric__label">通过</span>
          <span class="audit-metric__num is-pass">{{ audit.passedCount }}</span>
        </div>
        <div class="audit-metric">
          <span class="audit-metric__label">异常</span>
          <span class="audit-metric__num" :class="{ 'is-fail': audit.anomalyItemCount > 0 }">
            {{ audit.anomalyItemCount }}
          </span>
        </div>
        <div class="audit-metric">
          <span class="audit-metric__label">快照时点</span>
          <span class="audit-metric__time">{{ audit.snapshotAt }}</span>
        </div>
      </div>
      <el-alert
        :type="audit.anomalyItemCount ? 'warning' : 'success'"
        :closable="false"
        show-icon
        :title="audit.conclusion"
        style="margin: 12px 0"
      />
      <el-table :data="audit.items" size="small" stripe max-height="320">
        <el-table-column prop="ruleId" label="编号" width="72" />
        <el-table-column prop="name" label="检查项" min-width="180">
          <template #default="{ row }">
            <span class="cell-primary">{{ row.name }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="level" label="层级" width="64" />
        <el-table-column label="结果" width="76">
          <template #default="{ row }">
            <el-tag :type="row.passed ? 'success' : 'danger'" size="small">
              {{ row.passed ? '通过' : '异常' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="count" label="异常行数" width="88">
          <template #default="{ row }">
            <span class="cell-num">{{ row.count }}</span>
          </template>
        </el-table-column>
        <el-table-column label="定位 / 期望值" min-width="260">
          <template #default="{ row }">
            <span v-if="row.passed" class="cell-secondary">{{ row.expected }}</span>
            <span v-else class="audit-hit">
              {{ row.samples && row.samples.length ? row.samples.join('，') : row.expected }}
            </span>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </div>
</template>

<script setup>
defineProps({
  audit: { type: Object, default: null },
  auditing: { type: Boolean, default: false },
  scanning: { type: Boolean, default: false }
})
const emit = defineEmits(['audit', 'scan'])
</script>

<style scoped>
/* —— 数据健康诊断 —— */
.audit-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}
.audit-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.audit-hint {
  color: var(--libms-text-regular);
  font-size: var(--libms-font-secondary);
  line-height: 1.9;
}
.audit-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr)) minmax(180px, 1.6fr);
  gap: 12px;
  margin-bottom: 4px;
}
.audit-metric {
  background: var(--libms-bg-subtle);
  border-radius: var(--libms-radius-control);
  padding: 10px 14px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.audit-metric__label {
  font-size: var(--libms-font-aux);
  line-height: 18px;
  color: var(--libms-text-secondary);
}
.audit-metric__num {
  font-size: 20px;
  font-weight: 680;
  line-height: 28px;
  color: var(--libms-text-primary);
  font-variant-numeric: tabular-nums;
}
.audit-metric__num.is-pass {
  color: var(--el-color-success);
}
.audit-metric__num.is-fail {
  color: var(--el-color-danger);
}
.audit-metric__time {
  font-size: var(--libms-font-secondary);
  line-height: 28px;
  color: var(--libms-text-regular);
  font-variant-numeric: tabular-nums;
}
.audit-hit {
  color: var(--libms-accent);
  font-weight: 400;
  font-size: var(--libms-font-aux);
}
</style>
