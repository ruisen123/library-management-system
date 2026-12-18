<template>
  <div class="pager">
    <el-pagination
      :current-page="currentPage"
      :page-size="pageSize"
      :total="total"
      :page-sizes="pageSizes"
      :layout="layout"
      @update:current-page="(v) => $emit('update:currentPage', v)"
      @update:page-size="(v) => $emit('update:pageSize', v)"
      @current-change="$emit('change')"
      @size-change="$emit('change')"
    />
  </div>
</template>

<script setup>
// 列表页统一分页条：等价封装 el-pagination（外层 .pager 与默认页大小/布局与原页面一致）
defineProps({
  currentPage: { type: Number, required: true },
  pageSize: { type: Number, required: true },
  total: { type: Number, default: 0 },
  pageSizes: { type: Array, default: () => [10, 20, 50] },
  layout: { type: String, default: 'total, sizes, prev, pager, next' }
})
defineEmits(['update:currentPage', 'update:pageSize', 'change'])
</script>
