import { ref, reactive, computed, nextTick } from 'vue'
import { getOverview, getTrend, getPie, getTop } from '@/api/stats'
import { CHART_PALETTE, token } from './dashboardUtils'

/**
 * 数据总览页数据层：总览指标 + 统计卡片（含数字滚动动画）+ 热度榜 + 首屏加载。
 * 数据与 DOM 就绪后，通过 chartsRef 调图表组件暴露的 renderTrend / renderPie。
 */
export function useOverview(chartsRef) {
  const loading = ref(false)
  const overview = reactive({
    bookKinds: 0,
    totalStock: 0,
    onBorrow: 0,
    readerCount: 0,
    todayBorrow: 0,
    todayReturn: 0
  })
  // 统计数字的"显示值"：加载完成后从 0 滚到目标值（600ms，一次性，不循环）
  const shown = reactive({
    bookKinds: 0,
    totalStock: 0,
    onBorrow: 0,
    readerCount: 0,
    todayBorrow: 0,
    todayReturn: 0
  })

  function animateNumbers(target) {
    const keys = Object.keys(shown)
    const start = {}
    keys.forEach((k) => (start[k] = shown[k]))
    const t0 = performance.now()
    const dur = 600
    function step(now) {
      const p = Math.min(1, (now - t0) / dur)
      const e = 1 - Math.pow(1 - p, 3)
      keys.forEach((k) => {
        shown[k] = Math.round(start[k] + (Number(target[k] || 0) - start[k]) * e)
      })
      if (p < 1) requestAnimationFrame(step)
    }
    requestAnimationFrame(step)
  }

  const topBooks = ref([])

  // 统计卡片（值来自 overview，样式色按设计规范）
  // 2026-12-07 P3：新增 sub 副标题 —— 纯前端用 overview 已有 6 个字段交叉组合，**不调新接口、不改后端**
  // 注意：sub 必须用 overview（真实值）而不是 shown（600ms 动画中间值），否则副标题会跟主数字一起跳动
  const statCards = computed(() => [
    {
      label: '图书品种',
      value: shown.bookKinds,
      sub: `馆藏 ${overview.totalStock} 册`,
      icon: 'Collection',
      bg: token('--el-color-primary-light-9', '#EBF3FB'),
      color: CHART_PALETTE[0]
    },
    {
      label: '馆藏总册数',
      value: shown.totalStock,
      sub: `${overview.bookKinds} 个品种`,
      icon: 'Files',
      bg: '#E6F4F0',
      color: CHART_PALETTE[1]
    },
    {
      label: '当前在借',
      value: shown.onBorrow,
      sub: `今日借出 ${overview.todayBorrow} 册`,
      icon: 'Tickets',
      bg: '#FBEEE3',
      color: CHART_PALETTE[2]
    },
    {
      label: '注册读者',
      value: shown.readerCount,
      sub: `今日归还 ${overview.todayReturn} 册`,
      icon: 'UserFilled',
      bg: '#EAF5E6',
      color: CHART_PALETTE[3]
    },
    {
      label: '今日借/还（次）',
      value: shown.todayBorrow + ' / ' + shown.todayReturn,
      sub: `借 ${overview.todayBorrow} · 还 ${overview.todayReturn}`,
      icon: 'Calendar',
      bg: '#EDEAF6',
      color: CHART_PALETTE[4]
    }
  ])

  async function loadData() {
    loading.value = true
    try {
      const [ov, tr, pie, top] = await Promise.all([getOverview(), getTrend(), getPie(), getTop()])
      Object.assign(overview, ov.data)
      animateNumbers(ov.data)
      topBooks.value = top.data
      await nextTick()
      chartsRef.value.renderTrend(tr.data)
      chartsRef.value.renderPie(pie.data)
    } catch (e) {
      // 拦截器已提示
    } finally {
      loading.value = false
    }
  }

  return { loading, statCards, topBooks, loadData }
}
