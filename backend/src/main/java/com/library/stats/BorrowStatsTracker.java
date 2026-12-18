package com.library.stats;

import com.library.common.constant.BorrowStatusConstant;
import com.library.entity.BorrowRecord;
import com.library.mapper.BorrowRecordMapper;
import com.library.mapper.BorrowStatsMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 借阅统计写穿计数器（唯一生产实现，单实例进程内状态）。
 *
 * 写路径：borrow/returnBook/compensate 事务提交后（afterCommit）按记录 id 增量更新；
 * 回滚不改变计数。读路径：O(1) 读内存字段，仅首次使用 / 跨天 / 重建时访问 DB。
 *
 * 重建与并发提交回调的防双计/防漏计（核心不变量）：
 * 1. 事务内数据库写入成功后、提交前，先把事件放进 pendingById（ConcurrentHashMap，不加本类锁）；
 * 2. 重建在持有 lock 时开一个 REPEATABLE READ 只读事务（一致性快照）做全部聚合，
 *    最后在同一快照内查询 pending 的 id 对应行，判断该事件是否已被快照计入（reflected）：
 *    BORROW 看行是否存在、RETURN 看 status=2、COMPENSATE 看 status=3；
 * 3. reflected 的 id 记入 skipIds，对应 afterCommit 回调到来时跳过增量（快照已含）；
 *    未被快照看到的 pending 事件（提交晚于快照）由回调正常应用增量；
 * 4. pending 快照在重建锁内、聚合查询之后读取：之后才登记的事件其事务提交必晚于快照起点，
 *    不会被快照看到，因此回调一定应用而不漏计；
 * 5. 任一侧异常回滚时 afterCompletion 移除 pending，不留脏事件。
 * 同一借阅记录的 BORROW/RETURN/COMPENSATE 状态迁移由行锁严格串行且前一事件回调先于后续业务开始，
 * 故 pendingById 以记录 id 为 key 时每个 id 同时至多一个待完成事件。
 *
 * 外部变更：对账周期（默认 30s）检测 MAX(id) 与 lastId 不一致（外部插入/库重置）→ 安全重建；
 * 空闲窗口（上轮以来无写入活动、无在途事件）→ 全量重算，覆盖外部直接 SQL 的删改。
 * 有写入活动时本轮不覆盖计数，等写入停止后的空闲周期收敛。
 */
@Slf4j
@Component
public class BorrowStatsTracker implements BorrowStatsProvider {

    private static final int STATUS_BORROWING = BorrowStatusConstant.BORROWING;
    private static final int STATUS_RETURNED = BorrowStatusConstant.RETURNED;
    private static final int STATUS_COMPENSATED = BorrowStatusConstant.COMPENSATED;

    private final BorrowRecordMapper borrowRecordMapper;
    private final BorrowStatsMapper borrowStatsMapper;
    private final TransactionTemplate snapshotTemplate;
    private final Clock clock;

    /** 保护下方全部内存状态（临界区只做字段读写；重建时才在锁内访问 DB） */
    private final Object lock = new Object();
    private boolean initialized;
    private LocalDate trackedDay;
    private long totalRecords;
    private long todayBorrow;
    private long todayReturn;
    private final long[] statusCounts = new long[4];
    private Map<String, Long> monthCounts = new HashMap<>();
    /** 追踪到的最大 borrow_record.id（重建取 MAX(id)，借书增量取 max(current, id)） */
    private long lastId;
    /** 已应用的写入序号（每次增量应用 +1），用于对账判断"上轮以来是否有写入活动" */
    private long writeSeq;
    private long lastTickSeq;

    /** 事务内已登记、尚未完成（afterCommit/afterCompletion 未跑）的事件；写入不经 lock */
    private final ConcurrentHashMap<Long, PendingEvent> pendingById = new ConcurrentHashMap<>();
    /** 重建快照已经计入的待完成事件 id：对应 afterCommit 回调据此跳过，防止双计（受 lock 保护） */
    private final Set<Long> skipIds = new HashSet<>();

    @Autowired
    public BorrowStatsTracker(BorrowRecordMapper borrowRecordMapper,
                              BorrowStatsMapper borrowStatsMapper,
                              PlatformTransactionManager transactionManager,
                              ObjectProvider<Clock> clockProvider) {
        this(borrowRecordMapper, borrowStatsMapper, transactionManager,
                clockProvider.getIfAvailable(Clock::systemDefaultZone));
    }

    /** 可显式注入 Clock（默认 Clock.systemDefaultZone()，便于跨天测试）；不注册新的 Clock Bean，避免与既有冲突 */
    public BorrowStatsTracker(BorrowRecordMapper borrowRecordMapper,
                              BorrowStatsMapper borrowStatsMapper,
                              PlatformTransactionManager transactionManager,
                              Clock clock) {
        this.borrowRecordMapper = borrowRecordMapper;
        this.borrowStatsMapper = borrowStatsMapper;
        this.snapshotTemplate = new TransactionTemplate(transactionManager);
        // afterCommit 回调里也可能触发重建（首次使用/跨天），REQUIRES_NEW 确保拿到独立连接与一致性快照
        this.snapshotTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.snapshotTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshotTemplate.setReadOnly(true);
        this.clock = clock;
    }

