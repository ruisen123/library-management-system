<template>
  <!-- 2026-12-07 P3 重排：报表导出与巡检从页尾卡片上移到页头右侧。
       注意：element-plus 的 el-date-picker 不透传 data-testid 到根元素（实测挂上后
       查询结果为 0），所以测试脚本用 .el-range-editor input 定位——本页只有这一个
       日期范围控件，选择器唯一。 -->
  <el-date-picker
    v-model="exportRange"
    type="daterange"
    value-format="YYYY-MM-DD"
    range-separator="至"
    start-placeholder="开始日期"
    end-placeholder="结束日期"
    :shortcuts="exportShortcuts"
    size="default"
    style="width: 240px"
  />
  <el-button :loading="exporting" data-testid="stats-export" @click="doExport">
    导出报表
  </el-button>
</template>

<script setup>
import { useExport } from './useExport'

const { exportRange, exporting, exportShortcuts, doExport } = useExport()
</script>
