// 2026-10-24 R3 缺口补齐验证：管理员端封面能力 + 补扫通知按钮（临时脚本，不计入 19 套件）
const { chromium } = require('playwright');
const { waitFor } = require('./wait_helpers');
const BASE = 'http://localhost:5173';
const results = [];
const pass = (name, cond, detail) => {
  results.push({ name, pass: !!cond });
  console.log('[' + (cond ? 'PASS' : 'FAIL') + '] ' + name + ' ' + (detail || ''));
};
async function loginRole(page, tid) {
  await page.evaluate(() => localStorage.clear()).catch(() => {});
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.click('[data-testid="' + tid + '"]');
  await page.waitForURL((u) => !u.pathname.endsWith('/login'), { timeout: 10000 });
  // F-3：等登录后布局壳（侧栏菜单 + 主内容区）渲染完成（原固定 700ms）
  await waitFor(page, () => {
    const main = document.querySelector('.el-main');
    return !!main && (main.textContent || '').trim().length > 5 &&
      document.querySelectorAll('.el-menu-item').length > 0;
  }, null, { timeout: 8000 }).catch(() => {});
}
(async () => {
  const browser = await chromium.launch({ args: ['--host-resolver-rules=MAP localhost 127.0.0.1'] });
  const page = await browser.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  const consoleErrs = [];
  page.on('console', (m) => { if (m.type() === 'error') consoleErrs.push(m.text()); });
  // 1) 馆员端：图书档案管理
  await loginRole(page, 'quick-login-librarian');
  await page.goto(BASE + '/book-manage', { waitUntil: 'domcontentloaded' });
  // F-3：等图书表格加载完成（封面列表头与数据行封面出现；原固定 1200ms）
  await page.waitForSelector('.el-table__header th:has-text("封面")', { timeout: 10000 }).catch(() => {});
  await page.waitForSelector('.el-table__body .book-cover', { timeout: 10000 }).catch(() => {});
  const hasCoverCol = await page.locator('.el-table__header th:has-text("封面")').count();
  pass('B1 列表出现封面列', hasCoverCol >= 1, 'th count=' + hasCoverCol);
  const coverCells = await page.locator('.el-table__body .book-cover').count();
  pass('B2 列表渲染出封面缩略图', coverCells >= 1, 'book-cover count=' + coverCells);
  await page.locator('.el-button:has-text("新增图书")').first().click();
  // F-3：等新增弹窗打开并渲染封面编辑区（原固定 800ms）
  await page.locator('.el-dialog:visible').first().waitFor({ state: 'visible', timeout: 8000 }).catch(() => {});
  await page.locator('.el-dialog .cover-editor').waitFor({ state: 'visible', timeout: 8000 }).catch(() => {});
  const dlg = page.locator('.el-dialog:visible').first();
  const hasCoverItem = await dlg.locator('.el-form-item:has(.cover-editor)').count();
  pass('B3 新增弹窗有封面地址字段', hasCoverItem >= 1, 'count=' + hasCoverItem);
  const coverItem = dlg.locator('.el-form-item:has(.cover-editor)');
  const input = coverItem.locator('.cover-url input').first();
  await input.fill('/covers/9787111544937.jpg');
  // F-3：等封面预览切到新地址并真正加载成功（原固定 1000ms）
  await waitFor(page, () => {
    const img = document.querySelector('.el-dialog .cover-editor .book-cover__img');
    return !!img && img.complete && img.naturalWidth > 0 &&
      (img.getAttribute('src') || '').includes('/covers/9787111544937.jpg');
  }, null, { timeout: 5000 }).catch(() => {});
  const b4src = (await coverItem.locator('.book-cover__img').getAttribute('src').catch(() => '')) || '';
  pass('B4 填真实图片地址 → 预览出真图', b4src.includes('/covers/9787111544937.jpg'), 'src=' + b4src);
  await input.fill('/upload/not-exist-xyz.jpg');
  // F-3：等坏图加载失败并降级为生成封面（原固定 1500ms）
  await page.locator('.el-dialog .cover-editor .book-cover__fallback').waitFor({ state: 'visible', timeout: 8000 }).catch(() => {});
  const fb = await coverItem.locator('.book-cover__fallback').count();
  pass('B5 填坏地址 → 降级为生成封面（不显示坏图）', fb >= 1, 'fallback=' + fb);
  const warn = await coverItem.locator('.cover-tip--warn:has-text("该地址加载不出来")').count();
  pass('B6 坏地址出现「已回退」提示（管理员不再误以为生效）', warn >= 1, 'warn=' + warn);
  await input.fill('/covers/9787111407010.jpg');
  // F-3：等改回可用地址后重新出图（加载成功）且回退提示消失（原固定 1500ms）
  await waitFor(page, () => {
    const editor = document.querySelector('.el-dialog .cover-editor');
    if (!editor) return false;
    const warn = editor.querySelector('.cover-tip--warn');
    const img = editor.querySelector('.book-cover__img');
    return !warn && !!img && img.complete && img.naturalWidth > 0 &&
      (img.getAttribute('src') || '').includes('/covers/9787111407010.jpg');
  }, null, { timeout: 8000 }).catch(() => {});
  const warn2 = await coverItem.locator('.cover-tip--warn:has-text("该地址加载不出来")').count();
  const img2 = (await coverItem.locator('.book-cover__img').getAttribute('src').catch(() => '')) || '';
  pass('B7 改回可用地址 → 提示消失并重新出图（watch 修正生效）',
    warn2 === 0 && img2.includes('9787111407010'), 'warn=' + warn2 + ' src=' + img2);
  await page.locator('.el-dialog:visible .el-button:has-text("取消")').first().click().catch(() => {});
  // F-3：等新增弹窗关闭隐藏（原固定 400ms）
  await page.locator('.el-dialog .cover-editor').waitFor({ state: 'hidden', timeout: 5000 }).catch(() => {});
  // 2) 管理员端：数据总览
  await loginRole(page, 'quick-login-admin');
  await page.goto(BASE + '/dashboard', { waitUntil: 'domcontentloaded' });
  // F-3：等数据总览渲染出「补扫通知」按钮（原固定 1500ms）
  await page.locator('.el-button:has-text("补扫通知")').first().waitFor({ state: 'visible', timeout: 10000 }).catch(() => {});
  const scanBtn = await page.locator('.el-button:has-text("补扫通知")').count();
  pass('A1 数据总览出现补扫通知按钮', scanBtn >= 1, 'count=' + scanBtn);
  let clicked = false;
  if (scanBtn >= 1) {
    await page.locator('.el-button:has-text("补扫通知")').first().click();
    clicked = true;
    // F-3：等补扫接口返回并出现「补扫完成」提示（原固定 2500ms）
    await waitFor(page, () => {
      const ms = [...document.querySelectorAll('.el-message')];
      return ms.some((m) => (m.textContent || '').includes('补扫完成'));
    }, null, { timeout: 10000 }).catch(() => {});
  }
  pass('A2 点击补扫通知无异常', clicked && errors.length === 0, 'pageerrors=' + errors.length);
  pass('A3 全程无 JS 运行时错误', errors.length === 0, errors.slice(0, 2).join(' | ').slice(0, 160));
  const realConsole = consoleErrs.filter((t) => !/favicon|ResizeObserver|Download the Vue Devtools/i.test(t));
  pass('A4 全程无控制台错误（已滤 frameware 噪声）', realConsole.length === 0, realConsole.slice(0, 2).join(' | ').slice(0, 160));
  await browser.close();
  const bad = results.filter((r) => !r.pass);
  console.log('---');
  console.log('合计 ' + results.length + ' 项，通过 ' + (results.length - bad.length) + '，失败 ' + bad.length);
  process.exit(bad.length ? 1 : 0);
})();