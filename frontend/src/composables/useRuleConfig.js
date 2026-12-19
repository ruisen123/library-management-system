import { ref } from 'vue'
import { getRuleConfig } from '@/api/rule'

/**
 * 借阅规则配置（GET /rule/config）：借期 / 续借天数 / 默认可借上限 / 逾期日罚金。
 * 初始化时取一次；接口失败或字段缺失时逐项回落到后端默认值（30 天 / 30 天 / 5 册 / 0.5 元），
 * 不弹错误提示，避免规则展示影响借还主流程。
 */
export const DEFAULT_RULE_CONFIG = Object.freeze({
  maxBorrow: 5,
  borrowDays: 30,
  renewDays: 30,
  finePerDay: 0.5
})

/** 把接口返回的规则对象归一为完整配置：null/undefined 字段逐项回落默认值 */
export function normalizeRuleConfig(data) {
  const src = data && typeof data === 'object' ? data : {}
  const pick = (value, fallback) => (value === null || value === undefined ? fallback : value)
  return {
    maxBorrow: pick(src.maxBorrow, DEFAULT_RULE_CONFIG.maxBorrow),
    borrowDays: pick(src.borrowDays, DEFAULT_RULE_CONFIG.borrowDays),
    renewDays: pick(src.renewDays, DEFAULT_RULE_CONFIG.renewDays),
    finePerDay: pick(src.finePerDay, DEFAULT_RULE_CONFIG.finePerDay)
  }
}

/** 续借确认文案：续借延长天数来自 libms.rules.renew-days（缺省 30 天） */
export function renewConfirmMessage(renewDays = DEFAULT_RULE_CONFIG.renewDays) {
  const days = renewDays ?? DEFAULT_RULE_CONFIG.renewDays
  return `每册图书仅可续借一次，续借后借期延长 ${days} 天，确定续借吗？`
}

/**
 * 页面初始化时调用一次，立即发起 GET /rule/config；返回响应式 ref。
 * 请求失败静默回落默认值（silent 请求不弹全局提示，与 BookAssistant 的取值口径一致）。
 */
export function useRuleConfig() {
  const ruleConfig = ref({ ...DEFAULT_RULE_CONFIG })
  async function load() {
    try {
      const res = await getRuleConfig({ silent: true })
      ruleConfig.value = normalizeRuleConfig(res && res.data)
    } catch (e) {
      ruleConfig.value = { ...DEFAULT_RULE_CONFIG }
    }
  }
  load()
  return ruleConfig
}