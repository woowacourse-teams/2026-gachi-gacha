package com.gachi.gacha.server.common.infra.elastic;

import com.gachi.gacha.server.common.exception.BusinessException;
import com.gachi.gacha.server.common.exception.ErrorCode;

public class SearchUnavailableException extends BusinessException {

    public SearchUnavailableException() {
        super(ErrorCode.SEARCH_UNAVAILABLE);
    }

    /** 장애 중에는 검색 요청마다 발생하므로 스택 트레이스를 남기지 않는다. 원인은 SearchGuard가 기록한다. */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
