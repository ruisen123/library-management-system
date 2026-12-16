<template>
  <div class="reader-hero">
    <div class="hero-greet">
      <h2 class="hero-name">{{ realName }}，欢迎回来</h2>
      <p class="hero-tip">
        <template v-if="readyReservations > 0"
          >有 <b class="warn">{{ readyReservations }}</b> 本预约已到书，请及时到馆取书</template
        >
        <template v-else-if="dueSoon > 0"
          >有 <b class="warn">{{ dueSoon }}</b> 本将在 7 天内到期，记得按时归还</template
        >
        <template v-else-if="unpaidFines > 0"
          >你有 <b class="warn">{{ unpaidFines }}</b> 笔罚金待缴纳</template
        >
        <template v-else>目前没有待办事项，祝你阅读愉快</template>
      </p>
    </div>
    <div class="hero-stats">
      <div class="hs" @click="emit('go', 'borrowing')">
        <b>{{ onBorrow }}</b
        ><span>在借</span>
      </div>
      <div class="hs" :class="{ 'hs-warn': unpaidFines > 0 }" @click="emit('go', 'fines')">
        <b>{{ unpaidFines }}</b
        ><span>待缴罚金</span>
      </div>
      <div class="hs" :class="{ 'hs-warn': dueSoon > 0 }" @click="emit('go', 'borrowing')">
        <b>{{ dueSoon }}</b
        ><span>7 天内到期</span>
      </div>
      <div
        class="hs"
        :class="{ 'hs-ready': readyReservations > 0 }"
        @click="emit('go', 'reservations')"
      >
        <b>{{ readyReservations }}</b
        ><span>待取预约</span>
      </div>
    </div>
  </div>
</template>

<script setup>
defineProps({
  realName: { type: String, default: '' },
  onBorrow: { type: Number, default: 0 },
  unpaidFines: { type: Number, default: 0 },
  dueSoon: { type: Number, default: 0 },
  readyReservations: { type: Number, default: 0 }
})
const emit = defineEmits(['go'])
</script>

<style scoped>
/* ============ 读者个人摘要 ============ */
.reader-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 22px;
  margin-bottom: 18px;
  padding: 18px 24px;
  border-radius: 12px;
  background: linear-gradient(
    100deg,
    var(--el-color-primary-light-9) 0%,
    var(--libms-bg-subtle) 60%,
    var(--libms-bg-card) 100%
  );
  border: 1px solid var(--el-color-primary-light-8);
}
.hero-name {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--libms-text-primary);
}
.hero-tip {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--libms-text-regular);
}
.hero-tip .warn {
  color: var(--libms-accent);
  font-size: 15px;
}
.hero-stats {
  display: flex;
  gap: 10px;
  flex-shrink: 0;
}
.hs {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-width: 78px;
  padding: 8px 12px;
  border-radius: var(--libms-radius-control);
  background: var(--libms-bg-card);
  border: 1px solid var(--libms-border-light);
  cursor: pointer;
  transition:
    box-shadow 0.16s ease,
    transform 0.16s ease;
}
.hs:hover {
  box-shadow: var(--libms-shadow-card-hover);
  transform: translateY(-1px);
}
.hs b {
  font-size: 20px;
  font-weight: 700;
  color: var(--el-color-primary);
  line-height: 1.2;
}
.hs span {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--libms-text-secondary);
}
.hs-warn b {
  color: var(--libms-accent);
}
.hs-ready b {
  color: var(--el-color-success-dark-2);
}
@media (max-width: 820px) {
  .reader-hero {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
