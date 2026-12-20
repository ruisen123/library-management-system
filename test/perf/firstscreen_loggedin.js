#!/usr/bin/env node
// -*- coding: utf-8 -*-
/**
 * 登录后常规页面首屏补测（2026-12-20 结构性修订用）
 * - 生产构建（frontend/dist）经静态服务器 + /api 代理提供；
 * - 通过后端 /auth/login 取测试账号令牌，addInitScript 注入 localStorage(token,user)；
 * - 测 FCP / LCP / TTFB / DCL / load 与 data_ready_ms（主数据区渲染完成的 performance.now()）；
 * - 冷缓存：每样本全新 browser context；热缓存：同 context 预热一次后 reload；
 * - 输出 summary.json / summary.md 到 --out。
 */
'use strict';
const fs = require('fs');
const path = require('path');
const ROOT = path.resolve(__dirname, '..', '..');
const { chromium } = require(path.join(ROOT, 'test', 'browser', 'node_modules', 'playwright'));

function arg(name, def) {
  const i = process.argv.indexOf('--' + name);
  return i >= 0 && i + 1 < process.argv.length ? process.argv[i + 1] : def;
}

if (process.argv.includes('--help') || process.argv.includes('-h')) {
  console.log([
    '用法：node test/perf/firstscreen_loggedin.js [选项]',
    '',
    'LibMS 登录后常规页面首屏测量（管理员数据总览 /dashboard、读者找书页 /book-search；headless Chromium）',
    '',
    '前置：后端连接专用压测库 library_db_perf（M 档造数）；前端已 npm run build，并由静态服务器 + /api 反向代理提供。',
    '可用 .workbuddy 归档中的临时 serve_proxy.js（静态服务 + /api 代理）或 Nginx 同口径提供。',
    '',
    '选项：',
    '  --base-url <URL>  前端地址（默认 http://127.0.0.1:4173）',
    '  --api-url <URL>   后端 API 地址（默认 http://127.0.0.1:8080）',
    '  --runs <N>        冷/热每种缓存口径的采样次数（正整数，默认 5）',
    '  --out <DIR>       输出目录（默认 <项目根>/test/artifacts/firstscreen_loggedin_<YYYYMMDD_HHMMSS>/）',
    '  --password <PWD>  演示/压测种子账号口令（默认 123456；admin 与 perf_reader_0001）',
    '  --help, -h        打印本帮助并退出 0',
    '',
    '口径：冷缓存=每样本全新 context；热缓存=同 context 预热后 reload；data_ready_ms=导航开始到主数据区渲染完成。',
  ].join('\n'));
  process.exit(0);
}
if (!Number.isInteger(parseInt(arg('runs', '5'), 10)) || parseInt(arg('runs', '5'), 10) < 1) {
  console.error('--runs 必须为正整数'); process.exit(2);
}
const STAMP = (() => { const d = new Date(); const p = (n) => String(n).padStart(2, '0');
  return d.getFullYear() + p(d.getMonth() + 1) + p(d.getDate()) + '_' + p(d.getHours()) + p(d.getMinutes()) + p(d.getSeconds()); })();
const BASE_URL = arg('base-url', 'http://127.0.0.1:4173').replace(/\/$/, '');
const API_URL = arg('api-url', 'http://127.0.0.1:8080').replace(/\/$/, '');
const RUNS = parseInt(arg('runs', '5'), 10);
const OUT = arg('out', path.join(ROOT, 'test', 'artifacts', 'firstscreen_loggedin_' + STAMP));
const PASSWORD = arg('password', '123456');
const VIEWPORT = { width: 1440, height: 900 };
const LCP_STABLE_MS = 1000, LCP_MAX_WAIT_MS = 6000, LCP_POLL_MS = 200;

const PAGE_SPECS = [
  {
    id: 'dashboard', label: '管理员数据总览', path: '/dashboard', role: 'ADMIN',
    username: 'admin',
    readyExpr: () => {
      const page = document.querySelector('.dashboard-page');
      if (!page) return false;
      if (page.querySelector(':scope > .el-loading-mask')) return false;
      return document.querySelectorAll('.stat-card .stat-num').length >= 5 &&
        Array.from(document.querySelectorAll('.stat-card .stat-num')).every(e => e.textContent.trim() !== '');
    },
    readyDesc: '统计卡片 5 张已渲染、根 v-loading 遮罩消失（/stats/overview、trend、pie、top 全部返回且图表已渲染）',
  },
  {
    id: 'book-search', label: '读者找书页', path: '/book-search', role: 'READER',
    username: 'perf_reader_0001',
    readyExpr: () => {
      const page = document.querySelector('.booksearch-page');
      if (!page) return false;
      if (page.querySelector(':scope > .el-loading-mask')) return false;
      return document.querySelectorAll('[data-testid="book-card"]').length >= 1;
    },
    readyDesc: '首屏图书卡片已渲染、根 v-loading 遮罩消失（GET /books 第一页返回并完成渲染）',
  },
];

