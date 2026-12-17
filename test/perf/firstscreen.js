#!/usr/bin/env node
// -*- coding: utf-8 -*-
/**
 * LibMS 首屏测量工具（test/perf/firstscreen.js）
 *
 * 独立脚本（不接进 run_perf.py）：用 headless Chromium 测量生产构建页面的
 * FCP / LCP / TTFB / DOMContentLoaded / load，冷缓存与热缓存分开采样，输出
 * summary.json 与 summary.md。
 *
 * 用法：
 *   node test/perf/firstscreen.js --url http://127.0.0.1:4173/ --runs 5
 *   node test/perf/firstscreen.js --help
 *
 * 前置：
 *   - 前端已 npm run build，并用静态服务器 / vite preview / Nginx 提供产物
 *     （默认 http://127.0.0.1:4173/；不测开发服务器 5173）
 *   - Playwright 位于 test/browser/node_modules/playwright（项目既有依赖，不新增）
 *
 * 退出码：0 成功；1 数据不足（某口径零有效样本或指标全缺）；2 参数错误或页面导航失败。
 */
'use strict';

const fs = require('fs');
const path = require('path');

const TOOL_NAME = 'libms-firstscreen';
const TOOL_VERSION = '1.0';
const PROJECT_ROOT = path.resolve(__dirname, '..', '..');
const PLAYWRIGHT_PATH = path.join(__dirname, '..', 'browser', 'node_modules', 'playwright');
const DEFAULT_URL = 'http://127.0.0.1:4173/';
const DEFAULT_RUNS = 5;
const GOTO_TIMEOUT_MS = 30000;
const LCP_STABLE_MS = 1000;
const LCP_MAX_WAIT_MS = 6000;
const LCP_POLL_MS = 200;

const METRIC_KEYS = ['fcp_ms', 'lcp_ms', 'ttfb_ms', 'domcontentloaded_ms', 'load_ms'];
const METRIC_LABELS = {
  fcp_ms: 'FCP',
  lcp_ms: 'LCP',
  ttfb_ms: 'TTFB',
  domcontentloaded_ms: 'DOMContentLoaded',
  load_ms: 'load',
};
const LIMITATIONS = [
  'headless Chromium 的 LCP 与真实 Chrome/Edge 可能有差异',
  '未做网络节流/低端设备模拟',
  '测量对象为生产构建（npm run build 产物）经静态服务器 / vite preview / Nginx 提供的页面，不测开发服务器 5173',
  '样本数少时中位数只代表本次测量，无环境档位含义',
  '缺值（null）不参与统计，各指标有效样本数可能小于采样次数',
];

function usageText() {
  return [
    '用法：node test/perf/firstscreen.js [选项]',
    '',
    'LibMS 首屏 FCP/LCP 测量（headless Chromium，冷/热缓存分开采样）',
    '',
    '选项：',
    '  --url <URL>    被测页面地址（默认 ' + DEFAULT_URL + '；应为生产构建 + 静态服务，不是开发服务器 5173）',
    '  --runs <N>     每种缓存口径的采样次数（正整数，默认 ' + DEFAULT_RUNS + '）',
    '  --out <DIR>    输出目录（默认 <项目根>/test/artifacts/firstscreen_<YYYYMMDD_HHMMSS>/）',
    '  --help, -h     打印本帮助并退出 0（不启动浏览器）',
    '',
    '口径：',
    '  - 冷缓存（cold）：每个样本使用全新的 browser context（无缓存、无 service worker）',
    '  - 热缓存（warm）：同一 context 首次加载预热（不计入）后，重复 reload N 次采样',
    '  - 指标：FCP（paint first-contentful-paint）、LCP（PerformanceObserver 最新值，load 后等稳定）、',
    '    TTFB / DOMContentLoaded / load（navigation timing 的 responseStart / domContentLoadedEventEnd / loadEventEnd）',
    '  - 输出 summary.json + summary.md 到 --out 目录，并写入 .gitignore（*）',
    '  - 退出码：0 成功；1 数据不足（某口径零有效样本或指标全缺）；2 参数错误或页面导航失败',
  ].join('\n');
}

