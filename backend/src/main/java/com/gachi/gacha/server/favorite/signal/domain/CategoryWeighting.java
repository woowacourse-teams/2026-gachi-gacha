package com.gachi.gacha.server.favorite.signal.domain;

/** 대상 하나의 카테고리가 여러 개일 때 카테고리 하나가 갖는 가중치를 정한다. */
public enum CategoryWeighting {

    /**
     * 1/√n. 교환글과 가챠에 쓴다.
     * 1/n 으로 나누면 카테고리를 자세히 붙인 가챠일수록 하나가 겹쳤을 때의 점수가 너무 작아진다.
     */
    INVERSE_SQUARE_ROOT {
        @Override
        double weightOf(final int categoryCount) {
            return 1.0 / Math.sqrt(categoryCount);
        }
    },

    /**
     * 1/n. 매장에 쓴다.
     * 매장은 파는 가챠의 카테고리를 모두 모아 개수가 많으므로, 매장 하나가 만드는 가중치의 합을 1.0 으로 묶어 둔다.
     */
    EQUAL_SHARE {
        @Override
        double weightOf(final int categoryCount) {
            return 1.0 / categoryCount;
        }
    };

    abstract double weightOf(int categoryCount);
}
