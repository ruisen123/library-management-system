<template>
  <!-- 数据总览：页头 + 统计卡片 + 借阅趋势/分类占比 + 数据健康诊断 + 热度榜（2026-12-07 P3 重排） -->
  <div v-loading="loading" class="dashboard-page">
    <!-- 页头：标题 + 副标题 + 右侧操作（报表导出与巡检从页尾上移到此处） -->
    <PageHeader title="数据总览">
      <template #extra>
        <!-- 2026-12-07 P3 重排：报表导出与巡检从页尾卡片上移到页头右侧。
             注意：element-plus 的 el-date-picker 不透传 data-testid 到根元素（实测挂上后
             查询结果为 0），所以测试脚本用 .el-range-editor input 定位——本页只有这一个
             日期范围控件，选择器唯一。 -->
        <el-date-picker
          v-model="exportRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          range-separator="至"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          :shortcuts="exportShortcuts"
          size="default"
          style="width: 240px"
        />
        <el-button :loading="exporting" data-testid="stats-export" @click="doExport">
          导出报表
        </el-button>
      </template>
    </PageHeader>
    <div class="page-hint">
      不选日期默认近 30 天，单次最多 20000 行
    </div>

    <!-- 统计卡片：标签在上、数字在下、配副标题（2026-12-07 P3：图标左数字右 → 上下结构） -->
    <div class="stat-row">
      <div v-for="s in statCards" :key="s.label" class="stat-card libms-card">
        <div class="stat-card__head">
          <span class="stat-label">{{ s.label }}</span>
          <span class="stat-icon" :style="{ background: s.bg, color: s.color }">
            <el-icon :size="18"><component :is="s.icon" /></el-icon>
          </span>
        </div>
        <div class="stat-num">{{ s.value }}</div>
        <div class="stat-sub">{{ s.sub }}</div>
      </div>
    </div>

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

    <!-- 数据健康诊断（巡检是本项目创新点①，管理员最该先看到，上移到 TOP10 之前） -->
    <div class="page-card libms-card">
      <div class="audit-title">
        <span class="card-title" style="margin-bottom: 0">数据健康诊断</span>
        <span class="audit-actions">
          <el-tag
            v-if="audit"
            :type="audit.anomalyItemCount ? 'danger' : 'success'"
            size="small"
            style="margin-right: 8px"
          >
            {{ audit.anomalyItemCount ? '发现 ' + audit.anomalyItemCount + ' 项异常' : '全部通过' }}
          </el-tag>
          <el-button type="primary" :loading="auditing" @click="doAudit">开始巡检</el-button>
          <el-button :loading="scanning" @click="doScanNotifications">补扫通知</el-button>
        </span>
      </div>

      <div v-if="!audit" class="audit-hint">
        <!-- 2026-12-08：原还罗列检查项（库存、在借数、借阅状态…），执行后报告里本来就会列，属重复；
             只留「只读」——它是用户敢不敢点「开始巡检」的前提。 -->
        只读诊断，不会修改任何业务数据。
      </div>

      <template v-else>
        <div class="audit-metrics">
          <div class="audit-metric">
            <span class="audit-metric__label">规则数</span>
            <span class="audit-metric__num">{{ audit.ruleCount }}</span>
          </div>
          <div class="audit-metric">
            <span class="audit-metric__label">检查项</span>
            <span class="audit-metric__num">{{ audit.checkCount }}</span>
          </div>
          <div class="audit-metric">
            <span class="audit-metric__label">通过</span>
            <span class="audit-metric__num is-pass">{{ audit.passedCount }}</span>
          </div>
          <div class="audit-metric">
            <span class="audit-metric__label">异常</span>
            <span class="audit-metric__num" :class="{ 'is-fail': audit.anomalyItemCount > 0 }">
              {{ audit.anomalyItemCount }}
            </span>
          </div>
          <div class="audit-metric">
            <span class="audit-metric__label">快照时点</span>
            <span class="audit-metric__time">{{ audit.snapshotAt }}</span>
          </div>
        </div>
        <el-alert
          :type="audit.anomalyItemCount ? 'warning' : 'success'"
          :closable="false"
          show-icon
          :title="audit.conclusion"
          style="margin: 12px 0"
        />
        <el-table :data="audit.items" size="small" stripe max-height="320">
          <el-table-column prop="ruleId" label="编号" width="72" />
          <el-table-column prop="name" label="检查项" min-width="180">
            <template #default="{ row }">
              <span class="cell-primary">{{ row.name }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="level" label="层级" width="64" />
          <el-table-column label="结果" width="76">
            <template #default="{ row }">
              <el-tag :type="row.passed ? 'success' : 'danger'" size="small">
                {{ row.passed ? '通过' : '异常' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="count" label="异常行数" width="88">
            <template #default="{ row }">
              <span class="cell-num">{{ row.count }}</span>
            </template>
          </el-table-column>
          <el-table-column label="定位 / 期望值" min-width="260">
            <template #default="{ row }">
              <span v-if="row.passed" class="cell-secondary">{{ row.expected }}</span>
              <span v-else class="audit-hit">
                {{ row.samples && row.samples.length ? row.samples.join('，') : row.expected }}
              </span>
            </template>
          </el-table-column>
        </el-table>
      </template>
    </div>

    <!-- 热度榜：主次列分层（书名加粗一级色、作者次级色、分类用标签、数字等宽右对齐） -->
    <div class="page-card libms-card">
      <div class="card-title">借阅热度 TOP10 图书</div>
      <el-table :data="topBooks" stripe>
        <el-table-column type="index" label="排名" width="64">
          <template #default="{ $index }">
            <span class="rank-badge" :class="{ 'is-top': $index < 3 }">{{ $index + 1 }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="title" label="书名" min-width="240">
          <template #default="{ row }">
            <span class="cell-primary">{{ row.title }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="author" label="作者" min-width="160">
          <template #default="{ row }">
            <span class="cell-secondary">{{ row.author }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="categoryName" label="分类" width="130">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ row.categoryName }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="borrowCount" label="累计借阅" width="120" sortable>
          <template #default="{ row }">
            <span class="cell-num">{{ row.borrowCount }}</span>
          </template>
        </el-table-column>
      </el-table>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, onUnmounted, nextTick } from 'vue'
// ECharts 按需引入（docs/02 迭代五要求），显著减小首屏包体
import * as echarts from 'echarts/core'
// 2026-12-08：趋势图由折线改柱状，需显式注册 BarChart（本项目是 echarts/core 按需引入，
// 不注册会用不了且只在控制台报「Series bar is used but not imported」，图表静默空白）
import { LineChart, BarChart, PieChart } from 'echarts/charts'
import { GridComponent, TooltipComponent, LegendComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { getOverview, getTrend, getPie, getTop, exportReport } from '@/api/stats'
import { runAudit } from '@/api/audit'
import { scanNotifications } from '@/api/notification'
import { msg } from '@/utils/message'
import { saveBlobResponse } from '@/utils/download'
import PageHeader from '@/components/layout/PageHeader.vue'

echarts.use([LineChart, BarChart, PieChart, GridComponent, TooltipComponent, LegendComponent, CanvasRenderer])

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
const trendRef = ref(null)
const pieRef = ref(null)
let trendChart = null
let pieChart = null

// 转义 ECharts tooltip formatter 里拼进来的动态文本。
// 来历（2026-12-09 实测确证）：echarts 的 TooltipHTMLContent 用 el.innerHTML 渲染
//   formatter 的返回值（node_modules/echarts/lib/component/tooltip/TooltipHTMLContent.js:311）。
//   分类名来自 category.name，后端无 @Pattern 校验（Category.java:23 只有字段声明），
//   实测 POST /categories 传入 `<img src=x onerror="window.__xss=1">` 返回 code=200 成功入库，
//   且 /stats/pie 原样返回该字符串。管理员打开总览页 hover 饼图即执行脚本。
//   复现证据：复刻本文件第 469 行 formatter 后 window.__xss===1、DOM 出现 <img src="x">。
// 修法：把动态文本的 & < > " ' 转成实体，实体在 innerHTML 里只会显示为字符，不会被解析成标签。
//   不用 echarts 自带的 tooltip.confine / rich text —— 前者管位置不管转义，后者要重写全部格式。
function escHtml(s) {
  return String(s ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

// 数据健康诊断：报告对象（null 表示尚未巡检）与执行中标记
const audit = ref(null)
const auditing = ref(false)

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

const scanning = ref(false)

/** 手动补扫通知：仅系统管理员可见（dashboard 路由本身即 ADMIN 专属）；成功与否只报状态，不假设返回结构 */
async function doScanNotifications() {
  scanning.value = true
  try {
    await scanNotifications()
    msg.success('补扫完成')
  } catch (e) {
    // 拦截器已提示
  } finally {
    scanning.value = false
  }
}

/** 执行一次只读巡检：规则由后端固定定义，前端不传任何参数 */
async function doAudit() {
  auditing.value = true
  try {
    const res = await runAudit()
    audit.value = res.data
  } catch (e) {
    // 拦截器已提示
  } finally {
    auditing.value = false
  }
}

/* ===== 图表配色 =====
   ECharts 在 <canvas> 里绘制，**不认 CSS 变量**，拿到的是计算后的具体色值。
   所以这里分两类处理：
   ① 与品牌/主题相关的色（主色、轴线、分割线、反白文字）→ 用 token() 从 :root 读，
      改主色时图表自动跟随，不用回来改两遍。
   ② 统计卡片的 5 色主题板（主蓝 / 青 / 橙棕 / 绿 / 紫）→ 属于图表装饰色板，
      不是品牌令牌体系，集中定义在 CHART_PALETTE 一处，避免散落各处。 */
const CHART_PALETTE = ['#2B6CB0', '#2C7A7B', '#C05621', '#529B4E', '#7C5CBF']

/** 读设计令牌的实际色值（ECharts 不接受 CSS 变量） */
function token(name, fallback) {
  if (typeof document === 'undefined') return fallback
  const v = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return v || fallback
}

/** #RRGGBB → rgba(r,g,b,alpha)：面积填充要透明度，而 ECharts 不认 var() */
function alphaOf(hexColor, alpha) {
  const h = String(hexColor).replace('#', '')
  const n =
    h.length === 3
      ? h
          .split('')
          .map((c) => c + c)
          .join('')
      : h
  const r = parseInt(n.slice(0, 2), 16)
  const g = parseInt(n.slice(2, 4), 16)
  const b = parseInt(n.slice(4, 6), 16)
  return 'rgba(' + r + ',' + g + ',' + b + ',' + alpha + ')'
}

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
    renderTrend(tr.data)
    renderPie(pie.data)
  } catch (e) {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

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
  const pctOf = (v) => ((Number(v) || 0) / total * 100).toFixed(1) + '%'
  pieChart.setOption({
    tooltip: {
      trigger: 'item',
      // p.name 来自 category.name（用户可写），必须转义后再拼 —— 详见上方 escHtml 注释
      formatter: (p) => escHtml(p.name) + '：' + escHtml(p.value) + ' 笔（' + escHtml(p.percent) + '%）'
    },
    legend: {
      bottom: 0,
      icon: 'circle',
      itemWidth: 8,
      itemHeight: 8,
      textStyle: { fontSize: 10 },
      // 图例直接给出「名称 + 占比」，替代原先画在扇区上的百分比
      // 注：图例由 zrender 画在 canvas 上（legend 目录内无 innerHTML），不是 DOM 注入面，
      //   故此处无需转义；只有 tooltip 是 DOM + innerHTML 渲染（见上方 escHtml 注释）。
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
  loadData()
  window.addEventListener('resize', handleResize)
})

// 离开页面时销毁图表实例，释放内存，避免重复初始化报错
onUnmounted(() => {
  trendChart && trendChart.dispose()
  pieChart && pieChart.dispose()
  window.removeEventListener('resize', handleResize)
})
</script>

<style scoped>
/* 2026-12-07 P3：统计卡改「标签在上、数字在下」+ 副标题；图表 3fr+1fr；巡检指标块化 */
/* 底部留白：助理浮动按钮固定在内容区左下（距视口底 24px、高 52px），
   滚到底时避免盖住最后的卡片/表格（实测原遮挡 1926~1939 px²）。 */
.dashboard-page {
  padding-bottom: 96px;
}

/* 页头下方的报表说明小字 */
.page-hint {
  margin: -8px 0 var(--libms-page-gap);
  font-size: var(--libms-font-aux);
  line-height: 18px;
  color: var(--libms-text-secondary);
}

/* —— 统计卡 —— */
.stat-row {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: var(--libms-page-gap);
  margin-bottom: var(--libms-page-gap);
}
/* 统计卡：视觉（背景/圆角/阴影/内边距/过渡/hover）全部由全局 .libms-card 承担，
   这里只留本页布局。原来本文件另写了一份完整卡片视觉 + translateY(-2px) 上浮，
   与全站卡片并成两套实现（docs/13 CD-1 / CD-3 要的是一套）；
   上浮已按规范移除——卡片不是可点对象，上浮会误导「整块能点」。 */
.stat-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.stat-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.stat-label {
  font-size: var(--libms-font-secondary);
  line-height: 20px;
  color: var(--libms-text-secondary);
}
.stat-icon {
  flex-shrink: 0;
  width: 36px;
  height: 36px;
  border-radius: var(--libms-radius-control);
  display: flex;
  align-items: center;
  justify-content: center;
}
.stat-num {
  font-size: var(--libms-font-stat);
  font-weight: 680;
  letter-spacing: -1px;
  line-height: 38px;
  color: var(--libms-text-primary);
  font-variant-numeric: tabular-nums;
}
.stat-sub {
  font-size: var(--libms-font-aux);
  line-height: 18px;
  color: var(--libms-text-secondary);
}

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
@media (max-width: 1280px) {
  .stat-row {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

/* —— 热度榜排名徽标 —— */
.rank-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: var(--libms-radius-pill);
  font-size: var(--libms-font-aux);
  font-weight: 600;
  color: var(--libms-text-secondary);
  background: var(--libms-bg-subtle);
}
.rank-badge.is-top {
  color: var(--libms-text-inverse);
  background: var(--el-color-primary);
}

/* —— 数据健康诊断 —— */
.audit-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}
.audit-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.audit-hint {
  color: var(--libms-text-regular);
  font-size: var(--libms-font-secondary);
  line-height: 1.9;
}
.audit-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr)) minmax(180px, 1.6fr);
  gap: 12px;
  margin-bottom: 4px;
}
.audit-metric {
  background: var(--libms-bg-subtle);
  border-radius: var(--libms-radius-control);
  padding: 10px 14px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.audit-metric__label {
  font-size: var(--libms-font-aux);
  line-height: 18px;
  color: var(--libms-text-secondary);
}
.audit-metric__num {
  font-size: 20px;
  font-weight: 680;
  line-height: 28px;
  color: var(--libms-text-primary);
  font-variant-numeric: tabular-nums;
}
.audit-metric__num.is-pass {
  color: var(--el-color-success);
}
.audit-metric__num.is-fail {
  color: var(--el-color-danger);
}
.audit-metric__time {
  font-size: var(--libms-font-secondary);
  line-height: 28px;
  color: var(--libms-text-regular);
  font-variant-numeric: tabular-nums;
}
.audit-hit {
  color: var(--libms-accent);
  font-weight: 400;
  font-size: var(--libms-font-aux);
}
</style>
