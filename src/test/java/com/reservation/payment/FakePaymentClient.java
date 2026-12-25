package com.reservation.payment;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.context.annotation.Primary;

// 가짜 카카오페이. 자기 장부(받은 돈·돌려준 돈)를 따로 가져서, 우리 DB 기록이 아니라 실제 돈의 움직임을 검사할 수 있다.
// 부분 환불을 두 번 요청하면 두 번 다 돌려준다 (중복 환불 버그를 숨기지 않기 위해)
@Primary
public class FakePaymentClient implements PaymentClient {

    public enum Failure { NONE, REJECTED, TIMEOUT_BEFORE, TIMEOUT_AFTER } // AFTER: 처리는 됐는데 응답만 못 받음

    public static final LocalDateTime APPROVED_AT = LocalDateTime.of(2027, 3, 1, 12, 5);

    private final Map<String, Integer> paid = new ConcurrentHashMap<>();
    private final Map<String, Integer> canceled = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();

    public final AtomicInteger approveCalls = new AtomicInteger();
    public final AtomicInteger cancelCalls = new AtomicInteger();
    public volatile Failure approveFailure;
    public volatile Failure cancelFailure;
    public volatile Failure orderFailure;
    public volatile Runnable duringApprove; // 승인을 기다리는 사이에 일어나는 일

    public FakePaymentClient() {
        reset();
    }

    public void reset() {
        paid.clear();
        canceled.clear();
        approveCalls.set(0);
        cancelCalls.set(0);
        approveFailure = Failure.NONE;
        cancelFailure = Failure.NONE;
        orderFailure = Failure.NONE;
        duringApprove = () -> { };
    }

    // 손님이 실제로 낸 돈 = 받은 돈 - 돌려준 돈
    public int netPaid() {
        return paid.values().stream().mapToInt(Integer::intValue).sum()
                - canceled.values().stream().mapToInt(Integer::intValue).sum();
    }

    @Override
    public Ready ready(String orderId, Long memberId, int amount) {
        return new Ready("T" + sequence.incrementAndGet(), "https://pay.test/pc", "https://pay.test/mobile");
    }

    @Override
    public LocalDateTime approve(String tid, String orderId, Long memberId, int amount, String pgToken) {
        approveCalls.incrementAndGet();
        Runnable during = duringApprove;
        duringApprove = () -> { }; // 안에서 다시 승인을 불러도 한 번만 실행
        during.run();
        run(approveFailure, () -> paid.put(tid, amount));
        return APPROVED_AT;
    }

    @Override
    public void cancel(String tid, int cancelAmount) {
        cancelCalls.incrementAndGet();
        run(cancelFailure, () -> canceled.merge(tid, cancelAmount, Integer::sum));
    }

    @Override
    public Order getOrder(String tid) {
        run(orderFailure, () -> { });
        boolean isPaid = paid.containsKey(tid);
        return new Order(isPaid, isPaid ? APPROVED_AT : null, canceled.getOrDefault(tid, 0));
    }

    private void run(Failure failure, Runnable action) {
        if (failure == Failure.REJECTED) throw new PaymentClientException(true, "거절", null);
        if (failure == Failure.TIMEOUT_BEFORE) throw new PaymentClientException(false, "시간 초과", null);
        action.run();
        if (failure == Failure.TIMEOUT_AFTER) throw new PaymentClientException(false, "시간 초과", null);
    }
}
