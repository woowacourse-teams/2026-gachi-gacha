package com.gachi.gacha.server.common.infra.elastic;

public record SearchWindow(
        int offset,
        int limit
) {

    /** 다음 페이지가 있는지 확인하기 위해 한 건을 더 조회한다. */
    public static SearchWindow withNextPageProbe(final int page, final int size) {
        return new SearchWindow(page * size, size + 1);
    }

    public static SearchWindow top(final int limit) {
        return new SearchWindow(0, limit);
    }
}