const METRIC_KEYS = ['fcp_ms', 'lcp_ms', 'ttfb_ms', 'domcontentloaded_ms', 'load_ms', 'data_ready_ms'];
const METRIC_LABELS = { fcp_ms: 'FCP', lcp_ms: 'LCP', ttfb_ms: 'TTFB', domcontentloaded_ms: 'DOMContentLoaded', load_ms: 'load', data_ready_ms: '数据就绪（含数据加载）' };
const round1 = (v) => typeof v === 'number' && Number.isFinite(v) ? Math.round(v * 10) / 10 : null;
const median = (arr) => { if (!arr.length) return null; const a = arr.slice().sort((x, y) => x - y); const m = Math.floor(a.length / 2); return a.length % 2 ? a[m] : (a[m - 1] + a[m]) / 2; };
const maxOf = (arr) => arr.length ? arr.reduce((m, v) => v > m ? v : m, arr[0]) : null;

function lcpInitScript() {
  window.__libmsLcp = null;
  try {
    const po = new PerformanceObserver((list) => {
      const es = list.getEntries(); if (!es || !es.length) return;
      const e = es[es.length - 1];
      let el = null;
      try {
        if (e.element) {
          const tag = e.element.tagName ? String(e.element.tagName).toLowerCase() : '';
          const id = e.element.id ? '#' + e.element.id : '';
          let cls = '';
          if (e.element.className && typeof e.element.className === 'string') {
            const parts = e.element.className.trim().split(/\s+/).filter(Boolean).slice(0, 3);
            if (parts.length) cls = '.' + parts.join('.');
          }
          el = tag + id + cls;
        }
      } catch (_) { el = null; }
      window.__libmsLcp = { time: typeof e.startTime === 'number' ? e.startTime : null, size: e.size ?? null, element: el, url: e.url || null };
    });
    po.observe({ type: 'largest-contentful-paint', buffered: true });
  } catch (_) { window.__libmsLcp = null; }
}

async function waitForLcp(page) {
  const start = Date.now(); let lastTime = null, lastChange = Date.now(), current = null;
  while (Date.now() - start < LCP_MAX_WAIT_MS) {
    let snap = null;
    try { snap = await page.evaluate(() => window.__libmsLcp || null); } catch (_) {}
    if (snap && typeof snap.time === 'number' && Number.isFinite(snap.time)) {
      if (lastTime === null || snap.time !== lastTime) { lastTime = snap.time; lastChange = Date.now(); }
      current = snap;
      if (Date.now() - lastChange >= LCP_STABLE_MS) break;
    }
    await new Promise((r) => setTimeout(r, LCP_POLL_MS));
  }
  try { const snap = await page.evaluate(() => window.__libmsLcp || null); if (snap && typeof snap.time === 'number' && Number.isFinite(snap.time)) current = snap; } catch (_) {}
  return current;
}

async function readSample(page, spec, counters) {
  const sample = { ok: false, error: null, fcp_ms: null, lcp_ms: null, ttfb_ms: null, domcontentloaded_ms: null, load_ms: null, data_ready_ms: null, lcp_element: null, console_errors: 0, page_errors: 0 };
  try {
    await page.goto(BASE_URL + spec.path, { waitUntil: 'load', timeout: 30000 });
    await page.waitForFunction(spec.readyExpr, { timeout: 15000 });
    await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
    const dataReady = await page.evaluate(() => performance.now());
    await waitForLcp(page);
    const raw = await page.evaluate(() => {
      const out = { fcp_ms: null, lcp_ms: null, ttfb_ms: null, domcontentloaded_ms: null, load_ms: null, lcp_element: null };
      const paints = performance.getEntriesByType('paint') || [];
      for (const p of paints) { if (p && p.name === 'first-contentful-paint') { out.fcp_ms = p.startTime; break; } }
      const lcp = window.__libmsLcp; if (lcp && typeof lcp.time === 'number') { out.lcp_ms = lcp.time; out.lcp_element = lcp.element || null; }
      const nav = (performance.getEntriesByType('navigation') || [])[0];
      if (nav) { out.ttfb_ms = nav.responseStart; out.domcontentloaded_ms = nav.domContentLoadedEventEnd; out.load_ms = nav.loadEventEnd; }
      return out;
    });
    Object.assign(sample, {
      fcp_ms: round1(raw.fcp_ms), lcp_ms: round1(raw.lcp_ms), ttfb_ms: round1(raw.ttfb_ms),
      domcontentloaded_ms: round1(raw.domcontentloaded_ms), load_ms: round1(raw.load_ms),
      data_ready_ms: round1(dataReady), lcp_element: raw.lcp_element,
    });
    sample.ok = true;
  } catch (e) {
    sample.error = (e && e.message ? String(e.message).split('\n')[0] : String(e));
  }
  sample.console_errors = counters.console; sample.page_errors = counters.page;
  return sample;
}