function parseArgs(argv) {
  if (!argv.length) {
    return { error: '未提供任何参数。请使用 --help 查看用法，或至少指定 --url/--runs/--out 之一。' };
  }
  if (argv.includes('--help') || argv.includes('-h')) {
    return { help: true };
  }
  const opts = { url: DEFAULT_URL, runs: DEFAULT_RUNS, out: null };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    let flag = arg;
    let value = null;
    if (arg.startsWith('--') && arg.includes('=')) {
      const idx = arg.indexOf('=');
      flag = arg.slice(0, idx);
      value = arg.slice(idx + 1);
    }
    if (flag !== '--url' && flag !== '--runs' && flag !== '--out') {
      return { error: '未知参数：' + arg };
    }
    if (value === null) {
      if (i + 1 >= argv.length || argv[i + 1].startsWith('--')) {
        return { error: '参数 ' + flag + ' 缺少取值' };
      }
      value = argv[i + 1];
      i += 1;
    }
    if (value === '') {
      return { error: '参数 ' + flag + ' 取值不能为空' };
    }
    if (flag === '--url') {
      opts.url = value;
    } else if (flag === '--out') {
      opts.out = value;
    } else {
      if (!/^\d+$/.test(value)) {
        return { error: '--runs 必须是正整数（>=1），收到：' + value };
      }
      const n = parseInt(value, 10);
      if (!Number.isSafeInteger(n) || n < 1) {
        return { error: '--runs 必须是正整数（>=1），收到：' + value };
      }
      opts.runs = n;
    }
  }
  try {
    const u = new URL(opts.url);
    if (u.protocol !== 'http:' && u.protocol !== 'https:') {
      return { error: '--url 仅支持 http/https：' + opts.url };
    }
  } catch (e) {
    return { error: '--url 不是合法 URL：' + opts.url };
  }
  return opts;
}

function pad2(n) {
  return String(n).padStart(2, '0');
}

function stampNow(d) {
  const dt = d || new Date();
  return String(dt.getFullYear()) + pad2(dt.getMonth() + 1) + pad2(dt.getDate()) +
    '_' + pad2(dt.getHours()) + pad2(dt.getMinutes()) + pad2(dt.getSeconds());
}

function round1(v) {
  if (typeof v !== 'number' || !Number.isFinite(v)) return null;
  return Math.round(v * 10) / 10;
}

function median(values) {
  if (!values.length) return null;
  const sorted = values.slice().sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
}

function maxOf(values) {
  if (!values.length) return null;
  return values.reduce((m, v) => (v > m ? v : m), values[0]);
}

function fmtMetric(v) {
  return (typeof v === 'number' && Number.isFinite(v)) ? v.toFixed(1) : '—';
}

/**
 * 注入到页面的 LCP 采集脚本（page.addInitScript）：每次导航重置并重新观察，
 * 记录最新 largest-contentful-paint 条目到 window.__libmsLcp。
 */
function lcpInitScript() {
  window.__libmsLcp = null;
  try {
    const po = new PerformanceObserver((list) => {
      const entries = list.getEntries();
      if (!entries || !entries.length) return;
      const e = entries[entries.length - 1];
      let element = null;
      try {
        if (e.element) {
          const tag = e.element.tagName ? String(e.element.tagName).toLowerCase() : '';
          const id = e.element.id ? '#' + e.element.id : '';
          let cls = '';
          if (e.element.className && typeof e.element.className === 'string') {
            const parts = e.element.className.trim().split(/\s+/).filter(Boolean).slice(0, 3);
            if (parts.length) cls = '.' + parts.join('.');
          }
          element = tag + id + cls;
        }
      } catch (_) {
        element = null;
      }
      window.__libmsLcp = {
        time: typeof e.startTime === 'number' ? e.startTime : null,
        size: typeof e.size === 'number' ? e.size : null,
        renderTime: typeof e.renderTime === 'number' ? e.renderTime : null,
        loadTime: typeof e.loadTime === 'number' ? e.loadTime : null,
        element: element,
        url: e.url || null,
      };
    });
    po.observe({ type: 'largest-contentful-paint', buffered: true });
  } catch (_) {
    window.__libmsLcp = null;
  }
}

