import { ref } from 'vue'
import { getBook } from '@/api/book'

/**
 * 图书详情弹窗状态：打开时先用列表行数据占位，再拉完整详情补齐简介等字段。
 */
export function useBookDetail() {
  // —— 图书详情弹窗（二级界面）——
  const detailVisible = ref(false)
  const detailLoading = ref(false)
  const detail = ref(null)

  /** 点卡片：先把已展示的字段填进去立刻出图，再拉完整详情补齐简介等字段 */
  async function openDetail(row) {
    detail.value = { ...row }
    detailVisible.value = true
    detailLoading.value = true
    try {
      const res = await getBook(row.id)
      detail.value = res.data
    } catch (e) {
      // 详情拉取失败时降级用列表数据，弹窗仍可用
    } finally {
      detailLoading.value = false
    }
  }

  return { detailVisible, detailLoading, detail, openDetail }
}
