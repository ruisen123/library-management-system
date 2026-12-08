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
//   B 行内中心线    同一行内控件文字与正文文字的中心线差 ≤0.5px；单元格盒中心极差 ≤0.5px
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

const ADMIN_PAGES = ['/dashboard', '/user-manage', '/category-manage', '/publisher-manage', '/notice-manage',
  '/operation-log', '/rule-config', '/book-manage', '/borrow-record', '/fine-manage', '/borrow-handle', '/profile'];
const READER_PAGES = ['/book-search', '/my-borrow', '/notifications', '/book-detail/1', '/profile'];
const BASE = 'http://localhost:5173';

const results = [];
const ok = (cond, name, detail) => { results.push({ pass: !!cond, name }); console.log((cond ? '  [PASS] ' : '  [FAIL] ') + name + (detail ? '  ' + detail : '')); };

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
    await page.waitForTimeout(1800);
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
        return {
          cellCy: cr.top + cr.height / 2, cellH: cr.height,
          textCy: t ? (t.top + t.bottom) / 2 : null,
          hasCtrl: !!ctrl,
          ctrlCy: ct ? (ct.top + ct.bottom) / 2 : null,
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
    worstCellRange: 0, worstCtrlOffset: 0, cellIssue: '', ctrlIssue: '',
    rowHeightIssues: [], pages: 0,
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
      }
    });
    if (d.rowHeights.length > 1) agg.rowHeightIssues.push(url + ' ' + JSON.stringify(d.rowHeights));
  };

  const walk = async (pages) => {
    for (const u of pages) {
      await page.goto(BASE + u, { waitUntil: 'networkidle' });
      await page.waitForTimeout(1700);
      merge(await collect(), u);
      // 卡片 hover（每页第一个）
      const card = await page.$('.libms-card');
      if (card) {
        const before = await card.evaluate(e => getComputedStyle(e).boxShadow);
        await card.hover();
        await page.waitForTimeout(200);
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
  ok(agg.worstCtrlOffset <= 0.5, 'B 控件文字与正文中心线差 ≤0.5px', '实测最大 ' + agg.worstCtrlOffset.toFixed(2) + 'px @ ' + agg.ctrlIssue);

  // C 卡片
  const uniq = (k) => [...new Set(agg.cards.map(c => c[k]))];
  ok(agg.cards.length > 0, 'C 采到卡片', agg.cards.length + ' 个');
  ok(uniq('radius').length === 1, 'C 卡片圆角唯一', JSON.stringify(uniq('radius')));
  ok(uniq('pad').length === 1, 'C 卡片内边距唯一', JSON.stringify(uniq('pad')));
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
  ok(agg.rowHeightIssues.length === 0, 'E 每页行高唯一', agg.rowHeightIssues.length ? agg.rowHeightIssues.join(' | ') : '');

  // ===== F 交互反馈（2026-12-08 第二轮体检补：这两条曾被全局规则压平/视觉不可读） =====
  console.log('\n  F 交互反馈采集 ...');
  await login('admin');
  const linkProbe = [];
  const disabledProbe = [];
  // 借还页必须有：未选读者/图书时「确认借出」是禁用态，是 F2 的唯一稳定样本来源
  for (const u of ['/user-manage', '/book-manage', '/notice-manage', '/fine-manage', '/borrow-handle']) {
    await page.goto(BASE + u, { waitUntil: 'networkidle' });
    await page.waitForTimeout(1500);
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
      await page.waitForTimeout(180);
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

  // ---- 汇总 ----
  const passed = results.filter(r => r.pass).length;
  const failed = results.length - passed;
  console.log('\n============================================================');
  console.log('UI 一致性检查：' + passed + '/' + results.length + ' 通过' + (failed ? '，失败 ' + failed + ' 项' : ''));
  console.log('覆盖：' + agg.pages + ' 个页面 / ' + agg.rowsTotal + ' 个表格行 / ' + agg.cards.length + ' 个卡片 / ' + agg.ctrls.length + ' 个控件');
  console.log('============================================================');
  if (failed) results.filter(r => !r.pass).forEach(r => console.log('  ✗ ' + r.name));
  await browser.close();
  process.exit(failed ? 1 : 0);
})().catch(e => { console.error('FATAL ' + (e && e.message ? e.message : e)); process.exit(2); });