function createErrorCounters(page) {
  const counters = { console: 0, page: 0 };
  page.on('console', (m) => {
    if (m.type() === 'error') counters.console += 1;
  });
  page.on('pageerror', () => {
    counters.page += 1;
  });
  return counters;
}

function makeNavError(err, url) {
  const raw = err && err.message ? String(err.message).split('\n')[0] : String(err);
  const e = new Error('无法打开页面 ' + url + '：' + raw);
  e.isNavigationError = true;
  return e;
}

function makeFailedSample(err) {
  return {
    ok: false,
    error: '采样异常：' + (err && err.message ? String(err.message).split('\n')[0] : String(err)),
    fcp_ms: null,
    lcp_ms: null,
    ttfb_ms: null,
    domcontentloaded_ms: null,
    load_ms: null,
    lcp_element: null,
    console_errors: 0,
    page_errors: 0,
  };
}

async function waitForLcp(page) {
  const start = Date.now();
  let lastTime = null;
  let lastChange = Date.now();
  let current = null;
  while (Date.now() - start < LCP_MAX_WAIT_MS) {
    let snap = null;
    try {
      snap = await page.evaluate(() => window.__libmsLcp || null);
    } catch (_) {
      snap = null;
    }
    if (snap && typeof snap.time === 'number' && Number.isFinite(snap.time)) {
      if (lastTime === null || snap.time !== lastTime) {
        lastTime = snap.time;
        lastChange = Date.now();
      }
      current = snap;
      if (Date.now() - lastChange >= LCP_STABLE_MS) break;
    }
    await new Promise((resolve) => setTimeout(resolve, LCP_POLL_MS));
  }
  try {
    const snap = await page.evaluate(() => window.__libmsLcp || null);
    if (snap && typeof snap.time === 'number' && Number.isFinite(snap.time)) current = snap;
  } catch (_) {
    // 保留已读到的 current
  }
  return current;
}

async function readPageMetrics(page) {
  const raw = await page.evaluate(() => {
    const out = {
      fcp_ms: null,
      lcp_ms: null,
      ttfb_ms: null,
      domcontentloaded_ms: null,
      load_ms: null,
      lcp_element: null,
    };
    try {
      const paints = performance.getEntriesByType('paint') || [];
      for (const p of paints) {
        if (p && p.name === 'first-contentful-paint' && typeof p.startTime === 'number') {
          out.fcp_ms = p.startTime;
          break;
        }
      }
    } catch (_) {
      // ignore
    }
    try {
      const lcp = window.__libmsLcp;
      if (lcp && typeof lcp.time === 'number') {
        out.lcp_ms = lcp.time;
        out.lcp_element = lcp.element || null;
      }
    } catch (_) {
      // ignore
    }
    try {
      const nav = (performance.getEntriesByType('navigation') || [])[0];
      if (nav) {
        if (typeof nav.responseStart === 'number') out.ttfb_ms = nav.responseStart;
        if (typeof nav.domContentLoadedEventEnd === 'number') out.domcontentloaded_ms = nav.domContentLoadedEventEnd;
        if (typeof nav.loadEventEnd === 'number') out.load_ms = nav.loadEventEnd;
      }
    } catch (_) {
      // ignore
    }
    return out;
  });
  return {
    fcp_ms: round1(raw.fcp_ms),
    lcp_ms: round1(raw.lcp_ms),
    ttfb_ms: round1(raw.ttfb_ms),
    domcontentloaded_ms: round1(raw.domcontentloaded_ms),
    load_ms: round1(raw.load_ms),
    lcp_element: raw.lcp_element || null,
  };
}

async function measureAfterNavigation(page, counters) {
  const sample = {
    ok: false,
    error: null,
    fcp_ms: null,
    lcp_ms: null,
    ttfb_ms: null,
    domcontentloaded_ms: null,
    load_ms: null,
    lcp_element: null,
    console_errors: 0,
    page_errors: 0,
  };
  try {
    await waitForLcp(page);
    const m = await readPageMetrics(page);
    Object.assign(sample, m);
    sample.ok = true;
  } catch (e) {
    sample.error = '采集指标失败：' + (e && e.message ? String(e.message).split('\n')[0] : String(e));
  }
  sample.console_errors = counters.console;
  sample.page_errors = counters.page;
  return sample;
}

