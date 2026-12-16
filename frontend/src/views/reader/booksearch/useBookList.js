import { ref, reactive, computed, watch, onBeforeUnmount } from 'vue'
import { listBooks } from '@/api/book'
import { listCategories } from '@/api/category'

/**
 * 找书页列表状态：热门借阅、查询条件、分页、输入即搜（300ms 防抖）。
 * 只负责取数与筛选状态，不涉及预约/详情。
 */
export function useBookList() {
  const loading = ref(false)
  const typing = ref(false)
  const list = ref([])
  const total = ref(0)
  const categories = ref([])
  const query = reactive({ page: 1, size: 8, keyword: '', categoryId: '', sort: '' })

  const hotBooks = ref([])
  const showHot = computed(
    () =>
      hotBooks.value.length > 0 &&
      !query.keyword &&
      !query.categoryId &&
      !query.sort &&
      query.page === 1
  )

  let debounceTimer = null

  async function loadHot() {
    try {
      const res = await listBooks({ page: 1, size: 5, sort: 'popular' })
      hotBooks.value = res.data.records || []
    } catch (e) {
      hotBooks.value = []
    }
  }

  async function loadCategories() {
    try {
      const res = await listCategories()
      categories.value = res.data
    } catch (e) {
      // 加载失败由拦截器提示
    }
  }

  async function loadList() {
    loading.value = true
    try {
      const params = { page: query.page, size: query.size }
      if (query.keyword) params.keyword = query.keyword
      if (query.categoryId !== '' && query.categoryId !== undefined) {
        params.categoryId = query.categoryId
      }
      if (query.sort) params.sort = query.sort
      const res = await listBooks(params)
      list.value = res.data.records
      total.value = res.data.total
    } catch (e) {
      // 拦截器已提示
    } finally {
      loading.value = false
      typing.value = false
    }
  }

  /** 输入即搜：停手 300ms 才发请求，避免每敲一个字就打一次后端 */
  watch(
    () => query.keyword,
    () => {
      query.page = 1
      typing.value = true
      if (debounceTimer) clearTimeout(debounceTimer)
      debounceTimer = setTimeout(loadList, 300)
    }
  )

  function searchNow() {
    if (debounceTimer) clearTimeout(debounceTimer)
    query.page = 1
    typing.value = false
    loadList()
  }

  function onSizeChange() {
    query.page = 1
    loadList()
  }

  /** 是否设置了任一筛选条件（决定空态里要不要显示「清空筛选」按钮） */
  const hasFilter = computed(() => !!(query.keyword || query.categoryId || query.sort))

  /** 一键复位全部筛选并重查（空态里的「清空筛选」） */
  function clearFilters() {
    query.keyword = ''
    query.categoryId = ''
    query.sort = ''
    query.page = 1
    loadList()
  }

  onBeforeUnmount(() => {
    if (debounceTimer) clearTimeout(debounceTimer)
  })

  return {
    loading,
    typing,
    list,
    total,
    categories,
    query,
    hotBooks,
    showHot,
    hasFilter,
    loadList,
    loadHot,
    loadCategories,
    searchNow,
    onSizeChange,
    clearFilters
  }
}
