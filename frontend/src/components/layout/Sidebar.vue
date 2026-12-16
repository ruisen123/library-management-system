<template>
  <!-- 侧边导航：浅色方案 + 按角色分组（2026-12-07 P2：宽度 240→232，深墨蓝→浅色） -->
  <el-aside :width="collapsed ? '64px' : '232px'" class="layout-aside">
    <div class="brand">
      <el-icon color="var(--el-color-primary)"><Reading /></el-icon>
      <span v-show="!collapsed">LibMS 借阅系统</span>
    </div>
    <el-menu
      :default-active="activeMenu"
      :collapse="collapsed"
      background-color="var(--libms-sidebar-bg)"
      text-color="var(--libms-sidebar-text)"
      active-text-color="var(--el-color-primary)"
      :collapse-transition="false"
      router
    >
      <template v-for="group in groupedMenus" :key="group.title">
        <div v-if="!collapsed" class="menu-group-title">{{ group.title }}</div>
        <el-menu-item
          v-for="m in group.items"
          :key="m.path"
          :index="'/' + m.path"
          :data-testid="'menu-' + m.path"
        >
          <el-icon><component :is="m.meta.icon" /></el-icon>
          <template #title>
            <span class="menu-row">
              <span class="menu-label">{{ menuTitle(m.path, m.meta.title, userStore.role) }}</span>
              <!-- 读者有未缴罚金时，在「我的借阅」旁给一行小红字，不打扰但看得见 -->
              <span v-if="showFineHint(m)" class="menu-fine-hint"
                >{{ unpaidFineCount }} 笔待缴</span
              >
              <span v-if="showReservationHint(m)" class="menu-reserve-hint"
                >{{ reservationReadyCount }} 本待取</span
              >
            </span>
          </template>
        </el-menu-item>
      </template>
    </el-menu>
  </el-aside>
</template>

<script setup>
import { computed, onMounted, watch } from 'vue'
import { useRoute } from 'vue-router'
import { menuRoutes, menuTitle } from '@/router'
import { useUserStore } from '@/stores/user'

defineProps({ collapsed: { type: Boolean, default: false } })

const route = useRoute()

// 菜单数据来自守卫中 addRoute 动态注册的结果（已按角色过滤并剔除隐藏项）
const menus = computed(() => {
  const list = menuRoutes.value
  // 馆员每天的主业是办借还，把它提到第一行（管理员保持"管理类在前"的顺序）
  if (userStore.role === 'LIBRARIAN') {
    const idx = list.findIndex((m) => m.path === 'borrow-handle')
    if (idx > 0) {
      const copy = list.slice()
      const item = copy.splice(idx, 1)[0]
      copy.unshift(item)
      return copy
    }
  }
  // 读者：按"找书 → 我的书架 → 公告 → 借阅规则 → 个人中心"固定排序，
  // 贴合使用频率（进门先找书，通知与规则属查阅类，放后面）
  if (userStore.role === 'READER') {
    const order = [
      'book-search',
      'my-borrow',
      'notifications',
      'notice-manage',
      'rule-config',
      'profile'
    ]
    const map = new Map(list.map((m) => [m.path, m]))
    const sorted = order.map((p) => map.get(p)).filter(Boolean)
    // 兜底：数组里若新增了读者可见页，追加到个人中心之前，不丢项
    const rest = list.filter((m) => !order.includes(m.path))
    if (rest.length) {
      const profile = sorted.pop()
      return profile ? [...sorted, ...rest, profile] : [...sorted, ...rest]
    }
    return sorted
  }
  return list
})

const activeMenu = computed(() => '/' + route.path.split('/')[1])

/**
 * 菜单分组（2026-12-07 P2 新增）。
 *
 * 关键约束：分组的**排列顺序必须由 menus computed 的既有顺序推导**，
 * 不能用固定的 GROUP_DEFS 顺序，否则会破坏角色排序语义
 * （实测踩过：READER 的 book-search→my-borrow→notice-manage→rule-config→profile
 *  被固定组序打乱成 notice-manage→rule-config→profile→book-search→my-borrow）。
 *
 * 做法：遍历 menus.value，按 path 查它属于哪一组，组首次出现时建组。
 * 这样组的先后 = 角色排序里第一项的先后，组内顺序 = 角色排序里的相对顺序。
 */
const GROUP_OF_PATH = {
  'borrow-handle': '业务',
  'borrow-record': '业务',
  'fine-manage': '业务',
  'book-manage': '业务',
  'notice-manage': '业务',
  'category-manage': '资料',
  'publisher-manage': '资料',
  'rule-config': '资料',
  dashboard: '系统',
  'user-manage': '系统',
  'operation-log': '系统',
  profile: '系统',
  'book-search': '我的',
  'my-borrow': '我的',
  notifications: '我的'
}

