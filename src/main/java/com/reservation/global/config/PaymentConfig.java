package com.reservation.global.config;

import java.net.http.HttpClient;
import java.time.Duration;

import com.reservation.payment.KakaoPayClient;
import com.reservation.payment.PaymentClient;
import com.reservation.payment.PaymentRepository;
import com.reservation.payment.PaymentStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

@Configuration
@EnableScheduling // 예약 만료(ReservationService)와 결제 뒤처리(PaymentService)
public class PaymentConfig {

    // 카카오페이 자체 제한 시간이 11초라 그보다 길게 기다린다. 먼저 끊으면 결과를 모르는 결제가 늘어난다
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(15);

    @Bean
    public PaymentClient kakaoPayClient(@Value("${kakaopay.base-url}") String baseUrl,
                                        @Value("${kakaopay.secret-key}") String secretKey,
                                        @Value("${kakaopay.cid}") String cid,
                                        @Value("${kakaopay.callback-base-url}") String callbackBaseUrl) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return new KakaoPayClient(RestClient.builder().requestFactory(requestFactory), baseUrl, secretKey, cid, callbackBaseUrl);
    }

    // 여러 번 실패해 멈춘 환불은 사람이 확인해야 한다. 로그는 지나가면 놓치므로 지금 몇 건인지 지표로 보여준다
    @Bean
    public MeterBinder refundFailedGauge(PaymentRepository paymentRepository) {
        return registry -> Gauge.builder("payments.refund.failed", paymentRepository, r -> r.countByStatus(PaymentStatus.REFUND_FAILED)).register(registry);
    }
}
