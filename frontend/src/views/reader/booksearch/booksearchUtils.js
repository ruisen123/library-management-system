/**
 * 找书页纯函数工具：真实可借数与我的预约映射查询。
 * 从 BookSearch.vue 抽出，页面壳与子组件共用，逻辑与原实现一致。
 */

/** 真实可借数 = 库存 - 已被"待取书"预约占住的副本。
 *  待取预约不扣库存（保巡检 R1 口径），所以这里单独扣，
 *  否则会显示"可借 6 本"而实际 6 本都被预留、一借就被拒。 */
export function availableStock(row) {
  if (!row) return 0
  return Math.max(0, (row.stock || 0) - (row.reservedCount || 0))
}

export function reservationOf(row, map) {
  if (!row || row.id == null) return null
  return (map && map[row.id]) || null
}
