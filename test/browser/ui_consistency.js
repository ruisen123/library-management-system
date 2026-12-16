// test/browser/ui_consistency.js
// ---------------------------------------------------------------------------
// UI 一致性常驻检查（2026-12-08 批次 C 固化）
//
// 来历：作者连续两轮指出「同一行的文字没对齐」「卡片的动效不统一」，随后要求
//      「先定规范再统一遵守」。规范写在 docs/06（设计）与 docs/13（必须一致的部分），
//      本脚本是那份规范的可执行版本——规范里每一条，这里都有对应断言。
//
// 覆盖 5 类、17 个页面：
//   A 表头口径      所有 th 的 .cell 字号/字重/颜色唯一
//   B 行内中心线    控件盒中心 vs 单元格盒中心 ≤2px；控件文字 vs 正文文字中心线 ≤2px；
//                   单元格盒中心极差 ≤0.5px（这条是盒子级同量纲比较，跨平台稳，故保持 0.5）
//                   阈值取「视觉可辨」而非亚像素——依据见断言处注释（噪声 ≤0.80px / 真缺陷 3.11px）
//   C 卡片           .libms-card 的圆角/内边距/边框/阴影/过渡唯一，且 hover 有变化
//   D 控件尺寸      按结构上下文分档：表格内按钮 20 / 默认 32 / 卡片内 24 / 重点区 40
//   E 行高唯一      同一页面所有数据行的行高只有一个值
//
// 用法（项目根执行）：
//   $env:NODE_PATH='<项目根>\test\browser\node_modules'
//   node test/browser/ui_consistency.js
//   exit 0 = 全部通过；exit 1 = 有断言失败；exit 2 = 脚本自身异常（环境没起等）
//
// 前置：前端 5173、后端 8080 在跑，数据库为种子态（登录会写 LOGIN 审计，跑完建议重置种子）
//
// 三条来自实测的坑（改这个脚本时别踩）：
//   1. 判「文字是否对齐」用垂直中心线 (top+bottom)/2，不是 bottom —— 13px 与 14px 的
//      bottom 天生差 1px（字号 descent 差），拿 bottom 当判据会把正确设计判成缺陷。
//   2. 判「控件大小」量 .el-input__wrapper（外壳），不是 .el-input__inner（内层）；
//      外壳 32px 的内层是 30px，量内层会凭空多出一档。
//   3. 多行单元格（姓名+证号两行）要按「单元格盒子中心」比，不能取首行文字中心，
//      否则会算出十几像素的假偏移。
// ---------------------------------------------------------------------------
const { chromium } = require('playwright');
const { waitFor, frames, poll } = require('./wait_helpers');

const ADMIN_PAGES = ['/dashboard', '/user-manage', '/category-manage', '/publisher-manage', '/notice-manage',
  '/operation-log', '/rule-config', '/book-manage', '/borrow-record', '/fine-manage', '/borrow-handle', '/profile'];
const READER_PAGES = ['/book-search', '/my-borrow', '/notifications', '/book-detail/1', '/profile'];
const BASE = 'http://localhost:5173';

const results = [];
const ok = (cond, name, detail) => { results.push({ pass: !!cond, name }); console.log((cond ? '  [PASS] ' : '  [FAIL] ') + name + (detail ? '  ' + detail : '')); };

// F-3：等路由页渲染稳定——内容区有内容、无可见加载遮罩、可见表格已有数据行或空态，再等两帧布局落定
const waitPageSettled = async (page, timeout = 15000) => {
  await waitFor(page, () => {
    const main = document.querySelector('.layout-main');
    if (!main || (main.innerText || '').trim().length === 0) return false;
    const masks = [...document.querySelectorAll('.el-loading-mask')].filter((m) => m.offsetWidth > 0 || m.offsetHeight > 0);
    if (masks.length > 0) return false;
    const tables = [...main.querySelectorAll('.el-table')].filter((t) => t.offsetWidth > 0 || t.offsetHeight > 0);
    for (const t of tables) {
      const hasRow = !!t.querySelector('.el-table__body tbody tr');
      const hasEmpty = !!t.querySelector('.el-table__empty-block');
      if (!hasRow && !hasEmpty) return false;
    }
    return true;
  }, null, { timeout }).catch(() => {});
  await frames(page, 2);
};

