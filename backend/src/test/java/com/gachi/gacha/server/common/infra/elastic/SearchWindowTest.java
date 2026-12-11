package com.gachi.gacha.server.common.infra.elastic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.common.exception.InvalidPageRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SearchWindowTest {

    @DisplayName("다음 페이지 확인용 1건을 포함해 검색 한도 안에서 조회 범위를 계산한다")
    @ParameterizedTest
    @CsvSource({"0, 20, 0, 21", "198, 50, 9900, 51", "199, 50, 9950, 50", "333, 30, 9990, 10"})
    void limitsTheSearchWindow(final int page, final int size, final int offset, final int limit) {
        assertThat(SearchWindow.withNextPageProbe(page, size)).isEqualTo(new SearchWindow(offset, limit));
    }

    @DisplayName("음수 페이지와 1 미만의 페이지 크기, 조회 한도 밖의 페이지를 거부한다")
    @ParameterizedTest
    @CsvSource({"-1, 20", "0, 0", "0, -1", "200, 50", "2147483647, 50"})
    void rejectsInvalidPageRequests(final int page, final int size) {
        assertThatThrownBy(() -> SearchWindow.withNextPageProbe(page, size))
                .isInstanceOfSatisfying(InvalidPageRequestException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INVALID_PAGE_REQUEST));
    }
}
