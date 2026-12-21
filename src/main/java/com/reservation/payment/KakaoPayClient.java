package com.reservation.payment;

import java.time.LocalDateTime;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

// 카카오페이 단건결제 (https://developers.kakaopay.com/docs/payment/online/single-payment, 2026-12-21 확인)
public class KakaoPayClient implements PaymentClient {

    private final RestClient restClient;
    private final String cid;
    private final String callbackBaseUrl;

    public KakaoPayClient(RestClient.Builder builder, String baseUrl, String secretKey, String cid, String callbackBaseUrl) {
        this.restClient = builder.baseUrl(baseUrl)
                .defaultHeader("Authorization", "SECRET_KEY " + secretKey)
                .build();
        this.cid = cid;
        this.callbackBaseUrl = callbackBaseUrl;
    }

    @Override
    public Ready ready(String orderId, Long memberId, int amount) {
        String callback = callbackBaseUrl + "/payments/kakao/" + orderId;
        ReadyResponse response = post("ready", Map.of(
                "cid", cid,
                "partner_order_id", orderId,
                "partner_user_id", memberId.toString(), // 이메일·이름은 보내지 않는다 (카카오페이가 개인정보 전송을 금지)
                "item_name", "식당 예약금",
                "quantity", 1,
                "total_amount", amount,
                "tax_free_amount", 0,
                "approval_url", callback + "/approve",
                "cancel_url", callback + "/cancel",
                "fail_url", callback + "/fail"), ReadyResponse.class);
        return new Ready(response.tid(), response.pcUrl(), response.mobileUrl());
    }

    @Override
    public LocalDateTime approve(String tid, String orderId, Long memberId, int amount, String pgToken) {
        return post("approve", Map.of(
                "cid", cid,
                "tid", tid,
                "partner_order_id", orderId,
                "partner_user_id", memberId.toString(),
                "pg_token", pgToken,
                "total_amount", amount), ApproveResponse.class).approvedAt(); // total_amount는 준비 요청과 일치해야 한다
    }

    @Override
    public void cancel(String tid, int cancelAmount) {
        post("cancel", Map.of(
                "cid", cid,
                "tid", tid,
                "cancel_amount", cancelAmount,
                "cancel_tax_free_amount", 0), CancelResponse.class);
    }

    @Override
    public Order getOrder(String tid) {
        OrderResponse response = post("order", Map.of("cid", cid, "tid", tid), OrderResponse.class);
        int canceled = response.canceledAmount() == null ? 0 : response.canceledAmount().total();
        return new Order("SUCCESS_PAYMENT".equals(response.status()), response.approvedAt(), canceled);
    }

    // 예외 메시지에 요청 본문(pg_token)과 인증 키는 넣지 않는다
    private <T> T post(String action, Map<String, Object> body, Class<T> responseType) {
        T response;
        try {
            response = restClient.post().uri("/online/v1/payment/" + action)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(responseType);
        } catch (HttpClientErrorException e) {
            throw new PaymentClientException(true,
                    "카카오페이 " + action + " 거절: " + e.getStatusCode() + " " + e.getResponseBodyAsString(), e);
        } catch (RestClientException e) {
            throw new PaymentClientException(false, "카카오페이 " + action + " 결과를 알 수 없음", e);
        }
        if (response == null) {
            throw new PaymentClientException(false, "카카오페이 " + action + " 응답 본문이 비어 있음", null);
        }
        return response;
    }

    record ReadyResponse(String tid,
                         @JsonProperty("next_redirect_pc_url") String pcUrl,
                         @JsonProperty("next_redirect_mobile_url") String mobileUrl) {
    }

    record ApproveResponse(@JsonProperty("approved_at") LocalDateTime approvedAt) {
    }

    record CancelResponse(String status) {
    }

    record OrderResponse(String status,
                         @JsonProperty("approved_at") LocalDateTime approvedAt,
                         @JsonProperty("canceled_amount") Amount canceledAmount) {
    }

    record Amount(int total) {
    }
}
