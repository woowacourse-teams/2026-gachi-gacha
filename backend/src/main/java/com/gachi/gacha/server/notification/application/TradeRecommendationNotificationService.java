package com.gachi.gacha.server.notification.application;

import com.gachi.gacha.server.favorite.signal.application.TradeFavoriteMatcher;
import com.gachi.gacha.server.favorite.signal.application.dto.TradeFavoriteCandidate;
import com.gachi.gacha.server.member.application.MemberBlockService;
import com.gachi.gacha.server.notification.application.dto.NotificationInfo;
import com.gachi.gacha.server.notification.application.dto.SavedRecommendation;
import com.gachi.gacha.server.notification.domain.NotificationType;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 관심 신호 매칭 결과를 알림함에 저장하고, 새로 저장된 알림만 푸시한다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TradeRecommendationNotificationService {

    private final TradeFavoriteMatcher tradeFavoriteMatcher;
    private final TradeJpaRepository tradeJpaRepository;
    private final MemberBlockService memberBlockService;
    private final NotificationService notificationService;
    private final PushService pushService;
    private final DailyPushLimiter pushLimiter;


    @Value("${notification.trade-recommendation.max-age-days:7}")
    private int maxAgeDays;

    @Value("${notification.trade-recommendation.dry-run:false}")
    private boolean dryRun;

    @Value("${notification.trade-recommendation.minimum-score:0.02}")
    private double minimumScore;

    @Value("${notification.trade-recommendation.max-recipients:100}")
    private int maxRecipients;

    public void notifyInterestedMembers(final Long tradeId) {
        Trade trade = tradeJpaRepository.findById(tradeId).orElse(null);
        if (trade == null) {
            log.info("교환글 추천 알림 생략: 글이 없음. tradeId={}", tradeId);
            return;
        }
        if (!isEligible(trade)) {
            log.debug("교환글 추천 알림 생략: 새 글이 아니거나 거래 불가 상태. tradeId={}", tradeId);
            return;
        }

        List<TradeFavoriteCandidate> candidates = tradeFavoriteMatcher.findCandidates(tradeId);
        alarm(tradeId, candidates, trade);
    }

    private void alarm(final Long tradeId, final List<TradeFavoriteCandidate> candidates, final Trade trade) {
        int candidateLimit = Math.max(0, maxRecipients);
        List<TradeFavoriteCandidate> eligibleCandidates = candidates.stream()
                .filter(candidate -> candidate.interestScore() >= minimumScore)
                .toList();
        List<TradeFavoriteCandidate> selectedCandidates = eligibleCandidates.stream()
                .limit(candidateLimit)
                .toList();
        int capped = eligibleCandidates.size() - selectedCandidates.size();
        int skipped = candidates.size() - selectedCandidates.size();

        List<Long> selectedIds = selectedCandidates.stream()
                .map(TradeFavoriteCandidate::memberId)
                .toList();
        Set<Long> blockedIds = memberBlockService.findBlockedCandidateIds(
                trade.getMember().getId(), selectedIds);
        List<TradeFavoriteCandidate> targets = selectedCandidates.stream()
                .filter(candidate -> !blockedIds.contains(candidate.memberId()))
                .toList();
        List<SavedRecommendation> saved = List.of();
        if (dryRun) {
            targets.forEach(target -> log.info("교환글 추천 알림 드라이런 tradeId={} receiverId={} score={}",
                    tradeId, target.memberId(), target.interestScore()));
            skipped += selectedCandidates.size() - targets.size();
        } else {
            saved = saveNew(targets, trade);
            skipped += selectedCandidates.size() - saved.size();
        }
        log.info("교환글 추천 알림 처리 완료 tradeId={} candidates={} eligible={} selected={} capped={} notified={} skipped={} maxRecipients={} dryRun={}",
                tradeId, candidates.size(), eligibleCandidates.size(), selectedCandidates.size(), capped,
                saved.size(), skipped, candidateLimit, dryRun);
        pushSaved(trade.getId(), saved);
    }

    private boolean isEligible(final Trade trade) {
        return (trade.getStatus() == TradeStatus.AVAILABLE)
                && trade.getCreatedAt() != null
                && !trade.getCreatedAt().isBefore(LocalDateTime.now().minusDays(maxAgeDays));
    }

    /** 추천 점수 순서를 유지하면서 새로 저장된 알림만 반환한다. */
    private List<SavedRecommendation> saveNew(final List<TradeFavoriteCandidate> targets, final Trade trade) {
        if (targets.isEmpty()) {
            return List.of();
        }
        List<Long> receiverIds = targets.stream()
                .map(TradeFavoriteCandidate::memberId)
                .toList();
        Map<Long, NotificationInfo> created = notificationService.createTradeRecommendationNotifications(
                receiverIds, trade.getId(), trade.getTitle());
        return targets.stream()
                .filter(target -> created.containsKey(target.memberId()))
                .map(target -> new SavedRecommendation(target, created.get(target.memberId())))
                .toList();
    }

    private void pushSaved(Long tradeId, List<SavedRecommendation> saved) {
        if (saved.isEmpty()) {
            return;
        }

        List<Long> receiverIds = saved.stream()
                .map(item -> item.candidate().memberId())
                .toList();
        Set<Long> allowedIds = pushLimiter.findAllowedReceiverIds(
                receiverIds, NotificationType.TRADE_RECOMMENDATION);

        List<Long> pushIds = receiverIds.stream()
                .filter(allowedIds::contains)
                .toList();
        Map<Long, List<String>> tokensByMember = pushIds.isEmpty()
                ? Map.of()
                : pushService.loadTokensByMember(pushIds);

        for (SavedRecommendation item : saved) {
            Long receiverId = item.candidate().memberId();
            if (!allowedIds.contains(receiverId)) {
                log.info("일일 푸시 한도 초과로 푸시 생략. tradeId={} receiverId={}", tradeId, receiverId);
                continue;
            }

            try {
                pushService.sendToTokens(
                        receiverId,
                        PushMessage.from(item.notification()),
                        tokensByMember.getOrDefault(receiverId, List.of()));
            } catch (Exception e) {
                log.warn("푸시 발송 실패. 알림함에는 저장됨 tradeId={} receiverId={}", tradeId, receiverId, e);
            }
        }
    }
}
