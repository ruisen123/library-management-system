import { ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { reserveBook, cancelReservation, listMyReservations } from '@/api/reservation'
import { msg } from '@/utils/message'
import { reservationOf } from './booksearchUtils'

/**
 * 我的预约状态映射（bookId -> 有效预约）与预约/取消预约操作。
 * toggleReserve 成功后依次刷新预约映射、列表与个人摘要（页面注入 loadList / loadMySummary）。
 */
export function useReservation({ loadList, loadMySummary }) {
  const reservingId = ref(null)

  // —— 预约状态映射：bookId -> 我的有效预约，供按钮红/蓝切换 ——
  // 单个读者有效预约上限 5 个（MAX_ACTIVE_PER_USER），一次拉全量开销可忽略
  const myReservationMap = ref({})

  async function loadMyReservations() {
    try {
      const res = await listMyReservations({ page: 1, size: 50 })
      const recs = (res.data && res.data.records) || []
      if (Number((res.data && res.data.total) || 0) > recs.length) {
        msg.warning('预约记录超过 50 条，仅加载前 50 条')
      }
      const map = {}
      for (const r of recs) {
        // 只认"仍有效"的预约；已完成 / 已取消 / 已过期的不再显示取消按钮
        if (r.status === 1 || r.status === 2) map[r.bookId] = r
      }
      myReservationMap.value = map
    } catch (e) {
      myReservationMap.value = {}
    }
  }

  /**
   * 预约 / 取消预约 共用一个按钮（作者 2026-10-22 要求）：
   * 未预约 -> 蓝色「预约」；已预约 -> 红色「取消预约」。
   * 取消前一律二次确认（排队中与已到书都确认）。
   */
  async function toggleReserve(row) {
    if (reservingId.value) return
    const mine = reservationOf(row, myReservationMap.value)

    if (mine) {
      const tip =
        mine.status === 2
          ? '《' + row.title + '》已到馆待取，取消后需要重新排队，确定取消吗？'
          : '确定取消《' + row.title + '》的预约吗？取消后需要重新排队。'
      try {
        await ElMessageBox.confirm(tip, '取消预约', {
          type: 'warning',
          confirmButtonText: '确定取消',
          cancelButtonText: '再想想'
        })
      } catch (e) {
        return // 用户点了"再想想"
      }
      reservingId.value = row.id
      try {
        await cancelReservation(mine.id)
        msg.success('预约已取消')
        await loadMyReservations()
        await loadList()
        await loadMySummary()
      } catch (e) {
        // 拦截器已提示
      } finally {
        reservingId.value = null
      }
      return
    }

    reservingId.value = row.id
    try {
      const res = await reserveBook({ bookId: row.id })
      msg.success(res.msg)
      // 不再自动关闭详情弹窗：让读者当场看到按钮由蓝变红
      await loadMyReservations()
      await loadList()
      await loadMySummary()
    } catch (e) {
      // 拦截器已提示
    } finally {
      reservingId.value = null
    }
  }

  return { reservingId, myReservationMap, loadMyReservations, toggleReserve }
}