/**
 * 读者侧栏分组（2026-12-08 新增）。
 * 上面的 GROUP_OF_PATH 是管理端语义：「公告」属业务、「借阅规则」属资料。
 * 但读者端没有"业务"这个概念——实测读者看到「业务 / 公告」「资料 / 借阅规则」时不知所措，
 * 分组名对读者不成立。读者只分两组：「我的」（自己会点开的）+「服务」（查阅类）。
 */
const READER_GROUP_OF_PATH = {
  'book-search': '我的',
  'my-borrow': '我的',
  notifications: '我的',
  'notice-manage': '服务',
  'rule-config': '服务',
  profile: '服务'
}

const groupedMenus = computed(() => {
  const groups = []
  const indexOf = {}
  for (const m of menus.value) {
    const table = userStore.role === 'READER' ? READER_GROUP_OF_PATH : GROUP_OF_PATH
    const title = table[m.path] || '其他'
    if (!(title in indexOf)) {
      indexOf[title] = groups.length
      groups.push({ title, items: [] })
    }
    groups[indexOf[title]].items.push(m)
  }
  return groups
})

const userStore = useUserStore()
const unpaidFineCount = computed(() => userStore.unpaidFineCount)
const reservationReadyCount = computed(() => userStore.reservationReadyCount)

/** 只在「我的借阅」这一项上提示未缴罚金（罚金 Tab 就在该页内） */
function showFineHint(m) {
  return m.path === 'my-borrow' && unpaidFineCount.value > 0
}

/** 预约到书提示（待取 Tab 就在「我的借阅」内，到书后即登录即见） */
function showReservationHint(m) {
  return m.path === 'my-borrow' && reservationReadyCount.value > 0
}

onMounted(() => {
  userStore.refreshUnpaidFines()
  userStore.refreshReservationReady()
})

// 进入「我的借阅」（可能刚缴完费/取走预约）时重算一次，保证提示与后端一致
watch(
  () => route.path,
  (p) => {
    if (p.indexOf('my-borrow') >= 0) {
      userStore.refreshUnpaidFines()
      userStore.refreshReservationReady()
    }
  }
)
</script>

<style scoped>
.layout-aside {
  /* 2026-12-07 P2：深墨蓝 → 浅色方案；右边界用 1px 分隔线与内容区区分 */
  background: var(--libms-sidebar-bg);
  border-right: 1px solid var(--libms-border-light);
  transition: width 0.2s;
  overflow-x: hidden;
}
.brand {
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--libms-text-primary);
  font-size: 17px;
  font-weight: 600;
  background: var(--libms-sidebar-bg);
  border-bottom: 1px solid var(--libms-border-light);
  white-space: nowrap;
}
/* 组标题（折叠态由模板 v-if 隐藏，不占空间） */
.menu-group-title {
  padding: 16px 20px 6px;
  font-size: var(--libms-font-aux);
  font-weight: 600;
  color: var(--libms-sidebar-icon);
  letter-spacing: 0.5px;
}
.layout-aside :deep(.el-menu) {
  border-right: none;
}
/* 菜单项内部：标题占满，红字提示靠右 */
.menu-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
}
.menu-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.menu-fine-hint {
  flex-shrink: 0;
  padding: 0 6px;
  border-radius: var(--libms-radius-pill);
  font-size: 11px;
  line-height: 16px;
  /* 2026-12-07 P2：浅色侧栏上改用深红字 + 浅红底（原浅粉字在白底上对比不足） */
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
  border: 1px solid var(--el-color-danger-light-7);
  animation: fineBlink 2.4s ease-in-out infinite;
}
/* 红字轻微呼吸，吸引注意但不刺眼 */
@keyframes fineBlink {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.62;
  }
}
/* 预约到书：绿色系，与欠费红字区分 */
.menu-reserve-hint {
  flex-shrink: 0;
  padding: 0 6px;
  border-radius: var(--libms-radius-pill);
  font-size: 11px;
  line-height: 16px;
  /* 2026-12-07 P2：浅色侧栏上改用深绿字 + 浅绿底 */
  color: var(--el-color-success);
  background: var(--el-color-success-light-9);
  border: 1px solid var(--el-color-success-light-7);
  animation: fineBlink 2.4s ease-in-out infinite;
}
/* 折叠时只留图标，提示会挤，直接隐藏 */
.layout-aside:has(:deep(.el-menu--collapse)) .menu-fine-hint,
.layout-aside:has(:deep(.el-menu--collapse)) .menu-reserve-hint {
  display: none;
}
/* 菜单项：圆角 + 两侧留白，激活项浅蓝底（2026-12-07 P2 替换旧深色方案） */
.layout-aside :deep(.el-menu-item) {
  margin: 2px 12px;
  border-radius: var(--libms-radius-control);
  height: 44px;
  line-height: 44px;
}
.layout-aside :deep(.el-menu-item.is-active) {
  background: var(--libms-sidebar-active-bg) !important;
  font-weight: 600;
}
.layout-aside :deep(.el-menu-item:hover) {
  background: var(--libms-sidebar-hover-bg);
}
</style>
