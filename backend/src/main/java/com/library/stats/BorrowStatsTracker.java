package com.library.stats;

import com.library.common.constant.BorrowStatusConstant;
import com.library.entity.BorrowRecord;
import com.library.mapper.BorrowRecordMapper;
import com.library.mapper.BorrowStatsMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 借阅统计写穿计数器（唯一生产实现，单实例进程内状态）。
 *
 * 写路径：borrow/returnBook/compensate 事务提交后（afterCommit）只做内存 O(1) 增量；
 * 回滚不改变计数。afterCommit 内绝不访问 DB / 开启新事务。读路径：每次读前先在锁外做一次
 * O(1) 的 SELECT COALESCE(MAX(id), 0) 探测，再在锁内 O(1) 读内存字段；仅首次使用 / 跨天 / dirty / MAX(id) 变化时在锁内访问 DB 重建。
 *
 * 重建与并发提交回调的防双计/防漏计（核心不变量）：
 * 1. 每个写穿事件分配全局唯一 token；事务内数据库写入成功后、提交前，先把
 *    PendingEvent(token,type,day,recordId,bookId) 放进 pendingByToken（ConcurrentHashMap，不加本类锁），
 *    不以记录 id 为 key，因此同一记录的 BORROW→RETURN/COMPENSATE 回调即使重叠也不会互相覆盖。
 * 2. 重建在持有 lock 时开一个 REPEATABLE READ 只读事务（一致性快照）做全部聚合，
 *    最后在同一快照内查询 pending 事件的 recordId 对应行，按事件类型判断该 token 是否已被快照计入：
 *    BORROW 看行是否存在、RETURN 看 status=2、COMPENSATE 看 status=3。
 * 3. 已计入快照的 token 记入 skipTokens；对应 afterCommit 回调按自己的 token 判断并跳过增量
 *    （快照已含）；未被快照看到的 pending 事件（提交晚于快照）由回调正常应用增量。
 * 4. pending 快照在重建锁内、聚合查询之后读取：之后才登记的事件其事务提交必晚于快照起点，
 *    不会被快照看到，因此回调一定应用而不漏计。
 * 5. afterCommit 发现未初始化 / 跨天 / 已有 dirty 时不重建也不增量，只标记 dirtyRebuild=true，
 *    由下一次读或定时 reconcile 重建（重建快照自然包含已提交数据）。
 * 6. 异常处理：afterCommit 捕获 Throwable → 记 warn + 标 dirtyRebuild + 移除自己的 pending；
 *    afterCompletion 无论状态都移除自己的 token 与 skip 标记，若 status==COMMITTED 且 token 仍在 pending
 *    （afterCommit 未执行/失败）→ 标 dirtyRebuild=true。任一侧回滚时 afterCompletion 移除 pending，不留脏事件。
 *
 * 外部变更收敛语义：
 * - 外部 INSERT 使 MAX(id) 变化、或库被重置（MAX(id) 与 lastId 不一致）、或 dirtyRebuild=true：
 *   下一次读立即重建；下一轮定时对账（约 30s 内）也会重建。
 * - 不改变 MAX(id) 的外部 UPDATE/DELETE：仅在无写入流量时的空闲全量重算周期内收敛
 *   （默认 idleRecheckMs=60s；需 pending 为空、距上次写入 ≥ idleRecheckMs 且距上次空闲全量重算
 *   ≥ idleRecheckMs）。持续写入期间空闲重算被推迟，不承诺 30s 内收敛。
 * - 仅支持单实例（多实例进程内计数不一致）。
 */
@Slf4j
@Component
public class BorrowStatsTracker implements BorrowStatsProvider {

    private static final int STATUS_BORROWING = BorrowStatusConstant.BORROWING;
    private static final int STATUS_RETURNED = BorrowStatusConstant.RETURNED;
    private static final int STATUS_COMPENSATED = BorrowStatusConstant.COMPENSATED;
    private static final long DEFAULT_IDLE_RECHECK_MS = 60000L;

    private final BorrowRecordMapper borrowRecordMapper;
    private final BorrowStatsMapper borrowStatsMapper;
    private final TransactionTemplate snapshotTemplate;
    private final Clock clock;
    /** 空闲全量重算间隔（libms.stats.idle-recheck-ms，默认 60s） */
    private final long idleRecheckMs;
    /** 毫秒来源（生产为 System.currentTimeMillis，测试可注入以确定性验证空闲窗口） */
    private final LongSupplier millisSource;

