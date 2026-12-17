package com.gachi.gacha.server.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.gachi.gacha.server.favorite.signal.application.TradeFavoriteMatcher;
import com.gachi.gacha.server.favorite.signal.application.dto.TradeFavoriteCandidate;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberBlock;
import com.gachi.gacha.server.member.domain.MemberBlockJpaRepository;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.notification.application.dto.NotificationInfo;
import com.gachi.gacha.server.notification.application.dto.PushTokenRegisterCommand;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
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
    private PushTokenService pushTokenService;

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

        List<String> statements = SqlCapture.record(() -> recommendationService.notifyInterestedMembers(trade.getId()));
        verifyOutcome(trade.getId(), expectedReceivers, expectedTokens, statements);
    }

    @Test
    @Transactional
    @DisplayName("앞사람에게 발송하는 동안 다른 계정으로 옮겨진 토큰에는 이전 계정의 푸시를 보내지 않는다")
    void doesNotPushToTokenReassignedDuringEarlierSend() {
        Member author = members.save(Member.builder().nickname("reassign-author").build());
        Member first = members.save(Member.builder().nickname("reassign-first").build());
        Member second = members.save(Member.builder().nickname("reassign-second").build());
        Member newOwner = members.save(Member.builder().nickname("reassign-new-owner").build());
        Trade trade = trades.save(Trade.builder()
                .member(author)
                .title("토큰 이동 검증")
                .status(TradeStatus.AVAILABLE)
                .build());
        String firstToken = UUID.randomUUID().toString();
        String movedToken = UUID.randomUUID().toString();
        tokens.save(PushToken.of(first.getId(), firstToken, PushPlatform.ANDROID));
        tokens.save(PushToken.of(second.getId(), movedToken, PushPlatform.ANDROID));
        tokens.flush();
        given(matcher.findCandidates(trade.getId())).willReturn(List.of(
                new TradeFavoriteCandidate(first.getId(), 0.5),
                new TradeFavoriteCandidate(second.getId(), 0.4)));
        given(pushSender.send(eq(List.of(firstToken)), any(PushMessage.class))).willAnswer(invocation -> {
            pushTokenService.register(newOwner.getId(),
                    new PushTokenRegisterCommand(movedToken, PushPlatform.ANDROID));
            return List.of();
        });

        recommendationService.notifyInterestedMembers(trade.getId());

        verify(pushSender).send(eq(List.of(firstToken)), any(PushMessage.class));
        verify(pushSender, never()).send(eq(List.of(movedToken)), any(PushMessage.class));
    }

    private void verifyOutcome(Long tradeId, List<Long> expectedReceivers, List<List<String>> expectedTokens,
                               List<String> statements) {
        int blockReads = countReads(statements, "member_block");
        int tokenReads = countReads(statements, "push_token");
        int dailyReads = (int) statements.stream()
                .filter(sql -> readsTable(sql, "notification") && sql.contains("created_at") && sql.contains("count("))
                .count();
        int inserts = (int) statements.stream().filter(sql -> sql.startsWith("insert into notification ")).count();

        assertThat(blockReads).as("차단 조회").isEqualTo(1);
        assertThat(inserts).as("중복 확인과 알림 저장").isEqualTo(1);
        assertThat(dailyReads).as("일일 한도 조회").isEqualTo(1);
        assertThat(tokenReads).as("수신자마다 발송 직전에 하는 푸시 토큰 조회").isEqualTo(expectedReceivers.size());
        assertThat(statements).as("글 조회를 포함한 전체 SQL").hasSizeLessThanOrEqualTo(4 + expectedReceivers.size());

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
            assertThat(createOne(receiverId, 101L, "첫째")).isPresent();
            assertThat(createOne(receiverId, 102L, "둘째")).isPresent();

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
            assertThat(createOne(receiverId, tradeId, "동시 추천")).isPresent();
            bothCommitted.await(10, TimeUnit.SECONDS);
            return dailyPushLimiter.findAllowedReceiverIds(List.of(receiverId), TYPE);
        };
    }

    private Optional<NotificationInfo> createOne(Long receiverId, Long tradeId, String title) {
        return Optional.ofNullable(notificationService
                .createTradeRecommendationNotifications(List.of(receiverId), tradeId, title)
                .get(receiverId));
    }

    @Test
    @DisplayName("같은 글을 서로 다른 순서로 동시에 저장해도 회원마다 한 번만 저장되고 한쪽만 새 알림으로 받는다")
    void concurrentSavesOfSameTradeCreateEachNotificationOnce() throws Exception {
        List<Long> receiverIds = IntStream.range(0, 100)
                .mapToObj(index -> members.save(Member.builder().nickname("same-trade-" + index).build()).getId())
                .toList();
        try {
            for (long tradeId = 9_000_001L; tradeId <= 9_000_020L; tradeId++) {
                var start = new CyclicBarrier(2);
                try (var executor = Executors.newFixedThreadPool(2)) {
                    var first = executor.submit(saveTogether(receiverIds, tradeId, start));
                    var second = executor.submit(saveTogether(receiverIds.reversed(), tradeId, start));
                    List<Long> created = new ArrayList<>(first.get(15, TimeUnit.SECONDS));
                    created.addAll(second.get(15, TimeUnit.SECONDS));
                    assertThat(created).containsExactlyInAnyOrderElementsOf(receiverIds);
                }
            }
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM notification WHERE trade_id BETWEEN 9000001 AND 9000020", Long.class))
                    .isEqualTo(2_000);
        } finally {
            jdbcTemplate.update("DELETE FROM notification WHERE trade_id BETWEEN 9000001 AND 9000020");
            jdbcTemplate.update("DELETE FROM member WHERE nickname LIKE 'same-trade-%'");
        }
    }

    private Callable<Set<Long>> saveTogether(List<Long> receiverIds, Long tradeId, CyclicBarrier start) {
        return () -> {
            start.await(10, TimeUnit.SECONDS);
            return notificationService
                    .createTradeRecommendationNotifications(receiverIds, tradeId, "동시 저장")
                    .keySet();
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
