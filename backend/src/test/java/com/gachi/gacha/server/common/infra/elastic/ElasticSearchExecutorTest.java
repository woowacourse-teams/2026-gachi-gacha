package com.gachi.gacha.server.common.infra.elastic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.TotalHitsRelation;
import co.elastic.clients.util.ObjectBuilder;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ElasticSearchExecutorTest {

    private static final SearchTarget TARGET = new SearchTarget("trades", "tradeId", "trade");
    private static final Query EXACT = Query.of(q -> q.matchAll(m -> m));
    private static final Query EXPANDED = Query.of(q -> q.matchNone(m -> m));

    private final ElasticsearchClient client = mock(ElasticsearchClient.class);
    private final ElasticSearchExecutor executor = new ElasticSearchExecutor(client);
    private final List<SearchRequest> requests = new ArrayList<>();
    private final Queue<SearchResponse<String>> responses = new ArrayDeque<>();

    @BeforeEach
    void captureSearchRequests() throws IOException {
        when(client.search(anySearchBuilder(), eq(String.class))).thenAnswer(invocation -> {
            final Function<SearchRequest.Builder, ObjectBuilder<SearchRequest>> build = invocation.getArgument(0);
            requests.add(build.apply(new SearchRequest.Builder()).build());
            return responses.remove();
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void fetchesOnlyTheRemainingHitsOnTheFirstPage(final int exactCount) throws IOException {
        final SearchWindow window = SearchWindow.withNextPageProbe(0, 2);
        responses.add(responseWithoutTotal(exactCount, "exact-"));
        if (exactCount < window.limit()) {
            responses.add(responseWithoutTotal(window.limit() - exactCount, "expanded-"));
        }

        final List<Hit<String>> hits = executor.searchExactThenExpanded(TARGET, EXACT, EXPANDED, window, String.class);

        assertThat(hits).extracting(Hit::source).containsExactlyElementsOf(
                IntStream.range(0, window.limit())
                        .mapToObj(i -> i < exactCount ? "exact-" + i : "expanded-" + (i - exactCount))
                        .toList());
        assertThat(requests.getFirst().trackTotalHits().enabled()).isFalse();
        assertThat(requests.getFirst().stats()).containsExactly("trade_exact");
        if (exactCount == window.limit()) {
            assertThat(requests).hasSize(1);
        } else {
            assertThat(requests).hasSize(2);
            assertThat(requests.getLast().from()).isZero();
            assertThat(requests.getLast().size()).isEqualTo(window.limit() - exactCount);
            assertThat(requests.getLast().stats()).containsExactly("trade_expanded");
        }
    }

    @Test
    void subtractsEarlierExactHitsFromTheExpandedOffset() throws IOException {
        responses.add(SearchResponse.of(r -> r
                .took(1)
                .timedOut(false)
                .shards(s -> s.total(1).successful(1).failed(0))
                .hits(h -> h.total(t -> t.value(3).relation(TotalHitsRelation.Eq)).hits(List.of()))));
        responses.add(responseWithoutTotal(1, "expanded-"));

        final List<Hit<String>> hits = executor.searchExactThenExpanded(TARGET, EXACT, EXPANDED,
                SearchWindow.withNextPageProbe(2, 2), String.class);

        assertThat(hits).extracting(Hit::source).containsExactly("expanded-0");
        assertThat(requests.getFirst().from()).isEqualTo(4);
        assertThat(requests.getFirst().trackTotalHits().count()).isEqualTo(4);
        assertThat(requests.getLast().from()).isEqualTo(1);
        assertThat(requests.getLast().size()).isEqualTo(3);
    }

    private static Function<SearchRequest.Builder, ObjectBuilder<SearchRequest>> anySearchBuilder() {
        return any();
    }

    private static SearchResponse<String> responseWithoutTotal(final int count, final String prefix) {
        final List<Hit<String>> hits = IntStream.range(0, count)
                .mapToObj(i -> Hit.<String>of(h -> h.index("trades").id(prefix + i).source(prefix + i)))
                .toList();
        return SearchResponse.of(r -> r
                .took(1)
                .timedOut(false)
                .shards(s -> s.total(1).successful(1).failed(0))
                .hits(h -> h.hits(hits)));
    }
}
