package com.gachi.gacha.server.news.domain;

import static com.gachi.gacha.server.news.domain.NewsFixtures.news;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class NewsPushTargetsTest {

    private static final LocalDate START = LocalDate.of(2026, 11, 20);
    private long sequence;

    @Test
    @DisplayName("푸시 대상만 시작일이 빠른 순(날짜 모름은 뒤, 같으면 먼저 수집한 순)으로 30건까지 승인 요청에 올리고, 나머지는 다음으로 넘긴다")
    void splitsPushTargetsByApprovalLimit() {
        List<NewsCandidate> candidates = new ArrayList<>();
        NewsCandidate noDate = push(null);
        candidates.add(noDate);
        for (int day = 30; day >= 1; day--) {
            candidates.add(push(START.plusDays(day)));
        }
        NewsCandidate earliest = push(START);
        NewsCandidate sameDayLater = push(START);
        candidates.add(sameDayLater);
        candidates.add(earliest);
        candidates.add(tabOnly());

        List<NewsCandidate> inApproval = NewsPushTargets.inApproval(candidates);
        List<NewsCandidate> deferred = NewsPushTargets.deferred(candidates);

        assertThat(inApproval).hasSize(NewsPushTargets.MAX_PER_APPROVAL).allMatch(NewsCandidate::isPushTarget);
        assertThat(inApproval.subList(0, 2)).containsExactly(earliest, sameDayLater);
        assertThat(inApproval.getLast().getStartDate()).isEqualTo(START.plusDays(28));
        assertThat(deferred).extracting(NewsCandidate::getStartDate).containsExactly(START.plusDays(29), START.plusDays(30), null);
        assertThat(deferred.getLast()).isSameAs(noDate);
    }

    @Test
    @DisplayName("푸시 대상이 30건 이하면 모두 승인 요청에 올리고 넘기는 소식이 없다")
    void keepsAllWithinLimit() {
        List<NewsCandidate> candidates = List.of(push(START), push(START.plusDays(1)), tabOnly());

        assertThat(NewsPushTargets.inApproval(candidates)).hasSize(2);
        assertThat(NewsPushTargets.deferred(candidates)).isEmpty();
    }

    private NewsCandidate push(@Nullable final LocalDate start) {
        return candidate(NewsSection.KOREA_STORE, start);
    }

    private NewsCandidate tabOnly() {
        return candidate(NewsSection.OTHER_GOODS, START);
    }

    private NewsCandidate candidate(final NewsSection section, @Nullable final LocalDate start) {
        sequence++;
        NewsCandidate candidate = NewsCandidate.collected(1L, news(section, NewsKind.RELEASE, "소식 " + sequence, start, null,
                "https://x.com/a/status/" + sequence, true, null));
        ReflectionTestUtils.setField(candidate, "id", sequence);
        return candidate;
    }
}
