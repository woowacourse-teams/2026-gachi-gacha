package com.gachi.gacha.server.favorite.signal.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gachi.gacha.server.favorite.signal.application.event.FavoriteSignalEventListener;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteType;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class FavoriteSignalConsistencyTest {

    private static final String KEYWORD = "치이카와";
    private static final long TIMEOUT_SECONDS = 10;

    @Autowired
    private MemberJpaRepository members;

    @Autowired
    private TradeJpaRepository trades;

    @Autowired
    private TradeFavoriteJpaRepository favorites;

    @Autowired
    private TradeInferenceJpaRepository inferences;

    @Autowired
    private FavoriteSignalService signals;

    @Autowired
    private FavoriteSignalAdvisoryLock advisoryLock;

    @Autowired
    private FavoriteSignalEventListener eventListener;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @ParameterizedTest(name = "동일 키의 역순 이벤트 경합 후 관심 신호는 최종 찜 상태와 일치한다 (최종 찜: {0})")
    @ValueSource(booleans = {true, false})
    void concurrentRebuildsConvergeOnCommittedFavorite(final boolean finalFavorite) throws Exception {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        Fixture fixture = transactions.execute(status -> createFixture(!finalFavorite));
        FavoriteSignalEventListener listener = AopTestUtils.getUltimateTargetObject(eventListener);
        ExecutorService workers = Executors.newFixedThreadPool(2);

        try {
            signals.rebuildForTradeFavorite(fixture.memberId(), fixture.tradeId());
            assertState(fixture, !finalFavorite);

            List<Future<?>> rebuilds = transactions.execute(status -> {
                advisoryLock.acquire(fixture.memberId(), FavoriteType.TRADE, fixture.tradeId());
                Future<?> latest = workers.submit(() -> listener.handleTradeFavoriteChangedEvent(
                        new TradeFavoriteChangedEvent(fixture.memberId(), fixture.tradeId(), finalFavorite)));
                awaitWaiters(1);
                Future<?> stale = workers.submit(() -> listener.handleTradeFavoriteChangedEvent(
                        new TradeFavoriteChangedEvent(fixture.memberId(), fixture.tradeId(), !finalFavorite)));
                awaitWaiters(2);

                // Commit the source of truth before either rebuild can acquire the advisory lock.
                if (finalFavorite) {
                    favorites.save(TradeFavorite.of(
                            members.getReferenceById(fixture.memberId()), trades.getReferenceById(fixture.tradeId())));
                } else {
                    favorites.deleteByMemberIdAndTradeId(fixture.memberId(), fixture.tradeId());
                }
                return List.of(latest, stale);
            });
            for (Future<?> rebuild : rebuilds) {
                rebuild.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }

            assertState(fixture, finalFavorite);
        } finally {
            workers.shutdownNow();
            if (!workers.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("관심 신호 갱신 작업이 종료되지 않았습니다.");
            }
            transactions.executeWithoutResult(status -> cleanUp(fixture));
        }
    }

    private Fixture createFixture(final boolean initiallyFavorite) {
        Member author = saveMember("signal-owner");
        Member member = saveMember("signal-reader");
        Trade trade = trades.save(Trade.builder().member(author).title("관심 신호 경합 테스트").build());
        inferences.save(TradeInference.of(trade.getId(), null, 1.0, Set.of(), Set.of(KEYWORD), LocalDateTime.now()));
        if (initiallyFavorite) {
            favorites.save(TradeFavorite.of(member, trade));
        }
        return new Fixture(author.getId(), member.getId(), trade.getId());
    }

    private Member saveMember(final String nickname) {
        return members.save(Member.builder()
                .oauthId(new OauthId(UUID.randomUUID().toString(), OauthProviderType.KAKAO))
                .nickname(nickname)
                .build());
    }

    private void awaitWaiters(final int expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        do {
            Integer waiting = jdbc.queryForObject("""
                    select count(*) from pg_locks waiter
                    join pg_locks holder using (locktype, database, classid, objid, objsubid)
                    where holder.pid = pg_backend_pid() and holder.granted
                      and waiter.locktype = 'advisory' and not waiter.granted
                    """, Integer.class);
            if (waiting != null && waiting >= expected) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("잠금 대기 확인 중 인터럽트가 발생했습니다.", e);
            }
        } while (System.nanoTime() < deadline);
        throw new AssertionError("PostgreSQL에서 동일 키의 대기 작업 " + expected + "개를 확인하지 못했습니다.");
    }

    private void assertState(final Fixture fixture, final boolean favorite) {
        assertThat(favorites.existsByMemberIdAndTradeId(fixture.memberId(), fixture.tradeId()))
                .isEqualTo(favorite);
        List<String> savedSignals = jdbc.queryForList("""
                select signal_type || ':' || signal_value from favorite_signal
                where member_id = ? and favorite_type = 'TRADE' and target_id = ?
                """, String.class, fixture.memberId(), fixture.tradeId());
        assertThat(savedSignals).containsExactlyElementsOf(favorite ? List.of("KEYWORD:" + KEYWORD) : List.of());
    }

    private void cleanUp(final Fixture fixture) {
        jdbc.update("delete from favorite_signal where member_id = ? and favorite_type = 'TRADE' and target_id = ?",
                fixture.memberId(), fixture.tradeId());
        jdbc.update("delete from trade where id = ?", fixture.tradeId());
        jdbc.update("delete from member where id in (?, ?)", fixture.memberId(), fixture.authorId());
    }

    private record Fixture(Long authorId, Long memberId, Long tradeId) {
    }
}
