<template>
  <div class="search-bar">
    <div class="search-input">
      <el-input
        v-model="keyword"
        placeholder="搜书名、作者或 ISBN"
        size="large"
        clearable
        data-testid="search-keyword"
        @keyup.enter="emit('search')"
      >
        <template #prefix
          ><el-icon><Search /></el-icon
        ></template>
      </el-input>
    </div>
    <el-select
      v-model="category"
      placeholder="全部分类"
      size="large"
      clearable
      class="search-cat"
      @change="emit('search')"
    >
      <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
    </el-select>
    <!-- 2026-12-08 外部审查 P3-03：v-model 初值是 ''，EP 把空串视为「未选中」，
         所以即使有个 value="" 的「最新上架」选项也不会回显，界面只显示「请选择」，
         读者看不出这个下拉是排序。补 placeholder 说明用途（默认排序仍是最新上架）。 -->
    <el-select
      v-model="sort"
      size="large"
      class="search-sort"
      data-testid="search-sort"
      placeholder="排序方式"
      @change="emit('search')"
    >
      <el-option label="最新上架" value="" />
      <el-option label="借阅热度" value="popular" />
    </el-select>
    <el-button size="large" type="primary" data-testid="search-submit" @click="emit('search')"
      >搜索</el-button
    >
  </div>
</template>

<script setup>
const keyword = defineModel('keyword', { type: String, default: '' })
const category = defineModel('category', { type: [String, Number], default: '' })
const sort = defineModel('sort', { type: String, default: '' })
defineProps({
  categories: { type: Array, default: () => [] }
})
const emit = defineEmits(['search'])
</script>

<style scoped>
/* ============ 搜索区 ============ */
.search-bar {
  display: flex;
  gap: 12px;
  align-items: center;
  margin: -4px 0 18px;
}
.search-input {
  flex: 1;
  max-width: 460px;
}
.search-cat {
  width: 150px;
}
.search-sort {
  width: 132px;
}
@media (max-width: 640px) {
  .search-bar {
    flex-wrap: wrap;
  }
  .search-cat,
  .search-sort {
    width: 120px;
  }
}
</style>
