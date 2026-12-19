// @vitest-environment jsdom
import { describe, it, expect } from 'vitest'
import { MAX_BORROW, readerBorrowLimit } from '../borrowUtils'
import sfcSource from '../ReaderCardAside.vue?raw'

// Vitest 独立配置（vitest.config.js）未启用 Vue 单文件组件编译插件，
// 无法在测试里直接 import .vue 挂载；这里用「等价纯逻辑 + SFC 绑定校验」覆盖：
// 读者卡额度显示 = readerBorrowLimit(reader, maxBorrow)，模板把结果渲染为 已借/上限。
const READER = { borrowedCount: 2, borrowLimit: null }

describe('ReaderCardAside 读者额度兜底', () => {
  it('reader.borrowLimit 为空时用 maxBorrow（8 → 显示 /8）', () => {
    expect(readerBorrowLimit(READER, 8)).toBe(8)
  })

  it('reader.borrowLimit 有值时优先用读者自己的额度（3 → 显示 /3）', () => {
    expect(readerBorrowLimit({ ...READER, borrowLimit: 3 }, 8)).toBe(3)
    expect(readerBorrowLimit({ ...READER, borrowLimit: 0 }, 8)).toBe(0)
  })

  it('未传 maxBorrow 时默认回落 MAX_BORROW=5', () => {
    expect(MAX_BORROW).toBe(5)
    expect(readerBorrowLimit(READER)).toBe(5)
    expect(readerBorrowLimit({}, undefined)).toBe(5)
  })

  it('模板渲染「已借/readerLimit」，组件用 maxBorrow prop 与 readerBorrowLimit 计算', () => {
    expect(sfcSource).toContain('{{ reader.borrowedCount || 0 }}<span>/{{ readerLimit }}</span>')
    expect(sfcSource).toContain('maxBorrow: { type: Number, default: MAX_BORROW }')
    expect(sfcSource).toContain('readerBorrowLimit(props.reader, props.maxBorrow)')
  })
})