function formatSampleLine(s) {
  if (!s.ok) return 'ok=false  error=' + (s.error || '未知错误');
  return 'FCP=' + fmtMetric(s.fcp_ms) + 'ms LCP=' + fmtMetric(s.lcp_ms) + 'ms TTFB=' +
    fmtMetric(s.ttfb_ms) + 'ms DCL=' + fmtMetric(s.domcontentloaded_ms) + 'ms load=' +
    fmtMetric(s.load_ms) + 'ms';
}

async function collectCold(browser, url, runs) {
  const samples = [];
  for (let i = 0; i < runs; i++) {
    const context = await browser.newContext({ serviceWorkers: 'block' });
    try {
      let sample;
      try {
        const page = await context.newPage();
        await page.addInitScript(lcpInitScript);
        const counters = createErrorCounters(page);
        try {
          await page.goto(url, { waitUntil: 'load', timeout: GOTO_TIMEOUT_MS });
        } catch (e) {
          throw makeNavError(e, url);
        }
        sample = await measureAfterNavigation(page, counters);
      } catch (e) {
        if (e && e.isNavigationError) throw e;
        sample = makeFailedSample(e);
      }
      sample.index = i + 1;
      samples.push(sample);
      console.log('[cold ' + (i + 1) + '/' + runs + '] ' + formatSampleLine(sample));
    } finally {
      await context.close().catch(() => {});
    }
  }
  return samples;
}

async function collectWarm(browser, url, runs) {
  const samples = [];
  const context = await browser.newContext({ serviceWorkers: 'block' });
  try {
    const page = await context.newPage();
    await page.addInitScript(lcpInitScript);
    const counters = createErrorCounters(page);
    try {
      await page.goto(url, { waitUntil: 'load', timeout: GOTO_TIMEOUT_MS });
    } catch (e) {
      throw makeNavError(e, url);
    }
    // 首次加载仅作预热（填充缓存），不计入统计
    for (let i = 0; i < runs; i++) {
      counters.console = 0;
      counters.page = 0;
      let sample;
      try {
        try {
          await page.reload({ waitUntil: 'load', timeout: GOTO_TIMEOUT_MS });
        } catch (e) {
          throw makeNavError(e, url);
        }
        sample = await measureAfterNavigation(page, counters);
      } catch (e) {
        if (e && e.isNavigationError) throw e;
        sample = makeFailedSample(e);
      }
      sample.index = i + 1;
      samples.push(sample);
      console.log('[warm ' + (i + 1) + '/' + runs + '] ' + formatSampleLine(sample));
    }
  } finally {
    await context.close().catch(() => {});
  }
  return samples;
}

function summarizeSamples(samples) {
  const out = {
    total_samples: samples.length,
    valid_samples: samples.filter((s) => s.ok).length,
  };
  for (const key of METRIC_KEYS) {
    const vals = samples
      .filter((s) => s.ok && typeof s[key] === 'number' && Number.isFinite(s[key]))
      .map((s) => s[key]);
    out[key] = {
      n: vals.length,
      median: round1(median(vals)),
      max: round1(maxOf(vals)),
    };
  }
  return out;
}

