package com.library.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.library.common.constant.NotificationConstant;
import com.library.config.NotificationProperties;
import com.library.entity.Notification;
import com.library.entity.SysUser;
import com.library.mapper.NotificationMapper;
import com.library.mapper.SysUserMapper;
import com.library.service.NotificationEmailService;
import com.library.vo.EmailDispatchVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 通知邮件投递实现
 *
 * 可靠性口径（工程实现，不包装成创新点）：
 * 1. 认领式发送：先条件更新为"发送中"，抢到才发，避免定时任务与手动扫描重复投递；
 * 2. 网络 I/O 一律在数据库事务之外，发送慢/SMTP 不可达不会拖住业务连接；
 * 3. 失败按退避重试，超过上限置为"失败"；进程崩溃残留的"发送中"由超时回收兜底；
 * 4. 语义为"至少一次"：极端情况下（已发出但回写前崩溃）可能重复一封，正文不含敏感信息。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationEmailServiceImpl implements NotificationEmailService {

    /** 退避间隔（分钟），第 n 次失败后取第 n 个值 */
    private static final int[] BACKOFF_MINUTES = {1, 5, 30, 120, 360};
    /** "发送中"超过该分钟数视为进程遗留，回收重投 */
    private static final int SENDING_LEASE_MINUTES = 10;

    private final NotificationMapper notificationMapper;
    private final SysUserMapper sysUserMapper;
    private final NotificationProperties properties;
    private final ObjectProvider<JavaMailSender> mailSenderProvider;

    /** 邮件派发互斥：定时任务与手动 scan 可能并发调用 dispatch()，同一时刻只允许一路认领/发送 */
    private final AtomicBoolean dispatching = new AtomicBoolean(false);

    @Override
    public EmailDispatchVO dispatch() {
        EmailDispatchVO result = new EmailDispatchVO();
        NotificationProperties.Email cfg = properties.getEmail();
        if (!cfg.isEnabled()) {
            return result;
        }
        // 定时任务与手动 scan 都会进入 dispatch()：互斥保证同一时刻只有一路派发，避免重复投递
        if (!dispatching.compareAndSet(false, true)) {
            return result;
        }
        try {
            recoverStaleSending();
            LocalDateTime now = LocalDateTime.now();
            List<Notification> pending = notificationMapper.selectList(new LambdaQueryWrapper<Notification>()
                    .in(Notification::getEmailStatus, NotificationConstant.EMAIL_PENDING, NotificationConstant.EMAIL_RETRY)
                    .and(w -> w.isNull(Notification::getNextAttemptTime)
                            .or().le(Notification::getNextAttemptTime, now))
                    .lt(Notification::getEmailAttempts, cfg.getMaxAttempts())
                    .orderByAsc(Notification::getId)
                    .last("LIMIT " + Math.max(cfg.getBatchSize(), 1)));

            for (Notification n : pending) {
                int baseAttempts = n.getEmailAttempts() == null ? 0 : n.getEmailAttempts();
                // 认领：只有把状态从 0/2 抢到 5 的那一次才真正发送；
                // 同时校验 attempts 与退避时间，避免把别的派发者刚写回的 RETRY/新次数再次抢发
                int claimed = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                        .eq(Notification::getId, n.getId())
                        .in(Notification::getEmailStatus,
                                NotificationConstant.EMAIL_PENDING, NotificationConstant.EMAIL_RETRY)
                        .eq(Notification::getEmailAttempts, baseAttempts)
                        .lt(Notification::getEmailAttempts, cfg.getMaxAttempts())
                        .and(w -> w.isNull(Notification::getNextAttemptTime)
                                .or().le(Notification::getNextAttemptTime, now))
                        .set(Notification::getEmailStatus, NotificationConstant.EMAIL_SENDING));
                if (claimed == 0) {
                    continue;
                }
                sendOne(n, cfg, result, baseAttempts);
            }
            return result;
        } finally {
            dispatching.set(false);
        }
    }

    private void sendOne(Notification n, NotificationProperties.Email cfg, EmailDispatchVO result, int baseAttempts) {
        SysUser user = sysUserMapper.selectById(n.getUserId());
        if (user == null || StrUtil.isBlank(user.getEmail())
                || Integer.valueOf(0).equals(user.getEmailNotify())) {
            markSkipped(n.getId(), baseAttempts);
            result.setSkipped(result.getSkipped() + 1);
            return;
        }
        if (cfg.isSkipIfRead() && NotificationConstant.READ_YES.equals(n.getReadFlag())) {
            // 用户已在站内读过，不再重复发邮件
            markSkipped(n.getId(), baseAttempts);
            result.setSkipped(result.getSkipped() + 1);
            return;
        }
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        if (sender == null) {
            markFailure(n, "邮件服务未配置（缺少 JavaMailSender）", baseAttempts);
            result.setFailed(result.getFailed() + 1);
            return;
        }
        try {
            var message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(cfg.getFrom());
            helper.setTo(user.getEmail());
            helper.setSubject("[LibMS] " + StrUtil.blankToDefault(n.getTitle(), "系统通知"));
            helper.setText(StrUtil.blankToDefault(n.getContent(), ""), false);
            sender.send(message);
            // 回写同时校验 SENDING 与 baseAttempts：若记录在发送期间已被回收并被另一路重新认领，
            // 本次旧线程的回写影响 0 行，只告警不覆盖新认领者的活跃记录，也不计入 sent。
            int rows = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                    .eq(Notification::getId, n.getId())
                    .eq(Notification::getEmailStatus, NotificationConstant.EMAIL_SENDING)
                    .eq(Notification::getEmailAttempts, baseAttempts)
                    .set(Notification::getEmailStatus, NotificationConstant.EMAIL_SENT)
                    .set(Notification::getEmailSentTime, LocalDateTime.now())
                    .set(Notification::getEmailError, null));
            if (rows > 0) {
                result.setSent(result.getSent() + 1);
            } else {
                log.warn("通知邮件发送成功但回写未命中（记录可能已被回收并重新认领）：id={}", n.getId());
            }
        } catch (Exception e) {
            log.warn("通知邮件发送失败 id={} err={}", n.getId(), e.getMessage());
            markFailure(n, e.getMessage(), baseAttempts);
            result.setFailed(result.getFailed() + 1);
        }
    }

    private void markSkipped(Long id, int baseAttempts) {
        int rows = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getId, id)
                .eq(Notification::getEmailStatus, NotificationConstant.EMAIL_SENDING)
                .eq(Notification::getEmailAttempts, baseAttempts)
                .set(Notification::getEmailStatus, NotificationConstant.EMAIL_SKIPPED));
        if (rows == 0) {
            log.warn("通知邮件跳过回写未命中（记录可能已被回收并重新认领）：id={}", id);
        }
    }

    private void markFailure(Notification n, String error, int baseAttempts) {
        int attempts = baseAttempts + 1;
        int max = Math.max(properties.getEmail().getMaxAttempts(), 1);
        int slot = Math.min(attempts, BACKOFF_MINUTES.length) - 1;
        int rows = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getId, n.getId())
                .eq(Notification::getEmailStatus, NotificationConstant.EMAIL_SENDING)
                .eq(Notification::getEmailAttempts, baseAttempts)
                .set(Notification::getEmailAttempts, attempts)
                .set(Notification::getEmailStatus,
                        attempts >= max ? NotificationConstant.EMAIL_FAILED : NotificationConstant.EMAIL_RETRY)
                .set(Notification::getNextAttemptTime,
                        attempts >= max ? null : LocalDateTime.now().plusMinutes(BACKOFF_MINUTES[Math.max(slot, 0)]))
                .set(Notification::getEmailError, StrUtil.maxLength(StrUtil.blankToDefault(error, "未知错误"), 500)));
        if (rows == 0) {
            log.warn("通知邮件失败回写未命中（记录可能已被回收并重新认领）：id={}", n.getId());
        }
    }

    private void recoverStaleSending() {
        int recovered = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getEmailStatus, NotificationConstant.EMAIL_SENDING)
                .lt(Notification::getUpdateTime, LocalDateTime.now().minusMinutes(SENDING_LEASE_MINUTES))
                .set(Notification::getEmailStatus, NotificationConstant.EMAIL_RETRY));
        if (recovered > 0) {
            log.warn("回收 {} 条超时未回写的邮件（发送中 → 重试）", recovered);
        }
    }
}
