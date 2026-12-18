package com.gachi.gacha.server.favorite.signal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SignalExtractorTest {

    private static final double CATEGORY_WEIGHT = 0.6;
    private static final double KEYWORD_WEIGHT = 0.4;

    @ParameterizedTest(name = "{0}: 카테고리 {1}개면 하나당 {2}")
    @CsvSource({
            "INVERSE_SQUARE_ROOT, 1, 0.6",
            "INVERSE_SQUARE_ROOT, 4, 0.3",
            "INVERSE_SQUARE_ROOT, 9, 0.2",
            "EQUAL_SHARE, 1, 0.6",
            "EQUAL_SHARE, 4, 0.15"
    })
    @DisplayName("카테고리 하나의 가중치는 개수와 나누는 방식에 따라 정해진다")
    void extract_dividesCategoryWeight(final CategoryWeighting weighting, final int count, final double expected) {
        Set<Long> categories = Set.copyOf(LongStream.rangeClosed(1, count).boxed().toList());

        List<SignalItem> items = extract(categories, List.of(), weighting);

        assertThat(items).hasSize(count).allSatisfy(item -> {
            assertThat(item.type()).isEqualTo(SignalType.CATEGORY);
            assertThat(item.weight()).isCloseTo(expected, within(1e-9));
        });
    }

    @Test
    @DisplayName("키워드 가중치는 카테고리 방식과 관계없이 개수대로 똑같이 나눈다")
    void extract_dividesKeywordWeightEqually() {
        List<SignalItem> items = extract(
                Set.of(), List.of("치이카와", "키링"), CategoryWeighting.INVERSE_SQUARE_ROOT);

        assertThat(items).extracting(SignalItem::value).containsExactly("치이카와", "키링");
        assertThat(items).allSatisfy(item -> assertThat(item.weight()).isCloseTo(0.2, within(1e-9)));
    }

    private List<SignalItem> extract(
            final Set<Long> categories, final List<String> keywords, final CategoryWeighting weighting
    ) {
        return SignalExtractor.extract(
                categories, Set.of(), null, 0.0, keywords, weighting, CATEGORY_WEIGHT, KEYWORD_WEIGHT);
    }
}
