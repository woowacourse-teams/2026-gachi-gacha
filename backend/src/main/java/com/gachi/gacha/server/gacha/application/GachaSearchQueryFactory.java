package com.gachi.gacha.server.gacha.application;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.gachi.gacha.server.gacha.application.dto.GachaSearchCondition;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
class GachaSearchQueryFactory {

    private static final String CATEGORY_NAMES = "categoryNames";
    private static final List<String> EXACT_FIELDS = List.of("name^3", "categoryNames^2");
    private static final List<String> EXPANDED_FIELDS = List.of("name^3", "categoryNames^2", "caption");
    private static final List<String> INFERENCE_FIELDS = List.of("name^3", CATEGORY_NAMES);
    private static final String KOREAN_ANALYZER = "korean";
    private static final String INFERENCE_MIN_SHOULD_MATCH = "60%";
    private static final double DEFAULT_DISTANCE_KM = 3.0;

    Query withoutKeyword(final GachaSearchCondition condition) {
        return withFilters(searchFilters(condition), Query.of(q -> q.matchAll(m -> m)));
    }

    Query exact(final GachaSearchCondition condition) {
        return withFilters(searchFilters(condition), exactMatch(condition.keyword()));
    }

    Query expanded(final GachaSearchCondition condition) {
        final String keyword = condition.keyword();
        final Query query = Query.of(q -> q.bool(b -> b
                .should(s -> s.multiMatch(m -> m
                        .query(keyword)
                        .fields(EXPANDED_FIELDS)
                        .fuzziness("AUTO")
                        .prefixLength(1)
                        .maxExpansions(20)))
                .should(categoryNameMatch(keyword, Operator.Or))
                .should(nameNgramMatch(keyword))
                .minimumShouldMatch("1")
                .mustNot(exactMatch(keyword))));
        return withFilters(searchFilters(condition), query);
    }

    Query inference(final GachaSearchCondition condition) {
        final String keyword = condition.keyword();
        final Query query = Query.of(q -> q.bool(b -> b
                .should(s -> s.multiMatch(m -> m
                        .query(keyword)
                        .fields(INFERENCE_FIELDS)
                        .fuzziness("AUTO")
                        .minimumShouldMatch(INFERENCE_MIN_SHOULD_MATCH)))
                .should(nameNgramMatch(keyword))
                .minimumShouldMatch("1")));
        return withFilters(categoryFilter(condition).stream().toList(), query);
    }

    private Query exactMatch(final String keyword) {
        return Query.of(q -> q.bool(b -> b
                .should(s -> s.multiMatch(m -> m
                        .query(keyword)
                        .fields(EXACT_FIELDS)
                        .analyzer(KOREAN_ANALYZER)
                        .operator(Operator.And)))
                .should(categoryNameMatch(keyword, Operator.And))
                .minimumShouldMatch("1")));
    }

    private Query categoryNameMatch(final String keyword, final Operator operator) {
        return Query.of(q -> q.match(m -> m
                .query(keyword)
                .field(CATEGORY_NAMES)
                .analyzer(KOREAN_ANALYZER)
                .operator(operator)
                .boost(0.5f)));
    }

    private Query nameNgramMatch(final String keyword) {
        return Query.of(q -> q.match(m -> m
                .query(keyword)
                .field("name.ngram")
                .operator(Operator.And)
                .boost(1.0f)));
    }

    private List<Query> searchFilters(final GachaSearchCondition condition) {
        final List<Query> filters = new ArrayList<>();
        categoryFilter(condition).ifPresent(filters::add);
        if (condition.lat() != null && condition.lon() != null) {
            final double km = condition.distanceKm() != null ? condition.distanceKm() : DEFAULT_DISTANCE_KM;
            filters.add(Query.of(q -> q.geoDistance(g -> g
                    .field("locations")
                    .distance(km + "km")
                    .location(l -> l.latlon(ll -> ll.lat(condition.lat()).lon(condition.lon()))))));
        }
        return filters;
    }

    private Optional<Query> categoryFilter(final GachaSearchCondition condition) {
        final List<Long> categoryIds = condition.categoryIds();
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(Query.of(q -> q.terms(t -> t
                .field("categoryIds")
                .terms(tf -> tf.value(categoryIds.stream().map(FieldValue::of).toList())))));
    }

    private Query withFilters(final List<Query> filters, final Query query) {
        return filters.isEmpty() ? query : Query.of(q -> q.bool(b -> b.must(query).filter(filters)));
    }
}
