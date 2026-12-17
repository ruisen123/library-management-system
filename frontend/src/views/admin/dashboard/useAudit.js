import { ref } from 'vue'
import { runAudit } from '@/api/audit'
import { scanNotifications } from '@/api/notification'
import { msg } from '@/utils/message'

/**
 * 数据健康诊断：只读巡检（runAudit）与手动补扫通知。
 */
export function useAudit() {
  // 数据健康诊断：报告对象（null 表示尚未巡检）与执行中标记
  const audit = ref(null)
  const auditing = ref(false)
  const scanning = ref(false)

  /** 手动补扫通知：仅系统管理员可见（dashboard 路由本身即 ADMIN 专属）；成功与否只报状态，不假设返回结构 */
  async function doScanNotifications() {
    scanning.value = true
    try {
      await scanNotifications()
      msg.success('补扫完成')
    } catch (e) {
      // 拦截器已提示
    } finally {
      scanning.value = false
    }
  }

  /** 执行一次只读巡检：规则由后端固定定义，前端不传任何参数 */
  async function doAudit() {
    auditing.value = true
    try {
      const res = await runAudit()
      audit.value = res.data
    } catch (e) {
      // 拦截器已提示
    } finally {
      auditing.value = false
    }
  }

  return { audit, auditing, scanning, doAudit, doScanNotifications }
}
