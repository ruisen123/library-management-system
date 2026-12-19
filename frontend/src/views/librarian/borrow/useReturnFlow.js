import { ref, watch, onBeforeUnmount } from 'vue'
import { ElMessageBox } from 'element-plus'
import { listBorrowRecords, searchReaders, returnBook, renewBook } from '@/api/borrow'
import { renewConfirmMessage } from '@/composables/useRuleConfig'
import { msg } from '@/utils/message'

/**
 * 还书页签：读者查询与选中、在借图书列表、归还 / 续借。
 * 跨区块共享的 selectedReader / submitting / loading 由页面注入。
 */
export function useReturnFlow({
  selectedReader,
  submitting,
  loading,
  loadReaderCard,
  loadToday,
  ruleConfig
}) {
  // —— 还书页签 ——
  const returnReaderKeyword = ref('')
  const returnReaderList = ref([])
  const returnReader = ref(null)
  const returnList = ref([])

  let returnTimer = null
  let returnQuerySeq = 0

  // —— 还书 ——
  async function queryReturnReaders() {
    if (returnTimer) {
      clearTimeout(returnTimer)
      returnTimer = null
    }
    if (!returnReaderKeyword.value) {
      msg.warning('请输入读者证号或姓名')
      return
    }
    const seq = ++returnQuerySeq
    loading.value = true
    try {
      const res = await searchReaders(returnReaderKeyword.value)
      if (seq !== returnQuerySeq) return
      returnReaderList.value = res.data || []
      returnReader.value = null
      returnList.value = []
    } catch (e) {
      return
    } finally {
      if (seq === returnQuerySeq) loading.value = false
    }
  }

  function onSelectReturnReader(row) {
    if (!row) return
    returnReader.value = row
    loadReturnList()
  }

  function clearReturnReader() {
    returnReader.value = null
    returnList.value = []
    returnReaderKeyword.value = ''
    returnReaderList.value = []
  }

  async function loadReturnList() {
    if (!returnReader.value) return
    loading.value = true
    try {
      const res = await listBorrowRecords({ userId: returnReader.value.id, status: 1, size: 100 })
      returnList.value = res.data.records || []
    } catch (e) {
      return
    } finally {
      loading.value = false
    }
  }

  async function doReturn(row) {
    if (submitting.value) return
    try {
      await ElMessageBox.confirm(
        '确定归还《' + row.bookTitle + '》吗？若已逾期将产生逾期罚金。',
        '还书确认',
        { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
      )
    } catch (e) {
      return // 用户取消
    }
    submitting.value = true
    try {
      const res = await returnBook({ recordId: row.id })
      msg.success(res.msg)
      loadReturnList()
      loadToday()
      if (selectedReader.value) loadReaderCard()
    } catch (e) {
      return
    } finally {
      submitting.value = false
    }
  }

  async function doRenew(row) {
    if (submitting.value) return
    try {
      await ElMessageBox.confirm(
        renewConfirmMessage(ruleConfig?.value?.renewDays),
        '续借确认',
        { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
      )
    } catch (e) {
      return // 用户取消
    }
    submitting.value = true
    try {
      const res = await renewBook({ recordId: row.id })
      msg.success(res.msg)
      loadReturnList()
      loadToday()
      if (selectedReader.value) loadReaderCard()
    } catch (e) {
      return
    } finally {
      submitting.value = false
    }
  }

  watch(returnReaderKeyword, (v) => {
    if (returnTimer) clearTimeout(returnTimer)
    returnTimer = null
    if (!v) {
      returnReaderList.value = []
      return
    }
    returnTimer = setTimeout(() => {
      returnTimer = null
      if (!returnReader.value) queryReturnReaders()
    }, 300)
  })

  onBeforeUnmount(() => {
    if (returnTimer) clearTimeout(returnTimer)
  })

  return {
    returnReaderKeyword,
    returnReaderList,
    returnReader,
    returnList,
    queryReturnReaders,
    onSelectReturnReader,
    clearReturnReader,
    loadReturnList,
    doReturn,
    doRenew
  }
}
