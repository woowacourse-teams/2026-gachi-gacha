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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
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
        int notified = 0;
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
        List<SavedRecommendation> saved = new ArrayList<>();
        for (TradeFavoriteCandidate candidate : selectedCandidates) {
            Long receiverId = candidate.memberId();
            if (blockedIds.contains(receiverId)) {
                skipped++;
                continue;
            }
            if (dryRun) {
                log.info("교환글 추천 알림 드라이런 tradeId={} receiverId={} score={}",
                        tradeId, receiverId, candidate.interestScore());
                continue;
            }
            Optional<NotificationInfo> created;
            try {
                created = saveIfNew(receiverId, trade);
            } catch (DataIntegrityViolationException saveFailure) {
                try {
                    pushSaved(trade.getId(), saved);
                } catch (RuntimeException pushFailure) {
                    saveFailure.addSuppressed(pushFailure);
                }
                throw saveFailure;
            }
            if (created.isPresent()) {
                saved.add(new SavedRecommendation(candidate, created.get()));
                notified++;
            } else {
                skipped++;
            }
        }
        log.info("교환글 추천 알림 처리 완료 tradeId={} candidates={} eligible={} selected={} capped={} notified={} skipped={} maxRecipients={} dryRun={}",
                tradeId, candidates.size(), eligibleCandidates.size(), selectedCandidates.size(), capped,
                notified, skipped, candidateLimit, dryRun);
        pushSaved(trade.getId(), saved);
    }

    private boolean isEligible(final Trade trade) {
        return (trade.getStatus() == TradeStatus.AVAILABLE)
                && trade.getCreatedAt() != null
                && !trade.getCreatedAt().isBefore(LocalDateTime.now().minusDays(maxAgeDays));
    }

    private Optional<NotificationInfo> saveIfNew(Long receiverId, Trade trade) {
        try {
            return notificationService.createTradeRecommendationNotification(
                    receiverId, trade.getId(), trade.getTitle());
        } catch (DataIntegrityViolationException e) {
            if (notificationService.hasTradeRecommendationNotification(receiverId, trade.getId())) {
                log.debug("교환글 중복 추천 알림 생략 tradeId={} receiverId={}", trade.getId(), receiverId);
                return Optional.empty();
            }
            throw e;
        }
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
