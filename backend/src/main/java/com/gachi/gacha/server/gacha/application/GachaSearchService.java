package com.gachi.gacha.server.gacha.application;

import co.elastic.clients.elasticsearch.core.search.Hit;
import com.gachi.gacha.server.common.infra.elastic.ElasticSearchExecutor;
import com.gachi.gacha.server.common.infra.elastic.SearchGuard;
import com.gachi.gacha.server.common.infra.elastic.SearchTarget;
import com.gachi.gacha.server.common.infra.elastic.SearchWindow;
import com.gachi.gacha.server.common.infra.elastic.config.UserSearchConfig;
import com.gachi.gacha.server.common.infra.elastic.dto.SearchResult;
import com.gachi.gacha.server.gacha.application.dto.GachaDocument;
import com.gachi.gacha.server.gacha.application.dto.GachaSearchCondition;
import com.gachi.gacha.server.gacha.application.dto.InferenceGacha;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class GachaSearchService {

    private static final String STATS_NO_KEYWORD = "gacha_no_keyword";
    private static final String STATS_INFERENCE = "gacha_inference";

    private final ElasticSearchExecutor userSearchExecutor;
    private final ElasticSearchExecutor inferenceExecutor;
    private final GachaSearchQueryFactory queryFactory;
    private final SearchGuard guard;

    @Value("${elasticsearch.index.gacha}")
    private String index;

    public GachaSearchService(
            @Qualifier(UserSearchConfig.USER_SEARCH_EXECUTOR) final ElasticSearchExecutor userSearchExecutor,
            final ElasticSearchExecutor inferenceExecutor,
            final GachaSearchQueryFactory queryFactory,
            final SearchGuard guard
    ) {
        this.userSearchExecutor = userSearchExecutor;
        this.inferenceExecutor = inferenceExecutor;
        this.queryFactory = queryFactory;
        this.guard = guard;
    }

    public SearchResult<GachaDocument> search(final GachaSearchCondition condition) throws IOException {
        return guard.call(() -> searchDocuments(condition));
    }

    private SearchResult<GachaDocument> searchDocuments(final GachaSearchCondition condition) throws IOException {
        final SearchWindow window = SearchWindow.withNextPageProbe(condition.page(), condition.size());
        final SearchTarget target = target();
        final List<Hit<GachaDocument>> hits = StringUtils.hasText(condition.keyword())
                ? userSearchExecutor.searchExactThenExpanded(target, queryFactory.exact(condition),
                        queryFactory.expanded(condition), window, GachaDocument.class)
                : userSearchExecutor.search(target, queryFactory.withoutKeyword(condition), window,
                        STATS_NO_KEYWORD, GachaDocument.class);
        return toSearchResult(condition, hits);
    }

    /** 스케줄러가 순서대로 호출하는 추론이라 사용자 검색의 제한을 적용하지 않는다. */
    public Optional<InferenceGacha> infer(final GachaSearchCondition condition) throws IOException {
        if (!StringUtils.hasText(condition.keyword())) {
            return Optional.empty();
        }
        return inferenceExecutor.search(target(), queryFactory.inference(condition),
                        SearchWindow.top(1), STATS_INFERENCE, GachaDocument.class)
                .stream()
                .filter(hit -> hit.source() != null)
                .findFirst()
                .map(this::toInferenceGacha);
    }

    private SearchTarget target() {
        return new SearchTarget(index, "id", "gacha");
    }

    private InferenceGacha toInferenceGacha(final Hit<GachaDocument> hit) {
        GachaDocument doc = hit.source();
        Set<Long> categoryIds = doc.categoryIds() != null ? new HashSet<>(doc.categoryIds()) : Set.of();
        return InferenceGacha.builder()
                .gachaId(doc.id())
                .score(hit.score() != null ? hit.score() : 0.0)
                .categoryIds(categoryIds)
                .build();
    }

    private SearchResult<GachaDocument> toSearchResult(
            final GachaSearchCondition condition,
            final List<Hit<GachaDocument>> searchHits
    ) {
        List<GachaDocument> hits = searchHits.stream()
                .map(Hit::source)
                .toList();

        boolean hasNext = hits.size() > condition.size();
        List<GachaDocument> content = hasNext ? hits.subList(0, condition.size()) : hits;

        return new SearchResult<>(content, condition.page(), condition.size(), hasNext);
    }
}
