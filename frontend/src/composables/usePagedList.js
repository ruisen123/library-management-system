import { ref, reactive } from 'vue'

/**
 * 分页列表通用逻辑：维护 loading / list / total / query，统一查询与重置。
 *
 * @param {(params: object) => Promise<any>} fetcher 列表接口（返回 Result，data 为分页对象 { records, total } 或数组）
 * @param {object} [options]
 * @param {object} [options.initialQuery] 除 page/size 外的初始筛选条件（重置时恢复为这些值）
 * @param {(query: object) => object} [options.buildParams] 追加筛选参数（返回值合并进 page/size 一起传给接口）
 * @param {boolean} [options.immediate=true] 创建时是否立即加载
 * @param {boolean} [options.clearOnError=false] 请求失败时是否清空列表与总数（默认保留旧数据，错误由拦截器提示）
 * @param {() => void} [options.onReset] 重置筛选时的额外清理（例如页面里单独维护的日期范围）
 */
export function usePagedList(fetcher, options = {}) {
  const { initialQuery = {}, buildParams, immediate = true, clearOnError = false, onReset } = options
  const loading = ref(false)
  const list = ref([])
  const total = ref(0)
  const query = reactive({ page: 1, size: 10, ...initialQuery })

  async function loadList() {
    loading.value = true
    try {
      const params = { page: query.page, size: query.size }
      if (buildParams) Object.assign(params, buildParams(query) || {})
      const res = await fetcher(params)
      const data = res.data
      if (Array.isArray(data)) {
        list.value = data
        total.value = data.length
      } else {
        list.value = (data && data.records) || []
        total.value = Number((data && data.total) || 0)
      }
    } catch (e) {
      // 拦截器已提示
      if (clearOnError) {
        list.value = []
        total.value = 0
      }
    } finally {
      loading.value = false
    }
  }

  function resetQuery() {
    for (const key of Object.keys(initialQuery)) query[key] = initialQuery[key]
    query.page = 1
    if (onReset) onReset()
    return loadList()
  }

  if (immediate) loadList()

  return { loading, list, total, query, loadList, resetQuery }
}
