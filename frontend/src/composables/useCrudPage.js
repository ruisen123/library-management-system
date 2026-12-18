import { ref, reactive } from 'vue'
import { ElMessageBox } from 'element-plus'
import { msg } from '@/utils/message'
import { usePagedList } from './usePagedList'

/**
 * 简单 CRUD 管理页的通用逻辑：列表加载/分页 + 新增/编辑弹窗 + 删除确认。
 * 适用于「一个列表接口 + 增/改/删接口」的标准管理页（分类、出版社、公告）。
 *
 * @param {object} options
 * @param {(params: object) => Promise<any>} options.fetchList 列表接口（返回数组或分页对象 { records, total }）
 * @param {(form: object) => Promise<any>} [options.create] 新增接口
 * @param {(id: any, form: object) => Promise<any>} [options.update] 编辑接口
 * @param {(row: object) => Promise<any>} [options.remove] 删除接口
 * @param {() => object} [options.emptyForm] 新增表单初始值（不含 id）
 * @param {string} [options.entityLabel] 删除确认文案中的实体名（如「分类」「公告」）
 * @param {() => object} [options.rowName] 取行显示名（默认 row.name）
 * @param {object} [options.initialQuery] 初始筛选条件；分页页传 { page: 1, size: 10, ...筛选字段 }
 * @param {(query: object) => object} [options.buildParams] 由 query 生成额外查询参数
 * @param {object} [options.messages] 成功提示覆盖：{ create, update, remove }
 * @param {boolean} [options.immediate=true] 是否立即加载
 */
export function useCrudPage(options) {
  const {
    fetchList,
    create,
    update,
    remove,
    emptyForm,
    entityLabel = '',
    rowName = (row) => row.name,
    initialQuery = {},
    buildParams,
    messages = {},
    immediate = true
  } = options
  const createText = messages.create || '新增成功'
  const updateText = messages.update || '保存成功'
  const removeText = messages.remove || '删除成功'

  const { loading, list, total, query, loadList, resetQuery } = usePagedList(fetchList, {
    initialQuery,
    buildParams,
    immediate
  })

  const saving = ref(false)
  const formRef = ref()
  const dialog = reactive({ visible: false, form: {} })

  function openDialog(row) {
    if (row) {
      dialog.form = { ...row }
    } else {
      dialog.form = { id: null, ...emptyForm() }
    }
    dialog.visible = true
  }

  async function save() {
    try {
      await formRef.value.validate()
    } catch (e) {
      return // 校验未通过
    }
    saving.value = true
    try {
      if (dialog.form.id) {
        await update(dialog.form.id, dialog.form)
        msg.success(updateText)
      } else {
        await create(dialog.form)
        msg.success(createText)
      }
      dialog.visible = false
      loadList()
    } finally {
      saving.value = false
    }
  }

  async function removeRow(row) {
    try {
      await ElMessageBox.confirm(
        `确定删除${entityLabel}「${rowName(row)}」吗？删除后不可恢复。`,
        '删除确认',
        {
          type: 'warning',
          confirmButtonText: '删除',
          confirmButtonClass: 'el-button--danger',
          cancelButtonText: '取消'
        }
      )
    } catch (e) {
      return // 用户取消
    }
    await remove(row)
    msg.success(removeText)
    loadList()
  }

  return {
    loading,
    saving,
    list,
    total,
    query,
    formRef,
    dialog,
    loadList,
    resetQuery,
    openDialog,
    save,
    removeRow
  }
}
