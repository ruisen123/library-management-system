// @vitest-environment jsdom
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { createApp, h, ref, nextTick } from 'vue'

vi.mock('element-plus', () => ({ ElMessageBox: { confirm: vi.fn() } }))
vi.mock('@/utils/message', () => ({
  msg: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() }
}))
vi.mock('@/api/book', () => ({ listBooks: vi.fn() }))
vi.mock('@/api/borrow', () => ({
  borrowBook: vi.fn(),
  listBorrowRecords: vi.fn(),
  renewBook: vi.fn(),
  returnBook: vi.fn(),
  searchReaders: vi.fn()
}))

import { listBooks } from '@/api/book'
import { searchReaders } from '@/api/borrow'
import { useBorrowFlow } from '../useBorrowFlow'

const READER = { id: 2, readerNo: 'R20260001', realName: '张三', borrowedCount: 2 }
const BOOK = { id: 1, title: '算法导论', isbn: '9780262033848', stock: 3 }

const flush = async () => {
  for (let i = 0; i < 6; i += 1) await Promise.resolve()
}

function deferred() {
  let resolve
  const promise = new Promise((r) => {
    resolve = r
  })
  return { promise, resolve }
}

let mountedApps = []

function mountFlow(selectedReader = ref(null)) {
  let flow
  const loading = ref(false)
  const app = createApp({
    setup() {
      flow = useBorrowFlow({
        selectedReader,
        submitting: ref(false),
        loading,
        loadReaderCard: vi.fn(),
        resetReaderCard: vi.fn(),
        loadToday: vi.fn(),
        focusReaderInput: vi.fn(),
        focusBookInput: vi.fn()
      })
      return () => h('div')
    }
  })
  app.mount(document.createElement('div'))
  mountedApps.push(app)
  return { flow, selectedReader, loading }
}

describe('useBorrowFlow 输入防抖与手动查询竞态', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.resetAllMocks()
    searchReaders.mockResolvedValue({ data: [] })
    listBooks.mockResolvedValue({ data: { records: [] } })
  })

  afterEach(() => {
    mountedApps.forEach((app) => app.unmount())
    mountedApps = []
    vi.useRealTimers()
  })

  it('借书读者：手动查询会取消待触发的防抖查询，不会重复请求或清空选择', async () => {
    searchReaders.mockResolvedValueOnce({ data: [READER] })
    const { flow, selectedReader } = mountFlow()
    flow.readerKeyword.value = 'R20260001'
    await nextTick()

    await flow.queryReaders()
    await vi.advanceTimersByTimeAsync(300)

    expect(searchReaders).toHaveBeenCalledTimes(1)
    expect(flow.readerList.value).toEqual([READER])
    flow.onSelectReader(READER)
    await flush()
    expect(selectedReader.value).toEqual(READER)
  })

  it('借书读者：早先查询晚到时丢弃旧响应，不清空已选读者', async () => {
    const first = deferred()
    const second = deferred()
    searchReaders.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const { flow, selectedReader } = mountFlow()
    flow.readerKeyword.value = 'R20260001'
    await nextTick()
    await vi.advanceTimersByTimeAsync(300)
    expect(searchReaders).toHaveBeenCalledTimes(1)

    const manual = flow.queryReaders()
    expect(searchReaders).toHaveBeenCalledTimes(2)
    const latest = { ...READER, borrowedCount: 3 }
    second.resolve({ data: [latest] })
    await manual
    flow.onSelectReader(latest)
    expect(selectedReader.value).toEqual(latest)

    first.resolve({ data: [READER] })
    await flush()
    expect(flow.readerList.value).toEqual([latest])
    expect(selectedReader.value).toEqual(latest)
  })

  it('借书读者：旧查询先返回不提前结束 loading，最新查询完成后才结束', async () => {
    const first = deferred()
    const second = deferred()
    searchReaders.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const { flow, loading } = mountFlow()
    flow.readerKeyword.value = 'R20260001'
    await nextTick()
    await vi.advanceTimersByTimeAsync(300)

    const manual = flow.queryReaders()
    first.resolve({ data: [READER] })
    await flush()
    expect(loading.value).toBe(true)

    second.resolve({ data: [{ ...READER, borrowedCount: 3 }] })
    await manual
    expect(loading.value).toBe(false)
    expect(flow.readerList.value).toEqual([{ ...READER, borrowedCount: 3 }])
  })

  it('借书图书：手动查询会取消待触发的防抖查询，不会重复请求', async () => {
    const { flow } = mountFlow(ref(READER))
    listBooks.mockResolvedValueOnce({ data: { records: [BOOK] } })
    flow.bookKeyword.value = '算法导论'
    await nextTick()

    await flow.searchBooks()
    await vi.advanceTimersByTimeAsync(300)

    expect(listBooks).toHaveBeenCalledTimes(1)
    expect(flow.bookList.value).toEqual([BOOK])
    expect(flow.selectedBook.value).toBeNull()
  })

  it('借书图书：早先查询晚到时丢弃旧响应，不清空已选图书', async () => {
    const { flow } = mountFlow(ref(READER))
    const first = deferred()
    const second = deferred()
    listBooks.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    flow.bookKeyword.value = '算法导论'
    await nextTick()
    await vi.advanceTimersByTimeAsync(300)
    expect(listBooks).toHaveBeenCalledTimes(1)

    const manual = flow.searchBooks()
    expect(listBooks).toHaveBeenCalledTimes(2)
    const latest = { ...BOOK, title: '算法导论（第4版）' }
    second.resolve({ data: { records: [latest] } })
    await manual
    flow.onSelectBook(latest)
    expect(flow.selectedBook.value).toEqual(latest)

    first.resolve({ data: { records: [BOOK] } })
    await flush()
    expect(flow.bookList.value).toEqual([latest])
    expect(flow.selectedBook.value).toEqual(latest)
  })
})