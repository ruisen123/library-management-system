import { ref } from 'vue'
import { useUserStore } from '@/stores/user'
import { listMyBorrows } from '@/api/borrow'
import { listFines } from '@/api/fine'
import { listMyReservations } from '@/api/reservation'
import { msg } from '@/utils/message'

/**
 * 读者个人摘要（在借 / 待缴罚金 / 7 天内到期 / 待取预约）与欢迎语姓名。
 */
export function useReaderSummary() {
  const userStore = useUserStore()
  const realName = computedSafeName()

  // —— 读者个人摘要 ——
  const onBorrow = ref(0)
  const unpaidFines = ref(0)
  const dueSoon = ref(0)
  const readyReservations = ref(0)

  function computedSafeName() {
    const info = userStore.userInfo || {}
    return info.realName || '读者'
  }

  function todayStr() {
    const t = new Date()
    const m = String(t.getMonth() + 1).padStart(2, '0')
    const d = String(t.getDate()).padStart(2, '0')
    return t.getFullYear() + '-' + m + '-' + d
  }

  async function loadMySummary() {
    try {
      const res = await listMyBorrows({ page: 1, size: 100, status: 1 })
      const recs = (res.data && res.data.records) || []
      const total = Number((res.data && res.data.total) || 0)
      onBorrow.value = total
      if (total > recs.length) msg.warning('在借记录超过 100 条，摘要仅统计前 100 条')
      const today = new Date(todayStr())
      dueSoon.value = recs.filter((r) => {
        const days = Math.floor((new Date(r.dueDate) - today) / 86400000)
        return days >= 0 && days <= 7
      }).length
    } catch (e) {
      // 摘要失败不影响找书
    }
    try {
      const f = await listFines({ page: 1, size: 1, status: 1 })
      unpaidFines.value = Number((f.data && f.data.total) || 0)
    } catch (e) {
      // 同上
    }
    try {
      const r = await listMyReservations({ page: 1, size: 1, status: 2 })
      readyReservations.value = Number((r.data && r.data.total) || 0)
    } catch (e) {
      readyReservations.value = 0
    }
  }

  return { realName, onBorrow, unpaidFines, dueSoon, readyReservations, loadMySummary }
}
