package com.gachi.gacha.server.gacha.application;

import static org.assertj.core.api.Assertions.assertThat;

import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.gachi.gacha.server.gacha.application.dto.GachaSearchCondition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GachaSearchQueryFactoryTest {

    private final GachaSearchQueryFactory factory = new GachaSearchQueryFactory();

    @Test
    @DisplayName("가챠 정확 매칭은 동의어 없이 검색하고 확장 매칭과 추론은 필드의 검색 분석기를 사용한다")
    void usesTheKoreanAnalyzerOnlyForTheExactMultiMatch() {
        final GachaSearchCondition condition = GachaSearchCondition.builder().keyword("산리오").build();
        final Query exact = factory.exact(condition);
        final Query expanded = factory.expanded(condition);
        final Query inference = factory.inference(condition);

        assertThat(exact.bool().should().getFirst().multiMatch()).satisfies(query -> {
            assertThat(query.analyzer()).isEqualTo("korean");
            assertThat(query.operator()).isEqualTo(Operator.And);
        });
        assertThat(expanded.bool().should().getFirst().multiMatch().analyzer()).isNull();
        assertThat(inference.bool().should().getFirst().multiMatch().analyzer()).isNull();
        assertThat(expanded.bool().mustNot()).singleElement().satisfies(query ->
                assertThat(query.toString()).isEqualTo(exact.toString()));
    }
}
