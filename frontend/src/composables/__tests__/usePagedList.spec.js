import { describe, it, expect, vi } from 'vitest'
import { usePagedList } from '@/composables/usePagedList'

const flush = () => new Promise((r) => setTimeout(r, 0))

describe('usePagedList 分页列表', () => {
  it('立即加载：拼接 page/size 与筛选参数并回填 list/total', async () => {
    const fetcher = vi.fn().mockResolvedValue({ data: { records: [{ id: 1 }], total: 42 } })
    const { loading, list, total, query, loadList } = usePagedList(fetcher, {
      initialQuery: { keyword: '', status: '' },
      buildParams: (q) => {
        const params = {}
        if (q.keyword) params.keyword = q.keyword
        if (q.status !== '') params.status = q.status
        return params
      }
    })
    expect(loading.value).toBe(true)
    await flush()
    expect(fetcher).toHaveBeenCalledTimes(1)
    expect(fetcher).toHaveBeenCalledWith({ page: 1, size: 10 })
    expect(list.value).toEqual([{ id: 1 }])
    expect(total.value).toBe(42)
    expect(loading.value).toBe(false)
    expect(query.page).toBe(1)

    query.page = 3
    query.keyword = '万历'
    query.status = 1
    await loadList()
    expect(fetcher).toHaveBeenLastCalledWith({ page: 3, size: 10, keyword: '万历', status: 1 })
  })

  it('resetQuery：筛选条件复位、页码回 1、调用 onReset 后重新查询', async () => {
    const fetcher = vi.fn().mockResolvedValue({ data: { records: [], total: 0 } })
    let resetCalled = false
    const { query, resetQuery } = usePagedList(fetcher, {
      initialQuery: { keyword: 'a', status: 1 },
      onReset: () => {
        resetCalled = true
      }
    })
    await flush()
    query.keyword = 'b'
    query.status = 2
    query.page = 5
    await resetQuery()
    expect(resetCalled).toBe(true)
    expect(query.keyword).toBe('a')
    expect(query.status).toBe(1)
    expect(query.page).toBe(1)
    expect(fetcher).toHaveBeenLastCalledWith({ page: 1, size: 10 })
  })

  it('数组型 data 视为不分页列表：list 为数组、total 为长度', async () => {
    const fetcher = vi.fn().mockResolvedValue({ data: [{ id: 1 }, { id: 2 }] })
    const { list, total } = usePagedList(fetcher)
    await flush()
    expect(list.value).toEqual([{ id: 1 }, { id: 2 }])
    expect(total.value).toBe(2)
  })

  it('请求失败：默认保留旧数据；clearOnError 时清空；loading 均回落', async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce({ data: { records: [{ id: 1 }], total: 1 } })
      .mockRejectedValue(new Error('boom'))
    const keep = usePagedList(fetcher)
    await flush()
    await keep.loadList()
    expect(keep.list.value).toEqual([{ id: 1 }])
    expect(keep.loading.value).toBe(false)

    const fetcher2 = vi
      .fn()
      .mockResolvedValueOnce({ data: { records: [{ id: 1 }], total: 1 } })
      .mockRejectedValue(new Error('boom'))
    const clear = usePagedList(fetcher2, { clearOnError: true })
    await flush()
    await clear.loadList()
    expect(clear.list.value).toEqual([])
    expect(clear.total.value).toBe(0)
    expect(clear.loading.value).toBe(false)
  })

  it('immediate=false：创建时不加载，手动调用 loadList 才请求', async () => {
    const fetcher = vi.fn().mockResolvedValue({ data: { records: [], total: 0 } })
    const { loadList } = usePagedList(fetcher, { immediate: false })
    expect(fetcher).not.toHaveBeenCalled()
    await loadList()
    expect(fetcher).toHaveBeenCalledTimes(1)
  })
})
