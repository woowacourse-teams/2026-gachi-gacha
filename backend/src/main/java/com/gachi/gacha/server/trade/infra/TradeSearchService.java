package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.HitsMetadata;
import com.gachi.gacha.server.common.infra.elastic.dto.SearchResult;
import com.gachi.gacha.server.trade.infra.dto.TradeDocument;
import com.gachi.gacha.server.trade.infra.dto.TradeSearchCondition;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class TradeSearchService {

    private static final String STATS_BROWSE = "trade_browse";
    private static final String STATS_EXACT = "trade_exact";
    private static final String STATS_EXPANDED = "trade_expanded";
    private static final int NO_TOTAL_HITS = 0;

    @Value("${elasticsearch.index.trade}")
    private String index;

    @Value("${elasticsearch.search.request-cache:false}")
    private boolean requestCacheEnabled;

    private final ElasticsearchClient esClient;
    private final TradeSearchQueryFactory queryFactory;

    public SearchResult<TradeDocument> search(final TradeSearchCondition condition) throws IOException {
        final Window window = Window.from(condition);
        final List<Hit<TradeDocument>> hits = StringUtils.hasText(condition.keyword())
                ? searchByKeyword(condition, window)
                : searchRecent(condition, window);
        return toSearchResult(condition, hits);
    }

    private List<Hit<TradeDocument>> searchRecent(final TradeSearchCondition condition, final Window window)
            throws IOException {
        return execute(queryFactory.searchRecent(condition), window, NO_TOTAL_HITS, STATS_BROWSE).hits();
    }

    /**
     * 정확 매치 결과를 앞에, 확장 매치 결과를 뒤에 이어 붙여 하나의 목록처럼 페이지네이션한다.
     */
    private List<Hit<TradeDocument>> searchByKeyword(final TradeSearchCondition condition, final Window window)
            throws IOException {
        final HitsMetadata<TradeDocument> exact = searchExact(condition, window);
        final int remaining = window.limit() - exact.hits().size();
        if (remaining == 0) {
            return exact.hits();
        }
        final List<Hit<TradeDocument>> expanded = searchExpanded(condition, window, exact, remaining);
        return concat(exact.hits(), expanded);
    }

    private HitsMetadata<TradeDocument> searchExact(final TradeSearchCondition condition, final Window window)
            throws IOException {
        // 확장 단계의 시작 위치를 계산하려면 offset 앞쪽의 정확 매치 건수만 알면 되므로 offset까지만 센다.
        return execute(queryFactory.exact(condition), window, window.offset(), STATS_EXACT);
    }

    private List<Hit<TradeDocument>> searchExpanded(
            final TradeSearchCondition condition,
            final Window window,
            final HitsMetadata<TradeDocument> exact,
            final int remaining
    ) throws IOException {
        final Window expandedWindow = new Window(expandedOffset(window, exact), remaining);
        return execute(queryFactory.expanded(condition), expandedWindow, NO_TOTAL_HITS, STATS_EXPANDED).hits();
    }

    /**
     * 정확 매치가 offset보다 적으면, 모자란 만큼을 확장 매치에서 건너뛴다.
     * 정확 매치 건수는 offset까지만 세므로 offset 이상이면 건너뛸 필요가 없다(0).
     * offset이 0이면 건수를 세지 않으므로(total이 없음) 계산 없이 0을 반환한다.
     */
    private int expandedOffset(final Window window, final HitsMetadata<TradeDocument> exact) {
        if (window.isFirstPage()) {
            return 0;
        }
        return (int) Math.max(0, window.offset() - exact.total().value());
    }

    private HitsMetadata<TradeDocument> execute(
            final Query query,
            final Window window,
            final int trackTotalHitsUpTo,
            final String statsGroup
    ) throws IOException {
        return esClient.search(s -> s
                        .index(index)
                        .from(window.offset())
                        .size(window.limit())
                        .query(query)
                        .trackTotalHits(t -> trackTotalHitsUpTo > 0 ? t.count(trackTotalHitsUpTo) : t.enabled(false))
                        .requestCache(requestCacheEnabled)
                        .stats(statsGroup)
                        .sort(so -> so.score(sc -> sc.order(SortOrder.Desc)))
                        .sort(so -> so.field(f -> f.field("tradeId").order(SortOrder.Desc))),
                TradeDocument.class).hits();
    }

    private List<Hit<TradeDocument>> concat(final List<Hit<TradeDocument>> first, final List<Hit<TradeDocument>> second) {
        final List<Hit<TradeDocument>> merged = new ArrayList<>(first);
        merged.addAll(second);
        return merged;
    }

    private SearchResult<TradeDocument> toSearchResult(
            final TradeSearchCondition condition,
            final List<Hit<TradeDocument>> searchHits
    ) {
        final List<TradeDocument> documents = searchHits.stream().map(Hit::source).toList();
        final boolean hasNext = documents.size() > condition.size();
        final List<TradeDocument> content = hasNext ? documents.subList(0, condition.size()) : documents;
        return new SearchResult<>(content, condition.page(), content.size(), hasNext);
    }

    /** 다음 페이지 존재 여부 판단용으로 size + 1건을 조회하는 조회 구간. */
    private record Window(int offset, int limit) {

        static Window from(final TradeSearchCondition condition) {
            return new Window(condition.page() * condition.size(), condition.size() + 1);
        }

        boolean isFirstPage() {
            return offset == 0;
        }
    }
}
