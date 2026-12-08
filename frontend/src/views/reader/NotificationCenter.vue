<template>
  <!-- 消息中心：读者本人的站内通知（预约到书 / 到期 / 逾期 / 罚金 / 证件到期 / 欢迎） -->
  <div class="libms-page" data-testid="notification-page">
    <PageHeader
      title="消息中心"
      subtitle="预约到书、借阅到期、逾期与证件到期等提醒都会出现在这里；点任意一条查看全文"
    >
      <template #extra>
        <span class="notify-unread">未读 {{ unreadCount }}</span>
        <el-button
          link
          type="primary"
          :disabled="unreadCount === 0"
          data-testid="notification-read-all"
          @click="readAll"
          >全部已读</el-button
        >
      </template>
    </PageHeader>

    <div class="page-card libms-card">
      <el-tabs v-model="tab" class="notify-tabs" @tab-change="onTabChange">
        <el-tab-pane label="全部" name="all" />
        <el-tab-pane label="仅未读" name="unread" />
      </el-tabs>

      <!-- 消息属阅读型内容，给阅读宽度上限（窄屏自动回落，不写死） -->
      <div v-loading="loading" class="notify-list notify-wrap">
        <div
          v-for="n in list"
          :key="n.id"
          class="notify-item"
          :class="{ 'is-unread': n.readFlag === 0 }"
          data-testid="notification-item"
          @click="openItem(n)"
        >
          <span v-if="n.readFlag === 0" class="notify-dot"></span>
          <div class="notify-main">
            <div class="notify-title-row">
              <el-tag :type="tagType(n.type)" size="small" effect="light">{{
                typeText(n.type)
              }}</el-tag>
              <span class="notify-title">{{ n.title }}</span>
            </div>
            <p class="notify-content">{{ n.content }}</p>
            <span class="notify-time">{{ n.createTime }}</span>
          </div>
        </div>
        <el-empty
          v-if="!loading && !list.length"
          description="还没有收到通知；预约到书、借阅到期等提醒会自动出现在这里"
          :image-size="120"
        />
      </div>

      <div v-if="total > 0" class="pager">
        <el-pagination
          v-model:current-page="query.page"
          v-model:page-size="query.size"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="load"
          @size-change="onSizeChange"
        />
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import PageHeader from '@/components/layout/PageHeader.vue'
import { useRouter } from 'vue-router'
import { listNotifications, markNotificationRead, markAllNotificationsRead } from '@/api/notification'
import { useNotificationStore } from '@/stores/notification'
import { useUserStore } from '@/stores/user'
import { msg } from '@/utils/message'
import {
  NOTIFICATION_TYPE_MAP,
  NOTIFICATION_TAG_MAP,
  NOTIFICATION_LINK_MAP
} from '@/utils/dict'

const router = useRouter()
const store = useNotificationStore()
const userStore = useUserStore()

const loading = ref(false)
const tab = ref('all')
const list = ref([])
const total = ref(0)
const unreadCount = ref(0)
const query = reactive({ page: 1, size: 10 })

const typeText = (t) => NOTIFICATION_TYPE_MAP[t] ?? '通知'
const tagType = (t) => NOTIFICATION_TAG_MAP[t] ?? 'info'

async function load() {
  loading.value = true
  try {
    const res = await listNotifications({
      page: query.page,
      size: query.size,
      unreadOnly: tab.value === 'unread'
    })
    const data = res.data || {}
    list.value = data.records || []
    total.value = Number(data.total || 0)
    unreadCount.value = Number(data.unreadCount || 0)
    store.setUnread(unreadCount.value)
  } catch (e) {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

function onTabChange() {
  query.page = 1
  load()
}

function onSizeChange() {
  query.page = 1
  load()
}

async function openItem(n) {
  if (n.readFlag === 0) {
    try {
      await markNotificationRead(n.id)
      n.readFlag = 1
      unreadCount.value = Math.max(unreadCount.value - 1, 0)
      store.setUnread(unreadCount.value)
    } catch (e) {
      // 已读失败不阻断跳转
    }
  }
  const link = NOTIFICATION_LINK_MAP[n.type] || { path: '/my-borrow' }
  router.push(link)
}

async function readAll() {
  await markAllNotificationsRead()
  msg.success('已全部标记为已读')
  await load()
  userStore.refreshUnpaidFines && userStore.refreshUnpaidFines()
}

onMounted(load)
</script>

<style scoped>
.notify-unread {
  font-size: var(--libms-font-aux);
  color: var(--libms-text-secondary);
}
/* 阅读宽度上限：消息正文超宽屏一行过长难以扫读（窄屏不足此宽时自动回落） */
.notify-wrap {
  max-width: 960px;
  /* 2026-12-08：原来只写 max-width 没有 margin:0 auto，容器在卡片里左对齐，
     空态图标因此偏左（实测卡片中心 x=614、图标中心 x=580，差 34px）。 */
  margin: 0 auto;
}
.notify-list {
  min-height: 220px;
}
/* 上下居中补偿：tabs 头在空态上方占 74px、卡片底部 padding 只有 20px，
   两者差 54px 会让空态中心比卡片中心低 27px（实测 344 vs 317）。
   给空态上内边距减半、下内边距补足，把内容抬回卡片中心。 */
.notify-list .el-empty {
  padding-top: 40px;
  padding-bottom: 94px;
}
.notify-item {
  display: flex;
  gap: 10px;
  padding: 14px 12px;
  border-bottom: 1px solid var(--libms-border-light);
  cursor: pointer;
  transition: background 0.15s;
}
.notify-item:hover {
  background: var(--libms-bg-subtle);
}
.notify-dot {
  flex-shrink: 0;
  width: 8px;
  height: 8px;
  margin-top: 6px;
  border-radius: 50%;
  background: var(--el-color-danger);
}
.notify-main {
  min-width: 0;
  flex: 1;
}
.notify-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.notify-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--libms-text-primary);
}
.is-unread .notify-title {
  font-weight: 700;
}
.notify-content {
  margin: 6px 0 4px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--libms-text-regular);
}
.notify-time {
  font-size: var(--libms-font-aux);
  /* 时间戳虽是辅助信息，但 placeholder 档在白底上只有 1.6:1 对比度、读不清；
     降到 secondary 档约 3.5:1，既弱于正文又足够可读（同 rank badge 的对比度教训） */
  color: var(--libms-text-secondary);
}
.pager {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
}
</style>
