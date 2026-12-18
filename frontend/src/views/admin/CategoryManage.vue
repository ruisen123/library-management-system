<template>
  <!-- 分类管理：分类列表 + 新增 / 编辑 / 删除 -->
  <div v-loading="loading" class="libms-page">
    <PageHeader title="分类管理">
      <template #extra>
        <el-button type="primary" @click="openDialog(null)">
          <el-icon><Plus /></el-icon>&nbsp;新增分类
        </el-button>
      </template>
    </PageHeader>

    <div class="page-card libms-card">
      <el-table :data="list" stripe>
        <el-table-column prop="name" label="分类名称" min-width="300" class-name="cell-primary" />
        <el-table-column prop="sort" label="排序值" width="80" class-name="cell-num" />
        <el-table-column
          prop="createTime"
          label="创建时间"
          min-width="200"
          class-name="cell-secondary"
        />
        <el-table-column label="操作" width="110">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDialog(row)">编辑</el-button>
            <el-button link type="danger" @click="removeRow(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty
            v-if="!loading"
            description="还没有分类，点右上角「新增分类」建立第一个"
            :image-size="120"
          />
        </template>
      </el-table>
    </div>

    <!-- 新增 / 编辑弹窗 -->
    <el-dialog
      v-model="dialog.visible"
      :title="dialog.form.id ? '编辑分类' : '新增分类'"
      width="480px"
    >
      <el-form ref="formRef" :model="dialog.form" :rules="rules" label-width="80px">
        <el-form-item label="分类名称" prop="name">
          <el-input v-model="dialog.form.name" placeholder="请输入分类名称" />
        </el-form-item>
        <el-form-item label="排序值" prop="sort">
          <el-input-number v-model="dialog.form.sort" :min="0" :max="999" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import PageHeader from '@/components/layout/PageHeader.vue'
import { listCategories, addCategory, updateCategory, deleteCategory } from '@/api/category'
import { useCrudPage } from '@/composables/useCrudPage'

const { loading, saving, list, formRef, dialog, openDialog, save, removeRow } = useCrudPage({
  fetchList: listCategories,
  create: addCategory,
  update: updateCategory,
  remove: (row) => deleteCategory(row.id),
  emptyForm: () => ({ name: '', sort: 1 }),
  entityLabel: '分类'
})

const rules = {
  name: [{ required: true, message: '请输入分类名称', trigger: 'blur' }]
}
</script>
