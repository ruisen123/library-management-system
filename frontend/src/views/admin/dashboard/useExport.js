import { ref } from 'vue'
import { exportReport } from '@/api/stats'
import { msg } from '@/utils/message'
import { saveBlobResponse } from '@/utils/download'

/**
 * 页头报表导出：日期范围（不选默认近 30 天）、快捷项与下载。
 */
export function useExport() {
  // —— 报表导出 ——
  const exportRange = ref([])
  const exporting = ref(false)
  const exportShortcuts = [
    {
      text: '近 30 天',
      value: () => {
        const end = new Date()
        const start = new Date()
        start.setDate(end.getDate() - 29)
        return [start, end]
      }
    },
    {
      text: '本月',
      value: () => {
        const now = new Date()
        return [new Date(now.getFullYear(), now.getMonth(), 1), now]
      }
    },
    {
      text: '上月',
      value: () => {
        const now = new Date()
        return [
          new Date(now.getFullYear(), now.getMonth() - 1, 1),
          new Date(now.getFullYear(), now.getMonth(), 0)
        ]
      }
    }
  ]

  async function doExport() {
    if (exporting.value) return
    exporting.value = true
    try {
      const params = {}
      if (exportRange.value && exportRange.value.length === 2) {
        params.startDate = exportRange.value[0]
        params.endDate = exportRange.value[1]
      }
      const res = await exportReport(params)
      saveBlobResponse(res, 'LibMS_报表.xlsx')
      msg.success('报表已开始下载')
    } catch (e) {
      msg.error((e && e.message) || '导出失败，请重试')
    } finally {
      exporting.value = false
    }
  }

  return { exportRange, exporting, exportShortcuts, doExport }
}
