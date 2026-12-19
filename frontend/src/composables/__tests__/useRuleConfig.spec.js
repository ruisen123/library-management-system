import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('@/api/rule', () => ({ getRuleConfig: vi.fn() }))

import { getRuleConfig } from '@/api/rule'
import {
  DEFAULT_RULE_CONFIG,
  normalizeRuleConfig,
  renewConfirmMessage,
  useRuleConfig
} from '@/composables/useRuleConfig'

const flush = async () => {
  for (let i = 0; i < 6; i += 1) await Promise.resolve()
}

describe('useRuleConfig 借阅规则配置', () => {
  beforeEach(() => {
    vi.resetAllMocks()
  })

  it('初始化调用一次 GET /rule/config，取到自定义规则值', async () => {
    getRuleConfig.mockResolvedValueOnce({
      data: { maxBorrow: 8, borrowDays: 14, renewDays: 7, finePerDay: 1 }
    })
    const config = useRuleConfig()
    expect(getRuleConfig).toHaveBeenCalledTimes(1)
    expect(getRuleConfig).toHaveBeenCalledWith({ silent: true })
    expect(config.value).toEqual(DEFAULT_RULE_CONFIG)
    await flush()
    expect(config.value).toEqual({ maxBorrow: 8, borrowDays: 14, renewDays: 7, finePerDay: 1 })
  })

  it('接口失败时静默回落默认值，不抛错', async () => {
    getRuleConfig.mockRejectedValueOnce(new Error('network'))
    const config = useRuleConfig()
    await flush()
    expect(config.value).toEqual({ maxBorrow: 5, borrowDays: 30, renewDays: 30, finePerDay: 0.5 })
  })

  it('字段缺失或为 null/undefined 时逐项回落默认值', async () => {
    getRuleConfig.mockResolvedValueOnce({ data: { borrowDays: 14, renewDays: null } })
    const config = useRuleConfig()
    await flush()
    expect(config.value).toEqual({ maxBorrow: 5, borrowDays: 14, renewDays: 30, finePerDay: 0.5 })
  })

  it('normalizeRuleConfig 对空响应返回完整默认配置，并保留 0 等合法值', () => {
    expect(normalizeRuleConfig(null)).toEqual({ ...DEFAULT_RULE_CONFIG })
    expect(normalizeRuleConfig({ finePerDay: 0 })).toEqual({
      maxBorrow: 5,
      borrowDays: 30,
      renewDays: 30,
      finePerDay: 0
    })
  })

  it('renewConfirmMessage 随 renewDays 变化，缺省/空值回落 30 天', () => {
    expect(renewConfirmMessage(14)).toContain('延长 14 天')
    expect(renewConfirmMessage(14)).not.toContain('30 天')
    expect(renewConfirmMessage()).toContain('延长 30 天')
    expect(renewConfirmMessage(null)).toContain('延长 30 天')
  })
})