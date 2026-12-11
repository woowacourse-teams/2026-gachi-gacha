package com.gachi.gacha.server.news.domain;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * 한 번의 승인 요청에서 다루는 푸시 대상.
 *
 * <p>슬랙은 메시지 하나에 블록 50개까지라 승인 요청에는 푸시 대상 30건까지만 [제외] 버튼을 달 수 있다.
 * 버튼이 없는 소식은 운영자가 확인하거나 뺄 수 없으므로 이 회차에서 공개하지 않고 다음 승인 요청으로 넘긴다.
 * 슬랙에 보여주는 순서와 승인할 소식을 고르는 순서가 같아야 하므로 둘 다 이 순서를 쓴다.
 */
public final class NewsPushTargets {

    public static final int MAX_PER_APPROVAL = 30;

    /**
     * 행사가 가장 빨리 시작하는 소식을 앞에 둔다. 날짜를 모르면 뒤로, 같으면 먼저 수집한 소식이 앞이다.
     */
    public static final Comparator<NewsCandidate> EARLIEST_START_FIRST = Comparator
            .comparing(NewsCandidate::getStartDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(NewsCandidate::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    private NewsPushTargets() {
    }

    /**
     * 이번 승인 요청에서 확인하고 공개할 푸시 대상. 제외한 소식도 [되돌리기] 버튼을 달아야 해서 포함한다.
     */
    public static List<NewsCandidate> inApproval(final Collection<NewsCandidate> candidates) {
        return sorted(candidates).stream().limit(MAX_PER_APPROVAL).toList();
    }

    /**
     * 한도를 넘어 이번 승인 요청에서 다루지 못하고 다음 승인 요청으로 넘기는 푸시 대상.
     */
    public static List<NewsCandidate> deferred(final Collection<NewsCandidate> candidates) {
        return sorted(candidates).stream().skip(MAX_PER_APPROVAL).toList();
    }

    private static List<NewsCandidate> sorted(final Collection<NewsCandidate> candidates) {
        return candidates.stream()
                .filter(NewsCandidate::isPushTarget)
                .sorted(EARLIEST_START_FIRST)
                .toList();
    }
}
