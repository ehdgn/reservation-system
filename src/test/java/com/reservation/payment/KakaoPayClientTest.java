package com.reservation.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

// 카카오페이 문서의 요청·응답 형식대로 주고받는지. 응답 예시는 공식 문서의 Sample을 줄인 것
class KakaoPayClientTest {

    private static final String BASE = "https://kakao.test";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final KakaoPayClient client = new KakaoPayClient(builder, BASE, "test-key", "TC0ONETIME", "http://localhost:8080");

    @Test
    void ready_sends_the_documented_request() {
        server.expect(requestTo(BASE + "/online/v1/payment/ready"))
                .andExpect(header("Authorization", "SECRET_KEY test-key"))
                .andExpect(content().json("""
                        {"cid":"TC0ONETIME","partner_order_id":"order-1","partner_user_id":"7","item_name":"식당 예약금",
                         "quantity":1,"total_amount":10000,"tax_free_amount":0,
                         "approval_url":"http://localhost:8080/payments/kakao/order-1/approve",
                         "cancel_url":"http://localhost:8080/payments/kakao/order-1/cancel",
                         "fail_url":"http://localhost:8080/payments/kakao/order-1/fail"}
                        """))
                .andRespond(withSuccess("""
                        {"tid":"T1234567890123456789","next_redirect_app_url":"https://kakao.test/aInfo",
                         "next_redirect_mobile_url":"https://kakao.test/mInfo","next_redirect_pc_url":"https://kakao.test/info",
                         "created_at":"2023-07-15T21:18:22"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.ready("order-1", 7L, 10_000))
                .isEqualTo(new PaymentClient.Ready("T1234567890123456789", "https://kakao.test/info", "https://kakao.test/mInfo"));
    }

    @Test
    void approve_and_order_read_documented_responses() {
        server.expect(requestTo(BASE + "/online/v1/payment/approve"))
                .andExpect(content().json("""
                        {"cid":"TC0ONETIME","tid":"T1","partner_order_id":"order-1","partner_user_id":"7",
                         "pg_token":"token","total_amount":10000}
                        """))
                .andRespond(withSuccess("""
                        {"aid":"A1","tid":"T1","amount":{"total":10000,"tax_free":0},"approved_at":"2023-07-15T21:18:22"}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/online/v1/payment/order"))
                .andRespond(withSuccess("""
                        {"tid":"T1","status":"SUCCESS_PAYMENT","canceled_amount":{"total":0,"tax_free":0},
                         "approved_at":"2023-07-15T21:18:22"}
                        """, MediaType.APPLICATION_JSON));
        LocalDateTime approvedAt = LocalDateTime.of(2023, 7, 15, 21, 18, 22);

        assertThat(client.approve("T1", "order-1", 7L, 10_000, "token")).isEqualTo(approvedAt);
        assertThat(client.getOrder("T1")).isEqualTo(new PaymentClient.Order(true, approvedAt, 0));
    }

    // 분명한 거절(4xx)과 결과를 모르는 경우(5xx·시간 초과)를 구분해야 돈을 잃지 않는다
    @Test
    void only_4xx_counts_as_rejected() {
        String url = BASE + "/online/v1/payment/cancel";
        server.expect(requestTo(url)).andRespond(withBadRequest().body("{\"error_code\":-781}"));
        server.expect(requestTo(url)).andRespond(withServerError());
        server.expect(requestTo(url)).andRespond(withException(new SocketTimeoutException("timeout")));

        assertRejected(true);
        assertRejected(false);
        assertRejected(false);
    }

    private void assertRejected(boolean rejected) {
        assertThatThrownBy(() -> client.cancel("T1", 5_000))
                .isInstanceOfSatisfying(PaymentClientException.class, e -> assertThat(e.isRejected()).isEqualTo(rejected));
    }
}