function renderMarkdown(summary, outDir) {
  const lines = [];
  lines.push('# LibMS 首屏测量报告（firstscreen）');
  lines.push('');
  lines.push('- 工具：' + summary.tool + ' ' + summary.version);
  lines.push('- 生成时间：' + summary.generated_at);
  lines.push('- URL：' + summary.url);
  lines.push('- 采样次数（每种缓存口径）：' + summary.runs);
  lines.push('- 浏览器：Chromium ' + summary.chromium_version + '（headless）');
  lines.push('- 输出目录：' + outDir);
  lines.push('');
  lines.push('## 结果（单位：ms）');
  lines.push('');
  for (const mode of ['cold', 'warm']) {
    const title = mode === 'cold'
      ? '冷缓存（cold，每样本全新 context）'
      : '热缓存（warm，同 context 预热后 reload）';
    const m = summary.metrics[mode];
    lines.push('### ' + title);
    lines.push('');
    lines.push('有效样本：' + m.valid_samples + ' / ' + m.total_samples);
    lines.push('');
    lines.push('| 指标 | 有效样本 | 中位数 | 最大值 |');
    lines.push('|---|---:|---:|---:|');
    for (const key of METRIC_KEYS) {
      const s = m[key];
      lines.push('| ' + METRIC_LABELS[key] + ' | ' + s.n + ' | ' + fmtMetric(s.median) + ' | ' + fmtMetric(s.max) + ' |');
    }
    lines.push('');
  }
  lines.push('## 口径与限制');
  lines.push('');
  lines.push('- 测量对象：生产构建（`npm run build` 产物）经静态服务器 / `vite preview` / Nginx 提供的页面；**不测开发服务器 5173**。');
  lines.push('- 冷缓存（cold）：每个样本使用全新的 browser context（无缓存、无 service worker），`page.goto(url, { waitUntil: \'load\' })`。');
  lines.push('- 热缓存（warm）：同一 context 首次加载预热（不计入统计），随后 N 次 `page.reload({ waitUntil: \'load\' })`。');
  lines.push('- FCP：`performance.getEntriesByType(\'paint\')` 中 `first-contentful-paint` 的 `startTime`（ms）。');
  lines.push('- LCP：`page.addInitScript` 注入 `PerformanceObserver({ type: \'largest-contentful-paint\', buffered: true })` 记录最新值；load 后等待稳定（1 秒内不再变化，最长 6 秒上限），拿不到则为 `null`。');
  lines.push('- TTFB / DOMContentLoaded / load：`performance.getEntriesByType(\'navigation\')[0]` 的 `responseStart` / `domContentLoadedEventEnd` / `loadEventEnd`（ms）。');
  lines.push('- 缺值（`null`）不参与统计，因此各指标「有效样本」可能小于采样次数；单个样本失败记 `ok:false` 并继续其它样本。');
  lines.push('');
  lines.push('限制：');
  lines.push('');
  for (const n of summary.notes) {
    lines.push('- ' + n);
  }
  lines.push('');
  lines.push('## 样本明细');
  lines.push('');
  for (const mode of ['cold', 'warm']) {
    lines.push('### ' + mode);
    lines.push('');
    lines.push('| # | ok | FCP | LCP | TTFB | DOMContentLoaded | load | 备注 |');
    lines.push('|---:|:---:|---:|---:|---:|---:|---:|---|');
    for (const s of summary.samples[mode]) {
      const note = s.ok ? '' : String(s.error || '').replace(/\|/g, '/').replace(/\r?\n/g, ' ');
      lines.push('| ' + s.index + ' | ' + (s.ok ? 'Y' : 'N') + ' | ' + fmtMetric(s.fcp_ms) + ' | ' +
        fmtMetric(s.lcp_ms) + ' | ' + fmtMetric(s.ttfb_ms) + ' | ' + fmtMetric(s.domcontentloaded_ms) +
        ' | ' + fmtMetric(s.load_ms) + ' | ' + note + ' |');
    }
    lines.push('');
  }
  return lines.join('\n');
}