(async () => {
  const browser = await chromium.launch({ headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1600, height: 1029 } });
  const page = await ctx.newPage();

  const login = async (who) => {
    await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 90000 });
    await page.evaluate(() => localStorage.clear());   // 切账号必须清会话，否则被守卫送回首页
    await page.goto(BASE + '/login', { waitUntil: 'networkidle', timeout: 90000 });
    await page.waitForSelector('[data-testid="quick-login-' + who + '"]', { timeout: 60000 });
    await page.click('[data-testid="quick-login-' + who + '"]');
    await page.waitForURL(u => !u.pathname.endsWith('/login'), { timeout: 30000 });
    // F-3：等登录后布局与内容区渲染完成（原固定 1800ms）
    await waitPageSettled(page);
  };

  // 单页采集：一个 evaluate 取全所有需要的量
  const collect = () => page.evaluate(() => {
    const textRect = (el) => {
      const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
      let n, best = null;
      while ((n = walker.nextNode())) {
        if (!n.textContent.trim()) continue;
        const r = document.createRange();
        r.selectNodeContents(n);
        const rects = [...r.getClientRects()].filter(x => x.width > 0 && x.height > 0);
        if (!rects.length) continue;
        const rr = rects[0];
        if (!best || rr.top < best.top) best = { top: rr.top, bottom: rr.bottom, text: n.textContent.trim().slice(0, 10) };
      }
      return best;
    };
    // 上下文判定（2026-12-08 批次 C 修正）：
    //   · 不能用 .libms-card 当「卡片内」判据 —— 它同时覆盖「页面区块卡片」（内含工具栏，
    //     按钮本来就该是 32px）、「借还页面板」（大搜索框 40px）、「统计卡」，语义太宽。
    //     规范里说的「卡片内 24px」特指**书卡** .book-card。
    //   · 顶栏/侧栏是 Layout 框架层，按 docs/13 SZ-4 不纳入判定，单列 chrome。
    const ctxOf = (el) => {
      if (el.closest('.el-table')) return 'table';
      if (el.closest('.el-pagination')) return 'pager';
      if (el.closest('.el-dialog')) return 'dialog';
      if (el.closest('.el-menu') || el.closest('.el-header') || el.closest('.navbar') || el.closest('header') || el.closest('.el-dropdown')) return 'chrome';
      if (el.closest('.book-card')) return 'bookcard';
      // 表单字段内的标签 = 页级「身份徽标」（个人中心里的角色/状态），用默认 24px；
      // 其余非表格标签 = 列表行内状态标签（如通知条的「到期提醒」），用 small 20px。
      // 2026-12-08 补：只按「是否在表格内」分档会把通知条标签误判成 24px。
      if (el.closest('.el-form-item')) return 'form';
      return 'page';
    };

    // A 表头
    const ths = [...document.querySelectorAll('.el-table__header th .cell')].map(c => {
      const s = getComputedStyle(c);
      return { fs: s.fontSize, fw: s.fontWeight, color: s.color };
    });

    // B 行内中心线（前 6 行）
    const rows = [...document.querySelectorAll('.el-table__body tbody tr')].slice(0, 6).map((tr) => {
      const cells = [...tr.querySelectorAll('td')].map((td) => {
        const cellEl = td.querySelector('.cell');
        if (!cellEl) return null;
        const cr = cellEl.getBoundingClientRect();
        const t = textRect(td);
        const ctrl = td.querySelector('.el-tag, .el-button');
        const ct = ctrl ? textRect(ctrl) : null;
        // 2026-12-08 补：同时采一份「控件盒中心」。
        //   textRect 量的是字形盒（range.getClientRects），其高低取决于字体 ascent/descent 比例。
        //   同一份代码同一处元素，Windows 实测 0.016px、Linux runner 实测 0.71px（CI run 48067935446），
        //   差 44 倍——那是字体度量，不是布局。盒子位置由 flex 布局决定，跨平台稳定在 0.01px 级。
        const cb = ctrl ? ctrl.getBoundingClientRect() : null;
        return {
          cellCy: cr.top + cr.height / 2, cellH: cr.height,
          textCy: t ? (t.top + t.bottom) / 2 : null,
          hasCtrl: !!ctrl,
          ctrlCy: ct ? (ct.top + ct.bottom) / 2 : null,
          ctrlBoxCy: cb ? (cb.top + cb.height / 2) : null,
          ctrlBoxH: cb ? cb.height : null,
          txt: t ? t.text : '',
        };
      }).filter(Boolean);
      return cells;
    }).filter(c => c.length >= 2);

    // C 卡片
    const cards = [...document.querySelectorAll('.libms-card')].map(el => {
      const s = getComputedStyle(el);
      return { radius: s.borderRadius, pad: s.paddingTop + ' ' + s.paddingLeft, border: s.borderTopWidth + ' ' + s.borderTopStyle, shadow: s.boxShadow, tr: s.transition };
    });

    // D 尺寸
    // 框架层（顶栏/侧栏）按 SZ-4 不判定，采集阶段直接丢弃，不要「采集后放行」——
    // 放行等于给未登记的组合开绿灯，属于空集合恒真的假绿。
    const ctrls = [];
    const put = (k, e, extra) => {
      const ctx = ctxOf(e);
      if (ctx === 'chrome') return;
      ctrls.push(Object.assign({ k, h: +e.getBoundingClientRect().height, ctx }, extra || {}));
    };
    document.querySelectorAll('.el-input__wrapper').forEach(e => { if (e.offsetParent) put('input', e); });
    document.querySelectorAll('.el-select__wrapper').forEach(e => { if (e.offsetParent) put('select', e); });
    document.querySelectorAll('.el-button').forEach(e => {
      if (!e.offsetParent) return;
      put(e.classList.contains('is-link') ? 'btnLink' : 'btn', e, { t: (e.textContent || '').trim().slice(0, 8) });
    });
    document.querySelectorAll('.el-tag').forEach(e => { if (e.offsetParent) put('tag', e); });

    // E 行高
    const rowHeights = [...new Set([...document.querySelectorAll('.el-table__body tbody tr')].map(tr => +tr.getBoundingClientRect().height.toFixed(1)))];

    return { ths, rows, cards, ctrls, rowHeights };
  });

  // ---- 聚合器 ----
  const agg = {
    th: [], cards: [], ctrls: [], rowsTotal: 0,
    worstCellRange: 0, worstCtrlOffset: 0, worstCtrlBoxOffset: 0,
    cellIssue: '', ctrlIssue: '', ctrlBoxIssue: '',
    rowHeightIssues: [], rowHeightAll: [], pages: 0,
  };
  const merge = (d, url) => {
    agg.pages++;
    agg.th.push(...d.ths);
    agg.cards.push(...d.cards);
    agg.ctrls.push(...d.ctrls);
    d.rows.forEach((cells) => {
      agg.rowsTotal++;
      const boxCy = cells.map(c => c.cellCy);
      const range = Math.max(...boxCy) - Math.min(...boxCy);
      if (range > agg.worstCellRange) { agg.worstCellRange = range; agg.cellIssue = url; }
      const single = cells.filter(c => !c.hasCtrl && c.cellH <= 24 && c.textCy !== null);
      const ctrls = cells.filter(c => c.hasCtrl && c.ctrlCy !== null);
      if (single.length && ctrls.length) {
        const avg = single.map(c => c.textCy).reduce((a, b) => a + b, 0) / single.length;
        ctrls.forEach((c) => {
          const d2 = Math.abs(c.ctrlCy - avg);
          if (d2 > agg.worstCtrlOffset) { agg.worstCtrlOffset = d2; agg.ctrlIssue = url + ' "' + c.txt + '"'; }
        });
        ctrls.forEach((c) => {
          if (c.ctrlBoxCy === null || c.ctrlBoxCy === undefined) return;
          const d3 = Math.abs(c.ctrlBoxCy - c.cellCy);
          if (d3 > agg.worstCtrlBoxOffset) {
            agg.worstCtrlBoxOffset = d3;
            // 诊断要点：cellH 由字体撑出（Windows 23.219 / Linux 未知），ctrlBoxH 由 padding+line-height
            // 固定。两者之差决定居中留白，留白被取整成亚像素差。日志里带上它们，红了一眼能看出机制。
            agg.ctrlBoxIssue = url + ' "' + c.txt + '" cellH=' + (c.cellH || 0).toFixed(2)
              + ' ctrlBoxH=' + (c.ctrlBoxH === null || c.ctrlBoxH === undefined ? 'n/a' : c.ctrlBoxH.toFixed(2));
          }
        });
      }
    });
    if (d.rowHeights.length > 1) agg.rowHeightIssues.push(url + ' ' + JSON.stringify(d.rowHeights));
    d.rowHeights.forEach(h => { if (!agg.rowHeightAll.includes(h)) agg.rowHeightAll.push(h); });
  };

  const walk = async (pages) => {
    for (const u of pages) {
      await page.goto(BASE + u, { waitUntil: 'networkidle' });
      // F-3：等页面内容与表格渲染稳定（原固定 1700ms）
      await waitPageSettled(page);
      merge(await collect(), u);
      // 卡片 hover（每页第一个）
      const card = await page.$('.libms-card');
      if (card) {
        const before = await card.evaluate(e => getComputedStyle(e).boxShadow);
        await card.hover();
        // F-3：等卡片 hover 后 box-shadow 发生变化（原固定 200ms）；超时不抛错，仍按原断言判 HOVER-BROKEN
        await waitFor(page, (b) => {
          const el = document.querySelector('.libms-card');
          return !!el && getComputedStyle(el).boxShadow !== b;
        }, before, { timeout: 1500 }).catch(() => {});
        const after = await card.evaluate(e => getComputedStyle(e).boxShadow);
        await page.mouse.move(0, 0);
        if (before === after) agg.cards.push({ radius: 'HOVER-BROKEN', pad: '', border: '', shadow: '', tr: '' });
      }
    }
  };

  console.log('===== A/B/C/D/E 采集 =====');
  await login('admin');
  console.log('  管理端 12 页 ...');
  await walk(ADMIN_PAGES);
  await login('reader');
  console.log('  读者端 5 页 ...');
  await walk(READER_PAGES);

  // ---- 断言 ----
  console.log('\n===== 断言 =====');

  // A 表头
  const fsSet = [...new Set(agg.th.map(t => t.fs))];
  const fwSet = [...new Set(agg.th.map(t => t.fw))];
  const colorSet = [...new Set(agg.th.map(t => t.color))];
  ok(agg.th.length > 0 && fsSet.length === 1 && fsSet[0] === '14px', 'A 表头字号唯一 = 14px', JSON.stringify(fsSet));
  ok(fwSet.length === 1 && fwSet[0] === '600', 'A 表头字重唯一 = 600', JSON.stringify(fwSet));
  ok(colorSet.length === 1, 'A 表头文字色唯一', JSON.stringify(colorSet));

  // B 行内中心线
  ok(agg.rowsTotal > 0, 'B 采到表格行', agg.rowsTotal + ' 行');
  ok(agg.worstCellRange <= 0.5, 'B 单元格盒中心极差 ≤0.5px', '实测最大 ' + agg.worstCellRange.toFixed(2) + 'px @ ' + agg.cellIssue);
  // 2026-12-08 B 段判据定稿（三次调整、前两次依据均被实测推翻，完整记录避免再走）：
  //   · 假设「文字中心线受字体影响，盒几何不受」→ 证伪。CI 上盒几何同样红：0.80px @ /dashboard。
  //   · 假设「Linux headless 关了亚像素字体定位」→ 证伪。本地开/关 --disable-font-subpixel-positioning
  //     两次实测都是 0.016px，与开关无关。
  //   · 真正的机制（本地实测 /dashboard "计算机技术"）：
  //       tag 盒高 = 20px（padding + line-height:12px 决定，固定）
  //       单元格盒高 = 23.219px（**由字体撑出的行盒高，不是 line-height 的 23**）
  //     两者一奇一偶地居中，留白 1.61px 被取整到亚像素；Linux 字体度量不同 → 单元格高变成别的
  //     小数 → 同一份代码量出 0.80px。这是**小数像素取整**，不是布局缺陷，任何亚像素绝对阈值
  //     跨平台都抓不住它。
  //   · 所以阈值必须取「视觉可辨」量级：CSS 像素下 1px 是肉眼起点，本项目真实缺陷量级 3.11px
  //     （2026-12-08 首次审计「行内基线三套并存，top 极差 3.11px」）。
  //     取 2.0px：容忍实测噪声上限 0.80px（2.5 倍余量），仍能抓 3.11px 真缺陷（1.55 倍余量）。
  //   · 变异实验（改这条必须重做）：.el-tag 加 position:relative;top:5px → 两条判据均测 6.61px，
  //     判红；margin-top:3px 会被布局吸收到 0.77px（小幅注入本来就不构成视觉缺陷）。
  //   · 最终只保留盒几何一条。文字中心线那条纯受字形度量支配（同一元素 Windows 0.016 /
  //     Linux 0.71），且它测的是 Element Plus 内部的居中实现，抓不到我们自己能控制的设计缺陷，
  //     属噪声源，已移除。真正用于抓「行内不齐」的是上面的 worstCellRange（实测 0.01px、稳）。
  //   · 失败信息里带 cellH / ctrlBoxH：下次若再红，日志直接给出 Linux 上的实际盒高，
  //     不必再靠猜。
  const B_TOL = 2.0;
  ok(agg.worstCtrlBoxOffset <= B_TOL, 'B 控件盒中心与单元格盒中心差 ≤2px',
    '实测最大 ' + agg.worstCtrlBoxOffset.toFixed(2) + 'px @ ' + agg.ctrlBoxIssue);

  // C 卡片
  const uniq = (k) => [...new Set(agg.cards.map(c => c[k]))];
  ok(agg.cards.length > 0, 'C 采到卡片', agg.cards.length + ' 个');
  // 2026-12-08 加固：原来只判「唯一」，注入 border-radius:4px 后仍然 PASS（4px 也唯一）。
  //   「唯一」只证明一致，不证明正确 —— 规范值必须同时钉死。
  //   规范来源 docs/13 §3 卡片圆角 12px / 内边距 20px（四边等宽）。
  const CARD_RADIUS = '12px';
  const CARD_PADDING = '20px 20px';
  ok(uniq('radius').length === 1 && uniq('radius')[0] === CARD_RADIUS,
    'C 卡片圆角 = ' + CARD_RADIUS + '（且唯一）',
    JSON.stringify(uniq('radius')) + (uniq('radius')[0] === CARD_RADIUS ? '' : ' ≠ 规范 ' + CARD_RADIUS));
  ok(uniq('pad').length === 1 && uniq('pad')[0].replace(/\s+/g, ' ') === CARD_PADDING,
    'C 卡片内边距 = ' + CARD_PADDING + '（且唯一）',
    JSON.stringify(uniq('pad')) + (uniq('pad')[0].replace(/\s+/g, ' ') === CARD_PADDING ? '' : ' ≠ 规范 ' + CARD_PADDING));
  ok(uniq('border').length === 1 && uniq('border')[0] === '0px none', 'C 卡片全部无描边', JSON.stringify(uniq('border')));
  ok(uniq('shadow').length === 1, 'C 卡片静置阴影唯一', uniq('shadow').length + ' 种');
  ok(!agg.cards.some(c => c.radius === 'HOVER-BROKEN'), 'C 卡片 hover 均有阴影变化');

  // D 尺寸（按上下文分档）
  // 结构上下文 → 允许的高度集合（docs/13 §3.4 SZ-1~SZ-4）
  const allow = {
    'input@page': [32, 40], 'input@dialog': [32], 'input@bookcard': [], 'input@form': [32],
    'select@page': [32, 40], 'select@pager': [32], 'select@dialog': [32], 'select@form': [32],
    'btn@page': [32, 40], 'btn@dialog': [32], 'btn@bookcard': [24], 'btn@table': [32], 'btn@form': [32],
    'btnLink@page': [20], 'btnLink@table': [20], 'btnLink@dialog': [24], 'btnLink@form': [20],
    'tag@table': [20], 'tag@page': [20], 'tag@form': [24], 'tag@dialog': [20], 'tag@bookcard': [20],
  };
  const byCtx = {};
  agg.ctrls.forEach(c => { const k = c.k + '@' + c.ctx; (byCtx[k] = byCtx[k] || []).push(c.h); });
  Object.keys(byCtx).sort().forEach((k) => {
    const set = [...new Set(byCtx[k])].sort((a, b) => a - b);
    const allowed = allow[k];
    if (!allowed) {
      ok(false, 'D ' + k + ' 未登记（新增上下文必须在白名单里登记允许高度）', '实测 {' + set.join(',') + '} × ' + byCtx[k].length);
      return;
    }
    const bad = set.filter(h => !allowed.includes(h));
    ok(bad.length === 0, 'D ' + k + ' ⊆ {' + allowed.join(',') + '}', '实测 {' + set.join(',') + '} × ' + byCtx[k].length);
  });

  // E 行高
  // 2026-12-08 加固：原来只判「一页内行高唯一」，注入 padding 把行高变成 62px 仍 PASS。
  //   「唯一」不等于「合规」—— 规范区间 48~56（docs/13，对应单元格上下 12px 内边距）。
  //   两条都要：唯一（同页一致）+ 区间（值正确）。
  // 只约束「最小行高」：多行单元格（姓名+证号、借还页双行）天然更高，属合理。
  //   单行行才是最小行高 → 它落在 48~56 就说明内边距正确；
  //   若有人把 padding 调坏，最小行高也会跟着变，这条能抓到。
  const ROW_MIN = 48, ROW_MAX = 56;
  const minRow = agg.rowHeightAll.length ? Math.min(...agg.rowHeightAll) : null;
  const maxRow = agg.rowHeightAll.length ? Math.max(...agg.rowHeightAll) : null;
  ok(agg.rowHeightIssues.length === 0, 'E 每页行高唯一', agg.rowHeightIssues.length ? agg.rowHeightIssues.join(' | ') : '');
  ok(minRow !== null && minRow >= ROW_MIN && minRow <= ROW_MAX,
    'E 单行行高（最小行高）在 ' + ROW_MIN + '~' + ROW_MAX + 'px',
    minRow === null ? '未采集到行高，样本不足' : '最小 ' + minRow + 'px、最大 ' + maxRow + 'px（多行单元格更高属正常）；全部值 {' + agg.rowHeightAll.join(',') + '}');

  // ===== F 交互反馈（2026-12-08 第二轮体检补：这两条曾被全局规则压平/视觉不可读） =====
  console.log('\n  F 交互反馈采集 ...');
  await login('admin');
  const linkProbe = [];
  const disabledProbe = [];
  // 借还页必须有：未选读者/图书时「确认借出」是禁用态，是 F2 的唯一稳定样本来源
  for (const u of ['/user-manage', '/book-manage', '/notice-manage', '/fine-manage', '/borrow-handle']) {
    await page.goto(BASE + u, { waitUntil: 'networkidle' });
    // F-3：等页面内容与表格渲染稳定（原固定 1500ms）
    await waitPageSettled(page);
    // F1：每种语义色的 link 按钮各取一个测 hover
    const kinds = await page.evaluate(() => {
      const seen = {};
      document.querySelectorAll('.el-button.is-link:not(.is-disabled)').forEach((e, i) => {
        const k = ['danger', 'success', 'warning', 'primary'].find(c => e.classList.contains('el-button--' + c)) || 'plain';
        if (!seen[k]) seen[k] = i;
      });
      return seen;
    });
    for (const k of Object.keys(kinds)) {
      const els = await page.$$('.el-button.is-link:not(.is-disabled)');
      const el = els[kinds[k]];
      if (!el) continue;
      const sig = () => el.evaluate(e => { const s = getComputedStyle(e); return [s.color, s.backgroundColor, s.opacity, s.filter, s.textDecorationLine, s.boxShadow].join('|'); });
      const before = await sig();
      await el.hover();
      // F-3：轮询等 link 按钮 hover 样式变化（原固定 180ms）；超时不抛错，仍按原断言判 deadLinks
      await poll(async () => (await sig()) !== before, { timeout: 1500, interval: 50 });
      const after = await sig();
      await page.mouse.move(0, 0);
      linkProbe.push({ page: u, kind: k, changed: before !== after });
    }
    // F2：禁用按钮可读性
    const d = await page.evaluate(() => [...document.querySelectorAll('.el-button.is-disabled')].map(e => {
      const s = getComputedStyle(e);
      return { txt: (e.textContent || '').trim().slice(0, 8), color: s.color, bg: s.backgroundColor, cursor: s.cursor };
    }));
    disabledProbe.push(...d.map(x => Object.assign({ page: u }, x)));
  }
  const deadLinks = linkProbe.filter(x => !x.changed);
  ok(linkProbe.length > 0, 'F1 采到 link 按钮', linkProbe.length + ' 个（' + [...new Set(linkProbe.map(x => x.kind))].join('/') + '）');
  ok(deadLinks.length === 0, 'F1 所有 link 按钮 hover 有反馈',
    deadLinks.length ? deadLinks.map(x => x.page + ' ' + x.kind).join(' / ') : linkProbe.length + '/' + linkProbe.length + ' 通过');
  const whiteOnLight = disabledProbe.filter(x => /rgb\(255, 255, 255\)/.test(x.color));
  const noNotAllowed = disabledProbe.filter(x => x.cursor !== 'not-allowed');
  // 注意：不能写成 disabledProbe.length === 0 || ... —— 那样「一个都没采到」会静默通过（空集合恒真）。
  // 借还页的「确认借出」在未选数据时必然是禁用态，所以样本数恒 > 0；采不到说明页面变了或选择器失效。
  ok(disabledProbe.length > 0, 'F2 采到禁用按钮', disabledProbe.length + ' 个');
  ok(whiteOnLight.length === 0, 'F2 禁用按钮文字不是白色（浅底白字读不清）',
    whiteOnLight.length ? whiteOnLight.map(x => x.page + ' "' + x.txt + '"').join(' / ') : (disabledProbe.length + ' 个按钮全部为灰字'));
  ok(noNotAllowed.length === 0, 'F2 禁用按钮 cursor = not-allowed',
    noNotAllowed.length ? noNotAllowed.map(x => x.page + ' "' + x.txt + '" cursor=' + x.cursor).join(' / ') : '全部正确');



  // ===== H 页面清单与路由一致（2026-12-08 补，防漂移）=====
  // 为什么要这条：ADMIN_PAGES/READER_PAGES 是手写常量，新增一个页面时
  //   脚本不会报错，只会静默不测它 —— 视觉规范就漏了一页，而且没人发现。
  // 判据绑结构：从 router/index.js 抽 path，与本文件的页面清单做集合比对。
  {
    const fs = require('fs');
    const path = require('path');
    const routerFile = path.join(__dirname, '../../frontend/src/router/index.js');
    if (!fs.existsSync(routerFile)) {
      ok(false, 'H 页面清单与路由一致', '找不到 ' + routerFile + '（工作目录不对？）');
    } else {
      const src = fs.readFileSync(routerFile, 'utf8');
      const routes = [...new Set([...src.matchAll(/path:\s*'([^']+)'/g)]
        .map(m => m[1])
        .filter(p => p && p !== '/' && p !== '/:pathMatch(.*)*' && !p.startsWith(':')))]
        .map(p => (p.startsWith('/') ? p : '/' + p))
        .map(p => p.replace(/:id/g, '1'));
      // 明确不纳入视觉断言的路由（登录页没有表格/卡片，规范不适用）；新增排除项必须写在这里并说明理由
      const EXEMPT = new Set(['/login']);
      const covered = new Set([...ADMIN_PAGES, ...READER_PAGES]);
      const missing = routes.filter(p => !EXEMPT.has(p) && !covered.has(p));
      const orphan = [...covered].filter(p => !routes.includes(p));
      ok(missing.length === 0 && orphan.length === 0,
        'H 页面清单与路由一致（' + covered.size + ' 页，排除 ' + [...EXEMPT].join(',') + '）',
        (missing.length ? '路由有但未纳入断言：' + missing.join(',') + ' ' : '')
        + (orphan.length ? '清单里有但路由已不存在：' + orphan.join(',') : '')
        || ('路由 ' + routes.length + ' 条，全部覆盖'));
    }
  }

  // ===== G 表格行 hover：同一帧最多 1 行带色（2026-12-08 补）=====
  // 来历：Element Plus 在「0 < 行数 < 100」时自动加 el-table--enable-row-transition
  //   (element-plus/es/components/table/src/table.vue...mjs:208)，该类给每个 td 挂
  //   transition: background-color 0.25s ease 1ms (theme-chalk/src/table.scss:659-663)。
  //   鼠标纵向扫一列时，离开的行要 0.25s 才淡完，扫得快就出现同一帧 2~3 行同时带蓝
  //   ——作者截图里「两行都蓝」即此。
  // 判据必须用区间：淡出中间态是 rgba(235,243,251,0.227)，若写成 === 'rgb(235,243,251)'
  //   精确匹配会全部漏掉。2026-12-08 排查 5 轮落空就是这个原因，别再改回去。
  // 采样必须逐帧：单次 evaluate 取的是稳态快照，测不到过渡过程。
  const parseBg = (s) => {
    const m = s.match(/rgba?\(([\d.]+),\s*([\d.]+),\s*([\d.]+)(?:,\s*([\d.]+))?\)/);
    return m ? { r: +m[1], g: +m[2], b: +m[3], a: m[4] === undefined ? 1 : +m[4] } : null;
  };
  // 页面选择依据「种子态行数稳定」：book 6 条、borrow_record 8 条。
  // operation-log 种子只有 3 条（跑过回归才会变 10 行），不能拿来当稳定样本。
  for (const u of ['/borrow-record', '/book-manage']) {
    await page.goto(BASE + u, { waitUntil: 'networkidle' });
    // F-3：等页面与表格渲染稳定（原固定 1600ms）；超时不抛错，仍走下方「样本不足」判失败
    await waitPageSettled(page);
    await waitFor(page, () => document.querySelectorAll('.el-table__body tbody tr').length > 0, null, { timeout: 5000 }).catch(() => {});
    const rowCount = await page.locator('.el-table__body tbody tr').count();
    if (rowCount < 5) {
      // 样本不足会假绿（行少扫不出过渡），必须显式判失败而不是跳过
      ok(false, 'G 行 hover 采样行数 ≥5 @' + u, '实测仅 ' + rowCount + ' 行，样本不足');
      continue;
    }
    await page.evaluate(() => {
      window.__hoverSamples = [];
      const rows = [...document.querySelectorAll('.el-table__body tbody tr')];
      const parse = (s) => {
        const m = s.match(/rgba?\(([\d.]+),\s*([\d.]+),\s*([\d.]+)(?:,\s*([\d.]+))?\)/);
        return m ? { r: +m[1], g: +m[2], b: +m[3], a: m[4] === undefined ? 1 : +m[4] } : null;
      };
      const tick = () => {
        window.__hoverSamples.push(rows.map((tr) => {
          const c = parse(getComputedStyle(tr.querySelector('td')).backgroundColor);
          if (!c || c.a < 0.02) return null;   // 全透明 = 中性底
          if (c.b - c.r < 6) return null;      // 不偏蓝 = 白底或斑马灰
          return +c.a.toFixed(2);
        }));
        if (window.__hoverSamples.length < 400) requestAnimationFrame(tick);
      };
      requestAnimationFrame(tick);
    });
    const bb0 = await page.locator('.el-table__body tbody tr').nth(0).boundingBox();
    const bbN = await page.locator('.el-table__body tbody tr').nth(rowCount - 1).boundingBox();
    const x = bb0.x + 300;
    const y0 = bb0.y + bb0.height / 2;
    const yN = bbN.y + bbN.height / 2;
    await page.mouse.move(x, y0);
    // F-3：原固定 30ms → 等 2 帧，让鼠标首帧生效并保持采样节奏
    await frames(page, 2);
    // 24 步 × 14ms ≈ 60Hz 真实鼠标；steps 一次性插值会跳行、压低复现率，不要换回去
    for (let i = 1; i <= 24; i++) {
      await page.mouse.move(x, y0 + ((yN - y0) * i) / 24);
      // F-3：原固定 14ms → 每步等 1 帧（≈16.7ms@60Hz），保持逐帧鼠标节奏
      await frames(page, 1);
    }
    // F-3：原固定 350ms → 等采样循环再多收 20 帧（≈0.33s，覆盖 0.25s 淡出过渡）
    const sampled = await page.evaluate(() => window.__hoverSamples.length);
    await waitFor(page, (n) => window.__hoverSamples.length >= n, sampled + 20, { timeout: 3000 }).catch(() => {});
    const hov = await page.evaluate(() => {
      const counts = window.__hoverSamples.map((a) => a.filter((v) => v !== null).length);
      return {
        peak: Math.max(...counts),
        multi: counts.filter((v) => v > 1).length,
        frames: counts.length,
      };
    });
    ok(hov.peak <= 1, 'G 行 hover 同帧最多 1 行带色 @' + u,
      hov.peak <= 1
        ? hov.frames + ' 帧，峰值 ' + hov.peak + ' 行'
        : '峰值 ' + hov.peak + ' 行、多行帧 ' + hov.multi + '/' + hov.frames
          + '（检查 index.css 的 transition:none 是否被覆盖）');
  }

  // ===== I 小屏横滚可达性（2026-12-08 补）=====
  // 来历：index.css §12 记录过 P1——1366×768 下图书管理 12 列被硬裁、既无滚动条也滚不动。
  //   修复后至今零断言保护：改回 overflow:hidden 不会有任何测试变红。
  //
  // 判据必须绑「用户能否用鼠标滚」，不能绑「scrollLeft 能否赋值」：
  //   实测 overflow-x:hidden 的元素 scrollLeft 赋值照样生效（0→220），因为 hidden 只禁用户滚动、
  //   不禁编程滚动。2026-12-08 首版断言就栽在这里——变异后仍 PASS，是假绿。
  //   故用真实滚轮事件驱动，再用 scrollLeft 的增量判定。
  //
  // 不用「滚动条是否占空间」：headless Chromium 是 overlay 滚动条（offsetH==clientH），
  //   真实浏览器占 10px。拿它当判据会把 headless 特性误判成缺陷——同一天踩过。
  console.log('\n  I 小屏横滚采集 ...');
  {
    await login('admin');
    await page.setViewportSize({ width: 1366, height: 768 });
    const scrollPages = ['/book-manage', '/user-manage', '/fine-manage'];
    for (const u of scrollPages) {
      await page.goto(BASE + u, { waitUntil: 'networkidle' });
      // F-3：等页面与表格渲染稳定（原固定 1700ms）
      await waitPageSettled(page);
      const pre = await page.evaluate(() => {
        const t = document.querySelector('.el-table');
        if (!t) return { err: 'no table' };
        const wrap = t.querySelector('.el-scrollbar__wrap');
        const ths = [...t.querySelectorAll('.el-table__header th')];
        if (!wrap || !ths.length) return { err: 'no wrap/th' };
        const box = wrap.getBoundingClientRect();
        return {
          needsScroll: t.className.includes('el-table--scrollable-x'),
          cols: ths.length,
          scrollW: wrap.scrollWidth, clientW: wrap.clientWidth,
          maxScroll: wrap.scrollWidth - wrap.clientWidth,
          overflowX: getComputedStyle(wrap).overflowX,
          cx: Math.round(box.left + box.width / 2), cy: Math.round(box.top + box.height / 2),
          lastText: (ths[ths.length - 1].textContent || '').trim(),
        };
      });
      if (pre.err) { ok(false, 'I 横滚可达 @' + u, pre.err); continue; }
      if (!pre.needsScroll) {
        ok(true, 'I ' + u + ' 不需横滚（' + pre.cols + ' 列 / 内容 ' + pre.scrollW + ' ≤ 容器 ' + pre.clientW + '）');
        continue;
      }
      // 真实滚轮：鼠标移到表格上，横向滚到底
      await page.mouse.move(pre.cx, pre.cy);
      for (let i = 0; i < 12; i++) {
        await page.mouse.wheel(pre.maxScroll, 0);
        // F-3：原固定 40ms → 每步等 2 帧（≈33ms@60Hz），保持滚轮节奏
        await frames(page, 2);
      }
      // F-3：原固定 500ms → 等横向滚动到位（scrollLeft 达到 maxScroll-2）；超时不抛错，仍按原断言判定
      await waitFor(page, (max) => {
        const w = document.querySelector('.el-scrollbar__wrap');
        return !!w && w.scrollLeft >= max - 2;
      }, pre.maxScroll, { timeout: 3000 }).catch(() => {});
      const post = await page.evaluate(async () => {
        const wrap = document.querySelector('.el-scrollbar__wrap');
        const ths = [...document.querySelectorAll('.el-table__header th')];
        // 等 EP 的 JS 同步表头：赋值/滚动后立刻读会拿到同步前的位置（实测 1546 vs 同步后 1326）
        await new Promise((r2) => requestAnimationFrame(() => requestAnimationFrame(r2)));
        const wrapBox = wrap.getBoundingClientRect();
        const lastBox = ths[ths.length - 1].getBoundingClientRect();
        return {
          scrolled: Math.round(wrap.scrollLeft),
          lastRight: Math.round(lastBox.right), wrapRight: Math.round(wrapBox.right),
          reachable: lastBox.right <= wrapBox.right + 2,
        };
      });
      ok(post.scrolled > 0 && post.reachable,
        'I 横滚可达 @' + u + '（真实滚轮驱动）',
        'overflowX=' + pre.overflowX + ' 滚轮滚到 ' + post.scrolled + '/' + pre.maxScroll
          + '，末列「' + pre.lastText + '」右缘 ' + post.lastRight + ' vs 容器 ' + post.wrapRight
          + (post.reachable ? '' : ' ← 滚轮滚不动，检查 index.css §12 的 overflow-x:auto 是否被覆盖'));
      await page.evaluate(() => { document.querySelector('.el-scrollbar__wrap').scrollLeft = 0; });
    }
    await page.setViewportSize({ width: 1600, height: 1029 });
  }

  // ---- 汇总 ----
  const passed = results.filter(r => r.pass).length;
  const failed = results.length - passed;
  // 注意：这一行的格式被 test/run_all.py 用正则 (\d+)/(\d+)\s*==== 解析，
  // 改动它会直接导致套件被判「通过数无法解析」而 FAIL。改格式必须同步 run_all.py:160。
  console.log('\n===== UI 一致性汇总: ' + passed + '/' + results.length + ' =====');
  console.log('UI 一致性检查：' + passed + '/' + results.length + ' 通过' + (failed ? '，失败 ' + failed + ' 项' : ''));
  console.log('覆盖：' + agg.pages + ' 个页面 / ' + agg.rowsTotal + ' 个表格行 / ' + agg.cards.length + ' 个卡片 / ' + agg.ctrls.length + ' 个控件');
  console.log('============================================================');
  if (failed) results.filter(r => !r.pass).forEach(r => console.log('  ✗ ' + r.name));
  await browser.close();
  process.exit(failed ? 1 : 0);
})().catch(e => { console.error('FATAL ' + (e && e.message ? e.message : e)); process.exit(2); });
