package com.gachi.gacha.server.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.gachi.gacha.server.favorite.signal.application.TradeFavoriteMatcher;
import com.gachi.gacha.server.favorite.signal.application.dto.TradeFavoriteCandidate;
import com.gachi.gacha.server.member.application.MemberBlockService;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberBlock;
import com.gachi.gacha.server.member.domain.MemberBlockJpaRepository;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.notification.domain.NotificationJpaRepository;
import com.gachi.gacha.server.notification.domain.NotificationType;
import com.gachi.gacha.server.notification.domain.PushPlatform;
import com.gachi.gacha.server.notification.domain.PushToken;
import com.gachi.gacha.server.notification.domain.PushTokenJpaRepository;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.session_factory.statement_inspector="
                + "com.gachi.gacha.server.notification.application.RecommendationBatchVerificationTest$SqlCapture",
        "spring.jpa.show-sql=false",
        "notification.trade-recommendation.max-recipients=100",
        "notification.trade-recommendation.dry-run=false",
        "favorite.push.daily-limit=3",
        "elasticsearch.schedule.inference-initial-delay=PT1H",
        "elasticsearch.schedule.sync-initial-delay=PT1H"
})
public class RecommendationBatchVerificationTest {

    private static final NotificationType TYPE = NotificationType.TRADE_RECOMMENDATION;

    @Autowired
    private TradeRecommendationNotificationService recommendationService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private DailyPushLimiter dailyPushLimiter;

    @Autowired
    private MemberBlockService memberBlockService;

    @Autowired
    private PushService pushService;

    @Autowired
    private MemberJpaRepository members;

    @Autowired
    private MemberBlockJpaRepository blocks;

    @Autowired
    private TradeJpaRepository trades;

    @Autowired
    private PushTokenJpaRepository tokens;

    @Autowired
    private NotificationJpaRepository notifications;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private TradeFavoriteMatcher matcher;

    @MockitoBean
    private PushSender pushSender;

    @Test
    @Transactional
    @DisplayName("후보 100명의 조회 SQL과 저장·푸시 대상을 검증한다")
    void countsActualRecommendationReadSql() {
        Member author = members.save(Member.builder().nickname("sql-author").build());
        Trade trade = trades.save(Trade.builder()
                .member(author)
                .title("추천 SQL 검증")
                .status(TradeStatus.AVAILABLE)
                .build());

        String tokenPrefix = UUID.randomUUID().toString();
        List<TradeFavoriteCandidate> candidates = new ArrayList<>();
        List<Long> expectedReceivers = new ArrayList<>();
        List<List<String>> expectedTokens = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            Member receiver = members.save(Member.builder().nickname("sql-receiver-" + index).build());
            candidates.add(new TradeFavoriteCandidate(receiver.getId(), 0.5));
            if (index < 9) {
                MemberBlock block = index % 2 == 0
                        ? MemberBlock.of(author.getId(), receiver.getId())
                        : MemberBlock.of(receiver.getId(), author.getId());
                blocks.save(block);
            } else {
                String token = tokenPrefix + "-" + index;
                tokens.save(PushToken.of(receiver.getId(), token, PushPlatform.ANDROID));
                expectedReceivers.add(receiver.getId());
                expectedTokens.add(List.of(token));
            }
        }
        tokens.flush();
        given(matcher.findCandidates(trade.getId())).willReturn(candidates);
        given(pushSender.send(anyList(), any(PushMessage.class))).willReturn(List.of());

        List<String> baselineStatements = SqlCapture.record(() -> runBaseline(author.getId(), trade, candidates));
        verifyOutcome(trade.getId(), expectedReceivers, expectedTokens, baselineStatements, true);

        jdbcTemplate.update("DELETE FROM notification WHERE trade_id = ? AND type = ?", trade.getId(), TYPE.name());
        clearInvocations(pushSender);

