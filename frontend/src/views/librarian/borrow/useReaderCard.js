import { ref } from 'vue'
import { listBorrowRecords } from '@/api/borrow'
import { listFines } from '@/api/fine'
import { overdueDays } from './borrowUtils'

/**
 * 右栏读者卡：在借清单 + 未缴罚金 + 逾期数（选中读者后拉一次）。
 * 传入页面共享的 selectedReader ref；页面在选中/借还/赔偿成功后调用 loadReaderCard。
 */
export function useReaderCard(selectedReader) {
  const readerActiveList = ref([])
  const readerUnpaidCount = ref(0)
  /** 未缴罚金金额合计（策略按金额与 maxUnpaid 比较，不能只看笔数） */
  const readerUnpaidAmount = ref(0)
  const readerOverdueCount = ref(0)
  const readerCardLoading = ref(false)

  function resetReaderCard() {
    readerActiveList.value = []
    readerUnpaidCount.value = 0
    readerUnpaidAmount.value = 0
    readerOverdueCount.value = 0
  }

  async function loadReaderCard() {
    const reader = selectedReader.value
    if (!reader) {
      resetReaderCard()
      return
    }
    readerCardLoading.value = true
    try {
      const [borrows, fines] = await Promise.all([
        listBorrowRecords({ userId: reader.id, status: 1, size: 100 }),
        listFines({ userId: reader.id, status: 1, page: 1, size: 1000 })
      ])
      readerActiveList.value = (borrows.data && borrows.data.records) || []
      const fineRows = (fines.data && fines.data.records) || []
      readerUnpaidCount.value = Number((fines.data && fines.data.total) || 0)
      readerUnpaidAmount.value = fineRows.reduce((sum, f) => sum + Number(f.amount || 0), 0)
      readerOverdueCount.value = readerActiveList.value.filter(
        (r) => overdueDays(r.dueDate) > 0
      ).length
    } catch (e) {
      resetReaderCard()
    } finally {
      readerCardLoading.value = false
    }
  }

  return {
    readerActiveList,
    readerUnpaidCount,
    readerUnpaidAmount,
    readerOverdueCount,
    readerCardLoading,
    loadReaderCard,
    resetReaderCard
  }
}
