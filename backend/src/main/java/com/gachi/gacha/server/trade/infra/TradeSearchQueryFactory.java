package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.gachi.gacha.server.trade.infra.dto.TradeSearchCondition;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class TradeSearchQueryFactory {

    private static final String TITLE = "title";
    private static final String TITLE_NGRAM = "title.ngram";
    private static final String CATEGORIES = "categories";
    private static final String DESCRIPTION = "description";
    private static final String CATEGORY_IDS = "categoryIds";
    private static final String STATUS = "status";
    private static final String DELETED = "deleted";
    private static final String MEMBER_ID = "memberId";
    private static final String KOREAN_ANALYZER = "korean";

    private static final String[] TITLE_AND_CATEGORIES = {TITLE + "^3", CATEGORIES};
    private static final float TITLE_CATEGORIES_BOOST = 2.0f;
    private static final float CATEGORY_BOOST = 0.5f;
    private static final float NGRAM_BOOST = 1.0f;
    private static final float DESCRIPTION_BOOST = 0.3f;

    private static final int FUZZY_PREFIX_LENGTH = 1;
    private static final int FUZZY_MAX_EXPANSIONS = 20;

    public Query withoutKeyword(final TradeSearchCondition condition, final List<Long> blockedMemberIds) {
        return withFilters(condition, blockedMemberIds, Query.of(q -> q.matchAll(m -> m)));
    }

    /** 동의어 확장 없이 제목이나 카테고리에서 모든 검색 토큰이 일치하는 글. */
    public Query exact(final TradeSearchCondition condition, final List<Long> blockedMemberIds) {
        return withFilters(condition, blockedMemberIds, exactMatch(condition.keyword()));
    }

    /** exact 결과를 제외한, 퍼지/ngram/설명까지 확장한 매치. */
    public Query expanded(final TradeSearchCondition condition, final List<Long> blockedMemberIds) {
        return withFilters(condition, blockedMemberIds, expandedMatch(condition.keyword()));
    }

    private Query exactMatch(final String keyword) {
        return Query.of(q -> q.bool(b -> b
                .should(exactTitleAndCategories(keyword))
                .should(categoryWithKoreanAnalyzer(keyword, Operator.And))
                .minimumShouldMatch("1")));
    }

    private Query expandedMatch(final String keyword) {
        return Query.of(q -> q.bool(b -> b
                .should(fuzzyTitleAndCategories(keyword))
                .should(categoryWithKoreanAnalyzer(keyword, Operator.Or))
                .should(titleNgram(keyword))
                .should(description(keyword))
                .minimumShouldMatch("1")
                .mustNot(exactMatch(keyword))));
    }

    private Query exactTitleAndCategories(final String keyword) {
        return Query.of(q -> q.multiMatch(m -> m
                .query(keyword)
                .fields(List.of(TITLE_AND_CATEGORIES))
                .analyzer(KOREAN_ANALYZER)
                .operator(Operator.And)
                .boost(TITLE_CATEGORIES_BOOST)));
    }

    private Query fuzzyTitleAndCategories(final String keyword) {
        return Query.of(q -> q.multiMatch(m -> m
                .query(keyword)
                .fields(List.of(TITLE_AND_CATEGORIES))
                .fuzziness("AUTO")
                .prefixLength(FUZZY_PREFIX_LENGTH)
                .maxExpansions(FUZZY_MAX_EXPANSIONS)
                .boost(TITLE_CATEGORIES_BOOST)));
    }

    private Query categoryWithKoreanAnalyzer(final String keyword, final Operator operator) {
        return Query.of(q -> q.match(m -> m
                .field(CATEGORIES)
                .query(keyword)
                .analyzer(KOREAN_ANALYZER)
                .operator(operator)
                .boost(CATEGORY_BOOST)));
    }

    private Query titleNgram(final String keyword) {
        return Query.of(q -> q.match(m -> m
                .field(TITLE_NGRAM)
                .query(keyword)
                .operator(Operator.And)
                .boost(NGRAM_BOOST)));
    }

    private Query description(final String keyword) {
        return Query.of(q -> q.match(m -> m
                .field(DESCRIPTION)
                .query(keyword)
                .operator(Operator.And)
                .boost(DESCRIPTION_BOOST)));
    }

    private Query withFilters(final TradeSearchCondition condition, final List<Long> blockedMemberIds,
                              final Query query) {
        final List<Long> categoryIds = condition.categoryIds();
        final boolean hasCategoryFilter = categoryIds != null && !categoryIds.isEmpty();
        final boolean hasStatusFilter = condition.status() != null;

        return Query.of(q -> q.bool(b -> {
            b.must(query).mustNot(n -> n.term(t -> t.field(DELETED).value(true)));
            if (!blockedMemberIds.isEmpty()) {
                b.mustNot(n -> n.terms(t -> t.field(MEMBER_ID)
                        .terms(tf -> tf.value(blockedMemberIds.stream()
                                .map(id -> FieldValue.of(id.longValue()))
                                .toList()))));
            }
            if (hasCategoryFilter) {
                b.filter(f -> f.terms(t -> t
                        .field(CATEGORY_IDS)
                        .terms(tf -> tf.value(categoryIds.stream().map(FieldValue::of).toList()))));
            }

            if (hasStatusFilter) {
                b.filter(f -> f.term(t -> t
                        .field(STATUS)
                        .value(condition.status().name())));
            }
            return b;
        }));
    }
}
