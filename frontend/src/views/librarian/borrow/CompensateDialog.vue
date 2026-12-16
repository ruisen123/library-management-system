<template>
  <!-- 赔偿登记弹窗 -->
  <el-dialog v-model="visible" title="赔偿登记" width="480px">
    <el-form :model="form" label-width="90px">
      <el-form-item label="图书">
        <!-- 只读信息块：赔偿单要一眼看出是哪本书，不能和一串可编辑控件混在一起 -->
        <div class="dlg-readonly">{{ form.bookTitle }}</div>
      </el-form-item>
      <el-form-item label="赔偿类型" required>
        <el-select v-model="form.type" style="width: 100%">
          <el-option label="破损赔偿" :value="2" />
          <el-option label="遗失赔偿" :value="3" />
        </el-select>
      </el-form-item>
      <el-form-item label="赔偿金额" required>
        <div class="dlg-amount">
          <el-input-number v-model="form.amount" :min="0.01" :precision="2" :step="1" />
          <span class="dlg-amount__unit">元</span>
        </div>
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="form.remark" type="textarea" :rows="3" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" @click="emit('save', form)">登记</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { reactive, ref } from 'vue'

const emit = defineEmits(['save'])

const visible = ref(false)
const form = reactive({
  recordId: null,
  bookTitle: '',
  type: 2,
  amount: 0.01,
  remark: ''
})

function open(row) {
  form.recordId = row.id
  form.bookTitle = row.bookTitle
  form.type = 2
  form.amount = 0.01
  form.remark = ''
  visible.value = true
}

function close() {
  visible.value = false
}

defineExpose({ open, close })
</script>

<style scoped>
/* ===== 赔偿登记弹窗内部（2026-12-07 P3 改造）===== */
.dlg-readonly {
  box-sizing: border-box;
  width: 100%;
  padding: 7px 12px;
  border-radius: var(--libms-radius-control);
  background: var(--libms-bg-subtle);
  border: 1px solid var(--libms-border-light);
  color: var(--libms-text-primary);
  font-weight: 600;
  line-height: 1.5;
}
.dlg-amount {
  display: flex;
  align-items: center;
  gap: 8px;
}
.dlg-amount :deep(.el-input-number) {
  width: 180px;
}
.dlg-amount__unit {
  color: var(--libms-text-secondary);
  font-size: var(--libms-font-aux);
}
</style>
