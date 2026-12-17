package com.gachi.gacha.server.favorite.signal.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutbox;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteType;
import com.gachi.gacha.server.favorite.trade.application.TradeFavoriteService;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.member.domain.auth.vo.OauthId;
import com.gachi.gacha.server.member.domain.auth.vo.OauthProviderType;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeInference;
import com.gachi.gacha.server.trade.domain.TradeInferenceJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 커밋된 할 일이 처리 중단, 실패, 동시 변경을 겪어도 최종 찜 상태로 신호를 갱신하는지 실제 DB에서 확인한다. */
@SpringBootTest
class FavoriteSignalOutboxRecoveryTest {

    private static final String KEYWORD = "치이카와";
    private static final long TIMEOUT_SECONDS = 10;
    private static final int CLAIM_ALL = 100;
    private static final long OTHER_TRADE_ID = Long.MAX_VALUE;

    @Autowired
    private FavoriteSignalOutboxWorker worker;

    @Autowired
    private FavoriteSignalOutboxService outboxService;

    @Autowired
    private FavoriteSignalService signals;

    @Autowired
    private TradeFavoriteService favorites;

    @Autowired
    private MemberJpaRepository members;

    @Autowired
    private TradeJpaRepository trades;

    @Autowired
    private TradeInferenceJpaRepository inferences;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    private Long memberId;
    private Long tradeId;

