<template>
  <div class="pager">
    <el-pagination
      v-model:current-page="page"
      v-model:page-size="size"
      :total="total"
      :page-sizes="[8, 12, 24]"
      layout="total, sizes, prev, pager, next"
      @current-change="emit('current-change', $event)"
      @size-change="emit('size-change', $event)"
    />
  </div>
</template>

<script setup>
const page = defineModel('page', { type: Number, default: 1 })
const size = defineModel('size', { type: Number, default: 8 })
defineProps({
  total: { type: Number, default: 0 }
})
const emit = defineEmits(['current-change', 'size-change'])
</script>

<style scoped>
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 22px;
}
</style>
