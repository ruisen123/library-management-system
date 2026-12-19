// @vitest-environment jsdom
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { borrowDueDate, DEFAULT_BORROW_DAYS } from '../borrowUtils'
import sfcSource from '../BorrowConfirmBar.vue?raw'

// Vitest 独立配置（vitest.config.js）未启用 Vue 单文件组件编译插件，
// 无法在测试里直接 import .vue 挂载；这里用「等价纯逻辑 + SFC 绑定校验」覆盖：
// 借书确认条的应还日期由 borrowDueDate(borrowDays) 计算，模板把 borrowDays prop 传给它。

describe('BorrowConfirmBar 应还日期预览', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 11, 19, 8, 0, 0)) // 本地时间 2026-12-19
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('borrowDays=14 时显示 14 天后的应还日期', () => {
    expect(borrowDueDate(14)).toBe('2027-01-02')
  })

  it('未传 borrowDays 时默认 30 天，与改前行为一致', () => {
    expect(DEFAULT_BORROW_DAYS).toBe(30)
    expect(borrowDueDate()).toBe('2027-01-18')
    expect(borrowDueDate(undefined)).toBe('2027-01-18')
  })

  it('模板把 borrowDays prop 传给 borrowDueDate，prop 缺省为 30', () => {
    expect(sfcSource).toContain('应还 {{ borrowDueDate(borrowDays) }}')
    expect(sfcSource).toContain('borrowDays: { type: Number, default: DEFAULT_BORROW_DAYS }')
    expect(sfcSource).toContain("import { borrowDueDate, DEFAULT_BORROW_DAYS } from './borrowUtils'")
  })
})