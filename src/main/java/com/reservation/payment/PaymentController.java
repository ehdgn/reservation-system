package com.reservation.payment;

import com.reservation.global.security.LoginMember;
import com.reservation.reservation.Reservation;
import com.reservation.reservation.ReservationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;

@Controller
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final ReservationService reservationService;

    // 손님만 (SecurityConfig), 그중에서도 예약한 본인만 (서비스). 결제 조회 API가 없어 Location은 주지 않는다
    @PostMapping("/api/v1/reservations/{reservationId}/payment")
    @ResponseStatus(HttpStatus.CREATED)
    @ResponseBody
    public PaymentReadyResponse prepare(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long reservationId) {
        return paymentService.prepare(loginMember.getId(), reservationId);
    }

    // 아래 세 개는 카카오페이가 손님 브라우저를 돌려보내는 주소. GET인데 상태를 바꾸는 이유는 카카오페이가 정한 방식이기 때문.
    // 로그인을 요구하지 않는다: 모바일에서는 결제 후 다른 브라우저로 열려 쿠키가 없을 수 있다.
    // 대신 추측할 수 없는 주문번호(UUID)와, 카카오페이가 검증하는 pg_token이 본인 확인을 대신한다.
    // 처리 후에는 결과 화면으로 보내 새로고침해도 승인 요청이 다시 가지 않고, 주소창에 pg_token도 남지 않는다
    @GetMapping("/payments/kakao/{orderId}/approve")
    public String approve(@PathVariable String orderId, @RequestParam("pg_token") String pgToken) {
        paymentService.approve(orderId, pgToken);
        return "redirect:/payments/{orderId}";
    }

    @GetMapping({"/payments/kakao/{orderId}/cancel", "/payments/kakao/{orderId}/fail"})
    public String abandon(@PathVariable String orderId) {
        paymentService.abandon(orderId);
        return "redirect:/payments/{orderId}";
    }

    // 로그인 없이 열리는 화면이라 상태와 금액만 보여준다. 가게와 시간은 예약한 손님이 로그인했을 때만 넣는다
    @GetMapping("/payments/{orderId}")
    public String result(@AuthenticationPrincipal LoginMember loginMember, @PathVariable String orderId, Model model) {
        Payment payment = paymentService.get(orderId);
        model.addAttribute("status", payment.getStatus().name());
        model.addAttribute("amount", payment.getAmount());
        model.addAttribute("refundAmount", payment.getRefundAmount());
        Reservation reservation = payment.getReservation();
        if (loginMember != null && loginMember.getId().equals(reservation.getMember().getId())) {
            model.addAttribute("reservation", reservationService.get(loginMember.getId(), reservation.getId()));
        }
        return "payment-result";
    }
}
