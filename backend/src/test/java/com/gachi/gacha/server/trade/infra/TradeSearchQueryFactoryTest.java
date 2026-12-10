package com.gachi.gacha.server.trade.infra;

import static org.assertj.core.api.Assertions.assertThat;

import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.gachi.gacha.server.trade.domain.TradeStatus;
import com.gachi.gacha.server.trade.infra.dto.TradeSearchCondition;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TradeSearchQueryFactoryTest {

    private final TradeSearchQueryFactory factory = new TradeSearchQueryFactory();
    private final List<Function<TradeSearchCondition, Query>> searches =
            List.of(factory::withoutKeyword, factory::exact, factory::expanded);

    @Test
    @DisplayName("거래 상태로 필터링하면서 기존 검색 조건을 유지한다")
    void filtersByStatusAndPreservesTheSearchQuery() {
        final TradeSearchCondition unfiltered = condition(null, null);
        final TradeSearchCondition filtered = condition(null, TradeStatus.AVAILABLE);

        assertThat(searches).allSatisfy(search -> {
            var query = search.apply(filtered).bool();
            var searchWithoutStatus = search.apply(unfiltered).bool().must().getFirst();
            assertThat(query.must()).singleElement().satisfies(match ->
                    assertThat(match.toString()).isEqualTo(searchWithoutStatus.toString()));
            assertThat(query.filter()).singleElement().satisfies(filter ->
                    assertStatusFilter(filter, TradeStatus.AVAILABLE));
        });
    }

    @Test
    @DisplayName("카테고리와 거래 상태 필터를 함께 적용한다")
    void appliesCategoryAndStatusFiltersTogether() {
        final List<Long> categoryIds = List.of(1L, 2L);
        final TradeSearchCondition filtered = condition(categoryIds, TradeStatus.COMPLETED);

        assertThat(searches).allSatisfy(search -> {
            var filters = search.apply(filtered).bool().filter();
            assertThat(filters).satisfiesExactly(
                    this::assertCategoryFilter,
                    filter -> assertStatusFilter(filter, TradeStatus.COMPLETED));
        });
    }

    @Test
    @DisplayName("거래 상태를 생략하면 상태 필터를 적용하지 않는다")
    void leavesStatusUnrestrictedWhenItIsOmitted() {
        final TradeSearchCondition categoryOnly = condition(List.of(1L, 2L), null);

        assertThat(searches).allSatisfy(search ->
                assertThat(search.apply(categoryOnly).bool().filter())
                        .singleElement().satisfies(this::assertCategoryFilter));
    }

    @Test
    @DisplayName("모든 거래 검색에서 삭제 표시가 있는 문서를 제외한다")
    void excludesDeletedDocumentsFromAllSearches() {
        final TradeSearchCondition condition = condition(null, null);

        assertThat(searches).allSatisfy(search ->
                assertThat(search.apply(condition).bool().mustNot()).singleElement().satisfies(query -> {
                    assertThat(query.term().field()).isEqualTo("deleted");
                    assertThat(query.term().value().booleanValue()).isTrue();
                }));
    }

    @Test
    @DisplayName("거래 정확 매칭은 동의어 없이 검색하고 확장 매칭은 정확 매칭 결과를 제외한다")
    void usesTheKoreanAnalyzerOnlyForTheExactMultiMatch() {
        final TradeSearchCondition condition = condition(null, null);
        final Query exact = factory.exact(condition).bool().must().getFirst();
        final Query expanded = factory.expanded(condition).bool().must().getFirst();

        assertThat(exact.bool().should().getFirst().multiMatch()).satisfies(query -> {
            assertThat(query.analyzer()).isEqualTo("korean");
            assertThat(query.operator()).isEqualTo(Operator.And);
        });
        assertThat(expanded.bool().should().getFirst().multiMatch().analyzer()).isNull();
        assertThat(expanded.bool().mustNot()).singleElement().satisfies(query ->
                assertThat(query.toString()).isEqualTo(exact.toString()));
    }

    private void assertCategoryFilter(final Query filter) {
        assertThat(filter.terms().field()).isEqualTo("categoryIds");
        assertThat(filter.terms().terms().value())
                .extracting(value -> value.isLong() ? value.longValue() : value.anyValue().to(Long.class))
                .containsExactly(1L, 2L);
    }

    private void assertStatusFilter(final Query filter, final TradeStatus status) {
        assertThat(filter.term().field()).isEqualTo("status");
        assertThat(filter.term().value().stringValue()).isEqualTo(status.name());
    }

    private TradeSearchCondition condition(final List<Long> categoryIds, final TradeStatus status) {
        return TradeSearchCondition.builder()
                .keyword("산리오")
                .categoryIds(categoryIds)
                .status(status)
                .size(20)
                .build();
    }
}
