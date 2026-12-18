import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('element-plus', () => ({ ElMessageBox: { confirm: vi.fn() } }))
vi.mock('@/utils/message', () => ({
  msg: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() }
}))

import { ElMessageBox } from 'element-plus'
import { msg } from '@/utils/message'
import { useCrudPage } from '@/composables/useCrudPage'

const flush = () => new Promise((r) => setTimeout(r, 0))

function makePage(apiOverrides = {}, optionOverrides = {}) {
  const api = {
    fetchList: vi.fn().mockResolvedValue({ data: [{ id: 1, name: '文学' }] }),
    create: vi.fn().mockResolvedValue({}),
    update: vi.fn().mockResolvedValue({}),
    remove: vi.fn().mockResolvedValue({}),
    ...apiOverrides
  }
  const page = useCrudPage({
    fetchList: api.fetchList,
    create: api.create,
    update: api.update,
    remove: api.remove,
    emptyForm: () => ({ name: '', sort: 1 }),
    entityLabel: '分类',
    ...optionOverrides
  })
  return { api, page }
}

describe('useCrudPage 通用 CRUD 页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('创建即加载列表（数组型 data）', async () => {
    const { api, page } = makePage()
    await flush()
    expect(api.fetchList).toHaveBeenCalledTimes(1)
    expect(page.list.value).toEqual([{ id: 1, name: '文学' }])
    expect(page.loading.value).toBe(false)
  })

  it('openDialog：新增用 emptyForm + id=null，编辑复制整行', () => {
    const { page } = makePage()
    page.openDialog(null)
    expect(page.dialog.visible).toBe(true)
    expect(page.dialog.form).toEqual({ id: null, name: '', sort: 1 })
    const row = { id: 7, name: '历史', sort: 2, extra: true }
    page.openDialog(row)
    expect(page.dialog.form).toEqual(row)
    expect(page.dialog.form).not.toBe(row)
  })

  it('save 新增：校验通过后 create、成功提示、关闭弹窗并刷新列表', async () => {
    const { api, page } = makePage()
    await flush()
    page.formRef.value = { validate: vi.fn().mockResolvedValue(true) }
    page.openDialog(null)
    page.dialog.form.name = '文学'
    await page.save()
    expect(api.create).toHaveBeenCalledWith({ id: null, name: '文学', sort: 1 })
    expect(api.update).not.toHaveBeenCalled()
    expect(msg.success).toHaveBeenCalledWith('新增成功')
    expect(page.dialog.visible).toBe(false)
    expect(page.saving.value).toBe(false)
    expect(api.fetchList).toHaveBeenCalledTimes(2)
  })

  it('save 编辑：带 id 走 update 并提示「保存成功」', async () => {
    const { api, page } = makePage()
    await flush()
    page.formRef.value = { validate: vi.fn().mockResolvedValue(true) }
    page.openDialog({ id: 3, name: '旧', sort: 1 })
    page.dialog.form.name = '新'
    await page.save()
    expect(api.update).toHaveBeenCalledWith(3, { id: 3, name: '新', sort: 1 })
    expect(api.create).not.toHaveBeenCalled()
    expect(msg.success).toHaveBeenCalledWith('保存成功')
    expect(api.fetchList).toHaveBeenCalledTimes(2)
  })

  it('save 校验未通过：不调接口、不关弹窗、saving 不悬挂', async () => {
    const { api, page } = makePage()
    await flush()
    page.formRef.value = { validate: vi.fn().mockRejectedValue(new Error('invalid')) }
    page.openDialog(null)
    await page.save()
    expect(api.create).not.toHaveBeenCalled()
    expect(page.dialog.visible).toBe(true)
    expect(page.saving.value).toBe(false)
    expect(msg.success).not.toHaveBeenCalled()
  })

  it('removeRow：确认后删除并刷新；取消则不发请求', async () => {
    const { api, page } = makePage()
    await flush()
    ElMessageBox.confirm.mockRejectedValueOnce(new Error('cancel'))
    await page.removeRow({ id: 1, name: '文学' })
    expect(api.remove).not.toHaveBeenCalled()

    ElMessageBox.confirm.mockResolvedValueOnce('confirm')
    await page.removeRow({ id: 1, name: '文学' })
    expect(ElMessageBox.confirm).toHaveBeenLastCalledWith(
      '确定删除分类「文学」吗？删除后不可恢复。',
      '删除确认',
      {
        type: 'warning',
        confirmButtonText: '删除',
        confirmButtonClass: 'el-button--danger',
        cancelButtonText: '取消'
      }
    )
    expect(api.remove).toHaveBeenCalledWith({ id: 1, name: '文学' })
    expect(msg.success).toHaveBeenCalledWith('删除成功')
    expect(api.fetchList).toHaveBeenCalledTimes(2)
  })

  it('公告式自定义：rowName/messages/分页入参与 buildParams 原样传给列表接口', async () => {
    const fetchList = vi
      .fn()
      .mockResolvedValue({ data: { records: [{ id: 1, title: 't' }], total: 1 } })
    const create = vi.fn().mockResolvedValue({})
    const { page } = makePage(
      { fetchList, create, update: vi.fn(), remove: vi.fn() },
      {
        emptyForm: () => ({ title: '', content: '' }),
        entityLabel: '公告',
        rowName: (row) => row.title,
        initialQuery: { page: 1, size: 10, status: '' },
        buildParams: (q) => (q.status === '' ? {} : { status: q.status }),
        messages: { create: '发布成功' }
      }
    )
    await flush()
    expect(fetchList).toHaveBeenCalledWith({ page: 1, size: 10 })
    page.query.status = 1
    page.query.page = 2
    await page.loadList()
    expect(fetchList).toHaveBeenLastCalledWith({ page: 2, size: 10, status: 1 })
    expect(page.total.value).toBe(1)
    await page.resetQuery()
    expect(page.query.status).toBe('')
    expect(page.query.page).toBe(1)

    ElMessageBox.confirm.mockResolvedValueOnce('confirm')
    await page.removeRow({ id: 9, title: '停水通知' })
    expect(ElMessageBox.confirm).toHaveBeenLastCalledWith(
      '确定删除公告「停水通知」吗？删除后不可恢复。',
      '删除确认',
      expect.any(Object)
    )

    page.formRef.value = { validate: vi.fn().mockResolvedValue(true) }
    page.openDialog(null)
    page.dialog.form.title = '新公告'
    await page.save()
    expect(create).toHaveBeenCalledWith({ id: null, title: '新公告', content: '' })
    expect(msg.success).toHaveBeenCalledWith('发布成功')
  })
})
