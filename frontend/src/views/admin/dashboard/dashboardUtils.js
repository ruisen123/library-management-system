/**
 * 数据总览页共用纯函数与图表色板（不依赖任何组件状态）。
 */

/* ===== 图表配色 =====
   ECharts 在 <canvas> 里绘制，**不认 CSS 变量**，拿到的是计算后的具体色值。
   所以这里分两类处理：
   ① 与品牌/主题相关的色（主色、轴线、分割线、反白文字）→ 用 token() 从 :root 读，
      改主色时图表自动跟随，不用回来改两遍。
   ② 统计卡片的 5 色主题板（主蓝 / 青 / 橙棕 / 绿 / 紫）→ 属于图表装饰色板，
      不是品牌令牌体系，集中定义在 CHART_PALETTE 一处，避免散落各处。 */
export const CHART_PALETTE = ['#2B6CB0', '#2C7A7B', '#C05621', '#529B4E', '#7C5CBF']

/** 读设计令牌的实际色值（ECharts 不接受 CSS 变量） */
export function token(name, fallback) {
  if (typeof document === 'undefined') return fallback
  const v = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return v || fallback
}

// 转义 ECharts tooltip formatter 里拼进来的动态文本。
// 来历（2026-12-09 实测确证）：echarts 的 TooltipHTMLContent 用 el.innerHTML 渲染
//   formatter 的返回值（node_modules/echarts/lib/component/tooltip/TooltipHTMLContent.js:311）。
//   分类名来自 category.name，后端无 @Pattern 校验（Category.java:23 只有字段声明），
//   实测 POST /categories 传入 `<img src=x onerror="window.__xss=1">` 返回 code=200 成功入库，
//   且 /stats/pie 原样返回该字符串。管理员打开总览页 hover 饼图即执行脚本。
//   复现证据：在拆出前的 Dashboard.vue 第 469 行 formatter（现为 DashboardCharts.vue 的
//   renderPie formatter）复刻后 window.__xss===1、DOM 出现 <img src="x">。
// 修法：把动态文本的 & < > " ' 转成实体，实体在 innerHTML 里只会显示为字符，不会被解析成标签。
//   不用 echarts 自带的 tooltip.confine / rich text —— 前者管位置不管转义，后者要重写全部格式。
export function escHtml(s) {
  return String(s ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}
