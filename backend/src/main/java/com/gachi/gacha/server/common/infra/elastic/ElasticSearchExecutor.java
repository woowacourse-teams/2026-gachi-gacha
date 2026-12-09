package com.gachi.gacha.server.common.infra.elastic;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.HitsMetadata;
import co.elastic.clients.elasticsearch.core.search.TrackHits;
import co.elastic.clients.elasticsearch.core.search.TrackHits.Builder;
import co.elastic.clients.util.ObjectBuilder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ElasticSearchExecutor {

    private static final int DO_NOT_COUNT = 0;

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
        return fetch(target, query, window, DO_NOT_COUNT, statsGroup, documentType).hits();
    }

    /**
     * 정확 매치 결과를 앞에, 확장 매치 결과를 뒤에 이어 붙여 하나의 목록처럼 조회한다.
     */
    public <T> List<Hit<T>> searchExactThenExpanded(
            final SearchTarget target, final Query exactQuery, final Query expandedQuery,
            final SearchWindow window, final Class<T> documentType
    ) throws IOException {
        final HitsMetadata<T> exact = fetchExact(target, exactQuery, window, documentType);
        final int remaining = window.limit() - exact.hits().size();
        if (remaining == 0) {
            return exact.hits();
        }

        final SearchWindow expandedWindow = new SearchWindow(expandedOffset(window, exact), remaining);
        final List<Hit<T>> expanded =
                search(target, expandedQuery, expandedWindow, target.expandedStats(), documentType);
        return concat(exact.hits(), expanded);
    }

    /** 확장 검색의 시작 위치 계산에는 offset 앞쪽의 정확 매치 건수만 필요하므로 offset까지만 센다. */
    private <T> HitsMetadata<T> fetchExact(
            final SearchTarget target, final Query query, final SearchWindow window, final Class<T> documentType
    ) throws IOException {
        return fetch(target, query, window, window.offset(), target.exactStats(), documentType);
    }

    /** 정확 매치가 offset보다 적으면, 모자란 만큼을 확장 검색에서 건너뛴다. */
    private int expandedOffset(final SearchWindow window, final HitsMetadata<?> exact) {
        if (window.offset() == 0) {
            return 0; // 첫 페이지는 건수를 세지 않으므로(total 없음) 건너뛸 것도 없다.
        }
        return (int) Math.max(0, window.offset() - exact.total().value());
    }

    private <T> HitsMetadata<T> fetch(
            final SearchTarget target, final Query query, final SearchWindow window,
            final int countUpTo, final String statsGroup, final Class<T> documentType
    ) throws IOException {
        return esClient.search(s -> s
                        .index(target.index())
                        .from(window.offset())
                        .size(window.limit())
                        .query(query)
                        .trackTotalHits(trackTotalHits(countUpTo))
                        .requestCache(requestCacheEnabled)
                        .stats(statsGroup)
                        .sort(byScoreDesc())
                        .sort(byFieldDesc(target.tieBreakerField())),
                documentType).hits();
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