    /** 保护下方全部内存状态（临界区只做字段读写；重建时才在锁内访问 DB） */
    private final Object lock = new Object();
    private boolean initialized;
    private LocalDate trackedDay;
    private long totalRecords;
    private long todayBorrow;
    private long todayReturn;
    private final long[] statusCounts = new long[4];
    private Map<String, Long> monthCounts = new HashMap<>();
    /** 按图书统计的"在借+已赔偿"（status ∈ {BORROWING, COMPENSATED}）记录数；读写均受 lock 保护 */
    private Map<Long, Long> heldByBook = new HashMap<>();
    /** 追踪到的最大 borrow_record.id（重建取 MAX(id)，借书增量取 max(current, id)） */
    private long lastId;
    /** 最近一次成功应用增量的毫秒时刻（用于判断"距上次写入已 ≥ idleRecheckMs"） */
    private long lastWriteAtMillis;
    /** 最近一次全量重建（含首次/跨天/MAX(id) 变化/dirty/空闲重算）的毫秒时刻 */
    private long lastIdleRecheckAtMillis;
    /** 需要重建：提交回调未能增量（未初始化/跨天/已有 dirty/异常/afterCommit 未跑）时置位 */
    private boolean dirtyRebuild;
    /** 成功应用增量的序号（在 lock 内自增；volatile 供锁外探测前后比较，判断 MAX(id) 探测是否被并发提交打断） */
    private volatile long writeSeq;

    /** 事务内已登记、尚未完成（afterCommit/afterCompletion 未跑）的事件；key 为唯一 token，写入不经 lock */
    private final ConcurrentHashMap<Long, PendingEvent> pendingByToken = new ConcurrentHashMap<>();
    /** 全局唯一事件 token 分配器 */
    private final AtomicLong tokenSeq = new AtomicLong();
    /** 重建快照已经计入的待完成事件 token：对应 afterCommit 回调据此跳过，防止双计（重建在 lock 内写入，回调以并发安全 Set 精确移除） */
    private final Set<Long> skipTokens = ConcurrentHashMap.newKeySet();

    @Autowired
    public BorrowStatsTracker(BorrowRecordMapper borrowRecordMapper,
                              BorrowStatsMapper borrowStatsMapper,
                              PlatformTransactionManager transactionManager,
                              ObjectProvider<Clock> clockProvider,
                              @Value("${libms.stats.idle-recheck-ms:60000}") long idleRecheckMs) {
        this(borrowRecordMapper, borrowStatsMapper, transactionManager,
                clockProvider.getIfAvailable(Clock::systemDefaultZone),
                idleRecheckMs, System::currentTimeMillis);
    }

    /** 可显式注入 Clock（默认 Clock.systemDefaultZone()，便于跨天测试）；不注册新的 Clock Bean，避免与既有冲突 */
    public BorrowStatsTracker(BorrowRecordMapper borrowRecordMapper,
                              BorrowStatsMapper borrowStatsMapper,
                              PlatformTransactionManager transactionManager,
                              Clock clock) {
        this(borrowRecordMapper, borrowStatsMapper, transactionManager,
                clock, DEFAULT_IDLE_RECHECK_MS, System::currentTimeMillis);
    }

    /** 包内可见：注入空闲重算间隔与毫秒来源，便于测试确定性验证空闲窗口语义 */
    BorrowStatsTracker(BorrowRecordMapper borrowRecordMapper,
                       BorrowStatsMapper borrowStatsMapper,
                       PlatformTransactionManager transactionManager,
                       Clock clock,
                       long idleRecheckMs,
                       LongSupplier millisSource) {
        this.borrowRecordMapper = borrowRecordMapper;
        this.borrowStatsMapper = borrowStatsMapper;
        this.snapshotTemplate = new TransactionTemplate(transactionManager);
        // 重建只在读线程/定时对账线程执行（绝不在 afterCommit 回调内），REQUIRES_NEW 拿独立连接与一致性快照
        this.snapshotTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.snapshotTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshotTemplate.setReadOnly(true);
        this.clock = clock;
        this.idleRecheckMs = idleRecheckMs;
        this.millisSource = millisSource;
    }

    // ======================= 写路径（服务事务内调用） =======================

    /** 借书流水 insert 后调用（事务内）：提交后 total/todayBorrow/当月/在借 +1、该书 held +1；回滚不计数 */
    public void trackBorrow(Long recordId, LocalDate borrowDate, Long bookId) {
        if (recordId == null || borrowDate == null) {
            return;
        }
        track(new PendingEvent(tokenSeq.incrementAndGet(), EventType.BORROW, borrowDate, recordId, bookId));
    }