async function measurePage(browser, spec, auth) {
  const result = { id: spec.id, label: spec.label, path: spec.path, role: spec.role, username: spec.username, viewport: VIEWPORT, runs: RUNS, ready_desc: spec.readyDesc, modes: {} };
  for (const mode of ['cold', 'warm']) {
    const samples = [];
    let context = null, page = null, counters = null;
    if (mode === 'cold') {
      for (let i = 0; i < RUNS; i++) {
        context = await browser.newContext({ serviceWorkers: 'block', viewport: VIEWPORT, locale: 'zh-CN' });
        await context.addInitScript(({ tok, usr }) => { localStorage.setItem('token', tok); localStorage.setItem('user', usr); }, { tok: auth.token, usr: JSON.stringify(auth.user) });
        page = await context.newPage();
        counters = { console: 0, page: 0 };
        page.on('console', (m) => { if (m.type() === 'error') counters.console += 1; });
        page.on('pageerror', () => { counters.page += 1; });
        await page.addInitScript(lcpInitScript);
        const s = await readSample(page, spec, counters);
        s.index = i + 1; samples.push(s);
        console.log(`[${spec.id} cold ${i + 1}/${RUNS}]`, JSON.stringify(s));
        await context.close().catch(() => {});
      }
    } else {
      context = await browser.newContext({ serviceWorkers: 'block', viewport: VIEWPORT, locale: 'zh-CN' });
      await context.addInitScript(({ tok, usr }) => { localStorage.setItem('token', tok); localStorage.setItem('user', usr); }, { tok: auth.token, usr: JSON.stringify(auth.user) });
      page = await context.newPage();
      counters = { console: 0, page: 0 };
      page.on('console', (m) => { if (m.type() === 'error') counters.console += 1; });
      page.on('pageerror', () => { counters.page += 1; });
      await page.addInitScript(lcpInitScript);
      // warm-up (not counted)
      await page.goto(BASE_URL + spec.path, { waitUntil: 'load', timeout: 30000 });
      await page.waitForFunction(spec.readyExpr, { timeout: 15000 });
      await waitForLcp(page);
      for (let i = 0; i < RUNS; i++) {
        counters.console = 0; counters.page = 0;
        const s = await readSample(page, spec, counters);
        s.index = i + 1; samples.push(s);
        console.log(`[${spec.id} warm ${i + 1}/${RUNS}]`, JSON.stringify(s));
      }
      await context.close().catch(() => {});
    }
    const summary = { total_samples: samples.length, valid_samples: samples.filter(s => s.ok).length };
    for (const key of METRIC_KEYS) {
      const vals = samples.filter((s) => s.ok && typeof s[key] === 'number' && Number.isFinite(s[key])).map(s => s[key]);
      summary[key] = { n: vals.length, median: round1(median(vals)), max: round1(maxOf(vals)) };
    }
    summary.samples = samples;
    result.modes[mode] = summary;
  }
  return result;
}

async function login(apiUrl, username, password) {
  const res = await fetch(apiUrl + '/auth/login', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ username, password }) });
  const j = await res.json();
  if (!j || j.code !== 200 || !j.data || !j.data.token) throw new Error('login failed for ' + username + ': ' + JSON.stringify(j).slice(0, 200));
  return { token: j.data.token, user: j.data.user };
}

