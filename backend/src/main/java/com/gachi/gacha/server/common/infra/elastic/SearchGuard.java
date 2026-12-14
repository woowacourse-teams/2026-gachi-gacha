package com.gachi.gacha.server.common.infra.elastic;

import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 검색 서버가 응답하지 않을 때 검색이 서버 스레드를 모두 차지해 다른 요청까지 막는 것을 방지한다.
 */
@Slf4j
@Component
public class SearchGuard {

    private final Semaphore permits;
    private final long maxWaitMillis;

    public SearchGuard(
            @Value("${elasticsearch.search.max-concurrent:10}") final int maxConcurrent,
            @Value("${elasticsearch.search.max-wait:100ms}") final Duration maxWait
    ) {
        this.permits = new Semaphore(maxConcurrent);
        this.maxWaitMillis = maxWait.toMillis();
    }

    public <T> T call(final SearchCall<T> search) throws IOException {
        if (!acquire()) {
            throw new SearchUnavailableException();
        }
        try {
            return search.execute();
        } catch (IOException | RuntimeException e) {
            if (!isOutage(e)) {
                throw e;
            }
            log.warn("검색 서버 응답 실패: {}", NestedExceptionUtils.getMostSpecificCause(e).toString());
            throw new SearchUnavailableException();
        } finally {
            permits.release();
        }
    }

    private boolean acquire() {
        try {
            return permits.tryAcquire(maxWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean isOutage(final Exception e) {
        if (e instanceof ElasticsearchException response) {
            return response.status() >= HttpStatus.INTERNAL_SERVER_ERROR.value()
                    || response.status() == HttpStatus.TOO_MANY_REQUESTS.value();
        }
        // RestClient는 빈 연결을 기다리다 시간이 넘으면 IOException이 아니라 RuntimeException으로 감싸 던진다.
        return e instanceof IOException || e.getCause() instanceof TimeoutException;
    }

    @FunctionalInterface
    public interface SearchCall<T> {

        T execute() throws IOException;
    }
}
