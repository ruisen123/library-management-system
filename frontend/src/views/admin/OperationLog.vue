<template>
  <!-- 操作日志：关键词筛选 + 分页列表（只读） -->
  <div v-loading="loading" class="libms-page">
    <PageHeader title="操作日志" />

    <div class="page-card libms-card">
      <div class="toolbar">
        <el-input
          v-model="query.keyword"
          placeholder="操作人 / 详情"
          clearable
          @keyup.enter="loadList"
        >
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-button @click="loadList">查询</el-button>
        <el-button @click="resetQuery">重置</el-button>
      </div>

      <!-- no-row-hover：本页是纯只读列表，行级 hover 高亮曾在真实浏览器出现「多行保持高亮」的渲染残留，
         去掉整行 hover 不损失任何功能（无行内按钮、无 row-click）。见 index.css 同名注释。 -->
    <el-table :data="list" stripe class="no-row-hover">
        <el-table-column
          prop="createTime"
          label="操作时间"
          width="160"
          class-name="cell-secondary"
        />
        <el-table-column prop="userName" label="操作人" width="110" class-name="cell-secondary" />
        <el-table-column label="操作类型" width="130">
          <template #default="{ row }">
            <el-tag type="info" size="small">{{ opText(row.operation) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column
          prop="detail"
          label="操作详情"
          min-width="400"
          show-overflow-tooltip
          class-name="cell-primary"
        />
        <el-table-column prop="ip" label="来源IP" width="130" class-name="cell-secondary" />
        <template #empty>
          <el-empty v-if="!loading" description="还没有操作记录，系统产生写操作后会自动留痕" :image-size="120" />
        </template>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="query.page"
          v-model:page-size="query.size"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="loadList"
          @size-change="loadList"
        />
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive } from 'vue'
import { listLogs } from '@/api/log'
import PageHeader from '@/components/layout/PageHeader.vue'

const loading = ref(false)
const list = ref([])
const total = ref(0)
const query = reactive({ page: 1, size: 10, keyword: '' })

// 操作类型映射：与后端实际写出的 34 种类型一一对应（2026-12-08 按 backend 全量 grep 核对）
// 覆盖范围：AuthServiceImpl / BookServiceImpl / UserServiceImpl / CategoryServiceImpl /
//          PublisherServiceImpl / NoticeServiceImpl / ReservationServiceImpl /
//          BorrowServiceImpl / FineServiceImpl / NotificationController / NotificationServiceImpl
// 未列出的类型仍回退显示原码（防御未来新增，但新增时应同步补这里）
const OP_MAP = {
  // 认证
  LOGIN: '登录',
  LOGIN_FAIL: '登录失败',
  LOGIN_LOCKED: '账号锁定',
  // 借还
  BORROW: '借书',
  RETURN: '还书',
  RENEW: '续借',
  // 罚金
  PAY: '罚金缴纳',
  COMPENSATE: '赔偿登记',
  // 图书
  BOOK_ADD: '图书新增',
  BOOK_UPDATE: '图书编辑',
  BOOK_DELETE: '图书删除',
  BOOK_IMPORT: '批量导入',
  // 账号
  USER_ADD: '账号新增',
  USER_UPDATE: '账号编辑',
  USER_DELETE: '账号删除',
  USER_STATUS: '账号状态变更',
  RESET_PASSWORD: '重置密码',
  UPDATE_PASSWORD: '修改密码',
  UPDATE_PROFILE: '修改资料',
  // 分类
  CATEGORY_ADD: '分类新增',
  CATEGORY_UPDATE: '分类编辑',
  CATEGORY_DELETE: '分类删除',
  // 出版社
  PUBLISHER_ADD: '出版社新增',
  PUBLISHER_UPDATE: '出版社编辑',
  PUBLISHER_DELETE: '出版社删除',
  // 公告
  NOTICE_ADD: '公告发布',
  NOTICE_UPDATE: '公告编辑',
  NOTICE_DELETE: '公告删除',
  // 预约
  RESERVE: '预约',
  RESERVE_CANCEL: '取消预约',
  RESERVE_FULFILL: '预约到书',
  // 通知
  NOTIFICATION_SCAN: '通知补扫',
  NOTIFICATION_READ: '通知已读',
  NOTIFICATION_READ_ALL: '通知全部已读'
}
const opText = (o) => OP_MAP[o] || o || ''

async function loadList() {
  loading.value = true
  try {
    const params = { page: query.page, size: query.size }
    if (query.keyword) params.keyword = query.keyword
    const res = await listLogs(params)
    list.value = res.data.records
    total.value = res.data.total
  } catch (e) {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

function resetQuery() {
  query.keyword = ''
  query.page = 1
  loadList()
}

loadList()
</script>
