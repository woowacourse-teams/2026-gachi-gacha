package com.gachi.gacha.server.common.infra.elastic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.ErrorResponse;
import com.gachi.gacha.server.common.exception.ErrorCode;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(10)
class SearchGuardTest {

    private final SearchGuard guard = new SearchGuard(1, Duration.ofMillis(50));

    static Stream<Exception> outages() {
        return Stream.of(
                new SocketTimeoutException("응답 없음"),
                new RuntimeException(new TimeoutException("연결 대기 시간 초과")),
                responseError(503),
                responseError(429)
        );
    }

    @DisplayName("검색 서버 장애는 검색을 사용할 수 없다는 예외로 바꾸고 자리를 반납한다")
    @ParameterizedTest
    @MethodSource("outages")
    void convertsOutages(final Exception outage) throws IOException {
        assertUnavailable(() -> {
            throwAny(outage);
            return null;
        });

        assertThat(guard.call(() -> "정상")).isEqualTo("정상");
    }

    @DisplayName("잘못된 요청이나 코드 오류는 장애로 숨기지 않는다")
    @ParameterizedTest
    @ValueSource(ints = {400, 404})
    void keepsOtherErrors(final int status) {
        final ElasticsearchException badRequest = responseError(status);
        assertThatThrownBy(() -> guard.call(() -> {
            throw badRequest;
        })).isSameAs(badRequest);

        final IllegalStateException bug = new IllegalStateException("버그");
        assertThatThrownBy(() -> guard.call(() -> {
            throw bug;
        })).isSameAs(bug);
    }

    @Test
    @DisplayName("동시에 처리할 수 있는 수를 넘으면 검색 서버를 호출하지 않고 거절한다")
    void rejectsWhenFull() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<String> running = occupy(guard, started, release);
        started.await();
        try {
            assertUnavailable(() -> {
                throw new AssertionError("호출되면 안 된다");
            });
        } finally {
            release.countDown();
        }

        assertThat(running.get()).isEqualTo("먼저 온 검색");
        assertThat(guard.call(() -> "다음 검색")).isEqualTo("다음 검색");
    }

    @Test
    @DisplayName("기다리는 동안 자리가 나면 검색한다")
    void waitsForAPermit() throws Exception {
        final SearchGuard patient = new SearchGuard(1, Duration.ofSeconds(5));
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        occupy(patient, started, release);
        started.await();
        CompletableFuture.runAsync(release::countDown,
                CompletableFuture.delayedExecutor(50, TimeUnit.MILLISECONDS));

        assertThat(patient.call(() -> "기다린 검색")).isEqualTo("기다린 검색");
    }

    private CompletableFuture<String> occupy(
            final SearchGuard target, final CountDownLatch started, final CountDownLatch release
    ) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return target.call(() -> {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "먼저 온 검색";
                });
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private void assertUnavailable(final SearchGuard.SearchCall<Object> search) {
        assertThatThrownBy(() -> guard.call(search))
                .isInstanceOfSatisfying(SearchUnavailableException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SEARCH_UNAVAILABLE));
    }

    private static ElasticsearchException responseError(final int status) {
        return new ElasticsearchException("search", ErrorResponse.of(r -> r
                .status(status)
                .error(e -> e.type("test").reason("test"))));
    }

    private static void throwAny(final Exception e) throws IOException {
        if (e instanceof IOException io) {
            throw io;
        }
        throw (RuntimeException) e;
    }
}
