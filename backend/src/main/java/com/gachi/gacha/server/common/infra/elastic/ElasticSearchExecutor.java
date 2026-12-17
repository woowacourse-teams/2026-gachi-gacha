package com.gachi.gacha.server.common.infra.elastic;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.Time;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.ClosePointInTimeRequest;
import co.elastic.clients.elasticsearch.core.OpenPointInTimeRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.HitsMetadata;
import co.elastic.clients.elasticsearch.core.search.TrackHits;
import co.elastic.clients.elasticsearch.core.search.TrackHits.Builder;
import co.elastic.clients.util.ObjectBuilder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class ElasticSearchExecutor {

    private static final int DO_NOT_COUNT = 0;
    private static final Time PIT_KEEP_ALIVE = Time.of(t -> t.time("1m"));

    private final ElasticsearchClient esClient;

    @Value("${elasticsearch.search.request-cache:false}")
    private boolean requestCacheEnabled;

    public <T> List<Hit<T>> search(
            final SearchTarget target,
            final Query query,
            final SearchWindow window,
            final String statsGroup,
            final Class<T> documentType
    ) throws IOException {
        return fetch(target, query, window, DO_NOT_COUNT, statsGroup, null, documentType).hits().hits();
    }

    /**
     * 정확 매치 결과를 앞에, 확장 매치 결과를 뒤에 이어 붙여 하나의 목록처럼 조회한다.
     */
    public <T> List<Hit<T>> searchExactThenExpanded(
            final SearchTarget target, final Query exactQuery, final Query expandedQuery,
            final SearchWindow window, final Class<T> documentType
    ) throws IOException {
        final OpenPointInTimeRequest open = OpenPointInTimeRequest.of(p -> p
                .index(target.index())
                .keepAlive(PIT_KEEP_ALIVE));
        String pitId = esClient.openPointInTime(open).id();
        try {
            // 확장 검색의 시작 위치를 계산하려면 offset 앞쪽의 정확 매치 건수만 필요하다.
            final SearchResponse<T> exactResponse = fetch(target, exactQuery, window, window.offset(),
                    target.exactStats(), pitId, documentType);
            pitId = Objects.requireNonNullElse(exactResponse.pitId(), pitId);
            final HitsMetadata<T> exact = exactResponse.hits();
            final int remaining = window.limit() - exact.hits().size();
            if (remaining == 0) {
                return exact.hits();
            }

            final SearchWindow expandedWindow = new SearchWindow(expandedOffset(window, exact), remaining);
            final SearchResponse<T> expanded = fetch(target, expandedQuery, expandedWindow, DO_NOT_COUNT,
                    target.expandedStats(), pitId, documentType);
            pitId = Objects.requireNonNullElse(expanded.pitId(), pitId);
            return concat(exact.hits(), expanded.hits().hits());
        } finally {
            closePointInTime(pitId);
        }
    }

    /** 정확 매치가 offset보다 적으면, 모자란 만큼을 확장 검색에서 건너뛴다. */
    private int expandedOffset(final SearchWindow window, final HitsMetadata<?> exact) {
        if (window.offset() == 0) {
            return 0; // 첫 페이지는 건수를 세지 않으므로(total 없음) 건너뛸 것도 없다.
        }
        return (int) Math.max(0, window.offset() - exact.total().value());
    }

    private <T> SearchResponse<T> fetch(
            final SearchTarget target, final Query query, final SearchWindow window,
            final int countUpTo, final String statsGroup, final String pitId, final Class<T> documentType
    ) throws IOException {
        return esClient.search(s -> {
            if (pitId == null) {
                s.index(target.index());
            } else {
                s.pit(p -> p.id(pitId).keepAlive(PIT_KEEP_ALIVE));
                s.allowPartialSearchResults(false);
            }
            return s.from(window.offset())
                    .size(window.limit())
                    .query(query)
                    .trackTotalHits(trackTotalHits(countUpTo))
                    .requestCache(requestCacheEnabled)
                    .stats(statsGroup)
                    .sort(byScoreDesc())
                    .sort(byFieldDesc(target.tieBreakerField()));
        }, documentType);
    }

    private void closePointInTime(final String pitId) {
        try {
            esClient.closePointInTime(ClosePointInTimeRequest.of(p -> p.id(pitId)));
        } catch (IOException | RuntimeException e) {
            log.warn("검색 PIT 종료 실패", e);
        }
    }

    private Function<Builder, ObjectBuilder<TrackHits>> trackTotalHits(final int countUpTo) {
        return (countUpTo > DO_NOT_COUNT) ? t -> t.count(countUpTo) : t -> t.enabled(false);
    }

    private SortOptions byScoreDesc() {
        return SortOptions.of(so -> so.score(sc -> sc.order(SortOrder.Desc)));
    }

    private SortOptions byFieldDesc(final String field) {
        return SortOptions.of(so -> so.field(f -> f.field(field).order(SortOrder.Desc)));
    }

    private <T> List<Hit<T>> concat(final List<Hit<T>> first, final List<Hit<T>> second) {
        final List<Hit<T>> merged = new ArrayList<>(first);
        merged.addAll(second);
        return merged;
    }
}
