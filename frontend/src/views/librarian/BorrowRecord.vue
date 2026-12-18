<template>
  <!-- 借阅记录查询 + 预约队列（馆员/管理员） -->
  <div v-loading="loading" class="libms-page">
    <PageHeader title="借阅记录查询" subtitle="预约队列可查看排队位置并回收过期预约" />

    <div class="page-card libms-card">
      <el-tabs v-model="tab" @tab-change="onTabChange">
        <!-- ============ 借阅记录 ============ -->
        <el-tab-pane label="借阅记录" name="records">
          <div class="toolbar">
            <el-input
              v-model="query.keyword"
              placeholder="读者姓名 / 证号 / 书名"
              clearable
              @keyup.enter="loadList"
            >
              <template #prefix
                ><el-icon><Search /></el-icon
              ></template>
            </el-input>
            <el-select v-model="query.status" placeholder="状态" clearable style="width: 140px">
              <el-option label="在借" :value="1" />
              <el-option label="已还" :value="2" />
              <el-option label="已赔偿" :value="3" />
            </el-select>
            <el-date-picker
              v-model="dateRange"
              type="daterange"
              value-format="YYYY-MM-DD"
              start-placeholder="借出开始日期"
              end-placeholder="借出结束日期"
              style="width: 260px"
            />
            <el-button @click="loadList">查询</el-button>
            <el-button @click="resetQuery">重置</el-button>
          </div>

          <el-table :data="list" stripe>
            <el-table-column label="读者" width="130">
              <template #default="{ row }">
                <div class="cell-primary">{{ row.userName }}</div>
                <div class="cell-secondary">{{ row.readerNo }}</div>
              </template>
            </el-table-column>
            <el-table-column
              prop="bookTitle"
              label="图书"
              min-width="300"
              show-overflow-tooltip
              class-name="cell-body"
            />
            <el-table-column
              prop="borrowDate"
              label="借出日期"
              width="115"
              class-name="cell-secondary"
            />
            <el-table-column
              prop="dueDate"
              label="应还日期"
              width="115"
              class-name="cell-secondary"
            />
            <el-table-column label="归还日期" width="115" class-name="cell-secondary">
              <template #default="{ row }">{{ row.returnDate || '—' }}</template>
            </el-table-column>
            <el-table-column prop="renewCount" label="续借次数" width="90" class-name="cell-num" />
            <el-table-column label="状态" width="76">
              <template #default="{ row }">
                <el-tag :type="borrowStatusTag(row.status)" size="small">{{
                  borrowStatusText(row.status)
                }}</el-tag>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty
                v-if="!loading"
                description="当前筛选条件下没有借阅记录，换个状态或日期范围试试"
                :image-size="120"
              />
            </template>
          </el-table>
          <AppPager
            v-model:current-page="query.page"
            v-model:page-size="query.size"
            :total="total"
            @change="loadList"
          />
        </el-tab-pane>

        <!-- ============ 预约队列 ============ -->
        <el-tab-pane label="预约队列" name="reservations" data-testid="reservation-queue-tab">
          <div class="toolbar">
            <el-input
              v-model="rQuery.keyword"
              placeholder="读者姓名 / 证号 / 书名"
              clearable
              @keyup.enter="loadReservations"
            >
              <template #prefix
                ><el-icon><Search /></el-icon
              ></template>
            </el-input>
            <el-select v-model="rQuery.status" placeholder="状态" clearable style="width: 140px">
              <el-option
                v-for="(text, value) in RESERVATION_STATUS_MAP"
                :key="value"
                :label="text"
                :value="Number(value)"
              />
            </el-select>
            <el-button @click="loadReservations">查询</el-button>
            <el-button @click="resetReservationQuery">重置</el-button>
            <el-button
              v-if="isAdmin"
              type="warning"
              plain
              :loading="expiring"
              data-testid="reservation-expire"
              @click="doExpire"
              >回收过期预约</el-button
            >
          </div>

          <el-table :data="reservationList" stripe data-testid="reservation-queue-table">
            <el-table-column label="读者" width="130">
              <template #default="{ row }">
                <div class="cell-primary">{{ row.userName }}</div>
                <div class="cell-secondary">{{ row.readerNo }}</div>
              </template>
            </el-table-column>
            <el-table-column
              prop="bookTitle"
              label="图书"
              min-width="300"
              show-overflow-tooltip
              class-name="cell-body"
            />
            <el-table-column prop="queueNo" label="排队序号" width="100" class-name="cell-num" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="reservationTagType(row.status)" size="small">{{
                  reservationStatusText(row.status)
                }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="当前排队位置" width="130" class-name="cell-secondary">
              <template #default="{ row }">
                <span v-if="row.status === 1">第 {{ row.queuePosition }} 位</span>
                <span v-else-if="row.status === 2" class="reserve-ready-text">已到书</span>
                <span v-else>—</span>
              </template>
            </el-table-column>
            <el-table-column
              prop="createTime"
              label="预约时间"
              width="170"
              class-name="cell-secondary"
            />
            <el-table-column label="取书截止" width="170" class-name="cell-secondary">
              <template #default="{ row }">{{ row.expireTime || '—' }}</template>
            </el-table-column>
            <template #empty>
              <el-empty
                v-if="!loading"
                description="当前没有待处理的预约，读者借光图书时会自动排队"
                :image-size="120"
              />
            </template>
          </el-table>
          <AppPager
            v-model:current-page="rQuery.page"
            v-model:page-size="rQuery.size"
            :total="reservationTotal"
            @change="loadReservations"
          />
        </el-tab-pane>
      </el-tabs>
    </div>
  </div>
</template>

<script setup>
import { ref, computed } from 'vue'
import { ElMessageBox } from 'element-plus'
import PageHeader from '@/components/layout/PageHeader.vue'
import AppPager from '@/components/AppPager.vue'
import { listBorrowRecords } from '@/api/borrow'
import { listReservations, expireReservations } from '@/api/reservation'
import {
  borrowStatusText,
  borrowStatusTag,
  reservationStatusText,
  RESERVATION_STATUS_MAP
} from '@/utils/dict'
import { useUserStore } from '@/stores/user'
import { msg } from '@/utils/message'
import { usePagedList } from '@/composables/usePagedList'

const userStore = useUserStore()
const isAdmin = computed(() => userStore.role === 'ADMIN')

const tab = ref('records')
// 借出日期范围（docs/03：状态/日期筛选）
const dateRange = ref([])

const { loading, list, total, query, loadList, resetQuery } = usePagedList(listBorrowRecords, {
  initialQuery: { keyword: '', status: '' },
  buildParams: (q) => {
    const params = {}
    if (q.keyword) params.keyword = q.keyword
    if (q.status !== '') params.status = q.status
    if (dateRange.value && dateRange.value.length === 2) {
      params.startDate = dateRange.value[0]
      params.endDate = dateRange.value[1]
    }
    return params
  },
  onReset: () => {
    dateRange.value = []
  }
})

// —— 预约队列 ——
const expiring = ref(false)
const {
  list: reservationList,
  total: reservationTotal,
  query: rQuery,
  loadList: loadReservations,
  resetQuery: resetReservationQuery
} = usePagedList(listReservations, {
  initialQuery: { keyword: '', status: '' },
  buildParams: (q) => {
    const params = {}
    if (q.keyword) params.keyword = q.keyword
    if (q.status !== '') params.status = q.status
    return params
  },
  immediate: false,
  clearOnError: true
})

function reservationTagType(status) {
  return { 1: 'warning', 2: 'success', 3: 'info', 4: 'info', 5: 'danger' }[status] || 'info'
}

async function doExpire() {
  if (expiring.value) return
  try {
    await ElMessageBox.confirm(
      '将回收所有已超过取书截止时间的待取预约，并顺延给下一位排队读者。确定执行？',
      '回收过期预约',
      { type: 'warning', confirmButtonText: '执行回收', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  expiring.value = true
  try {
    const res = await expireReservations()
    msg.success(res.msg || '已回收过期预约')
    await loadReservations()
  } catch (e) {
    // 拦截器已提示
  } finally {
    expiring.value = false
  }
}

function onTabChange(name) {
  if (name === 'reservations' && reservationList.value.length === 0) {
    loadReservations()
  }
}
</script>
