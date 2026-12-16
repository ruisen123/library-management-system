<template>
  <div class="result-head">
    <span class="result-count">
      共 <b>{{ total }}</b> 本
      <template v-if="keyword">· 关键词「{{ keyword }}」</template>
    </span>
    <span v-if="typing" class="result-typing">正在搜索…</span>
  </div>
</template>

<script setup>
defineProps({
  total: { type: Number, default: 0 },
  keyword: { type: String, default: '' },
  typing: { type: Boolean, default: false }
})
</script>

<style scoped>
.result-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 14px;
  font-size: 13px;
  color: var(--libms-text-secondary);
}
.result-count b {
  color: var(--el-color-primary);
  font-size: 15px;
}
.result-typing {
  animation: blink 1.2s ease-in-out infinite;
}
@keyframes blink {
  50% {
    opacity: 0.35;
  }
}
</style>
