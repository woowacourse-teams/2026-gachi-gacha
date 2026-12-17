package com.gachi.gacha.server.favorite.signal.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gachi.gacha.server.favorite.signal.domain.FavoriteType;
import com.gachi.gacha.server.favorite.signal.infra.FavoriteSignalExecutorConfig;
import com.gachi.gacha.server.favorite.trade.application.event.TradeFavoriteChangedEvent;
import com.gachi.gacha.server.favorite.trade.domain.TradeFavorite;
import com.gachi.gacha.server.favorite.trade.domain.TradeFavoriteJpaRepository;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.member.domain.auth.vo.OauthId;
import com.gachi.gacha.server.member.domain.auth.vo.OauthProviderType;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeInference;
import com.gachi.gacha.server.trade.domain.TradeInferenceJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 이벤트와 outbox 워커를 거쳐, 락 대기가 몰려도 다른 요청이 쓸 DB 커넥션이 남는지 확인한다. */
@SpringBootTest
class FavoriteSignalConnectionUsageTest {

    private static final String KEYWORD = "치이카와";
    private static final int MEMBER_COUNT = 12;
    /** 커넥션 10개 - 락을 쥔 트랜잭션 1개 - 갱신 작업 2개 - 스케줄러 등 다른 작업을 위한 여유 1개. */
    private static final int OTHER_REQUESTS = 6;
    private static final long TIMEOUT_SECONDS = 10;
    private static final long SETTLE_MILLIS = 500;

    @Autowired
    private MemberJpaRepository members;

    @Autowired
    private TradeJpaRepository trades;

    @Autowired
    private TradeFavoriteJpaRepository favorites;

    @Autowired
    private TradeInferenceJpaRepository inferences;

    @Autowired
    private FavoriteSignalAdvisoryLock advisoryLock;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Autowired
    private FavoriteSignalOutboxWorker worker;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("같은 글의 신호 갱신이 몰려 락을 기다려도 다른 요청은 DB 커넥션을 얻고, 대기하던 갱신은 모두 처리된다")
    void waitingRebuildsLeaveConnectionsForOtherRequests() {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Fixture fixture = transactions.execute(status -> createFixture());

        try {
            transactions.executeWithoutResult(status -> {
                // 찜이 많은 글을 다시 추론하는 작업처럼, 한 트랜잭션이 여러 회원의 락을 쥔다.
                fixture.memberIds().forEach(memberId ->
                        advisoryLock.acquire(memberId, FavoriteType.TRADE, fixture.tradeId()));
                transactions.executeWithoutResult(inner -> fixture.memberIds().forEach(memberId ->
                        publisher.publishEvent(new TradeFavoriteChangedEvent(memberId, fixture.tradeId(), true))));
                worker.poll();

                await("락을 기다리는 갱신 작업",
                        () -> countWaiters() >= FavoriteSignalExecutorConfig.POOL_SIZE);
                sleep(SETTLE_MILLIS);

                assertOtherRequestsCanConnect();
                assertThat(countWaiters()).isEqualTo(FavoriteSignalExecutorConfig.POOL_SIZE);
            });

            await("대기하던 모든 갱신의 완료", () -> countSignals(fixture.tradeId()) == MEMBER_COUNT);
        } finally {
            transactions.executeWithoutResult(status -> cleanUp(fixture));
        }
    }

    private void assertOtherRequestsCanConnect() {
        List<Connection> connections = new ArrayList<>();
        CompletableFuture<Void> requests = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < OTHER_REQUESTS; i++) {
                try {
                    connections.add(dataSource.getConnection());
                } catch (Exception e) {
                    throw new IllegalStateException("다른 요청이 DB 커넥션을 얻지 못했습니다.", e);
                }
            }
        });
        // 시간 안에 얻지 못해도 뒤늦게 얻은 커넥션까지 모두 반납한다.
        requests.whenComplete((ignored, error) -> connections.forEach(this::close));
        assertThat(requests).succeedsWithin(3, TimeUnit.SECONDS);
    }

    private void close(final Connection connection) {
        try {
            connection.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Fixture createFixture() {
        Member author = saveMember("signal-owner");
        Trade trade = trades.save(Trade.builder().member(author).title("커넥션 사용량 테스트").build());
        inferences.save(TradeInference.of(trade.getId(), null, 1.0, Set.of(), Set.of(KEYWORD), LocalDateTime.now()));
        List<Long> memberIds = IntStream.range(0, MEMBER_COUNT)
                .mapToObj(index -> saveMember("reader-" + index))
                .peek(member -> favorites.save(TradeFavorite.of(member, trade)))
                .map(Member::getId)
                .sorted()
                .toList();
        return new Fixture(author.getId(), memberIds, trade.getId());
    }

    private Member saveMember(final String nickname) {
        return members.save(Member.builder()
                .oauthId(new OauthId(UUID.randomUUID().toString(), OauthProviderType.KAKAO))
                .nickname(nickname)
                .build());
    }

    /** 현재 트랜잭션이 쥔 락을 기다리는 작업 수. 락을 쥔 트랜잭션 안에서 호출해야 한다. */
    private int countWaiters() {
        return jdbc.queryForObject("""
                select count(*) from pg_locks waiter
                join pg_locks holder using (locktype, database, classid, objid, objsubid)
                where holder.pid = pg_backend_pid() and holder.granted
                  and waiter.locktype = 'advisory' and not waiter.granted
                """, Integer.class);
    }

    private int countSignals(final Long tradeId) {
        return jdbc.queryForObject("""
                select count(*) from favorite_signal where favorite_type = 'TRADE' and target_id = ?
                """, Integer.class, tradeId);
    }

    private void await(final String description, final BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError(description + "을(를) 시간 안에 확인하지 못했습니다.");
            }
            sleep(20);
        }
    }

    private void sleep(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("대기 중 인터럽트가 발생했습니다.", e);
        }
    }

    private void cleanUp(final Fixture fixture) {
        jdbc.update("delete from favorite_signal where favorite_type = 'TRADE' and target_id = ?", fixture.tradeId());
        jdbc.update("delete from trade where id = ?", fixture.tradeId());
        fixture.memberIds().forEach(memberId -> jdbc.update("delete from member where id = ?", memberId));
        jdbc.update("delete from member where id = ?", fixture.authorId());
    }

    private record Fixture(Long authorId, List<Long> memberIds, Long tradeId) {
    }
}
