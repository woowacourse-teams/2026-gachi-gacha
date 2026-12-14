package com.gachi.gacha.server.gacha.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gachi.gacha.server.common.infra.elastic.ElasticSearchExecutor;
import com.gachi.gacha.server.common.infra.elastic.SearchGuard;
import com.gachi.gacha.server.common.infra.elastic.SearchUnavailableException;
import com.gachi.gacha.server.gacha.application.dto.GachaDocument;
import com.gachi.gacha.server.gacha.application.dto.GachaSearchCondition;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class GachaSearchServiceTest {

    private static final GachaSearchCondition CONDITION =
            new GachaSearchCondition("산리오", null, null, null, null, 0, 20);

    private final ElasticSearchExecutor userSearchExecutor = mock(ElasticSearchExecutor.class);
    private final ElasticSearchExecutor inferenceExecutor = mock(ElasticSearchExecutor.class);
    private final GachaSearchService searchService = new GachaSearchService(userSearchExecutor, inferenceExecutor,
            new GachaSearchQueryFactory(), new SearchGuard(1, Duration.ofMillis(50)));

    @BeforeEach
    void setIndex() {
        ReflectionTestUtils.setField(searchService, "index", "gachas");
    }

    @Test
    @DisplayName("검색 서버가 응답하지 않으면 검색을 사용할 수 없다고 알린다")
    void reportsSearchOutage() throws IOException {
        when(userSearchExecutor.searchExactThenExpanded(any(), any(), any(), any(), eq(GachaDocument.class)))
                .thenThrow(new SocketTimeoutException("응답 없음"));

        assertThatThrownBy(() -> searchService.search(CONDITION)).isInstanceOf(SearchUnavailableException.class);

        verifyNoInteractions(inferenceExecutor);
    }

    @Test
    @DisplayName("추론은 사용자 검색의 타임아웃을 쓰지 않는다")
    void infersWithoutUserSearchLimits() throws IOException {
        when(inferenceExecutor.search(any(), any(), any(), any(), eq(GachaDocument.class))).thenReturn(List.of());

        assertThat(searchService.infer(CONDITION)).isEmpty();

        verifyNoInteractions(userSearchExecutor);
    }
}
