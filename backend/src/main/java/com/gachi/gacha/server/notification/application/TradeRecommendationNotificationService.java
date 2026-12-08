package com.gachi.gacha.server.notification.application;

import com.gachi.gacha.server.favorite.signal.application.TradeFavoriteMatcher;
import com.gachi.gacha.server.favorite.signal.application.dto.TradeFavoriteCandidate;
import com.gachi.gacha.server.member.application.MemberBlockService;
import com.gachi.gacha.server.notification.application.dto.NotificationInfo;
import com.gachi.gacha.server.notification.domain.NotificationType;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeStatus;
import java.time.LocalDateTime;
import java.util.List;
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
            if (sendIfNew(receiverId, trade, candidate)) {
                notified++;
            } else {
                skipped++;
            }
        }
        log.info("교환글 추천 알림 처리 완료 tradeId={} candidates={} eligible={} selected={} capped={} notified={} skipped={} maxRecipients={} dryRun={}",
                tradeId, candidates.size(), eligibleCandidates.size(), selectedCandidates.size(), capped,
                notified, skipped, candidateLimit, dryRun);
    }

    private boolean isEligible(final Trade trade) {
        return (trade.getStatus() == TradeStatus.AVAILABLE)
                && trade.getCreatedAt() != null
                && !trade.getCreatedAt().isBefore(LocalDateTime.now().minusDays(maxAgeDays));
    }

    private boolean sendIfNew(
            final Long receiverId,
            final Trade trade,
            final TradeFavoriteCandidate candidate
    ) {
        Optional<NotificationInfo> created;
        try {
            created = notificationService.createTradeRecommendationNotification(
                    receiverId, trade.getId(), trade.getTitle());
        } catch (DataIntegrityViolationException e) {
            // 동시 처리된 이벤트의 중복 알림은 부분 유니크 인덱스가 차단한다.
            if (notificationService.hasTradeRecommendationNotification(receiverId, trade.getId())) {
                log.debug("교환글 중복 추천 알림 생략 tradeId={} receiverId={}", trade.getId(), receiverId);
                return false;
            }
            throw e;
        }
        if (created.isEmpty()) {
            return false;
        }
        pushIfAllowed(receiverId, trade.getId(), candidate, created.get());
        return true;
    }

    private void pushIfAllowed(final Long receiverId, final Long tradeId, final TradeFavoriteCandidate candidate,
                           final NotificationInfo created) {
        if (!pushLimiter.canPush(receiverId, NotificationType.TRADE_RECOMMENDATION)) {
            log.info("일일 푸시 한도 초과로 푸시 생략. tradeId={} receiverId = {}", tradeId, receiverId);
            return;
        }
        try {
            pushService.sendTo(receiverId, PushMessage.from(created));
            log.debug("푸시 알림 발송 완료 tradeId={} receiverId={} score={}", tradeId, receiverId, candidate.interestScore());
        } catch (Exception e) {
            log.warn("푸시 발송 실패. 알림함에는 저장됨 tradeId={} receiverId={}", tradeId, receiverId, e);
        }
    }
}
