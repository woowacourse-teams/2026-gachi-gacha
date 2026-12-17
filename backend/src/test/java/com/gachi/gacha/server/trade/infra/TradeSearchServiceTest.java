package com.gachi.gacha.server.trade.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.gachi.gacha.server.common.infra.elastic.ElasticSearchExecutor;
import com.gachi.gacha.server.common.infra.elastic.SearchGuard;
import com.gachi.gacha.server.member.application.MemberBlockService;
import com.gachi.gacha.server.trade.infra.dto.TradeDocument;
import com.gachi.gacha.server.trade.infra.dto.TradeSearchCondition;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class TradeSearchServiceTest {

    private final ElasticSearchExecutor executor = mock(ElasticSearchExecutor.class);
    private final MemberBlockService memberBlocks = mock(MemberBlockService.class);
    private final TradeSearchService searchService = new TradeSearchService(executor, new TradeSearchQueryFactory(),
            memberBlocks, new SearchGuard(10, Duration.ofMillis(100)));

    @Test
    @DisplayName("로그인 검색은 한 번 읽은 차단 목록을 정확 매칭과 확장 매칭에 함께 적용한다")
    void sharesOneBlockSnapshotBetweenSearches() throws IOException {
        ReflectionTestUtils.setField(searchService, "index", "trades");
        when(memberBlocks.findBlockedMemberIds(1L)).thenReturn(List.of(7L), List.of(9L));

        searchService.search(TradeSearchCondition.builder().keyword("산리오").viewerId(1L).size(20).build());

        verify(memberBlocks).findBlockedMemberIds(1L);
        final ArgumentCaptor<Query> queries = ArgumentCaptor.forClass(Query.class);
        verify(executor).searchExactThenExpanded(any(), queries.capture(), queries.capture(), any(),
                eq(TradeDocument.class));
        assertThat(queries.getAllValues()).allSatisfy(query ->
                assertThat(query.bool().mustNot()).filteredOn(Query::isTerms).singleElement().satisfies(exclusion ->
                        assertThat(exclusion.terms().terms().value()).extracting(FieldValue::longValue)
                                .containsExactly(7L)));
    }

    @Test
    @DisplayName("비로그인 검색은 차단 목록을 조회하지 않는다")
    void skipsBlockLookupForGuests() throws IOException {
        ReflectionTestUtils.setField(searchService, "index", "trades");

        searchService.search(TradeSearchCondition.builder().size(20).build());

        verifyNoInteractions(memberBlocks);
        final ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(executor).search(any(), query.capture(), any(), eq("trade_no_keyword"), eq(TradeDocument.class));
        assertThat(query.getValue().bool().mustNot()).noneMatch(Query::isTerms);
    }
}
