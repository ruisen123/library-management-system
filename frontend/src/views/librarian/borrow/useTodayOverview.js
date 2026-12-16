import { ref } from 'vue'
import { listBorrowRecords } from '@/api/borrow'
import { todayStr } from './borrowUtils'

/**
 * 今日概览 + 近期办理。
 * 馆员无权访问 /stats，统计改用借阅记录自算，零权限改动。
 */
export function useTodayOverview() {
  // —— 今日概览 ——
  const todayBorrow = ref(0)
  const onBorrowCount = ref(0)
  const dueToday = ref(0)
  // 在借记录超过单次拉取上限（1000）时，"今日到期"只是已加载范围内的统计，
  // 必须显式提示，不能让馆员误以为是全馆全量（2026-10-24 R3-D3）。
  // 后端 /borrow-records 只接受 startDate/endDate（借出日期），没有 dueDate，
  // 无法直接取"到期日=今天"的 total，故采用截断提示而非改造后端。
  const dueTodayTruncated = ref(false)

  /**
   * 近期办理：最近 6 条借阅记录。
   * 2026-12-08 美化：借还页内容只占一屏 3/4，下方 200+px 纯空白是「demo 感」的主要来源。
   * 复用已有的借阅记录接口，零后端改动；借/还成功后由 loadToday 一并刷新。
   */
  const recentList = ref([])
  const recentLoading = ref(false)

  async function loadRecent() {
    recentLoading.value = true
    try {
      const res = await listBorrowRecords({ page: 1, size: 6 })
      const recs = (res.data && res.data.records) || []
      recentList.value = [...recs]
        .sort(
          (a, b) =>
            String(b.borrowDate || '').localeCompare(String(a.borrowDate || '')) ||
            (b.id || 0) - (a.id || 0)
        )
        .slice(0, 6)
    } catch (e) {
      recentList.value = []
    } finally {
      recentLoading.value = false
    }
  }

  async function loadToday() {
    const today = todayStr()
    try {
      const [a, b] = await Promise.all([
        listBorrowRecords({ page: 1, size: 1, startDate: today, endDate: today }),
        listBorrowRecords({ page: 1, size: 1000, status: 1 })
      ])
      todayBorrow.value = Number((a.data && a.data.total) || 0)
      const recs = (b.data && b.data.records) || []
      const onLoanTotal = Number((b.data && b.data.total) || 0)
      onBorrowCount.value = onLoanTotal
      dueToday.value = recs.filter((r) => r.dueDate === today).length
      dueTodayTruncated.value = onLoanTotal > recs.length
    } catch (e) {
      // 概览失败不影响主流程
    }
    loadRecent()
  }

  return {
    todayBorrow,
    onBorrowCount,
    dueToday,
    dueTodayTruncated,
    recentList,
    recentLoading,
    loadToday,
    loadRecent
  }
}
