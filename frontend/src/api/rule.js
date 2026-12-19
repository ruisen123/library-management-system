import request from '@/utils/request'

/**
 * 借阅规则模块接口（只读展示）
 * config 透传给 axios；需要静默请求（如回落默认值的兜底读取）时传 { silent: true }
 */
export function getRuleConfig(config = {}) {
  return request.get('/rule/config', config)
}
