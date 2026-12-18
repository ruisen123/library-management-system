package com.library.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 借阅写穿统计计数器的重建/对账专用只读查询（仅 BorrowStatsTracker 使用）。
 * 聚合查询只在启动/首次使用/每日跨天/dirty/MAX(id) 变化/空闲全量重算时执行，
 * 不进入借书、还书、列表热路径；读路径每次只额外探测一次 O(1) 的 selectMaxId。
 */
@Mapper
public interface BorrowStatsMapper {

    @Select("SELECT COUNT(*) FROM borrow_record")
    long countTotal();

    /** 当前最大主键（走主索引，O(1)）；用于检测外部插入/库重置 */
    @Select("SELECT COALESCE(MAX(id), 0) FROM borrow_record")
    long selectMaxId();

    @Select("SELECT COUNT(*) FROM borrow_record WHERE borrow_date = #{day}")
    long countBorrowedOn(@Param("day") LocalDate day);

    @Select("SELECT COUNT(*) FROM borrow_record WHERE status = 2 AND return_date = #{day}")
    long countReturnedOn(@Param("day") LocalDate day);

    @Select("SELECT status AS status, COUNT(*) AS cnt FROM borrow_record GROUP BY status")
    List<Map<String, Object>> countByStatus();

    @Select("SELECT borrow_month AS month, COUNT(*) AS cnt FROM borrow_record GROUP BY borrow_month")
    List<Map<String, Object>> countByMonth();

    /** 按图书统计"在借+已赔偿"（status IN (1,3)）记录数，供 BookServiceImpl.update 库存自洽校验 */
    @Select("SELECT book_id AS bookId, COUNT(*) AS cnt FROM borrow_record WHERE status IN (1, 3) GROUP BY book_id")
    List<Map<String, Object>> countHeldByBook();
}
