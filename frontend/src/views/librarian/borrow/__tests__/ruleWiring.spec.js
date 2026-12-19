import { describe, it, expect } from 'vitest'
import borrowHandle from '../../BorrowHandle.vue?raw'
import myBorrow from '../../../reader/MyBorrow.vue?raw'
import userManage from '../../../admin/UserManage.vue?raw'
import profile from '../../../Profile.vue?raw'

// 借阅规则配置化的页面接线守卫（Vitest 未启用 Vue SFC 插件，沿用 ?raw 源串断言）：
// 子组件/组合式函数本身的行为由各自 spec 覆盖，这里防「组件读到了配置但页面没传/没接」。
describe('借阅规则配置接线', () => {
  it('BorrowHandle 把 borrowDays / maxBorrow / ruleConfig 传入借还子流程', () => {
    expect(borrowHandle).toContain("import { useRuleConfig } from '@/composables/useRuleConfig'")
    expect(borrowHandle).toContain(':borrow-days="ruleConfig.borrowDays"')
    expect(borrowHandle).toContain(':max-borrow="ruleConfig.maxBorrow"')
    expect(borrowHandle).toContain('loadReaderCard, loadToday, ruleConfig })')
  })

  it('MyBorrow 续借确认文案使用配置的 renewDays', () => {
    expect(myBorrow).toContain('useRuleConfig()')
    expect(myBorrow).toContain('renewConfirmMessage(ruleConfig.value.renewDays)')
  })

  it('UserManage 新建读者默认额度、列表兜底与提示跟随 maxBorrow', () => {
    expect(userManage).toContain('useRuleConfig()')
    expect(userManage).toContain('row.borrowLimit ?? ruleConfig.maxBorrow')
    expect(userManage).toContain('borrowLimit: ruleConfig.value.maxBorrow')
    expect(userManage).toContain('默认 {{ ruleConfig.maxBorrow }}')
    expect(userManage).not.toContain('?? 5')
    expect(userManage).not.toContain('borrowLimit: 5')
  })

  it('Profile 读者额度兜底跟随 maxBorrow', () => {
    expect(profile).toContain('useRuleConfig()')
    expect(profile).toContain('user.borrowLimit ?? ruleConfig.maxBorrow')
    expect(profile).not.toContain('?? 5')
  })
})