package com.gachi.gacha.server.common.infra.elastic.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.gachi.gacha.server.common.infra.elastic.ElasticSearchExecutor;
import com.gachi.gacha.server.common.infra.elastic.SearchTarget;
import com.gachi.gacha.server.common.infra.elastic.SearchWindow;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class UserSearchConfigTest {

    @Test
    @Timeout(10)
    @DisplayName("검색 서버가 연결만 받고 응답하지 않으면 읽기 타임아웃으로 끝낸다")
    void appliesReadTimeout() throws IOException {
        try (ServerSocket silentServer = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
             RestClient restClient = RestClient.builder(new HttpHost(
                     silentServer.getInetAddress(), silentServer.getLocalPort(), "http")).build()) {
            final ElasticsearchClient client = new ElasticsearchClient(
                    new RestClientTransport(restClient, new JacksonJsonpMapper()));
            final ElasticSearchExecutor executor = new UserSearchConfig().userSearchExecutor(
                    client, Duration.ofMillis(200), Duration.ofMillis(200), Duration.ofMillis(200));

            assertThatThrownBy(() -> executor.search(new SearchTarget("trades", "tradeId", "trade"),
                    Query.of(q -> q.matchAll(m -> m)), SearchWindow.top(1), "test", String.class))
                    .isInstanceOf(IOException.class)
                    .satisfies(e -> assertThat(e).hasStackTraceContaining("SocketTimeoutException"));
        }
    }
}
