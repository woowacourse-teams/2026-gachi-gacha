package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch.core.search.Hit;
import com.gachi.gacha.server.common.infra.elastic.ElasticSearchExecutor;
import com.gachi.gacha.server.common.infra.elastic.SearchGuard;
import com.gachi.gacha.server.common.infra.elastic.SearchTarget;
import com.gachi.gacha.server.common.infra.elastic.SearchWindow;
import com.gachi.gacha.server.common.infra.elastic.config.UserSearchConfig;
import com.gachi.gacha.server.common.infra.elastic.dto.SearchResult;
import com.gachi.gacha.server.member.application.MemberBlockService;
import com.gachi.gacha.server.trade.infra.dto.TradeDocument;
import com.gachi.gacha.server.trade.infra.dto.TradeSearchCondition;
import java.io.IOException;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class TradeSearchService {

    private static final String STATS_NO_KEYWORD = "trade_no_keyword";

    private final ElasticSearchExecutor executor;
    private final TradeSearchQueryFactory queryFactory;
    private final MemberBlockService memberBlockService;
    private final SearchGuard guard;

    @Value("${elasticsearch.index.trade}")
    private String index;

    public TradeSearchService(
            @Qualifier(UserSearchConfig.USER_SEARCH_EXECUTOR) final ElasticSearchExecutor executor,
            final TradeSearchQueryFactory queryFactory,
            final MemberBlockService memberBlockService,
            final SearchGuard guard
    ) {
        this.executor = executor;
        this.queryFactory = queryFactory;
        this.memberBlockService = memberBlockService;
        this.guard = guard;
    }

    public SearchResult<TradeDocument> search(final TradeSearchCondition condition) throws IOException {
        return guard.call(() -> searchDocuments(condition));
    }

    private SearchResult<TradeDocument> searchDocuments(final TradeSearchCondition condition) throws IOException {
        final SearchWindow window = SearchWindow.withNextPageProbe(condition.page(), condition.size());
        final SearchTarget target = new SearchTarget(index, "tradeId", "trade");
        final List<Long> blockedMemberIds = (condition.viewerId() == null)
                ? List.of()
                : memberBlockService.findBlockedMemberIds(condition.viewerId());
        final List<Hit<TradeDocument>> hits = StringUtils.hasText(condition.keyword())
                ? executor.searchExactThenExpanded(target, queryFactory.exact(condition, blockedMemberIds),
                        queryFactory.expanded(condition, blockedMemberIds), window, TradeDocument.class)
                : executor.search(target, queryFactory.withoutKeyword(condition, blockedMemberIds), window,
                        STATS_NO_KEYWORD, TradeDocument.class);
        return toSearchResult(condition, hits);
    }

    private SearchResult<TradeDocument> toSearchResult(
            final TradeSearchCondition condition,
            final List<Hit<TradeDocument>> searchHits
    ) {
        final List<TradeDocument> documents = searchHits.stream().map(Hit::source).toList();
        final boolean hasNext = documents.size() > condition.size();
        final List<TradeDocument> content = hasNext ? documents.subList(0, condition.size()) : documents;
        return new SearchResult<>(content, condition.page(), condition.size(), hasNext);
    }

}
