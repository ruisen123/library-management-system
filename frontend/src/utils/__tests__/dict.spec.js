import { describe, it, expect } from 'vitest'
import {
  BORROW_STATUS_MAP,
  BORROW_STATUS_TAG_MAP,
  FINE_TYPE_MAP,
  FINE_TYPE_TAG_MAP,
  NOTIFICATION_TYPE_MAP,
  NOTIFICATION_TAG_MAP,
  NOTIFICATION_LINK_MAP,
  ROLE_MAP,
  roleText,
  genderText,
  userStatusText,
  borrowStatusText,
  borrowStatusTag,
  fineTypeText,
  fineTypeTag,
  fineStatusText,
  noticeStatusText,
  reservationStatusText
} from '@/utils/dict'

describe('dict 字典映射', () => {
  it('各枚举值与后端约定一致并映射为中文', () => {
    expect(roleText('ADMIN')).toBe('系统管理员')
    expect(roleText('LIBRARIAN')).toBe('图书管理员')
    expect(roleText('READER')).toBe('读者')
    expect(genderText(0)).toBe('未知')
    expect(genderText(1)).toBe('男')
    expect(genderText(2)).toBe('女')
    expect(userStatusText(0)).toBe('冻结')
    expect(userStatusText(1)).toBe('正常')
    expect(borrowStatusText(1)).toBe('在借')
    expect(borrowStatusText(2)).toBe('已还')
    expect(borrowStatusText(3)).toBe('已赔偿')
    expect(fineTypeText(1)).toBe('逾期罚金')
    expect(fineTypeText(2)).toBe('破损赔偿')
    expect(fineTypeText(3)).toBe('遗失赔偿')
    expect(fineStatusText(1)).toBe('未缴')
    expect(fineStatusText(2)).toBe('已缴')
    expect(noticeStatusText(0)).toBe('已撤回')
    expect(noticeStatusText(1)).toBe('已发布')
    expect(reservationStatusText(1)).toBe('排队中')
    expect(reservationStatusText(2)).toBe('待取书')
    expect(reservationStatusText(3)).toBe('已完成')
    expect(reservationStatusText(4)).toBe('已取消')
    expect(reservationStatusText(5)).toBe('已过期')
  })

  it('未知值 / 空值按兜底规则返回', () => {
    expect(roleText('UNKNOWN')).toBe('UNKNOWN')
    expect(roleText(null)).toBe('')
    expect(roleText(undefined)).toBe('')
    expect(genderText(undefined)).toBe('未知')
    expect(userStatusText(99)).toBe('')
    expect(borrowStatusText(99)).toBe('')
    expect(borrowStatusTag(99)).toBe('info')
    expect(fineTypeTag(99)).toBe('danger')
    expect(fineTypeTag(2)).toBe('danger')
    expect(borrowStatusTag(1)).toBe('warning')
  })

  it('状态与标签类型映射的键集合保持一致（避免新增状态漏配 tag 类型）', () => {
    expect(Object.keys(BORROW_STATUS_TAG_MAP).sort()).toEqual(Object.keys(BORROW_STATUS_MAP).sort())
    expect(Object.keys(FINE_TYPE_TAG_MAP).sort()).toEqual(Object.keys(FINE_TYPE_MAP).sort())
    expect(Object.keys(NOTIFICATION_TAG_MAP).sort()).toEqual(
      Object.keys(NOTIFICATION_TYPE_MAP).sort()
    )
    expect(Object.keys(NOTIFICATION_LINK_MAP).sort()).toEqual(
      Object.keys(NOTIFICATION_TYPE_MAP).sort()
    )
    for (const link of Object.values(NOTIFICATION_LINK_MAP)) {
      expect(link.path.startsWith('/')).toBe(true)
    }
    expect(Object.keys(ROLE_MAP).sort()).toEqual(['ADMIN', 'LIBRARIAN', 'READER'])
  })
})
