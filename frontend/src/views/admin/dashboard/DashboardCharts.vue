<template>
  <!-- 图表区：趋势 3fr + 占比 1fr（占比只有 3 个分类，信息量小，不占一半宽） -->
  <div class="chart-flex">
    <div class="page-card libms-card">
      <div class="card-title">月度借阅量趋势（近 12 个月）</div>
      <div ref="trendRef" style="height: 240px"></div>
    </div>
    <div class="page-card libms-card">
      <div class="card-title">分类借阅占比</div>
      <div ref="pieRef" style="height: 240px"></div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
// ECharts 按需引入（docs/02 迭代五要求），显著减小首屏包体
import * as echarts from 'echarts/core'
// 2026-12-08：趋势图由折线改柱状，需显式注册 BarChart（本项目是 echarts/core 按需引入，
// 不注册会用不了且只在控制台报「Series bar is used but not imported」，图表静默空白）
import { LineChart, BarChart, PieChart } from 'echarts/charts'
import { GridComponent, TooltipComponent, LegendComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { CHART_PALETTE, token, escHtml } from './dashboardUtils'

echarts.use([
  LineChart,
  BarChart,
  PieChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  CanvasRenderer
])

const trendRef = ref(null)
const pieRef = ref(null)
let trendChart = null
let pieChart = null

function renderTrend(data) {
  const primaryColor = token('--el-color-primary', CHART_PALETTE[0])
  trendChart?.dispose()
  trendChart = echarts.init(trendRef.value)
  trendChart.setOption({
    grid: { left: 40, right: 20, top: 30, bottom: 30 },
    xAxis: {
      type: 'category',
      data: data.months,
      axisLine: { lineStyle: { color: token('--libms-border', '#E4E7ED') } }
    },
    yAxis: {
      type: 'value',
      minInterval: 1, // 借阅量是整数，避免出现 0.5 / 1.5 这种刻度
      splitLine: { lineStyle: { color: token('--libms-border-light', '#F5F7FA') } }
    },
    tooltip: { trigger: 'axis' },
    series: [
      // 2026-12-08 美化：折线改柱状。月度借阅量是「每月一个离散值」，柱状比折线更准确，
      // 且本项目数据稀疏（全年 8 笔），折线会贴底成一条几乎平的线，视觉上像「图表没数据」。
      // 柱状有实体、能在 0 值月份留出空位，一眼看得出「哪几个月有借阅」。
      {
        type: 'bar',
        data: data.values,
        barMaxWidth: 26,
        itemStyle: {
          color: primaryColor,
          borderRadius: [4, 4, 0, 0]
        },
        // 只在有值的位置显示数字，否则一排 0 会把图挤乱
        label: {
          show: true,
          position: 'top',
          fontSize: 11,
          color: token('--libms-text-secondary', '#6B7280'),
          formatter: (params) => (params.value > 0 ? String(params.value) : '')
        }
      }
    ]
  })
}

function renderPie(data) {
  pieChart?.dispose()
  pieChart = echarts.init(pieRef.value)
  // 2026-12-08 外部审查 + 4x 截图确认：扇区内标签在 286px 窄卡片下会被裁——
  // 橙色块「33.33%」首位字符落进内圈/扇区外（白字白底）显示成「3.33%」，差 10 倍。
  // 内外两侧都试过（外侧被卡片裁、内侧被扇区裁），根因是「文字宽度 > 该位置可用宽度」。
  // 结论：扇区上不画标签，占比并入底部图例——图例有独立空间，任何尺寸都不会裁，且信息不丢。
  const total = data.reduce((s, d) => s + (Number(d.value) || 0), 0) || 1
  const pctOf = (v) => (((Number(v) || 0) / total) * 100).toFixed(1) + '%'
  pieChart.setOption({
    tooltip: {
      trigger: 'item',
      // p.name 来自 category.name（用户可写），必须转义后再拼 —— 详见 dashboardUtils.js 的 escHtml 注释
      formatter: (p) =>
        escHtml(p.name) + '：' + escHtml(p.value) + ' 笔（' + escHtml(p.percent) + '%）'
    },
    legend: {
      bottom: 0,
      icon: 'circle',
      itemWidth: 8,
      itemHeight: 8,
      textStyle: { fontSize: 10 },
      // 图例直接给出「名称 + 占比」，替代原先画在扇区上的百分比
      // 注：图例由 zrender 画在 canvas 上（legend 目录内无 innerHTML），不是 DOM 注入面，
      //   故此处无需转义；只有 tooltip 是 DOM + innerHTML 渲染（见 dashboardUtils.js 的 escHtml 注释）。
      formatter: (name) => {
        const it = data.find((d) => d.name === name)
        return it ? name + ' ' + pctOf(it.value) : name
      }
    },
    color: CHART_PALETTE,
    series: [
      {
        type: 'pie',
        radius: ['46%', '70%'],
        center: ['50%', '42%'],
        label: { show: false },
        labelLine: { show: false },
        data
      }
    ]
  })
}

/** 窗口缩放时自适应图表尺寸 */
function handleResize() {
  trendChart && trendChart.resize()
  pieChart && pieChart.resize()
}

onMounted(() => {
  window.addEventListener('resize', handleResize)
})

// 离开页面时销毁图表实例，释放内存，避免重复初始化报错
onUnmounted(() => {
  trendChart && trendChart.dispose()
  pieChart && pieChart.dispose()
  window.removeEventListener('resize', handleResize)
})

defineExpose({ renderTrend, renderPie })
</script>

<style scoped>
/* —— 图表区：趋势 3fr + 占比 1fr —— */
.chart-flex {
  display: grid;
  grid-template-columns: minmax(0, 3fr) minmax(280px, 1fr);
  gap: var(--libms-page-gap);
  margin-bottom: var(--libms-page-gap);
}
.chart-flex .page-card {
  margin-bottom: 0;
}
@media (max-width: 1200px) {
  .chart-flex {
    grid-template-columns: 1fr;
  }
}
</style>
