package com.gachi.gacha.server.news.application;

import com.gachi.gacha.server.news.application.dto.BatchView;
import com.gachi.gacha.server.news.domain.CollectPeriod;
import com.gachi.gacha.server.news.domain.NewsApproval;
import com.gachi.gacha.server.news.domain.NewsApprovalJpaRepository;
import com.gachi.gacha.server.news.domain.NewsBatch;
import com.gachi.gacha.server.news.domain.NewsBatchJpaRepository;
import com.gachi.gacha.server.news.domain.NewsBatchStatus;
import com.gachi.gacha.server.news.domain.NewsCandidate;
import com.gachi.gacha.server.news.domain.NewsCandidateJpaRepository;
import com.gachi.gacha.server.news.domain.NewsExclusion;
import com.gachi.gacha.server.news.domain.NewsExclusionJpaRepository;
import com.gachi.gacha.server.news.domain.NewsItem;
import com.gachi.gacha.server.news.domain.NewsItemJpaRepository;
import com.gachi.gacha.server.news.domain.NewsPushTargets;
import com.gachi.gacha.server.news.domain.NewsSendPolicy;
import com.gachi.gacha.server.news.infra.NewsProperties;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 슬랙 버튼이 일으키는 상태 변화와 발송 시작·종료의 DB 작업. 제외·되돌리기, 승인(표 모으기와 공개), 다시 수집(회차 버리기),
 * 발송 중 표시와 결과 기록, 발송 미루기를 한다.
 * 슬랙 호출은 하지 않는다. 호출하는 쪽이 트랜잭션이 끝난 뒤에 메시지를 다시 그린다.
 *
 * <p>모든 메서드는 회차 행을 잠그고 시작한다. 같은 회차에 버튼이 동시에 들어와도 한 줄로 처리돼서,
 * 두 명이 동시에 [승인]을 눌러도 표가 서로 보이고 승인·공개는 한 번만 일어난다.
 * 승인 대기 상태가 아니거나 dry-run 회차면 아무것도 바꾸지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NewsApprovalService {

    private static final Long NO_BATCH = -1L;

    private final NewsBatchJpaRepository batchRepository;
    private final NewsCandidateJpaRepository candidateRepository;
    private final NewsApprovalJpaRepository approvalRepository;
    private final NewsExclusionJpaRepository exclusionRepository;
    private final NewsItemJpaRepository itemRepository;
    private final NewsSendPolicy sendPolicy;
    private final NewsProperties properties;
    private final Clock clock;

    /**
     * 소식을 제외한다. 그 링크는 공개도 푸시도 하지 않고 다음 수집에서 다시 올라오지도 않는다.
     */
    @Transactional
    public Result exclude(final Long batchId, final Long candidateId, final String slackUserId) {
        return changeExclusion(batchId, candidateId, slackUserId, true);
    }

    @Transactional
    public Result undoExclusion(final Long batchId, final Long candidateId, final String slackUserId) {
        return changeExclusion(batchId, candidateId, slackUserId, false);
    }

    private Result changeExclusion(final Long batchId, final Long candidateId, final String slackUserId, final boolean exclude) {
        Optional<NewsBatch> locked = batchRepository.findByIdForUpdate(batchId);
        if (locked.isEmpty()) {
            return Result.NOT_FOUND;
        }
        NewsBatch batch = locked.get();
        if (!isOpen(batch)) {
            return Result.NOT_AWAITING;
        }
        Optional<NewsCandidate> candidate = findPublishableCandidate(batchId, candidateId);
        if (candidate.isEmpty()) {
            return Result.NOT_FOUND;
        }
        if (!applyExclusion(batch.getTopic(), candidate.get().linkKey(), slackUserId, exclude)) {
            return Result.NO_CHANGE;
        }
        markChangedIfVoted(batch, slackUserId);
        return Result.DONE;
    }

    private Optional<NewsCandidate> findPublishableCandidate(final Long batchId, final Long candidateId) {
        return candidateRepository.findById(candidateId)
                .filter(found -> batchId.equals(found.getBatchId()))
                .filter(found -> found.getReview().isPublishable());
    }

    /**
     * @return 제외 기록을 새로 남겼거나 지웠으면 true. 이미 그 상태였으면 false
     */
    private boolean applyExclusion(final String topic, final String linkKey, final String slackUserId, final boolean exclude) {
        if (exclusionRepository.existsByTopicAndLinkKey(topic, linkKey) == exclude) {
            return false;
        }
        if (exclude) {
            exclusionRepository.save(new NewsExclusion(topic, linkKey, slackUserId));
        } else {
            exclusionRepository.deleteByTopicAndLinkKey(topic, linkKey);
        }
        return true;
    }

    /**
     * 승인 표가 들어온 뒤에 바뀌었으면 슬랙 메시지에 알린다. 이미 들어온 표는 지우지 않는다.
     */
    private void markChangedIfVoted(final NewsBatch batch, final String slackUserId) {
        if (approvalRepository.existsByBatchId(batch.getId())) {
            batch.markChangedAfterVote(slackUserId);
        }
    }

    /**
     * 승인 표를 하나 더한다. 같은 사람이 다시 눌러도 1표다. 서로 다른 N명이 모이면 승인 대기 → 승인됨으로 한 번만 바꾸고,
     * 그 순간의 후보 상태로 소식을 공개한다. 표가 들어온 뒤의 [제외]·[되돌리기]는 이미 들어온 표를 지우지 않는다.
     */
    @Transactional
    public Vote approve(final Long batchId, final String slackUserId) {
        Optional<NewsBatch> locked = batchRepository.findByIdForUpdate(batchId);
        if (locked.isEmpty()) {
            return new Vote(VoteStatus.NOT_FOUND, 0);
        }
        NewsBatch batch = locked.get();
        if (!isOpen(batch)) {
            return new Vote(VoteStatus.NOT_AWAITING, 0);
        }
        boolean alreadyVoted = approvalRepository.existsByBatchIdAndSlackUserId(batchId, slackUserId);
        if (!alreadyVoted) {
            approvalRepository.save(new NewsApproval(batchId, slackUserId));
        }
        int votes = (int) approvalRepository.countByBatchId(batchId);
        if (votes < properties.requiredApprovals()) {
            return new Vote(alreadyVoted ? VoteStatus.ALREADY_VOTED : VoteStatus.VOTED, votes);
        }
        publish(batch);
        return new Vote(VoteStatus.APPROVED, votes);
    }

    /**
     * [다시 수집]으로 이 회차를 버린다. 사람이 제외한 것이 아니므로 제외 기록은 남기지 않고, 같은 기간을 다시 수집한다.
     *
     * @return 버렸으면 다시 수집할 주제와 계정. 이미 승인됐거나 만료됐으면 비어 있다
     */
    @Transactional
    public Optional<Discarded> discard(final Long batchId) {
        Optional<NewsBatch> locked = batchRepository.findByIdForUpdate(batchId).filter(this::isOpen);
        locked.ifPresent(NewsBatch::discard);
        return locked.map(batch -> new Discarded(batch.getTopic(),
                batch.periods().stream().map(CollectPeriod::handle).toList()));
    }

    /**
     * 슬랙 메시지를 다시 그릴 때 필요한 회차의 현재 모습.
     */
    @Transactional(readOnly = true)
    public Optional<BatchView> view(final Long batchId) {
        return batchRepository.findById(batchId).map(batch -> {
            List<NewsCandidate> candidates = candidateRepository.findAllByBatchIdOrderByIdAsc(batchId);
            List<String> linkKeys = candidates.stream().map(NewsCandidate::linkKey).filter(key -> !key.isEmpty()).toList();
            Set<String> excluded = linkKeys.isEmpty() ? Set.of()
                    : exclusionRepository.findAllByTopicAndLinkKeyIn(batch.getTopic(), linkKeys).stream()
                            .map(NewsExclusion::getLinkKey).collect(Collectors.toSet());
            List<String> approvers = approvalRepository.findAllByBatchIdOrderByIdAsc(batchId).stream()
                    .map(NewsApproval::getSlackUserId).toList();
            return new BatchView(batch, candidates, approvers, excluded);
        });
    }

    /**
     * 승인된 회차의 소식을 공개한다. 푸시 대상이 있으면 발송 예정 시각에, 없으면 지금 공개한다.
     * 승인 요청에서 다루지 못한 푸시 대상(30건 초과분)은 공개하지 않고, 다음 수집 회차로 이월해 다음 승인 요청에 올린다.
     * 푸시와 목록 공개 시각을 같게 두려고 발송 예정 시각을 여기서 정하고, 하루·주 상한도 이때 반영한다.
     */
    private void publish(final NewsBatch batch) {
        Long batchId = batch.getId();
        String topic = batch.getTopic();
        LocalDate todayKst = LocalDate.now(clock.withZone(properties.zone()));
        List<NewsCandidate> collected = candidateRepository.findAllByBatchIdOrderByIdAsc(batchId);
        Set<Long> deferred = NewsPushTargets.deferred(collected).stream().map(NewsCandidate::getId).collect(Collectors.toSet());
        List<NewsCandidate> candidates = collected.stream()
                .filter(candidate -> candidate.getReview().isPublishable())
                .filter(candidate -> !deferred.contains(candidate.getId()))
                .toList();
        List<String> linkKeys = candidates.stream().map(NewsCandidate::linkKey).toList();
        Set<String> blocked = linkKeys.isEmpty() ? Set.of() : exclusionRepository.findAllByTopicAndLinkKeyIn(topic, linkKeys).stream()
                .map(NewsExclusion::getLinkKey).collect(Collectors.toSet());
        Set<String> alreadyPublished = linkKeys.isEmpty() ? Set.of() : Set.copyOf(itemRepository.findPublishedLinkKeys(topic, linkKeys));
        // 수집한 뒤 승인까지 시간이 걸려서 그 사이에 끝난 소식은 공개하지 않는다
        List<NewsCandidate> publishable = candidates.stream()
                .filter(candidate -> !blocked.contains(candidate.linkKey()))
                .filter(candidate -> !alreadyPublished.contains(candidate.linkKey()))
                .filter(candidate -> !candidate.isEndedOn(todayKst))
                .toList();

        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime sendAt = publishable.stream().anyMatch(NewsCandidate::isPushTarget) ? nextSendAt(topic, NO_BATCH) : null;
        batch.approve(now, sendAt);
        LocalDateTime publishedAt = sendAt != null ? sendAt : now;
        itemRepository.saveAll(publishable.stream().map(candidate -> NewsItem.publish(topic, candidate, publishedAt)).toList());
        log.info("신상 소식 승인. batchId = {}, 공개 {}건, 다음 승인으로 넘김 {}건, 발송 예정 = {}",
                batchId, publishable.size(), deferred.size(), sendAt);
    }

    /**
     * 허용 시간과 하루·주 상한을 지키는 가장 이른 발송 시각. 시각 컬럼은 서버 기본 시간대로 저장한다.
     */
    private LocalDateTime nextSendAt(final String topic, final Long excludeBatchId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        List<Instant> scheduled = sendsCountedForLimit(topic, excludeBatchId);
        return LocalDateTime.ofInstant(sendPolicy.nextSendAt(now, scheduled), clock.getZone());
    }

    /**
     * 발송 상한을 셀 때 넣는 같은 주제의 다른 회차의 시각. 발송을 시작한 회차는 예정 시각이 아니라 실제로 보낸 시각(sendStartedAt)으로,
     * 아직 보내지 않은 회차는 예정 시각으로 센다. 장애로 밀린 회차는 예정과 다른 날 나갔을 수 있기 때문이다.
     */
    private List<Instant> sendsCountedForLimit(final String topic, final Long excludeBatchId) {
        LocalDate monday = LocalDate.now(clock.withZone(properties.zone())).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDateTime weekStart = LocalDateTime.ofInstant(monday.atStartOfDay(properties.zone()).toInstant(), clock.getZone());
        return batchRepository.findSendScheduleFrom(topic, weekStart, excludeBatchId).stream()
                .map(batch -> batch.getSendStartedAt() != null ? batch.getSendStartedAt() : batch.getSendAt())
                .map(at -> at.atZone(clock.getZone()).toInstant())
                .toList();
    }

    /**
     * 발송 시각이 지난 승인된 회차의 ID.
     */
    @Transactional(readOnly = true)
    public List<Long> findDueForSending(final LocalDateTime now) {
        return batchRepository.findDueForSending(now).stream().map(NewsBatch::getId).toList();
    }

    /**
     * 발송하기 전에 발송 중으로 표시한다. 표시는 행을 잠그고 상태를 확인한 뒤 하므로 같은 회차를 두 곳에서 발송하는 일이 없다.
     *
     * <p>승인할 때 정한 발송 시각은 하루·주 상한을 지키지만, 장애로 밀린 회차들이 복구 뒤 함께 나가면 상한을 넘을 수 있다.
     * 그래서 보내기 직전에 다른 회차가 실제로 나간 시각을 기준으로 상한을 다시 확인하고, 넘으면 다음 가능한 시각으로 미룬다.
     */
    @Transactional
    public Claim claimForSending(final Long batchId, final LocalDateTime now) {
        Optional<NewsBatch> locked = batchRepository.findByIdForUpdate(batchId).filter(batch -> batch.getStatus() == NewsBatchStatus.APPROVED);
        if (locked.isEmpty()) {
            return Claim.NOT_APPROVED;
        }
        NewsBatch batch = locked.get();
        if (batch.getSendAt() != null && !hasRoomToSend(batch, now)) {
            LocalDateTime next = nextSendAt(batch.getTopic(), batchId);
            postponeTo(batch, next);
            log.info("발송 상한을 넘어 신상 소식 발송을 미룸. batchId = {}, 다음 발송 = {}", batchId, next);
            return Claim.POSTPONED;
        }
        batch.startSending(now);
        return Claim.CLAIMED;
    }

    private boolean hasRoomToSend(final NewsBatch batch, final LocalDateTime now) {
        List<Instant> others = sendsCountedForLimit(batch.getTopic(), batch.getId());
        return sendPolicy.hasRoomOn(now.atZone(clock.getZone()).toInstant(), others);
    }

    /**
     * 발송 결과를 남긴다. 성공은 FCM 이 요청을 받아들였다는 뜻이고, 실패는 받아들였는지 알 수 없다는 뜻이다.
     * 어느 쪽이든 다시 발송하지 않는다.
     */
    @Transactional
    public void finishSending(final Long batchId, final boolean succeeded) {
        batchRepository.findByIdForUpdate(batchId).filter(batch -> batch.getStatus() == NewsBatchStatus.SENDING)
                .ifPresent(batch -> batch.finishSending(succeeded));
    }

    /**
     * 발송 시각이 허용 시간 밖에 지나갔으면(서버가 꺼져 있었던 경우 등) 다음 발송 가능 시각으로 미룬다.
     * 목록 공개 시각도 같이 미뤄서 목록이 푸시보다 먼저 보이지 않게 한다.
     */
    @Transactional
    public void postpone(final Long batchId) {
        batchRepository.findByIdForUpdate(batchId)
                .filter(batch -> batch.getStatus() == NewsBatchStatus.APPROVED && batch.getSendAt() != null)
                .ifPresent(batch -> {
                    LocalDateTime next = nextSendAt(batch.getTopic(), batchId);
                    postponeTo(batch, next);
                    log.info("신상 소식 발송 시각을 미룸. batchId = {}, 다음 발송 = {}", batchId, next);
                });
    }

    private void postponeTo(final NewsBatch batch, final LocalDateTime next) {
        batch.postpone(next);
        itemRepository.reschedule(batch.getId(), next, LocalDateTime.now(clock));
    }

    /**
     * 발송 중으로 오래 남은 회차를 발송 결과를 알 수 없는 실패로 정리한다. 다시 보내지 않는다.
     *
     * @return 이번에 정리한 회차. 다른 곳이 먼저 정리했거나 끝났으면 비어 있다
     */
    @Transactional
    public Optional<NewsBatch> failStuckSending(final Long batchId) {
        Optional<NewsBatch> locked = batchRepository.findByIdForUpdate(batchId).filter(batch -> batch.getStatus() == NewsBatchStatus.SENDING);
        locked.ifPresent(batch -> batch.finishSending(false));
        return locked;
    }

    @Transactional(readOnly = true)
    public List<Long> findStuckSending(final LocalDateTime before) {
        return batchRepository.findAllByStatusAndSendStartedAtBefore(NewsBatchStatus.SENDING, before).stream().map(NewsBatch::getId).toList();
    }

    private boolean isOpen(final NewsBatch batch) {
        return batch.getStatus() == NewsBatchStatus.AWAITING_APPROVAL && !batch.isDryRun();
    }

    /**
     * 발송 중 표시 결과.
     */
    public enum Claim {
        /** 발송 중으로 표시했다. 이제 보내면 된다 */
        CLAIMED,
        /** 하루·주 발송 상한이 차서 보내지 않고 다음 가능한 시각으로 미뤘다 */
        POSTPONED,
        /** 이미 다른 곳이 가져갔거나 승인된 상태가 아니다 */
        NOT_APPROVED
    }

    /**
     * 제외·되돌리기 결과.
     */
    public enum Result {
        DONE,
        /** 이미 그 상태라 바뀐 것이 없다 */
        NO_CHANGE,
        /** 승인되었거나 만료되었거나 버려진 회차라 바꿀 수 없다 */
        NOT_AWAITING,
        NOT_FOUND
    }

    public enum VoteStatus {
        VOTED,
        ALREADY_VOTED,
        /** 이 표로 승인이 됐다 */
        APPROVED,
        NOT_AWAITING,
        NOT_FOUND
    }

    /**
     * @param votes 이 요청까지 반영한 승인 표 수
     */
    public record Vote(VoteStatus status, int votes) {
    }

    public record Discarded(String topic, List<String> handles) {
    }
}
