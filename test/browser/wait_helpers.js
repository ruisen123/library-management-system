'use strict';

/**
 * F-3 条件等待 helper（各浏览器脚本只读引用）。
 *
 * 只封装“条件 / 帧节奏”等待，内部不使用 page.waitForTimeout。
 * 用法：const { waitFor, frames, poll } = require('./wait_helpers');
 */

/**
 * 等待浏览器上下文内条件为真（page.waitForFunction 的薄封装）。
 * 超时会抛 Playwright 的 TimeoutError；需要“超时当失败”时配合 .catch(() => {}) 使用。
 *
 * @param {import('playwright').Page} page
 * @param {Function} fn 在页面中执行、返回真值即结束的函数
 * @param {*} [arg] 传给 fn 的参数
 * @param {{timeout?: number, polling?: number}} [opts]
 */
async function waitFor(page, fn, arg, { timeout = 8000, polling = 100 } = {}) {
  await page.waitForFunction(fn, arg, { timeout, polling });
}

/**
 * 等待 n 个 requestAnimationFrame。
 * 用于“等界面稳定几帧 / 模拟按帧节奏移动鼠标 / 等一帧渲染”的固定毫秒 sleep 替代。
 *
 * @param {import('playwright').Page} page
 * @param {number} [n]
 */
async function frames(page, n = 1) {
  await page.evaluate((count) => new Promise((resolve) => {
    let left = count;
    const tick = () => {
      left -= 1;
      if (left <= 0) resolve();
      else requestAnimationFrame(tick);
    };
    requestAnimationFrame(tick);
  }), n);
}

/**
 * 轮询 Node 侧异步条件直到返回真值；返回 true / false（不抛错，超时即 false）。
 * 适用于需要跨多次 page.evaluate / API 结果 / 状态检查的复合条件。
 *
 * @param {() => Promise<boolean>|boolean} condition
 * @param {{timeout?: number, interval?: number}} [opts]
 * @returns {Promise<boolean>}
 */
async function poll(condition, { timeout = 8000, interval = 50 } = {}) {
  const deadline = Date.now() + timeout;
  for (;;) {
    try {
      if (await condition()) return true;
    } catch (e) {
      // 条件未就绪（页面正在切换/重渲染），继续轮询
    }
    if (Date.now() >= deadline) return false;
    await new Promise((resolve) => setTimeout(resolve, interval));
  }
}

module.exports = { waitFor, frames, poll };