    @BeforeEach
    void setUp() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Member member = members.save(Member.builder()
                    .oauthId(new OauthId(UUID.randomUUID().toString(), OauthProviderType.KAKAO))
                    .nickname("outbox-recovery")
                    .build());
            Trade trade = trades.save(Trade.builder().member(member).title("할 일 복구 테스트").build());
            inferences.save(TradeInference.of(
                    trade.getId(), null, 1.0, Set.of(), Set.of(KEYWORD), LocalDateTime.now()));
            memberId = member.getId();
            tradeId = trade.getId();
        });
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from favorite_signal where member_id = ?", memberId);
        jdbc.update("delete from trade where id = ?", tradeId);
        jdbc.update("delete from member where id = ?", memberId);
    }

    @Test
    @DisplayName("찜을 저장하면 워커가 신호를 만들고, 취소하면 지운다")
    void worker_followsFavoriteState() {
        favorites.add(memberId, tradeId);
        worker.poll();
        await(() -> status().equals("DONE"));
        assertThat(findSignals()).containsExactly(KEYWORD);
        assertThat(row().get("processed_at")).isNotNull();

        favorites.remove(memberId, tradeId);
        assertThat(status()).isEqualTo("PENDING");
        worker.poll();
        await(() -> status().equals("DONE"));
        assertThat(findSignals()).isEmpty();
    }

    @Test
    @DisplayName("워커가 가져간 뒤 죽은 할 일은 가져간 시간이 지나기 전에는 조회되지 않고, 지나면 다시 처리된다")
    void abandonedTask_isReclaimedAfterLease() {
        favorites.add(memberId, tradeId);
        claimMine();

        assertThat(claimed(outboxService.claim(CLAIM_ALL))).isEmpty();

        makeDue();
        worker.poll();
        await(() -> status().equals("DONE"));
        assertThat(findSignals()).containsExactly(KEYWORD);
        assertThat(row().get("attempt_count")).isEqualTo(2);
    }

    @Test
    @DisplayName("신호를 갱신하는 동안 찜이 취소되면 할 일이 남아 취소까지 반영된다")
    void changeWhileProcessing_isProcessedAgain() {
        favorites.add(memberId, tradeId);
        FavoriteSignalOutbox task = claimMine();
        signals.rebuildForTradeFavorite(memberId, tradeId);

        favorites.remove(memberId, tradeId);
        outboxService.complete(task);

        assertThat(status()).isEqualTo("PENDING");
        worker.poll();
        await(() -> status().equals("DONE"));
        assertThat(findSignals()).isEmpty();
    }

    @Test
    @DisplayName("실패한 할 일은 미뤘다가 다시 시도하고, 시도를 모두 쓰면 FAILED로 남긴다")
    void failure_retriesThenGivesUp() {
        favorites.add(memberId, tradeId);

        for (int attempt = 1; attempt < FavoriteSignalOutboxService.MAX_ATTEMPTS; attempt++) {
            assertThat(outboxService.fail(claimMine(), new IllegalStateException("갱신 실패"))).isFalse();
            assertThat(status()).isEqualTo("PENDING");
            assertThat(claimed(outboxService.claim(CLAIM_ALL))).isEmpty();
            makeDue();
        }
        assertThat(outboxService.fail(claimMine(), new IllegalStateException("갱신 실패"))).isTrue();

        assertThat(status()).isEqualTo("FAILED");
        assertThat((String) row().get("last_error")).contains("갱신 실패");
        makeDue();
        assertThat(claimed(outboxService.claim(CLAIM_ALL))).isEmpty();
    }

    @Test
    @DisplayName("포기한 할 일을 다시 시도해 성공하면 신호가 찜 상태와 맞는다")
    void retryFailed_recoversSignals() {
        favorites.add(memberId, tradeId);
        giveUp(tradeId);

        worker.retryFailed();
        assertThat(status()).isEqualTo("PENDING");
        worker.poll();

        await(() -> status().equals("DONE"));
        assertThat(findSignals()).containsExactly(KEYWORD);
    }

    @Test
    @DisplayName("되돌린 할 일이 또 실패하면 한 번 만에 FAILED로 돌아간다")
    void retryFailed_triesOnlyOnce() {
        favorites.add(memberId, tradeId);
        giveUp(tradeId);

        worker.retryFailed();

        assertThat(outboxService.fail(claimMine(), new IllegalStateException("갱신 실패"))).isTrue();
        assertThat(status()).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("개수를 제한하면 오래전에 시도한 할 일부터 되돌린다")
    void retryFailed_reopensOldestWithinLimit() {
        favorites.add(memberId, tradeId);
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                outboxService.enqueue(memberId, FavoriteType.TRADE, OTHER_TRADE_ID));
        giveUp(tradeId);
        giveUp(OTHER_TRADE_ID);
        jdbc.update("update favorite_signal_outbox set updated_at = '2000-01-01' where member_id = ? and target_id = ?",
                memberId, OTHER_TRADE_ID);

        assertThat(outboxService.retryFailed(1)).isEqualTo(1);

        assertThat(status()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject(
                "select status from favorite_signal_outbox where member_id = ? and target_id = ?",
                String.class, memberId, OTHER_TRADE_ID)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("다른 워커가 고르는 중인 할 일은 기다리지 않고 건너뛴다")
    void lockedTask_isSkipped() {
        favorites.add(memberId, tradeId);
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        outer.executeWithoutResult(status -> {
            jdbc.queryForList("select id from favorite_signal_outbox where member_id = ? for update", memberId);
            List<FavoriteSignalOutbox> others = CompletableFuture
                    .supplyAsync(() -> outboxService.claim(CLAIM_ALL))
                    .orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();
            assertThat(claimed(others)).isEmpty();
        });

        assertThat(claimed(outboxService.claim(CLAIM_ALL))).hasSize(1);
    }

    private FavoriteSignalOutbox claimMine() {
        List<FavoriteSignalOutbox> mine = claimed(outboxService.claim(CLAIM_ALL));
        assertThat(mine).hasSize(1);
        return mine.getFirst();
    }

    private List<FavoriteSignalOutbox> claimed(final List<FavoriteSignalOutbox> tasks) {
        return tasks.stream().filter(task -> memberId.equals(task.getMemberId())).toList();
    }

    private void makeDue() {
        jdbc.update("update favorite_signal_outbox set next_attempt_at = ? where member_id = ?",
                LocalDateTime.now().minusSeconds(1), memberId);
    }

    private void giveUp(final Long targetId) {
        jdbc.update("""
                update favorite_signal_outbox set status = 'FAILED', attempt_count = ?, last_error = 'timeout'
                where member_id = ? and target_id = ?
                """, FavoriteSignalOutboxService.MAX_ATTEMPTS, memberId, targetId);
    }

    private String status() {
        return (String) row().get("status");
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap(
                "select * from favorite_signal_outbox where member_id = ? and favorite_type = ? and target_id = ?",
                memberId, FavoriteType.TRADE.name(), tradeId);
    }

    private List<String> findSignals() {
        return jdbc.queryForList("select signal_value from favorite_signal where member_id = ?", String.class, memberId);
    }

    private void await(final BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("할 일이 시간 안에 처리되지 않았습니다. " + row());
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("대기 중 인터럽트가 발생했습니다.", e);
            }
        }
    }
}