    /** 还书状态更新成功后调用（事务内）：提交后 todayReturn +1、在借 -1、已还 +1、该书 held -1；回滚不计数 */
    public void trackReturn(Long recordId, LocalDate returnDate, Long bookId) {
        if (recordId == null || returnDate == null) {
            return;
        }
        track(new PendingEvent(tokenSeq.incrementAndGet(), EventType.RETURN, returnDate, recordId, bookId));
    }

    /** 赔偿登记状态更新成功后调用（事务内）：提交后在借 -1、已赔偿 +1；不改 todayReturn/total/当月，该书 held 不变（1→3 仍计入） */
    public void trackCompensate(Long recordId, Long bookId) {
        if (recordId == null) {
            return;
        }
        track(new PendingEvent(tokenSeq.incrementAndGet(), EventType.COMPENSATE, null, recordId, bookId));
    }

    private void track(PendingEvent event) {
        // 先登记 pending 再注册回调：重建快照据此判断该行是否已计入快照（token 唯一，不覆盖其它事件）
        pendingByToken.put(event.token(), event);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    handleCommitted(event);
                }

                @Override
                public void afterCompletion(int status) {
                    // 无论提交还是回滚都精确移除自己的 token 与 skip 标记
                    skipTokens.remove(event.token());
                    boolean stillPending = pendingByToken.remove(event.token(), event);
                    if (status == TransactionSynchronization.STATUS_COMMITTED && stillPending) {
                        // afterCommit 未执行/失败：提交已成功但内存未增量，需要重建
                        log.warn("借阅统计 afterCompletion: afterCommit 未消费 pending（status={} id={} token={} type={}）",
                                status, event.recordId(), event.token(), event.type());
                        synchronized (lock) {
                            dirtyRebuild = true;
                        }
                    }
                }
            });
        } else {
            // 无事务同步上下文（未开启事务的直接调用）：按"已提交"立即应用
            handleCommitted(event);
        }
    }

    /** afterCommit 回调入口：只做内存增量；异常只标 dirty 并移除 pending，绝不影响业务返回 */
    private void handleCommitted(PendingEvent event) {
        try {
            applyCommitted(event);
        } catch (Throwable t) {
            // 提交已成功，回调失败不能影响业务返回；由下一次读/对账重建从 DB 补齐
            log.warn("借阅统计计数写穿回调失败（将由重建补齐）：id={}, token={}, type={}, err={}",
                    event.recordId(), event.token(), event.type(), t.toString());
            pendingByToken.remove(event.token(), event);
            skipTokens.remove(event.token());
            synchronized (lock) {
                dirtyRebuild = true;
            }
        }
    }

    private void applyCommitted(PendingEvent event) {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            try {
                if (!initialized || !today.equals(trackedDay) || dirtyRebuild) {
                    // 不重建、不增量：只标 dirty，由下一次读或定时 reconcile 重建（快照自然包含已提交数据）
                    dirtyRebuild = true;
                    return;
                }
                if (skipTokens.remove(event.token())) {
                    // 重建快照已计入本事件，跳过增量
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
                        if (event.bookId() != null) {
                            heldByBook.merge(event.bookId(), 1L, Long::sum);
                        }
                        if (event.recordId() > lastId) {
                            lastId = event.recordId();
                        }
                    }
                    case RETURN -> {
                        if (event.day().equals(trackedDay)) {
                            todayReturn++;
                        }
                        statusCounts[STATUS_BORROWING]--;
                        statusCounts[STATUS_RETURNED]++;
                        if (event.bookId() != null) {
                            heldByBook.merge(event.bookId(), -1L, Long::sum);
                        }
                    }
                    case COMPENSATE -> {
                        // BORROWING → COMPENSATED 仍计入 held（status IN (1,3)），heldByBook 不变
                        statusCounts[STATUS_BORROWING]--;
                        statusCounts[STATUS_COMPENSATED]++;
                    }
                }
                lastWriteAtMillis = millisSource.getAsLong();
                writeSeq++;
            } finally {
                // 精确移除自己的 pending（token 唯一，绝不误删其它事件）
                pendingByToken.remove(event.token(), event);
                skipTokens.remove(event.token());
            }
        }
    }

    // ======================= 读路径（O(1) + 一次 MAX(id) 探测） =======================

    @Override
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    /** 在锁外做 O(1) 的 MAX(id) 探测（获取连接时绝不持有本类状态锁，避免与提交回调互等） */
    private long probeMaxId() {
        return borrowStatsMapper.selectMaxId();
    }

    @Override
    public long totalRecords() {
        return readWithProbe(ProbeKind.TOTAL);
    }

    @Override
    public long todayBorrow() {
        return readWithProbe(ProbeKind.TODAY_BORROW);
    }

    @Override
    public long todayReturn() {
        return readWithProbe(ProbeKind.TODAY_RETURN);
    }

    @Override
    public long onBorrow() {
        return statusCount(STATUS_BORROWING);
    }

    @Override
    public long statusCount(int status) {
        LocalDate today = LocalDate.now(clock);
        long seq0 = writeSeq;
        long dbMaxId = probeMaxId();
        synchronized (lock) {
            ensureFreshLocked(today, dbMaxId, writeSeq != seq0);
            return status >= 1 && status <= 3 ? statusCounts[status] : 0L;
        }
    }

    @Override
    public long heldCountByBook(long bookId) {
        LocalDate today = LocalDate.now(clock);
        long seq0 = writeSeq;
        long dbMaxId = probeMaxId();
        synchronized (lock) {
            ensureFreshLocked(today, dbMaxId, writeSeq != seq0);
            return heldByBook.getOrDefault(bookId, 0L);
        }
    }

    @Override
    public Map<String, Long> monthlyBorrowCounts() {
        LocalDate today = LocalDate.now(clock);
        long seq0 = writeSeq;
        long dbMaxId = probeMaxId();
        synchronized (lock) {
            ensureFreshLocked(today, dbMaxId, writeSeq != seq0);
            return new HashMap<>(monthCounts);
        }
    }

    private long readWithProbe(ProbeKind kind) {
        LocalDate today = LocalDate.now(clock);
        long seq0 = writeSeq;
        long dbMaxId = probeMaxId();
        synchronized (lock) {
            ensureFreshLocked(today, dbMaxId, writeSeq != seq0);
            return switch (kind) {
                case TOTAL -> totalRecords;
                case TODAY_BORROW -> todayBorrow;
                case TODAY_RETURN -> todayReturn;
            };
        }
    }

    private enum ProbeKind { TOTAL, TODAY_BORROW, TODAY_RETURN }

    /**
     * 读路径新鲜度：dirty / 未初始化 / 跨天 / 库重置或外部 INSERT（见 needsRebuildForMaxId）→ 重建；
     * 正常稳态只多一次锁外的 O(1) SELECT COALESCE(MAX(id),0)。不改变 MAX(id) 的外部 UPDATE/DELETE
     * 不在读路径收敛（由空闲全量重算周期负责）。
     * 注意：dbMaxId 的探测必须在 {@code synchronized(lock)} 之外完成——锁内需要连接而连接池被
     * 等待本锁的提交回调占满时会形成互等超时。探测期间若有提交回调成功应用增量（writeSeq 变化），
     * 该 dbMaxId 可能早于 lastId（并发借书的 id 更大）而误判为"库重置"，因此这次不采用该探测值。
     */
    private void ensureFreshLocked(LocalDate today, long dbMaxId, boolean probeStale) {
        if (dirtyRebuild || !initialized || !today.equals(trackedDay)
                || (!probeStale && needsRebuildForMaxId(dbMaxId))) {
            rebuildLocked(today);
        }
    }

    /**
     * MAX(id) 与 lastId 不等的原因判定（调用方持有 lock）：
     * - 相等：无新行；
     * - dbMaxId < lastId：库被重置/回退 → 重建；
     * - dbMaxId > lastId 且 pending 中有该记录 id 的借书事件：本实例已提交但 afterCommit 尚未应用的
     *   借书，跳过重建（回调马上把 lastId/计数推进），避免在混合写流量下每次借书都误触发全量重建；
     * - 其他 dbMaxId > lastId：外部 INSERT → 重建。
     */
    private boolean needsRebuildForMaxId(long dbMaxId) {
        if (dbMaxId == lastId) {
            return false;
        }
        if (dbMaxId < lastId) {
            return true;
        }
        for (PendingEvent e : pendingByToken.values()) {
            if (e.recordId() == dbMaxId) {
                return false;
            }
        }
        return true;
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

    /** 定时静默对账：MAX(id) 变化/dirty/跨天立即安全重建；空闲且到间隔才全量重算，其余 no-op */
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
        // 锁外探测：获取连接时不持有状态锁（避免与等待锁的提交回调互等；20 并发 / Hikari 池 10 的场景）
        long seq0 = writeSeq;
        long dbMaxId = probeMaxId();
        synchronized (lock) {
            boolean probeStale = writeSeq != seq0;
            if (dirtyRebuild || !initialized || !today.equals(trackedDay)
                    || (!probeStale && needsRebuildForMaxId(dbMaxId))) {
                // dirty / 未初始化 / 跨天 / 外部 INSERT / 库被重置：安全重建
                rebuildLocked(today);
                return;
            }
            // 不改变 MAX(id) 的外部 UPDATE/DELETE：只在空闲且两个间隔都满足时全量重算
            long now = millisSource.getAsLong();
            boolean idle = pendingByToken.isEmpty()
                    && now - lastWriteAtMillis >= idleRecheckMs
                    && now - lastIdleRecheckAtMillis >= idleRecheckMs;
            if (idle) {
                rebuildLocked(today);
            }
            // 非空闲/未到间隔：no-op（不做任何 DB 写/long query）
        }
    }

    /** 立即强制全量重建（包内可见：供测试模拟空闲对账，生产不调用） */
    void reconcileIdleNow() {
        LocalDate today = LocalDate.now(clock);
        synchronized (lock) {
            rebuildLocked(today);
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
            Map<Long, Long> held = new HashMap<>();
            for (Map<String, Object> row : borrowStatsMapper.countHeldByBook()) {
                Object bookId = row.get("bookId");
                Object cnt = row.get("cnt");
                if (bookId != null && cnt != null) {
                    held.put(((Number) bookId).longValue(), ((Number) cnt).longValue());
                }
            }
            // 同一快照内按 token 判断在途事件是否已体现：pending 快照须在全部聚合查询之后取，
            // 之后才登记的事件其提交必晚于快照起点，不会被快照看到（由回调应用，不重复）
            Map<Long, PendingEvent> pending = new HashMap<>(pendingByToken);
            Set<Long> reflectedTokens = new HashSet<>();
            if (!pending.isEmpty()) {
                Set<Long> recordIds = new HashSet<>();
                for (PendingEvent e : pending.values()) {
                    recordIds.add(e.recordId());
                }
                Map<Long, BorrowRecord> rows = new HashMap<>();
                if (!recordIds.isEmpty()) {
                    for (BorrowRecord r : borrowRecordMapper.selectBatchIds(recordIds)) {
                        rows.put(r.getId(), r);
                    }
                }
                for (PendingEvent e : pending.values()) {
                    BorrowRecord row = rows.get(e.recordId());
                    if (row == null) {
                        continue; // 快照未见该行（尚未提交/已回滚）→ 留给回调应用或回滚丢弃
                    }
                    switch (e.type()) {
                        case BORROW -> reflectedTokens.add(e.token()); // 行已存在 ⇒ 借书 insert 已提交并被快照计入
                        case RETURN -> {
                            if (Integer.valueOf(STATUS_RETURNED).equals(row.getStatus())) {
                                reflectedTokens.add(e.token());
                            }
                        }
                        case COMPENSATE -> {
                            if (Integer.valueOf(STATUS_COMPENSATED).equals(row.getStatus())) {
                                reflectedTokens.add(e.token());
                            }
                        }
                    }
                }
            }
            return new Snapshot(total, maxId, borrowedToday, returnedToday, statuses, months, held, reflectedTokens);
        });
        if (snap == null) {
            return;
        }
        this.totalRecords = snap.total();
        this.todayBorrow = snap.todayBorrow();
        this.todayReturn = snap.todayReturn();
        System.arraycopy(snap.statusCounts(), 0, this.statusCounts, 0, this.statusCounts.length);
        this.monthCounts = new HashMap<>(snap.monthCounts());
        this.heldByBook = new HashMap<>(snap.heldByBook());
        this.lastId = snap.maxId();
        this.trackedDay = day;
        this.initialized = true;
        this.dirtyRebuild = false;
        this.skipTokens.clear();
        for (Long token : snap.reflectedTokens()) {
            if (pendingByToken.containsKey(token)) {
                this.skipTokens.add(token);
            }
        }
        this.lastIdleRecheckAtMillis = millisSource.getAsLong();
    }

    private record PendingEvent(long token, EventType type, LocalDate day, long recordId, Long bookId) {
    }

    private record Snapshot(long total, long maxId, long todayBorrow, long todayReturn,
                            long[] statusCounts, Map<String, Long> monthCounts, Map<Long, Long> heldByBook,
                            Set<Long> reflectedTokens) {
    }

    private enum EventType {
        BORROW, RETURN, COMPENSATE
    }
}
