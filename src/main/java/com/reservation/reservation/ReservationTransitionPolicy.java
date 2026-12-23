package com.reservation.reservation;

import java.time.LocalDateTime;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;

// PLAN.md 4장 "예약 상태 전이표"를 코드로 옮긴 것. API로 바꿀 수 있는 전이만 다룬다
// (HOLD→CONFIRMED는 ReservationService.confirmPaid, HOLD→EXPIRED는 expireHolds가 맡는다).
// 확인 순서: ① 누가(권한, 403) → ② 어떤 상태에서(409) → ③ 언제(409)
final class ReservationTransitionPolicy {

    private ReservationTransitionPolicy() {
    }

    static void check(ReservationStatus current, ReservationStatus target,
                      boolean isCustomer, boolean isStoreOwner,
                      LocalDateTime now, LocalDateTime slotStartsAt) {
        switch (target) {
            case CANCELED -> {
                // 손님 본인은 결제 전(HOLD)이든 후(CONFIRMED)든 가능 (환불 금액은 RefundPolicy).
                // 가게 사장님은 결제된 예약만 가능하고 전액 환불. 결제 전 예약은 10분 뒤 저절로 풀린다
                requireActor(isCustomer || isStoreOwner, "예약한 손님이나 가게 사장님만 취소할 수 있습니다");
                if (isStoreOwner) requireFrom(current, target, ReservationStatus.CONFIRMED);
                else requireFrom(current, target, ReservationStatus.HOLD, ReservationStatus.CONFIRMED);
                if (!now.isBefore(slotStartsAt)) {
                    throw invalid(current, target, "이미 시작된 예약은 취소할 수 없습니다");
                }
            }
            case VISITED, NO_SHOW -> {
                // 해당 가게 사장님만. 결제된 예약만. 슬롯 시작 전에는 "안 왔다"를 판단할 수 없다
                requireActor(isStoreOwner, "해당 가게 사장님만 처리할 수 있습니다");
                // 노쇼를 잘못 눌렀으면 방문으로 고칠 수 있다. 반대(방문 → 노쇼)는 나중에 손님에게 벌을 주는 일이라 막는다
                if (target == ReservationStatus.VISITED) requireFrom(current, target, ReservationStatus.CONFIRMED, ReservationStatus.NO_SHOW);
                else requireFrom(current, target, ReservationStatus.CONFIRMED);
                if (now.isBefore(slotStartsAt)) {
                    throw invalid(current, target, "예약 시간이 되기 전에는 방문·노쇼를 처리할 수 없습니다");
                }
            }
            default -> throw new BusinessException(ErrorCode.INVALID_INPUT,
                    target + "(으)로는 직접 바꿀 수 없습니다. CANCELED, VISITED, NO_SHOW만 가능합니다");
        }
    }

    private static void requireActor(boolean allowed, String message) {
        if (!allowed) throw new BusinessException(ErrorCode.FORBIDDEN, message);
    }

    private static void requireFrom(ReservationStatus current, ReservationStatus target, ReservationStatus... allowed) {
        for (ReservationStatus status : allowed) {
            if (status == current) return;
        }
        throw invalid(current, target, "허용되지 않는 상태 변경");
    }

    private static BusinessException invalid(ReservationStatus current, ReservationStatus target, String reason) {
        return new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION, current + " → " + target + ": " + reason);
    }
}
