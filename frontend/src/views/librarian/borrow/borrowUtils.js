/**
 * 借还办理页的纯函数工具：日期换算与可借库存口径。
 * 从 BorrowHandle.vue 抽出，页面与子组件共用，逻辑与原实现保持一致。
 */
/** 默认可借上限：仅在 /rule/config 不可用时兜底（后端真实默认值见 libms.rules.max-borrow） */
export const MAX_BORROW = 5

/** 默认借期（天）：仅在 /rule/config 不可用时兜底（后端配置见 libms.rules.borrow-days） */
export const DEFAULT_BORROW_DAYS = 30

/** 本地 'YYYY-MM-DD'（避免 toISOString 时区偏移） */
export function todayStr() {
  const t = new Date()
  const m = String(t.getMonth() + 1).padStart(2, '0')
  const d = String(t.getDate()).padStart(2, '0')
  return t.getFullYear() + '-' + m + '-' + d
}

/** 逾期天数：>0 表示已逾期 */
export function overdueDays(dueDate) {
  return Math.floor((new Date(todayStr()) - new Date(dueDate)) / 86400000)
}

/** 剩余天数（负数表示已逾期） */
export function remainDays(dueDate) {
  return -overdueDays(dueDate)
}

/** 借出 borrowDays 天后的应还日期（默认读取 /rule/config 的 borrowDays；缺省回落到 30 天，与后端 libms.rules.borrow-days 默认值一致） */
export function borrowDueDate(borrowDays = DEFAULT_BORROW_DAYS) {
  const t = new Date()
  t.setDate(t.getDate() + (borrowDays ?? DEFAULT_BORROW_DAYS))
  const m = String(t.getMonth() + 1).padStart(2, '0')
  const d = String(t.getDate()).padStart(2, '0')
  return t.getFullYear() + '-' + m + '-' + d
}

/** 真实可借数：扣掉“待取书”预约占用的副本（与 BookSearch/BookDetail 同口径） */
export function availableStock(row) {
  return Math.max(0, Number(row?.stock || 0) - Number(row?.reservedCount || 0))
}

/** 读者级可借上限：优先读者档案的 borrowLimit，为空时回落 /rule/config 的 maxBorrow（缺省 MAX_BORROW） */
export function readerBorrowLimit(reader, maxBorrow = MAX_BORROW) {
  return reader?.borrowLimit ?? maxBorrow
}

export function stockTagType(row) {
  const n = availableStock(row)
  return n <= 0 ? 'danger' : n <= 2 ? 'warning' : 'success'
}
