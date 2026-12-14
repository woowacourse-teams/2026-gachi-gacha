package com.gachi.gacha.server.common.infra.elastic.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.transport.rest_client.RestClientOptions;
import com.gachi.gacha.server.common.infra.elastic.ElasticSearchExecutor;
import java.time.Duration;
import org.apache.http.client.config.RequestConfig;
import org.elasticsearch.client.RequestOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class UserSearchConfig {

    public static final String USER_SEARCH_EXECUTOR = "userSearchExecutor";

    /**
     * 사용자가 요청한 검색에만 짧은 타임아웃을 건다. 연결 풀은 색인과 함께 쓰므로 빈 연결을 기다리는 시간도 제한한다.
     */
    @Bean(name = USER_SEARCH_EXECUTOR, defaultCandidate = false)
    public ElasticSearchExecutor userSearchExecutor(
            final ElasticsearchClient esClient,
            @Value("${elasticsearch.search.connect-timeout:500ms}") final Duration connectTimeout,
            @Value("${elasticsearch.search.read-timeout:1s}") final Duration readTimeout,
            @Value("${elasticsearch.search.connection-request-timeout:500ms}")
            final Duration connectionRequestTimeout
    ) {
        final RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout((int) connectTimeout.toMillis())
                .setSocketTimeout((int) readTimeout.toMillis())
                .setConnectionRequestTimeout((int) connectionRequestTimeout.toMillis())
                .build();
        final RestClientOptions defaults = (RestClientOptions) esClient._transportOptions();
        final RequestOptions requestOptions = defaults.restClientRequestOptions().toBuilder()
                .setRequestConfig(requestConfig)
                .build();
        return new ElasticSearchExecutor(esClient.withTransportOptions(new RestClientOptions(requestOptions)));
    }
}
