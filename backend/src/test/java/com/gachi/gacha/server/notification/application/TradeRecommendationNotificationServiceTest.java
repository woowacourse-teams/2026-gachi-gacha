package com.gachi.gacha.server.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.gachi.gacha.server.favorite.signal.application.TradeFavoriteMatcher;
import com.gachi.gacha.server.favorite.signal.application.dto.TradeFavoriteCandidate;
import com.gachi.gacha.server.member.application.MemberBlockService;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.notification.application.dto.NotificationInfo;
import com.gachi.gacha.server.notification.domain.NotificationType;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeStatus;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class TradeRecommendationNotificationServiceTest {

    private static final Long TRADE_ID = 100L;
    private static final Long AUTHOR_ID = 1L;
    private static final Long RECEIVER_ID = 2L;
    private static final Long OTHER_RECEIVER_ID = 3L;
    private static final Long THIRD_RECEIVER_ID = 4L;
    private static final NotificationType TYPE = NotificationType.TRADE_RECOMMENDATION;

    @Mock
    private TradeFavoriteMatcher tradeFavoriteMatcher;

    @Mock
    private TradeJpaRepository tradeJpaRepository;

    @Mock
    private MemberBlockService memberBlockService;

    @Mock
    private NotificationService notificationService;

    @Mock
    private PushService pushService;

    @Mock
    private DailyPushLimiter pushLimiter;

    private TradeRecommendationNotificationService service;
    private Trade trade;

    @BeforeEach
    void setUp() {
        service = new TradeRecommendationNotificationService(
                tradeFavoriteMatcher, tradeJpaRepository, memberBlockService, notificationService, pushService, pushLimiter);
        ReflectionTestUtils.setField(service, "maxAgeDays", 7);
        ReflectionTestUtils.setField(service, "minimumScore", 0.02);
        ReflectionTestUtils.setField(service, "maxRecipients", 100);
        ReflectionTestUtils.setField(service, "dryRun", false);

        trade = Trade.builder()
                .id(TRADE_ID)
                .member(Member.builder().id(AUTHOR_ID).build())
                .title("치이카와 신상품 교환")
                .status(TradeStatus.AVAILABLE)
                .build();
        ReflectionTestUtils.setField(trade, "createdAt", LocalDateTime.now().minusMinutes(2));
        given(tradeJpaRepository.findById(TRADE_ID)).willReturn(Optional.of(trade));
    }

    @Test
    @DisplayName("드라이런에서는 로그만 남기고 알림을 저장하거나 푸시하지 않는다")
    void notifyInterestedMembers_dryRun() {
        ReflectionTestUtils.setField(service, "dryRun", true);
        givenCandidates(RECEIVER_ID, 0.15);

        service.notifyInterestedMembers(TRADE_ID);

        verify(notificationService, never()).createTradeRecommendationNotifications(any(), any(), any());
        verify(pushService, never()).sendToTokens(any(), any(), anyList());
    }

    @Test
    @DisplayName("새로 저장한 추천 알림은 한도 안이면 푸시로 전달한다")
    void notifyInterestedMembers_persistsThenPushes() {
        givenCandidates(RECEIVER_ID, 0.15);
        givenNotificationsCreated(RECEIVER_ID);
        given(pushLimiter.findAllowedReceiverIds(List.of(RECEIVER_ID), TYPE)).willReturn(Set.of(RECEIVER_ID));
        given(pushService.loadTokensByMember(List.of(RECEIVER_ID)))
                .willReturn(Map.of(RECEIVER_ID, List.of("token-2")));
        service.notifyInterestedMembers(TRADE_ID);

        verify(notificationService).createTradeRecommendationNotifications(List.of(RECEIVER_ID), TRADE_ID, trade.getTitle());
        verify(pushService).sendToTokens(eq(RECEIVER_ID), any(PushMessage.class), eq(List.of("token-2")));
    }

    @Test
    @DisplayName("일일 푸시 한도를 넘으면 알림함에는 저장하되 푸시는 보내지 않는다")
    void notifyInterestedMembers_overDailyLimit() {
        givenCandidates(RECEIVER_ID, 0.15);
        givenNotificationsCreated(RECEIVER_ID);
        given(pushLimiter.findAllowedReceiverIds(List.of(RECEIVER_ID), TYPE)).willReturn(Set.of());

        service.notifyInterestedMembers(TRADE_ID);

        verify(notificationService).createTradeRecommendationNotifications(List.of(RECEIVER_ID), TRADE_ID, trade.getTitle());
        verify(pushService, never()).sendToTokens(any(), any(), anyList());
    }

    @Test
    @DisplayName("한도 확인은 알림을 저장한 수신자별로 각각 한다")
    void notifyInterestedMembers_limitCheckedPerReceiver() {
        givenCandidates(RECEIVER_ID, 0.15, OTHER_RECEIVER_ID, 0.10);
        givenNotificationsCreated(RECEIVER_ID, OTHER_RECEIVER_ID);
        given(pushLimiter.findAllowedReceiverIds(List.of(RECEIVER_ID, OTHER_RECEIVER_ID), TYPE))
                .willReturn(Set.of(OTHER_RECEIVER_ID));
        given(pushService.loadTokensByMember(List.of(OTHER_RECEIVER_ID)))
                .willReturn(Map.of(
                        OTHER_RECEIVER_ID, List.of("token-3")));
        service.notifyInterestedMembers(TRADE_ID);

        verify(pushService, never()).sendToTokens(eq(RECEIVER_ID), any(), anyList());
        verify(pushService).sendToTokens(eq(OTHER_RECEIVER_ID), any(PushMessage.class), eq(List.of("token-3")));
    }

    @Test
    @DisplayName("푸시 발송이 실패해도 알림 처리는 계속되고 다음 후보도 처리한다")
    void notifyInterestedMembers_pushFailureDoesNotStopOthers() {
        givenCandidates(RECEIVER_ID, 0.15, OTHER_RECEIVER_ID, 0.10);
        givenNotificationsCreated(RECEIVER_ID, OTHER_RECEIVER_ID);
        given(pushLimiter.findAllowedReceiverIds(any(), eq(TYPE))).willReturn(Set.of(RECEIVER_ID, OTHER_RECEIVER_ID));
        given(pushService.loadTokensByMember(List.of(RECEIVER_ID, OTHER_RECEIVER_ID)))
                .willReturn(Map.of(
                        RECEIVER_ID, List.of("token-2"),
                        OTHER_RECEIVER_ID, List.of("token-3")));

        doThrow(new RuntimeException("push failure"))
                .when(pushService)
                .sendToTokens(eq(RECEIVER_ID), any(PushMessage.class), eq(List.of("token-2")));

        service.notifyInterestedMembers(TRADE_ID);

        verify(pushService).sendToTokens(eq(OTHER_RECEIVER_ID), any(PushMessage.class), eq(List.of("token-3")));
    }

    @Test
    @DisplayName("이미 등록된 추천 알림은 한도 확인도 푸시도 하지 않는다")
    void notifyInterestedMembers_duplicateNotification() {
        givenCandidates(RECEIVER_ID, 0.15);
        givenNotificationsCreated();

        service.notifyInterestedMembers(TRADE_ID);

        verify(pushLimiter, never()).findAllowedReceiverIds(any(), any());
        verify(pushService, never()).sendToTokens(any(), any(), anyList());
    }

    @Test
    @DisplayName("일부만 새로 저장되면 새로 저장된 회원에게만 푸시한다")
    void notifyInterestedMembers_pushesOnlyNewlySaved() {
        givenCandidates(RECEIVER_ID, 0.15, OTHER_RECEIVER_ID, 0.10);
        givenNotificationsCreated(OTHER_RECEIVER_ID);
        given(pushLimiter.findAllowedReceiverIds(List.of(OTHER_RECEIVER_ID), TYPE))
                .willReturn(Set.of(OTHER_RECEIVER_ID));
        given(pushService.loadTokensByMember(List.of(OTHER_RECEIVER_ID)))
                .willReturn(Map.of(OTHER_RECEIVER_ID, List.of("token-3")));

        service.notifyInterestedMembers(TRADE_ID);

        verify(pushService, never()).sendToTokens(eq(RECEIVER_ID), any(), anyList());
        verify(pushService).sendToTokens(eq(OTHER_RECEIVER_ID), any(PushMessage.class), eq(List.of("token-3")));
    }

    @Test
    @DisplayName("저장이 실패하면 아무에게도 푸시하지 않고 예외를 그대로 던진다")
    void notifyInterestedMembers_saveFailure() {
        givenCandidates(RECEIVER_ID, 0.15, OTHER_RECEIVER_ID, 0.10);
        var failure = new DataIntegrityViolationException("other");
        given(notificationService.createTradeRecommendationNotifications(any(), eq(TRADE_ID), eq(trade.getTitle())))
                .willThrow(failure);

        assertThatThrownBy(() -> service.notifyInterestedMembers(TRADE_ID)).isSameAs(failure);
        verify(pushService, never()).sendToTokens(any(), any(), anyList());
    }

    @Test
    @DisplayName("차단 관계인 후보는 알림을 저장하지 않는다")
    void notifyInterestedMembers_blocked() {
        givenCandidates(RECEIVER_ID, 0.15);
        given(memberBlockService.findBlockedCandidateIds(AUTHOR_ID, List.of(RECEIVER_ID)))
                .willReturn(Set.of(RECEIVER_ID));

        service.notifyInterestedMembers(TRADE_ID);

        verify(notificationService, never()).createTradeRecommendationNotifications(any(), any(), any());
        verify(pushService, never()).sendToTokens(any(), any(), anyList());
    }

    @Test
    @DisplayName("최소 관심 점수보다 낮으면 후보를 건너뛴다")
    void notifyInterestedMembers_belowMinimumScore() {
        givenCandidates(RECEIVER_ID, 0.01);

        service.notifyInterestedMembers(TRADE_ID);

        verify(memberBlockService).findBlockedCandidateIds(AUTHOR_ID, List.of());
        verify(notificationService, never()).createTradeRecommendationNotifications(any(), any(), any());
    }

    @Test
    @DisplayName("상한을 넘으면 점수 상위 후보만 처리한다")
    void notifyInterestedMembers_limitsSelectedCandidates() {
        ReflectionTestUtils.setField(service, "maxRecipients", 2);
        givenCandidates(RECEIVER_ID, 0.15, OTHER_RECEIVER_ID, 0.10, THIRD_RECEIVER_ID, 0.08);
        givenNotificationsCreated(RECEIVER_ID, OTHER_RECEIVER_ID);
        given(pushLimiter.findAllowedReceiverIds(any(), eq(TYPE))).willReturn(Set.of(RECEIVER_ID));

        service.notifyInterestedMembers(TRADE_ID);

        verify(notificationService).createTradeRecommendationNotifications(
                List.of(RECEIVER_ID, OTHER_RECEIVER_ID), TRADE_ID, trade.getTitle());
        verify(memberBlockService).findBlockedCandidateIds(AUTHOR_ID, List.of(RECEIVER_ID, OTHER_RECEIVER_ID));
    }

    @Test
    @DisplayName("오래된 교환글은 매칭하지 않는다")
    void notifyInterestedMembers_oldTrade() {
        ReflectionTestUtils.setField(trade, "createdAt", LocalDateTime.now().minusDays(8));

        service.notifyInterestedMembers(TRADE_ID);

        verify(tradeFavoriteMatcher, never()).findCandidates(TRADE_ID);
        verify(notificationService, never()).createTradeRecommendationNotifications(any(), any(), any());
    }

    @Test
    @DisplayName("후보 100명 중 차단된 9명을 제외하고 후보 순서대로 저장과 푸시를 요청한다")
    void notifyInterestedMembers_preservesRecipientOrder() {
        List<Long> candidateIds = LongStream.rangeClosed(2, 101)
                .boxed()
                .toList();
        List<Long> blockedIds = LongStream.iterate(10, id -> id + 11)
                .limit(9)
                .boxed()
                .toList();
        List<Long> expected = candidateIds.stream()
                .filter(id -> !blockedIds.contains(id))
                .toList();

        given(tradeFavoriteMatcher.findCandidates(TRADE_ID)).willReturn(
                candidateIds.stream()
                        .map(id -> new TradeFavoriteCandidate(id, 0.15))
                        .toList());
        given(memberBlockService.findBlockedCandidateIds(AUTHOR_ID, candidateIds))
                .willReturn(Set.copyOf(blockedIds));
        givenNotificationsCreated(expected.toArray(Long[]::new));
        given(pushLimiter.findAllowedReceiverIds(any(), eq(TYPE))).willReturn(new HashSet<>(expected));

        service.notifyInterestedMembers(TRADE_ID);

        verify(notificationService).createTradeRecommendationNotifications(expected, TRADE_ID, trade.getTitle());

        var pushed = ArgumentCaptor.forClass(Long.class);
        verify(pushService, times(91)).sendToTokens(pushed.capture(), any(PushMessage.class), anyList());
        verify(pushService).loadTokensByMember(expected);

        assertThat(pushed.getAllValues()).containsExactlyElementsOf(expected);
    }

    private void givenCandidates(final Object... memberIdAndScorePairs) {
        List<TradeFavoriteCandidate> candidates = new java.util.ArrayList<>();
        for (int i = 0; i < memberIdAndScorePairs.length; i += 2) {
            candidates.add(new TradeFavoriteCandidate(
                    (Long) memberIdAndScorePairs[i], (Double) memberIdAndScorePairs[i + 1]));
        }
        given(tradeFavoriteMatcher.findCandidates(TRADE_ID)).willReturn(candidates);
    }

    private void givenNotificationsCreated(final Long... receiverIds) {
        Map<Long, NotificationInfo> created = new HashMap<>();
        for (Long receiverId : receiverIds) {
            created.put(receiverId, NotificationInfo.builder()
                    .notificationId(receiverId + 1_000)
                    .type(TYPE)
                    .title("관심 있을 만한 새 교환글")
                    .body("치이카와 신상품 교환")
                    .tradeId(TRADE_ID)
                    .build());
        }
        given(notificationService.createTradeRecommendationNotifications(
                any(), eq(TRADE_ID), eq(trade.getTitle()))).willReturn(created);
    }
}
