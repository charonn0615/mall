package com.hmall.api.client;

import com.hmall.api.config.DefaultFeignConfig;
import com.hmall.api.dto.CartItemDTO;
import com.hmall.api.dto.ItemDTO;
import com.hmall.api.dto.OrderSummaryDTO;
import com.hmall.api.dto.PageDTO;
import com.hmall.common.utils.UserContext;
import feign.Feign;
import feign.Logger;
import feign.Request;
import feign.codec.Decoder;
import feign.jackson.JacksonDecoder;
import feign.okhttp.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.springframework.cloud.openfeign.support.SpringMvcContract;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReadOnlyClientContractTest {

    private MockWebServer server;
    private Request.Options requestOptions;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        requestOptions = new Request.Options(1000, TimeUnit.MILLISECONDS, 1000, TimeUnit.MILLISECONDS, true);
        UserContext.setUser(42L);
    }

    @AfterEach
    void tearDown() throws IOException {
        UserContext.removeUser();
        server.shutdown();
    }

    @Test
    void itemSearchUsesReadOnlyUrlQueryAndUserHeader() throws Exception {
        server.enqueue(jsonResponse("{\"total\":1,\"pages\":1,\"list\":[{\"id\":7,\"name\":\"耳机\",\"price\":9900}]}"));

        ItemClient client = client(ItemClient.class);
        PageDTO<ItemDTO> result = client.searchItems("耳机", "数码", "示例品牌", 100, 10000, 2, 5);

        RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getMethod()).isEqualTo("GET");
        assertThat(request.getRequestUrl().encodedPath()).isEqualTo("/search/list");
        assertThat(request.getRequestUrl().queryParameter("key")).isEqualTo("耳机");
        assertThat(request.getRequestUrl().queryParameter("category")).isEqualTo("数码");
        assertThat(request.getRequestUrl().queryParameter("brand")).isEqualTo("示例品牌");
        assertThat(request.getRequestUrl().queryParameter("minPrice")).isEqualTo("100");
        assertThat(request.getRequestUrl().queryParameter("maxPrice")).isEqualTo("10000");
        assertThat(request.getRequestUrl().queryParameter("pageNo")).isEqualTo("2");
        assertThat(request.getRequestUrl().queryParameter("pageSize")).isEqualTo("5");
        assertThat(request.getHeader("user-info")).isEqualTo("42");
        assertThat(result.getList()).hasSize(1);
        assertThat(result.getList().get(0).getId()).isEqualTo(7L);
    }

    @Test
    void cartQueryMapsReadOnlyResponseAndPropagatesUserHeader() throws Exception {
        server.enqueue(jsonResponse("[{\"itemId\":7,\"num\":2,\"name\":\"耳机\",\"price\":9900}]"));

        CartClient client = client(CartClient.class);
        List<CartItemDTO> result = client.queryMyCart();

        RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getMethod()).isEqualTo("GET");
        assertThat(request.getRequestUrl().encodedPath()).isEqualTo("/carts");
        assertThat(request.getHeader("user-info")).isEqualTo("42");
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getItemId()).isEqualTo(7L);
        assertThat(result.get(0).getNum()).isEqualTo(2);
    }

    @Test
    void orderQueryMapsOnlyAgentSummaryFields() throws Exception {
        server.enqueue(jsonResponse("{\"id\":99,\"totalFee\":9900,\"status\":1,\"userId\":999}"));

        OrderClient client = client(OrderClient.class);
        OrderSummaryDTO result = client.queryMyOrder(99L);

        RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getMethod()).isEqualTo("GET");
        assertThat(request.getRequestUrl().encodedPath()).isEqualTo("/orders/99");
        assertThat(request.getHeader("user-info")).isEqualTo("42");
        assertThat(result.getId()).isEqualTo(99L);
        assertThat(result.getTotalFee()).isEqualTo(9900);
        assertThat(result.getStatus()).isEqualTo(1);
    }

    @Test
    void downstreamServerErrorRemainsFeignError() {
        server.enqueue(new MockResponse().setResponseCode(500));

        ItemClient client = client(ItemClient.class);

        assertThatThrownBy(() -> client.searchItems(null, null, null, null, null, 1, 10))
                .isInstanceOf(feign.FeignException.InternalServerError.class);
    }

    @Test
    void defaultFeignLoggingDoesNotExposeRequestCredentialsOrKeys() {
        assertThat(new DefaultFeignConfig().feignLoggerLevel())
                .isEqualTo(Logger.Level.NONE);
    }

    private <T> T client(Class<T> type) {
        Decoder decoder = new JacksonDecoder();
        return Feign.builder()
                .client(new OkHttpClient())
                .contract(new SpringMvcContract())
                .decoder(decoder)
                .options(requestOptions)
                .requestInterceptor(new DefaultFeignConfig().userInfoRequestInterceptor())
                .target(type, server.url("/").toString());
    }

    private MockResponse jsonResponse(String body) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(body);
    }
}