    // ======================= 写路径（服务事务内调用） =======================

    /** 借书流水 insert 后调用（事务内）：提交后 total/todayBorrow/当月/在借 +1；回滚不计数 */
    public void trackBorrow(Long recordId, LocalDate borrowDate) {
        if (recordId == null || borrowDate == null) {
            return;
        }
        track(recordId, new PendingEvent(EventType.BORROW, borrowDate));
    }

    /** 还书状态更新成功后调用（事务内）：提交后 todayReturn +1、在借 -1、已还 +1；回滚不计数 */
    public void trackReturn(Long recordId, LocalDate returnDate) {
        if (recordId == null || returnDate == null) {
            return;
        }
        track(recordId, new PendingEvent(EventType.RETURN, returnDate));
    }

    /** 赔偿登记状态更新成功后调用（事务内）：提交后在借 -1、已赔偿 +1；不改 todayReturn/total/当月 */
    public void trackCompensate(Long recordId) {
        if (recordId == null) {
            return;
        }
        track(recordId, new PendingEvent(EventType.COMPENSATE, null));
    }

    private void track(long id, PendingEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 先登记 pending 再注册回调：重建快照据此判断该行是否已计入快照
            pendingById.put(id, event);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        applyCommitted(id, event);
                    } catch (Exception e) {
                        // 提交已成功，回调失败不能影响业务返回；下一轮对账/重建从 DB 补齐
                        log.warn("借阅统计计数写穿回调失败（将由重建补齐）：id={}, type={}, err={}",
                                id, event.type(), e.getMessage());
                    }
                }

                @Override
                public void afterCompletion(int status) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED) {
                        pendingById.remove(id, event);
                    }
                }
            });
        } else {
            // 无事务同步上下文（未开启事务的直接调用）：按"已提交"立即应用
            pendingById.put(id, event);
            applyCommitted(id, event);
        }
    }

    private void applyCommitted(long id, PendingEvent event) {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            try {
                if (!initialized || !today.equals(trackedDay)) {
                    // 首次使用或跨天：先用一致性快照重建（本事件已提交且已登记 pending，
                    // 快照会看到它并记入 skipIds，下面据此跳过增量，不会双计）
                    rebuildLocked(today);
                }
                if (skipIds.remove(id)) {
                    return;
                }
                switch (event.type()) {
                    case BORROW -> {
                        totalRecords++;
                        if (event.day().equals(trackedDay)) {
                            todayBorrow++;
                        }
                        monthCounts.merge(YearMonth.from(event.day()).toString(), 1L, Long::sum);
                        statusCounts[STATUS_BORROWING]++;
                        if (id > lastId) {
                            lastId = id;
                        }
                    }
                    case RETURN -> {
                        if (event.day().equals(trackedDay)) {
                            todayReturn++;
                        }
                        statusCounts[STATUS_BORROWING]--;
                        statusCounts[STATUS_RETURNED]++;
                    }
                    case COMPENSATE -> {
                        statusCounts[STATUS_BORROWING]--;
                        statusCounts[STATUS_COMPENSATED]++;
                    }
                }
                writeSeq++;
            } finally {
                pendingById.remove(id, event);
            }
        }
    }

    // ======================= 读路径（O(1)） =======================

    @Override
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    @Override
    public long totalRecords() {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            ensureFreshLocked(today);
            return totalRecords;
        }
    }

    @Override
    public long todayBorrow() {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            ensureFreshLocked(today);
            return todayBorrow;
        }
    }

    @Override
    public long todayReturn() {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            ensureFreshLocked(today);
            return todayReturn;
        }
    }

    @Override
    public long onBorrow() {
        return statusCount(STATUS_BORROWING);
    }

    @Override
    public long statusCount(int status) {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            ensureFreshLocked(today);
            return status >= 1 && status <= 3 ? statusCounts[status] : 0L;
        }
    }

    @Override
    public Map<String, Long> monthlyBorrowCounts() {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            ensureFreshLocked(today);
            return new HashMap<>(monthCounts);
        }
    }

    /** 首次使用或跨天时重建；正常稳态只做 initialized/trackedDay 两次比较 */
    private void ensureFreshLocked(LocalDate today) {
        if (!initialized || !today.equals(trackedDay)) {
            rebuildLocked(today);
        }
    }

    // ======================= 初始化 / 外部变更 / 对账 =======================

    /** 启动预热（失败不阻塞启动：首次读取或下一轮对账会重建） */
    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        try {
            reconcile();
        } catch (Exception e) {
            log.warn("借阅统计计数启动预热失败（首次读取/下一轮对账将重建）：{}", e.getMessage());
        }
    }

    /** 静默对账：有写入活动时不覆盖计数，空闲时全量重算；发现外部插入/库重置立即安全重建 */
    @Scheduled(fixedDelayString = "${libms.stats.reconcile-ms:30000}")
    public void scheduledReconcile() {
        try {
            reconcile();
        } catch (Exception e) {
            log.warn("借阅统计计数对账失败，将在下一轮重试：{}", e.getMessage());
        }
    }

    /** 执行一轮对账（定时任务与测试可直接调用） */
    public void reconcile() {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            // MAX(id) 走主索引 O(1)；放在锁内与增量应用（同样持锁更新 lastId）比较，避免并发写造成误判
            long dbMaxId = borrowStatsMapper.selectMaxId();
            if (!initialized || !today.equals(trackedDay) || dbMaxId != lastId) {
                // 未初始化 / 跨天 / 外部插入（MAX(id) 与 lastId 不一致）或库被重置：安全重建
                rebuildLocked(today);
                return;
            }
            if (writeSeq == lastTickSeq && pendingById.isEmpty()) {
                // 空闲窗口：全量重算，收敛外部直接 SQL 的删改（DELETE/UPDATE 不一定改变 MAX(id)）
                rebuildLocked(today);
            } else {
                // 有写入活动或在途事务：本轮不覆盖计数，记录序号待空闲周期再重算
                lastTickSeq = writeSeq;
            }
        }
    }

    /** 立即重建（包内可见：供测试确定性地构造"重建与在途提交竞态"场景） */
    void rebuildNow() {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            rebuildLocked(today);
        }
    }

    private void rebuildLocked(LocalDate day) {
        Snapshot snap = snapshotTemplate.execute(status -> {
            long total = borrowStatsMapper.countTotal();
            long maxId = borrowStatsMapper.selectMaxId();
            long borrowedToday = borrowStatsMapper.countBorrowedOn(day);
            long returnedToday = borrowStatsMapper.countReturnedOn(day);
            long[] statuses = new long[4];
            for (Map<String, Object> row : borrowStatsMapper.countByStatus()) {
                int s = ((Number) row.get("status")).intValue();
                if (s >= 1 && s <= 3) {
                    statuses[s] = ((Number) row.get("cnt")).longValue();
                }
            }
            Map<String, Long> months = new HashMap<>();
            for (Map<String, Object> row : borrowStatsMapper.countByMonth()) {
                Object month = row.get("month");
                if (month != null) {
                    months.put(String.valueOf(month), ((Number) row.get("cnt")).longValue());
                }
            }
            // 同一快照内判断在途事件是否已体现：pending 快照须在全部聚合查询之后取，
            // 之后才登记的事件其提交必晚于快照起点，不会被快照看到（由回调应用，不重复）
            Map<Long, PendingEvent> pending = new HashMap<>(pendingById);
            Set<Long> reflected = new HashSet<>();
            if (!pending.isEmpty()) {
                Map<Long, BorrowRecord> rows = new HashMap<>();
                for (BorrowRecord r : borrowRecordMapper.selectBatchIds(pending.keySet())) {
                    rows.put(r.getId(), r);
                }
                for (Map.Entry<Long, PendingEvent> e : pending.entrySet()) {
                    BorrowRecord row = rows.get(e.getKey());
                    if (row == null) {
                        continue; // 快照未见该行（尚未提交/已回滚）→ 留给回调应用或回滚丢弃
                    }
                    switch (e.getValue().type()) {
                        case BORROW -> reflected.add(e.getKey()); // 行已存在 ⇒ 借书 insert 已提交并被快照计入
                        case RETURN -> {
                            if (Integer.valueOf(STATUS_RETURNED).equals(row.getStatus())) {
                                reflected.add(e.getKey());
                            }
                        }
                        case COMPENSATE -> {
                            if (Integer.valueOf(STATUS_COMPENSATED).equals(row.getStatus())) {
                                reflected.add(e.getKey());
                            }
                        }
                    }
                }
            }
            return new Snapshot(total, maxId, borrowedToday, returnedToday, statuses, months, reflected);
        });
        if (snap == null) {
            return;
        }
        this.totalRecords = snap.total();
        this.todayBorrow = snap.todayBorrow();
        this.todayReturn = snap.todayReturn();
        System.arraycopy(snap.statusCounts(), 0, this.statusCounts, 0, this.statusCounts.length);
        this.monthCounts = new HashMap<>(snap.monthCounts());
        this.lastId = snap.maxId();
        this.trackedDay = day;
        this.initialized = true;
        this.skipIds.clear();
        for (Long id : snap.reflectedPendingIds()) {
            if (pendingById.containsKey(id)) {
                skipIds.add(id);
            }
        }
        this.lastTickSeq = this.writeSeq;
    }

    private record PendingEvent(EventType type, LocalDate day) {
    }

    private record Snapshot(long total, long maxId, long todayBorrow, long todayReturn,
                            long[] statusCounts, Map<String, Long> monthCounts,
                            Set<Long> reflectedPendingIds) {
    }

    private enum EventType {
        BORROW, RETURN, COMPENSATE
    }
}