        List<String> statements = SqlCapture.record(() -> recommendationService.notifyInterestedMembers(trade.getId()));
        verifyOutcome(trade.getId(), expectedReceivers, expectedTokens, statements, false);
    }

    private void runBaseline(Long authorId, Trade trade, List<TradeFavoriteCandidate> candidates) {
        for (TradeFavoriteCandidate candidate : candidates) {
            Long receiverId = candidate.memberId();
            if (memberBlockService.isBlockedBetween(receiverId, authorId)) {
                continue;
            }
            notificationService.createTradeRecommendationNotification(receiverId, trade.getId(), trade.getTitle())
                    .ifPresent(notification -> {
                        if (dailyPushLimiter.canPush(receiverId, TYPE)) {
                            pushService.sendTo(receiverId, PushMessage.from(notification));
                        }
                    });
        }
    }

    private void verifyOutcome(Long tradeId, List<Long> expectedReceivers, List<List<String>> expectedTokens,
                               List<String> statements, boolean baseline) {
        int blockReads = countReads(statements, "member_block");
        int tokenReads = countReads(statements, "push_token");
        int dailyReads = (int) statements.stream()
                .filter(sql -> readsTable(sql, "notification") && sql.contains("created_at") && sql.contains("count("))
                .count();
        int inserts = (int) statements.stream().filter(sql -> sql.startsWith("insert into notification ")).count();

        System.out.printf("recommendation-sql mode=%s block=%d daily-limit=%d token=%d read-total=%d inserts=%d%n",
                baseline ? "baseline" : "batch",
                blockReads, dailyReads, tokenReads, blockReads + dailyReads + tokenReads, inserts);
        assertThat(blockReads).as("차단 조회").isEqualTo(baseline ? 100 : 1);
        assertThat(dailyReads).as("일일 한도 조회").isEqualTo(baseline ? 91 : 1);
        assertThat(tokenReads).as("푸시 토큰 조회").isEqualTo(baseline ? 91 : 1);
        assertThat(inserts).as("알림 저장").isEqualTo(91);

        assertThat(jdbcTemplate.queryForList(
                "SELECT receiver_id FROM notification WHERE trade_id = ? AND type = ? ORDER BY id",
                Long.class, tradeId, TYPE.name())).containsExactlyElementsOf(expectedReceivers);
        var tokenLists = ArgumentCaptor.<List<String>>captor();
        verify(pushSender, times(91)).send(tokenLists.capture(), any(PushMessage.class));
        assertThat(tokenLists.getAllValues()).containsExactlyElementsOf(expectedTokens);
    }

    @Test
    @DisplayName("같은 회원의 3·4번째 알림이 모두 커밋된 뒤에는 두 조회가 한도 초과를 반환한다")
    void concurrentThirdAndFourthNotificationsAreCountedAfterBothCommit() throws Exception {
        Long receiverId = members.save(Member.builder().nickname("limit-race").build()).getId();
        try {
            assertThat(notificationService.createTradeRecommendationNotification(receiverId, 101L, "첫째")).isPresent();
            assertThat(notificationService.createTradeRecommendationNotification(receiverId, 102L, "둘째")).isPresent();

            var bothCommitted = new CyclicBarrier(2);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var third = executor.submit(saveThenCheck(receiverId, 103L, bothCommitted));
                var fourth = executor.submit(saveThenCheck(receiverId, 104L, bothCommitted));
                assertThat(third.get(15, TimeUnit.SECONDS)).isEmpty();
                assertThat(fourth.get(15, TimeUnit.SECONDS)).isEmpty();
            }
            assertThat(notifications.countByReceiverIdAndTypeAndCreatedAtGreaterThanEqual(
                    receiverId, TYPE, java.time.LocalDateTime.now().minusMinutes(5))).isEqualTo(4);
            System.out.println("recommendation-concurrency saved=4 allowed-after-both-commits=0,0");
        } finally {
            jdbcTemplate.update("DELETE FROM notification WHERE receiver_id = ?", receiverId);
            members.deleteById(receiverId);
        }
    }

    private Callable<Set<Long>> saveThenCheck(Long receiverId, Long tradeId, CyclicBarrier bothCommitted) {
        return () -> {
            assertThat(notificationService.createTradeRecommendationNotification(receiverId, tradeId, "동시 추천"))
                    .isPresent();
            bothCommitted.await(10, TimeUnit.SECONDS);
            return dailyPushLimiter.findAllowedReceiverIds(List.of(receiverId), TYPE);
        };
    }

    private static int countReads(List<String> statements, String table) {
        return (int) statements.stream().filter(sql -> readsTable(sql, table)).count();
    }

    private static boolean readsTable(String sql, String table) {
        return sql.startsWith("select ") && sql.matches(".*\\bfrom\\s+(?:\\w+\\.)?" + table + "\\b.*");
    }

    public static final class SqlCapture implements StatementInspector {

        private static final ThreadLocal<List<String>> ACTIVE_STATEMENTS = new ThreadLocal<>();

        static List<String> record(Runnable action) {
            List<String> statements = new ArrayList<>();
            ACTIVE_STATEMENTS.set(statements);
            try {
                action.run();
                return statements;
            } finally {
                ACTIVE_STATEMENTS.remove();
            }
        }

        @Override
        public String inspect(String sql) {
            List<String> statements = ACTIVE_STATEMENTS.get();
            if (statements != null) {
                statements.add(sql.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
            }
            return sql;
        }
    }
}
