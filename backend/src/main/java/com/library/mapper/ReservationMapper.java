package com.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.library.entity.Reservation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * Reservation 表 Mapper
 */
@Mapper
public interface ReservationMapper extends BaseMapper<Reservation> {

    /**
     * 该书已分配过的最大预约序号（含历史记录，避免取消后序号复用造成排队歧义）。
     *
     * 不加锁（普通快照读）：调用方 reserve() 在读取之前已用 bookMapper.lockByIdForUpdate 锁住图书行，
     * 同书的预约/取消/顺延/借还全部被该图书行锁串行化；且预约写事务以 READ COMMITTED 运行，
     * 每条普通读都是语句级新快照，能看到最新已提交的值 → 不会算出相同序号。
     *
     * 2026-12-17 死锁修复（压测真实暴露：1/9057 请求）：此前这里用 FOR UPDATE，MAX() 走
     * uk_reservation_book_queue(book_id, queue_no) 索引；当目标书还没有预约记录时，当前读会锁住
     * "上一本书"的最后一条索引记录（并连带其主键行），与相邻书的取消/顺延事务（先改主键行、再锁本表
     * 索引记录）形成 AB-BA 死锁。READ COMMITTED 下 FOR UPDATE 仍会等上一本的记录，只有普通读
     * 完全不碰预约表锁（0 锁）才能从根上消除跨书锁耦合。
     */
    @Select("SELECT IFNULL(MAX(queue_no), 0) FROM reservation WHERE book_id = #{bookId}")
    Integer selectMaxQueueNo(@Param("bookId") Long bookId);

    /**
     * 当前读：锁住该书全部有效预约（排队中 + 待取书），按 queue_no 排序。保留 FOR UPDATE 是为了拿到
     * 最新已提交状态（promoteNext 的调用方在加锁前可能已有更早的读语句）。调用方已持有图书行锁，
     * 同书并发已被串行化，锁序仍为 book -> reservation。
     *
     * 2026-12-17：调用 promoteNext 的写事务统一以 READ COMMITTED 运行——该隔离级别下本查询只锁
     * 实际匹配的本书记录（记录锁，无间隙锁），不会再对"下一本书的第一条索引记录"加间隙锁而阻塞
     * 其他书的预约插入（REPEATABLE READ 下实测会加 X,GAP 锁并拦住相邻书的插入）。
     */
    @Select("SELECT * FROM reservation WHERE book_id = #{bookId} AND status IN (1, 2) "
            + "ORDER BY queue_no FOR UPDATE")
    List<Reservation> selectActiveByBookForUpdate(@Param("bookId") Long bookId);

    /**
     * 批量统计各书"待取书"预约数（status=2）。
     * 供图书列表/详情展示"真实可借数"（stock - 待取预约数）：
     * 待取预约不扣库存（保持巡检 R1 口径），所以必须单独统计，否则会出现
     * "显示可借 6 本、实际 6 本都被预约占住、一借就被拒"的显示与事实不一致。
     */
    @Select("<script>SELECT book_id AS bookId, COUNT(*) AS cnt FROM reservation "
            + "WHERE status = 2 AND book_id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "GROUP BY book_id</script>")
    List<Map<String, Object>> countReadyByBookIds(@Param("ids") List<Long> ids);

    /** 统计同书前面还有多少位有效预约（排队中 + 待取书） */
    @Select("SELECT COUNT(*) FROM reservation WHERE book_id = #{bookId} "
            + "AND status IN (1, 2) AND queue_no < #{queueNo}")
    Integer countAhead(@Param("bookId") Long bookId, @Param("queueNo") Integer queueNo);
}
