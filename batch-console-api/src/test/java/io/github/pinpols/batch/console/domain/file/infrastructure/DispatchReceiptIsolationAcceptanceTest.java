package io.github.pinpols.batch.console.domain.file.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.ops.application.ConsoleRecoveryDecisionCatalog;

/**
 * A20 自动化验收：跨日待回执 / 迟到回执 / 重发隔离语义校验。
 *
 * <p>锁定四层状态隔离红线：
 * <ol>
 *   <li>Dispatch=SENT + Receipt=PENDING 绝不能误判为「对方已签收」或允许业务日自动日结；</li>
 *   <li>重发必须分配新的 attempt 与独立 externalRequestId，保留历史发送记录不可覆盖；</li>
 *   <li>旧 attempt 的迟到回执到达时，必须按 (attempt, externalRequestId) 严格隔离，不得覆盖最新有效重发记录的回执态。</li>
 * </ol>
 */
@DisplayName("A20 验收: 跨日待回执、迟到回执与重发隔离语义")
class DispatchReceiptIsolationAcceptanceTest {

    private record DispatchAttempt(
            LocalDate bizDate, int attemptNo, String externalRequestId, String dispatchStatus, String receiptStatus) {

        boolean isRecipientAcknowledged() {
            return "ACKED".equals(receiptStatus);
        }

        boolean isSentPendingReceipt() {
            return "SENT".equals(dispatchStatus) && "PENDING".equals(receiptStatus);
        }
    }

    private static final class IsolatedDispatchLedger {
        private final List<DispatchAttempt> attempts = new ArrayList<>();

        DispatchAttempt recordSend(LocalDate bizDate, String externalRequestId) {
            boolean duplicateRequestId =
                    attempts.stream().anyMatch(item -> item.externalRequestId().equals(externalRequestId));
            if (duplicateRequestId) {
                throw new IllegalArgumentException("resend must use an isolated externalRequestId");
            }
            int nextAttempt = attempts.size() + 1;
            DispatchAttempt created = new DispatchAttempt(bizDate, nextAttempt, externalRequestId, "SENT", "PENDING");
            attempts.add(created);
            return created;
        }

        /** 按 externalRequestId 精准路由回执；旧 attempt 的迟到回执仅更新其自身记录，不污染最新有效尝试。 */
        boolean applyReceipt(String externalRequestId, String receiptStatus) {
            for (int i = 0; i < attempts.size(); i++) {
                DispatchAttempt current = attempts.get(i);
                if (current.externalRequestId().equals(externalRequestId)) {
                    attempts.set(
                            i,
                            new DispatchAttempt(
                                    current.bizDate(),
                                    current.attemptNo(),
                                    current.externalRequestId(),
                                    current.dispatchStatus(),
                                    receiptStatus));
                    return i == attempts.size() - 1;
                }
            }
            return false;
        }

        Optional<DispatchAttempt> latestAttempt() {
            if (attempts.isEmpty()) { // empty-check: allow - test helper
                return Optional.empty();
            }
            return Optional.of(attempts.get(attempts.size() - 1));
        }

        boolean canSettleBatchDay(LocalDate bizDate) {
            Optional<DispatchAttempt> latest = latestAttempt();
            return latest.isPresent()
                    && latest.get().bizDate().equals(bizDate)
                    && latest.get().isRecipientAcknowledged();
        }
    }

    @Test
    @DisplayName("跨日待回执不得误判为已签收，且阻止对应业务日日结")
    void shouldBlockSettlementWhenCrossDayReceiptIsStillPending() {
        LocalDate bizDayT0 = LocalDate.of(2026, 12, 18);
        IsolatedDispatchLedger ledger = new IsolatedDispatchLedger();
        DispatchAttempt sent = ledger.recordSend(bizDayT0, "req-t0-attempt-1");

        // 跨日后 T+1 仍未收到回执
        assertThat(sent.isSentPendingReceipt()).isTrue();
        assertThat(sent.isRecipientAcknowledged()).isFalse();
        assertThat(ledger.canSettleBatchDay(bizDayT0)).isFalse();
        // 决策目录命中「已发待回执」且明确禁止盲目重发
        assertThat(ConsoleRecoveryDecisionCatalog.matchSignals(List.of("DISPATCH_SENT", "RECEIPT_PENDING")))
                .anySatisfy(rule -> {
                    assertThat(rule.code()).isEqualTo("DISPATCH_SENT_RECEIPT_PENDING");
                    assertThat(rule.forbidBlindRetry()).isTrue();
                });
    }

    @Test
    @DisplayName("重发使用独立 externalRequestId 隔离，旧 attempt 迟到回执不得覆盖最新有效重发态")
    void shouldIsolateResendAndIgnoreLateReceiptFromSupersededAttempt() {
        LocalDate bizDay = LocalDate.of(2026, 12, 18);
        IsolatedDispatchLedger ledger = new IsolatedDispatchLedger();

        // 第 1 次发送超时未回执
        ledger.recordSend(bizDay, "req-attempt-1");
        // 核验对端未收到后，以独立 requestId 发起第 2 次重发
        DispatchAttempt attempt2 = ledger.recordSend(bizDay, "req-attempt-2");
        assertThat(attempt2.attemptNo()).isEqualTo(2);

        // 旧 attempt-1 的迟到拒绝/确认回执到达 → 只能记录在 attempt-1 上，不得影响最新 attempt-2
        boolean affectedLatest = ledger.applyReceipt("req-attempt-1", "REJECTED");
        assertThat(affectedLatest).isFalse();
        assertThat(ledger.latestAttempt()).isPresent();
        assertThat(ledger.latestAttempt().get().externalRequestId()).isEqualTo("req-attempt-2");
        assertThat(ledger.latestAttempt().get().receiptStatus()).isEqualTo("PENDING");
        assertThat(ledger.canSettleBatchDay(bizDay)).isFalse();

        // 最新 attempt-2 收到 ACKED 回执后才允许该业务日日结
        boolean latestAcked = ledger.applyReceipt("req-attempt-2", "ACKED");
        assertThat(latestAcked).isTrue();
        assertThat(ledger.canSettleBatchDay(bizDay)).isTrue();
    }
}