(async () => {
  fs.mkdirSync(OUT, { recursive: true });
  // fetch login for each distinct account
  const accounts = {};
  for (const spec of PAGE_SPECS) {
    if (!accounts[spec.username]) accounts[spec.username] = await login(API_URL, spec.username, PASSWORD);
  }
  const browser = await chromium.launch({ headless: true });
  const version = browser.version();
  const results = [];
  for (const spec of PAGE_SPECS) {
    try {
      const r = await measurePage(browser, spec, accounts[spec.username]);
      results.push(r);
    } catch (e) {
      console.error('PAGE FAILED', spec.id, e.message);
      results.push({ id: spec.id, label: spec.label, path: spec.path, error: e.message });
    }
  }
  await browser.close();
  const summary = {
    tool: 'firstscreen_loggedin', version: '1.0', generated_at: new Date().toISOString(),
    base_url: BASE_URL, api_url: API_URL, chromium_version: version, viewport: VIEWPORT, runs: RUNS,
    data_scale: 'library_db_perf（M 档：约 5,060 册图书、1,938 个用户、约 5 万条借阅记录）',
    notes: [
      '测量对象是登录后的常规页面（管理员数据总览、读者找书页），不是根路径登录页。',
      '数据来源库为专用压测库 library_db_perf（M 档造数），后端连接该库；测量期间只读，不改业务数据。',
      '冷缓存：每个样本全新 browser context（无缓存、无 service worker）；热缓存：同一 context 首次加载预热后 reload。',
      'data_ready_ms：从导航开始到主数据区渲染完成的 performance.now()。dashboard 需 5 张统计卡有值且根 v-loading 遮罩消失（/stats/overview、trend、pie、top 全部返回且图表已渲染）；book-search 需首屏图书卡片出现且根 v-loading 遮罩消失（GET /books 第一页返回并渲染）。',
      'LCP：PerformanceObserver 最新值，load 后等待稳定 1 秒（最长 6 秒）；FCP/TTFB/DCL/load 同 firstscreen.js 口径。',
      '环境为开发机（i5-13500HX/16GB）上的 headless Chromium，生产构建（frontend/dist）经静态服务器 + /api 反向代理到后端；未做网络节流/低端设备模拟；不等于真实低配云主机或真实 Chrome/Edge 的结果。',
      '登录通过后端 /auth/login（admin 与 perf_reader_0001）取令牌，由 addInitScript 注入 localStorage；每个样本不重新登录。'
    ],
    pages: results,
  };
  fs.writeFileSync(path.join(OUT, 'summary.json'), JSON.stringify(summary, null, 2));
  const lines = [];
  lines.push('# LibMS 登录后常规页面首屏补测（firstscreen_loggedin）', '');
  lines.push('- 生成时间：' + summary.generated_at);
  lines.push('- 测试对象：' + summary.pages.map(p => p.label + '（' + p.path + '，' + p.username + '）').join('；'));
  lines.push('- 基础 URL：' + BASE_URL + '；API：' + API_URL);
  lines.push('- 浏览器：Chromium ' + version + '（headless）；视口 1440×900；采样 ' + RUNS + ' 次/种缓存口径');
  lines.push('- 数据：' + summary.data_scale);
  lines.push('');
  for (const p of summary.pages) {
    lines.push('## ' + p.label + '（' + p.path + '）', '');
    if (p.error) { lines.push('- **ERROR**：' + p.error, ''); continue; }
    lines.push('- 就绪口径：' + p.ready_desc);
    lines.push('');
    lines.push('| 缓存 | 有效 | 指标 | 中位(ms) | 最大(ms) |');
    lines.push('|---|---:|---|---:|---:|');
    for (const mode of ['cold', 'warm']) {
      const m = p.modes[mode];
      for (const key of METRIC_KEYS) lines.push('| ' + (mode === 'cold' ? '冷' : '热') + ' | ' + m.valid_samples + '/' + m.total_samples + ' | ' + METRIC_LABELS[key] + ' | ' + (m[key].median ?? '—') + ' | ' + (m[key].max ?? '—') + ' |');
    }
    lines.push('');
  }
  lines.push('## 口径与限制', '');
  for (const n of summary.notes) lines.push('- ' + n);
  fs.writeFileSync(path.join(OUT, 'summary.md'), lines.join('\n') + '\n');
  console.log('SUMMARY ->', path.join(OUT, 'summary.md'));
  const failed = results.some(p => p.error || !p.modes || p.modes.cold.valid_samples === 0 || p.modes.warm.valid_samples === 0);
  process.exit(failed ? 1 : 0);
})();
