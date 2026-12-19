import { ref, watch, onBeforeUnmount } from 'vue'
import { ElMessageBox } from 'element-plus'
import { listBooks } from '@/api/book'
import { searchReaders, borrowBook } from '@/api/borrow'
import { msg } from '@/utils/message'

/**
 * 借书页签：读者查询与选中、可借图书查询与选中、确认借出。
 * 跨区块共享的 selectedReader / submitting / loading 由页面注入，
 * 读者卡刷新、今日概览与输入框聚焦通过回调注入。
 */
export function useBorrowFlow({
  selectedReader,
  submitting,
  loading,
  loadReaderCard,
  resetReaderCard,
  loadToday,
  focusReaderInput,
  focusBookInput
}) {
  // —— 借书页签 ——
  const readerKeyword = ref('')
  const readerList = ref([])
  const bookKeyword = ref('')
  const bookList = ref([])
  const selectedBook = ref(null)

  let readerTimer = null
  let bookTimer = null
  let readerQuerySeq = 0
  let bookQuerySeq = 0

  // —— 借书：读者查询 ——
  async function queryReaders() {
    if (readerTimer) {
      clearTimeout(readerTimer)
      readerTimer = null
    }
    if (!readerKeyword.value) {
      msg.warning('请输入读者证号或姓名')
      return
    }
    const seq = ++readerQuerySeq
    loading.value = true
    try {
      const res = await searchReaders(readerKeyword.value)
      if (seq !== readerQuerySeq) return
      readerList.value = res.data || []
      selectedReader.value = null
      if (readerList.value.length === 0) {
        msg.info('未找到匹配读者')
      }
    } catch (e) {
      return
    } finally {
      if (seq === readerQuerySeq) loading.value = false
    }
  }

  function onSelectReader(row) {
    if (!row) return
    selectedReader.value = row
    loadReaderCard()
    focusBookInput()
  }

  function clearReader() {
    selectedReader.value = null
    selectedBook.value = null
    bookList.value = []
    bookKeyword.value = ''
    resetReaderCard()
    focusReaderInput()
  }

  // —— 借书：图书查询（仅看有库存） ——
  async function searchBooks() {
    if (bookTimer) {
      clearTimeout(bookTimer)
      bookTimer = null
    }
    if (!selectedReader.value) {
      msg.warning('请先选择读者')
      return
    }
    if (!bookKeyword.value) {
      msg.warning('请输入书名 / 作者 / ISBN')
      return
    }
    const seq = ++bookQuerySeq
    loading.value = true
    try {
      const res = await listBooks({ keyword: bookKeyword.value, onlyStock: true })
      if (seq !== bookQuerySeq) return
      bookList.value = res.data.records || []
      selectedBook.value = null
      if (bookList.value.length === 0) {
        msg.info('未找到可借图书')
      }
    } catch (e) {
      return
    } finally {
      if (seq === bookQuerySeq) loading.value = false
    }
  }

  function onSelectBook(row) {
    if (row) selectedBook.value = row
  }

  async function doBorrow() {
    if (submitting.value) return
    try {
      await ElMessageBox.confirm(
        '确定为读者「' +
          selectedReader.value.realName +
          '」借阅《' +
          selectedBook.value.title +
          '》吗？',
        '借书确认',
        { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
      )
    } catch (e) {
      return // 用户取消
    }
    submitting.value = true
    try {
      const res = await borrowBook({
        userId: selectedReader.value.id,
        bookId: selectedBook.value.id
      })
      msg.success(res.msg)
      // 保留读者（连续给同一人借多本更省事），只清空图书选择并回焦图书框
      selectedBook.value = null
      bookList.value = []
      bookKeyword.value = ''
      await refreshReaders()
      await loadReaderCard()
      loadToday()
      focusBookInput()
    } catch (e) {
      return
    } finally {
      submitting.value = false
    }
  }

  /** 借书成功后重新查询读者，刷新在借数 */
  async function refreshReaders() {
    if (!readerKeyword.value) return
    try {
      const res = await searchReaders(readerKeyword.value)
      readerList.value = res.data || []
      // 同步身份条上的在借数
      const hit = (readerList.value || []).find((r) => r.id === (selectedReader.value || {}).id)
      if (hit) selectedReader.value = hit
    } catch (e) {
      return
    }
  }

  // —— 输入即搜（300ms 防抖）：保留「查询」按钮以兼容扫码枪与测试断言 ——
  watch(readerKeyword, (v) => {
    if (readerTimer) clearTimeout(readerTimer)
    readerTimer = null
    if (!v) {
      readerList.value = []
      return
    }
    readerTimer = setTimeout(() => {
      readerTimer = null
      if (!selectedReader.value) queryReaders()
    }, 300)
  })

  watch(bookKeyword, (v) => {
    if (bookTimer) clearTimeout(bookTimer)
    bookTimer = null
    if (!v) {
      bookList.value = []
      return
    }
    bookTimer = setTimeout(() => {
      bookTimer = null
      if (selectedReader.value) searchBooks()
    }, 300)
  })

  onBeforeUnmount(() => {
    if (readerTimer) clearTimeout(readerTimer)
    if (bookTimer) clearTimeout(bookTimer)
  })

  return {
    readerKeyword,
    readerList,
    bookKeyword,
    bookList,
    selectedBook,
    queryReaders,
    onSelectReader,
    clearReader,
    searchBooks,
    onSelectBook,
    doBorrow
  }
}
