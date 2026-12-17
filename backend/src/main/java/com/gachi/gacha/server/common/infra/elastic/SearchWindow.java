package com.gachi.gacha.server.common.infra.elastic;

import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.common.exception.InvalidPageRequestException;

public record SearchWindow(
        int offset,
        int limit
) {

    private static final int MAX_RESULT_WINDOW = 10_000;

    /** 조회 한도가 허용하는 경우 다음 페이지 확인용으로 한 건을 더 조회한다. */
    public static SearchWindow withNextPageProbe(final int page, final int size) {
        final long offset = (long) page * size;
        if (page < 0 || size < 1 || offset >= MAX_RESULT_WINDOW) {
            throw new InvalidPageRequestException(ErrorCode.INVALID_PAGE_REQUEST);
        }

        final int limit = (int) Math.min((long) size + 1, MAX_RESULT_WINDOW - offset);
        return new SearchWindow((int) offset, limit);
    }

    public static SearchWindow top(final int limit) {
        return new SearchWindow(0, limit);
    }
}
