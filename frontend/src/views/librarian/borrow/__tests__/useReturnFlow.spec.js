// @vitest-environment jsdom
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { createApp, h, ref, nextTick } from 'vue'

vi.mock('element-plus', () => ({ ElMessageBox: { confirm: vi.fn() } }))
vi.mock('@/utils/message', () => ({
  msg: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() }
}))
vi.mock('@/api/borrow', () => ({
  borrowBook: vi.fn(),
  listBorrowRecords: vi.fn(),
  renewBook: vi.fn(),
  returnBook: vi.fn(),
  searchReaders: vi.fn()
}))

import { ElMessageBox } from 'element-plus'
import { listBorrowRecords, searchReaders } from '@/api/borrow'
import { useReturnFlow } from '../useReturnFlow'

const READER = { id: 2, readerNo: 'R20260001', realName: '张三', borrowedCount: 2 }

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

function mountFlow({ ruleConfig } = {}) {
  let flow
  const app = createApp({
    setup() {
      flow = useReturnFlow({
        selectedReader: ref(null),
        submitting: ref(false),
        loading: ref(false),
        loadReaderCard: vi.fn(),
        loadToday: vi.fn(),
        ruleConfig
      })
      return () => h('div')
    }
  })
  app.mount(document.createElement('div'))
  mountedApps.push(app)
  return { flow }
}

describe('useReturnFlow 输入防抖与手动查询竞态', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.resetAllMocks()
    searchReaders.mockResolvedValue({ data: [] })
    listBorrowRecords.mockResolvedValue({ data: { records: [] } })
  })

  afterEach(() => {
    mountedApps.forEach((app) => app.unmount())
    mountedApps = []
    vi.useRealTimers()
  })

  it('还书读者：手动查询会取消待触发的防抖查询，不会重复请求或清空选择', async () => {
    searchReaders.mockResolvedValueOnce({ data: [READER] })
    const { flow } = mountFlow()
    flow.returnReaderKeyword.value = 'R20260001'
    await nextTick()

    await flow.queryReturnReaders()
    await vi.advanceTimersByTimeAsync(300)

    expect(searchReaders).toHaveBeenCalledTimes(1)
    expect(flow.returnReaderList.value).toEqual([READER])
    flow.onSelectReturnReader(READER)
    await flush()
    expect(flow.returnReader.value).toEqual(READER)
  })

  it('还书读者：早先查询晚到时丢弃旧响应，不清空已选读者', async () => {
    const first = deferred()
    const second = deferred()
    searchReaders.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const { flow } = mountFlow()
    flow.returnReaderKeyword.value = 'R20260001'
    await nextTick()
    await vi.advanceTimersByTimeAsync(300)
    expect(searchReaders).toHaveBeenCalledTimes(1)

    const manual = flow.queryReturnReaders()
    expect(searchReaders).toHaveBeenCalledTimes(2)
    const latest = { ...READER, borrowedCount: 3 }
    second.resolve({ data: [latest] })
    await manual
    flow.onSelectReturnReader(latest)
    await flush()
    expect(flow.returnReader.value).toEqual(latest)

    first.resolve({ data: [READER] })
    await flush()
    expect(flow.returnReaderList.value).toEqual([latest])
    expect(flow.returnReader.value).toEqual(latest)
  })

  it('续借确认文案：ruleConfig 的 renewDays=14 时显示「延长 14 天」', async () => {
    ElMessageBox.confirm.mockRejectedValueOnce(new Error('cancel'))
    const { flow } = mountFlow({ ruleConfig: ref({ renewDays: 14 }) })
    await flow.doRenew({ id: 1, bookTitle: '算法导论' })
    expect(ElMessageBox.confirm).toHaveBeenCalledTimes(1)
    const message = ElMessageBox.confirm.mock.calls[0][0]
    expect(message).toContain('延长 14 天')
    expect(message).not.toContain('30')
  })

  it('续借确认文案：未传 ruleConfig 或 renewDays 缺失时回落 30 天', async () => {
    ElMessageBox.confirm.mockRejectedValueOnce(new Error('cancel'))
    const { flow } = mountFlow()
    await flow.doRenew({ id: 1, bookTitle: '算法导论' })
    expect(ElMessageBox.confirm.mock.calls[0][0]).toBe(
      '每册图书仅可续借一次，续借后借期延长 30 天，确定续借吗？'
    )

    ElMessageBox.confirm.mockRejectedValueOnce(new Error('cancel'))
    const { flow: fallbackFlow } = mountFlow({ ruleConfig: ref({ renewDays: null }) })
    await fallbackFlow.doRenew({ id: 1, bookTitle: '算法导论' })
    expect(ElMessageBox.confirm.mock.calls[1][0]).toContain('延长 30 天')
  })
})