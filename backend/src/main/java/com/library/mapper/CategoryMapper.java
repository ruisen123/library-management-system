package com.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.library.entity.Category;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * Category 表 Mapper：继承 BaseMapper 获得通用 CRUD 能力，复杂查询在此扩展
 */
@Mapper
public interface CategoryMapper extends BaseMapper<Category> {

    /**
     * 按主键锁定分类物理行（FOR UPDATE，不附加 deleted 过滤：先锁行，再由 selectById 判断是否已删）。
     * 与图书新增/编辑/导入的父行锁互斥，避免删除分类与引用该分类的图书写入并发穿透。
     */
    @Select("SELECT id FROM category WHERE id = #{id} FOR UPDATE")
    Long lockByIdForUpdate(@Param("id") Long id);

    /** 锁定全部分类行（按 id 升序）：批量导入期间禁止并发删除分类，父表很小可接受。 */
    @Select("SELECT id FROM category ORDER BY id FOR UPDATE")
    List<Long> lockAllForUpdate();
}