function printModeSummary(label, m) {
  const parts = METRIC_KEYS.map((k) => METRIC_LABELS[k] + ' ' + fmtMetric(m[k].median) + ' ms (n=' + m[k].n + ')');
  console.log(label + '中位数：' + parts.join(' | ') + '（有效样本 ' + m.valid_samples + '/' + m.total_samples + '）');
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (opts.help) {
    console.log(usageText());
    return 0;
  }
  if (opts.error) {
    console.error('[错误] ' + opts.error);
    console.error('使用 --help 查看用法。');
    return 2;
  }

  const stamp = stampNow();
  const outDir = opts.out
    ? path.resolve(opts.out)
    : path.join(PROJECT_ROOT, 'test', 'artifacts', 'firstscreen_' + stamp);

  let chromium;
  try {
    ({ chromium } = require(PLAYWRIGHT_PATH));
  } catch (e) {
    console.error('[错误] 无法加载 Playwright（期望位于 ' + PLAYWRIGHT_PATH + '）：' +
      (e && e.message ? String(e.message).split('\n')[0] : String(e)));
    console.error('请确认项目依赖完整（test/browser/node_modules/playwright 存在）。');
    return 2;
  }

  let browser = null;
  try {
    try {
      browser = await chromium.launch({
        headless: true,
        args: ['--host-resolver-rules=MAP localhost 127.0.0.1'],
      });
    } catch (e) {
      console.error('[错误] 无法启动 headless Chromium：' +
        (e && e.message ? String(e.message).split('\n')[0] : String(e)));
      return 2;
    }
    const chromiumVersion = browser.version();
    console.log('LibMS 首屏测量（' + TOOL_NAME + ' ' + TOOL_VERSION + '）');
    console.log('URL：' + opts.url + '  采样：每种缓存口径 ' + opts.runs + ' 次  浏览器：Chromium ' +
      chromiumVersion + '（headless）');
    console.log('--- 冷缓存（cold，每样本全新 context）---');
    const cold = await collectCold(browser, opts.url, opts.runs);
    console.log('--- 热缓存（warm，同 context 预热后 reload）---');
    const warm = await collectWarm(browser, opts.url, opts.runs);

    const metrics = {
      cold: summarizeSamples(cold),
      warm: summarizeSamples(warm),
    };
    const summary = {
      tool: TOOL_NAME,
      version: TOOL_VERSION,
      generated_at: new Date().toISOString(),
      url: opts.url,
      runs: opts.runs,
      chromium_version: chromiumVersion,
      headless: true,
      metrics: metrics,
      samples: { cold: cold, warm: warm },
      notes: LIMITATIONS.slice(),
    };

    fs.mkdirSync(outDir, { recursive: true });
    const gitignorePath = path.join(outDir, '.gitignore');
    if (!fs.existsSync(gitignorePath)) {
      fs.writeFileSync(gitignorePath, '*\n', 'utf8');
    }
    const jsonPath = path.join(outDir, 'summary.json');
    const mdPath = path.join(outDir, 'summary.md');
    fs.writeFileSync(jsonPath, JSON.stringify(summary, null, 2) + '\n', 'utf8');
    fs.writeFileSync(mdPath, renderMarkdown(summary, outDir), 'utf8');

    console.log('--- 汇总 ---');
    printModeSummary('冷缓存（cold）', metrics.cold);
    printModeSummary('热缓存（warm）', metrics.warm);
    console.log('报告：' + mdPath);
    console.log('数据：' + jsonPath);

    const reasons = [];
    if (metrics.cold.valid_samples === 0) reasons.push('冷缓存（cold）口径零有效样本');
    if (metrics.warm.valid_samples === 0) reasons.push('热缓存（warm）口径零有效样本');
    const missing = METRIC_KEYS.filter((k) => (metrics.cold[k].n + metrics.warm[k].n) === 0);
    if (missing.length) {
      reasons.push('以下指标在冷/热两种口径下均未采集到有效值：' +
        missing.map((k) => METRIC_LABELS[k]).join(' / '));
    }
    if (reasons.length) {
      console.error('[数据不足] ' + reasons.join('；'));
      console.error('报告已写入，请查看 summary.md 的有效样本数与样本明细。');
      return 1;
    }
    return 0;
  } catch (e) {
    if (e && e.isNavigationError) {
      console.error('[错误] ' + e.message);
      console.error('请确认被测页面可访问（生产构建后经静态服务器 / vite preview / Nginx 提供，默认 ' +
        DEFAULT_URL + '）；未做自动重试。');
      return 2;
    }
    console.error('[错误] ' + (e && e.stack ? e.stack : String(e)));
    return 2;
  } finally {
    if (browser) await browser.close().catch(() => {});
  }
}

if (require.main === module) {
  main().then((code) => {
    process.exitCode = code;
  }).catch((e) => {
    console.error('[错误] ' + (e && e.stack ? e.stack : String(e)));
    process.exitCode = 2;
  });
}

module.exports = {
  parseArgs,
  median,
  maxOf,
  summarizeSamples,
  renderMarkdown,
};
