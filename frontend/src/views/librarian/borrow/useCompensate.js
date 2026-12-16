import { ElMessageBox } from 'element-plus'
import { compensateFine } from '@/api/fine'
import { msg } from '@/utils/message'

/**
 * 赔偿登记：打开弹窗（复用子组件里的表单）与提交保存。
 * 弹窗内部维护表单字段与显隐，页面通过 dialogRef 调用 open/close。
 */
export function useCompensate({
  selectedReader,
  submitting,
  loadReaderCard,
  loadToday,
  loadReturnList,
  dialogRef
}) {
  function openCompensate(row) {
    dialogRef.value?.open(row)
  }

  async function saveCompensate(form) {
    if (submitting.value) return
    if (!form.amount || Number(form.amount) <= 0) {
      msg.warning('请填写赔偿金额')
      return
    }
    try {
      await ElMessageBox.confirm('确定登记《' + form.bookTitle + '》的赔偿吗？', '赔偿确认', {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消'
      })
    } catch (e) {
      return // 用户取消
    }
    submitting.value = true
    try {
      const res = await compensateFine({
        recordId: form.recordId,
        amount: form.amount,
        type: form.type,
        remark: form.remark
      })
      msg.success(res.msg)
      dialogRef.value?.close()
      loadReturnList()
      loadToday()
      if (selectedReader.value) loadReaderCard()
    } catch (e) {
      return
    } finally {
      submitting.value = false
    }
  }

  return { openCompensate, saveCompensate }
}
