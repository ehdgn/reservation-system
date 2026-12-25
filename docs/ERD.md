# ERD — 가게 예약 시스템

> 초안 v0.2 (2026-12-18, dev-team 검토 반영). 근거: [PLAN.md](../PLAN.md), 원칙: [CLAUDE.md](../CLAUDE.md)
> DB: MySQL 8 (InnoDB, utf8mb4). `[가정]` 표시는 확정 전인 항목이에요.
>
> **구현 반영 (1주차):** 실제 테이블명은 복수형 `members`, `stores`, `time_slots`, `reservations`, `payments`예요 (`MEMBER`가 MySQL 8 예약어라 전체를 복수형으로 통일). 모든 테이블에 `created_at`, `updated_at`이 있어요. 실제 스키마의 기준은 `src/main/resources/db/migration/`의 SQL 파일들이에요.

## 다이어그램

```mermaid
erDiagram
    member ||--o{ store : "운영 (사장님)"
    member ||--o{ reservation : "예약 (손님)"
    store ||--o{ time_slot : "가진다"
    time_slot ||--o{ reservation : "배정"
    reservation ||--o{ payment : "결제 시도"
    member ||--o{ notice : "받는다"
    reservation ||--o{ notice : "예약 알림"
    time_slot ||--o{ notice : "빈자리 알림"
    member ||--o{ vacancy_watch : "신청"
    time_slot ||--o{ vacancy_watch : "기다림"

    member {
        bigint id PK
        varchar email UK
        varchar password_hash
        varchar name
        varchar phone
        varchar role
        datetime restricted_until
        datetime created_at
        datetime updated_at
    }
    store {
        bigint id PK
        bigint owner_id FK
        varchar name
        varchar address
        varchar phone
        time open_time
        time close_time
        int slot_interval_minutes
        int stay_minutes
        int default_capacity
        int max_party_size
        int deposit_per_person
        int booking_open_day
        time booking_open_time
        boolean listed
        datetime created_at
        datetime updated_at
    }
    time_slot {
        bigint id PK
        bigint store_id FK
        date slot_date
        time start_time
        int capacity
        datetime created_at
    }
    reservation {
        bigint id PK
        bigint member_id FK
        bigint time_slot_id FK
        int party_size
        varchar status
        varchar canceled_by
        int deposit_amount
        datetime hold_expires_at
        datetime created_at
        datetime updated_at
    }
    payment {
        bigint id PK
        bigint reservation_id FK
        varchar order_id UK
        varchar tid UK
        varchar status
        int amount
        int refund_amount
        int canceled_amount
        datetime approved_at
        datetime canceled_at
        datetime created_at
    }
```

## 공통 규칙
- PK는 `BIGINT AUTO_INCREMENT`
- 외래키 제약조건은 모두 유지 (원칙)
- enum 값은 MySQL `ENUM` 대신 `VARCHAR(20)`에 문자열로 저장 (JPA `@Enumerated(EnumType.STRING)`). 값을 추가할 때 테이블을 바꾸지 않아도 됨
- 금액은 원 단위 `INT` (원화는 소수점이 없음)
- 시간은 `DATETIME(6)`, 서버와 DB 시간대는 `Asia/Seoul` 고정. 현재 시각은 SQL `NOW()` 대신 앱의 `Clock`에서 `:now` 파라미터로 넘김 (테스트에서 시간 조작 가능)
- `created_at`, `updated_at`은 JPA Auditing으로 자동 기록

## 테이블

### member
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK | |
| email | VARCHAR(255) | NOT NULL, UNIQUE | 로그인 ID |
| password_hash | VARCHAR(100) | NOT NULL | BCrypt 해시 (원문은 저장하지 않음). 탈퇴하면 행은 두고 이메일, 이름, 전화번호, 비밀번호를 지움 |
| name | VARCHAR(50) | NOT NULL | |
| phone | VARCHAR(20) | NOT NULL | |
| role | VARCHAR(20) | NOT NULL | `CUSTOMER`, `OWNER`, `ADMIN`(운영자. 가입으로는 될 수 없음) |
| restricted_until | DATETIME(6) | NULL | 노쇼 패널티로 예약이 막히는 기한. NULL이면 제한 없음 |

- **노쇼 횟수는 저장하지 않아요.** `reservation`에서 `status = 'NO_SHOW'`인 건을 세면 되기 때문이에요 (정규화). `restricted_until`은 계산 결과가 아니라 "그 시점에 내린 제재"라는 별도 사실이라 저장해요.

### store
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK | |
| owner_id | BIGINT | NOT NULL, FK → member | 사장님 |
| name | VARCHAR(100) | NOT NULL | |
| address | VARCHAR(255) | NOT NULL | |
| phone | VARCHAR(20) | NOT NULL | |
| open_time | TIME | NOT NULL | 영업 시작 |
| close_time | TIME | NOT NULL | 영업 종료 |
| slot_interval_minutes | INT | NOT NULL | 슬롯 간격 (예: 60) |
| stay_minutes | INT | NOT NULL | 손님 한 팀의 이용 시간 (V11, 예: 90). 예약은 시작 시각부터 이 시간만큼 자리를 차지함. 바꾸면 이미 받은 예약끼리 겹쳐 정원을 넘을 수 있어 등록한 뒤에는 바꾸지 않음 |
| default_capacity | INT | NOT NULL | 슬롯을 만들 때 쓰는 기본 정원 |
| max_party_size | INT | NOT NULL | 예약 1건 최대 인원 (예: 6) |
| deposit_per_person | INT | NOT NULL | 1인당 예약금 |
| booking_open_day | INT | NOT NULL | 매달 며칠에 다음 달 예약을 여는지 (V14, 1~28). 29~31일은 없는 달이 있어 받지 않음 |
| booking_open_time | TIME | NOT NULL | 예약 오픈 시각 (예: 10:00) |
| listed | BOOLEAN | NOT NULL, 기본 TRUE | 식당 목록과 인기 순위에 보일지 (V10). 체험 사장님의 예시 가게만 FALSE |

- 슬롯의 예약 오픈 시점 = 방문하는 달의 바로 앞 달 `booking_open_day`일 `booking_open_time`. 저장하지 않고 계산해요 (정규화). 몰림 부하 테스트의 기준 시각이에요.

- 매주 쉬는 요일은 `store_closed_days (store_id, day_of_week)`에 요일마다 한 줄로 저장해요 (V4). 슬롯을 만들 때 건너뛰고, 예약할 때도 다시 확인해요.
- 로고는 `store_logos (id, store_id, content)`에 가게마다 하나 저장해요 (V13). `store`에 두면 가게를 읽을 때마다 큰 파일까지 읽게 돼서 나눴어요. 바꾸면 새 `id`가 생겨 로고 주소도 바뀌어요.
- 명절처럼 하루만 쉬는 날은 `store_holidays (store_id, holiday_date)`에 저장해요 (V7). 두 칸을 합친 기본키라 같은 날짜가 두 번 들어가지 않아요.
- 요일별 영업 시간은 아직 없어요.

### time_slot
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK | |
| store_id | BIGINT | NOT NULL, FK → store | |
| slot_date | DATE | NOT NULL | |
| start_time | TIME | NOT NULL | |
| capacity | INT | NOT NULL | 이 시각에 앉아 있을 수 있는 인원 수. 기본값은 가게 설정에서 복사하고 슬롯별로 바꿀 수 있음 |

- 예약된 인원(`reserved`)은 저장하지 않아요. 유효 예약의 합계로 계산해요 (PLAN.md 5장, 카운터 도입은 측정 후 결정).
- 이용 시간이 간격보다 길면 앞 슬롯 손님이 아직 앉아 있어요. 그래서 남은 자리는 이용하는 동안 거치는 슬롯마다 "정원 - 앉아 있는 인원"을 구한 뒤 **가장 작은 값**이에요 (`SlotService.remaining`). 끝나는 시각은 `start_time + stay_minutes`로 계산하고 저장하지 않아요.
- 앉아 있는 인원에는 방문 완료(`VISITED`)도 세요. 노쇼는 세지 않아요.
- 정원 변경은 슬롯 행을 잠근 상태에서 "새 정원 ≥ 그 시각에 앉아 있을 인원"일 때만 허용해요.
- 동시 예약의 락 대상은 이용하는 동안 거치는 슬롯 행 전부예요. 항상 이른 시각부터 잠가 데드락을 막아요.
- 낙관적 락 실험(4주차)에서 `version BIGINT` 컬럼을 추가할 수 있어요.

### reservation
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK | |
| member_id | BIGINT | NOT NULL, FK → member | 예약한 손님 |
| time_slot_id | BIGINT | NOT NULL, FK → time_slot | |
| party_size | INT | NOT NULL | 인원 (1 ~ 가게 `max_party_size`) |
| status | VARCHAR(20) | NOT NULL | `HOLD`, `CONFIRMED`, `EXPIRED`, `CANCELED`, `VISITED`, `NO_SHOW` |
| canceled_by | VARCHAR(20) | NULL | 취소한 쪽 `CUSTOMER`, `OWNER`. 취소되지 않았거나 이 칸(V3)이 생기기 전에 취소됐으면 NULL |
| deposit_amount | INT | NOT NULL | 예약 시점의 예약금 (= 1인당 예약금 × 인원) |
| hold_expires_at | DATETIME(6) | NOT NULL | 결제 대기 만료 시각 (생성 + 10분) |

- `deposit_amount`는 중복 저장이 아니에요. 사장님이 나중에 1인당 예약금을 바꿔도 **이미 한 예약의 금액은 그대로여야** 하므로, 예약 시점의 값을 기록하는 거예요.
- `store_id`는 두지 않아요. `time_slot`을 거쳐 알 수 있어요 (정규화).
- **유효 예약** = `status = 'CONFIRMED'` 또는 (`status = 'HOLD'` 이고 `hold_expires_at > :now`). 정원 계산과 중복 예약 확인은 모두 이 정의를 써요.
- **같은 회원의 같은 슬롯 유효 예약은 1건만** 허용해요. 취소나 만료된 예약은 남아 있어야 해서 `UNIQUE(member_id, time_slot_id)`를 걸 수 없어요. 그래서 정원 확인과 같은 슬롯 락 안에서 확인해요.
- 상태 변경은 모두 현재 상태를 조건에 넣은 UPDATE로 해요 (예: `... WHERE id = ? AND status = 'HOLD' AND hold_expires_at > :now`). 바뀐 행이 0건이면 다른 쪽이 먼저 바꾼 것이에요.

**불변식 검증 SQL** (동시성 테스트와 k6 실행 뒤 자동 실행, 결과가 0행이어야 통과)
```sql
SELECT s.id, s.capacity, SUM(r.party_size) AS used
FROM time_slot s
JOIN reservation r ON r.time_slot_id = s.id
WHERE r.status = 'CONFIRMED'
   OR (r.status = 'HOLD' AND r.hold_expires_at > :now)
GROUP BY s.id, s.capacity
HAVING SUM(r.party_size) > s.capacity;
```

### payment
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK | |
| reservation_id | BIGINT | NOT NULL, FK → reservation | |
| order_id | VARCHAR(36) | NOT NULL, UNIQUE | 결제 시도마다 만드는 주문번호(UUID). 콜백 주소에 넣어 어떤 결제인지 찾음 |
| tid | VARCHAR(50) | NOT NULL, UNIQUE | 카카오페이 결제 고유번호 |
| status | VARCHAR(20) | NOT NULL | `READY`, `APPROVING`, `APPROVED`, `FAILED`, `REFUND_PENDING`, `REFUNDING`, `CANCELED`, `PARTIAL_CANCELED`, `REFUND_FAILED` |
| amount | INT | NOT NULL | 결제 금액 |
| refund_amount | INT | NOT NULL, 기본 0 | 돌려주기로 한 금액 |
| canceled_amount | INT | NOT NULL, 기본 0 | 실제로 돌려준 금액 |
| approved_at | DATETIME(6) | NULL | |
| canceled_at | DATETIME(6) | NULL | |

- 예약 하나에 결제가 여러 건일 수 있어요 (결제 창을 닫고 다시 시도하는 경우). 승인(`APPROVED`)된 것은 최대 1건이고, 이건 `ReservationService.confirmPaid`에서 보장해요. 두 번째로 결제된 건 바로 환불 대기가 돼요.
- 환불은 예약당 한 번뿐이라 (취소는 한 번만 가능) 별도 환불 테이블 없이 `canceled_amount`, `canceled_at`으로 충분해요.
- `refund_attempts`(시도한 횟수)와 `next_refund_at`(다음에 시도할 시각)으로 환불 재시도를 늦추고 멈춰요 (V6). 10번 실패하면 `status = 'REFUND_FAILED'`예요. 결제됐는지 하루 동안 확인하지 못한 결제(`approved_at`이 비어 있음)도 이 상태로 운영자에게 넘겨요.
- 멈춘 환불은 운영자가 처리해요 (V12). `refund_error`는 마지막으로 실패한 이유, `refund_note`와 `refund_handled_by`(FK → member)는 카카오페이로 안 되어 직접 돌려줬을 때 어떻게, 누가 했는지예요.
- `reservation.deposit_amount`는 "받아야 할 금액", `payment.amount`는 "실제로 받은 금액"이라 서로 다른 사실이에요. 승인 요청에 금액을 함께 보내서, 준비 때와 다르면 카카오페이가 거절하게 해요.

### notice
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK | |
| reservation_id | BIGINT | NULL, FK → reservation | 예약에 대한 알림일 때. `time_slot_id`와 둘 중 하나만 있음 (CHECK) |
| time_slot_id | BIGINT | NULL, FK → time_slot | 빈자리 알림일 때 (V9) |
| member_id | BIGINT | NOT NULL, FK → member | 받는 사람 (V9). 예약에서도 알 수 있는 값이라 **반정규화**. 이유는 아래 |
| type | VARCHAR(20) | NOT NULL | `VISIT_REMINDER`(방문 전날), `STORE_CANCELED`(가게 취소), `CONFIRMED`(확정), `REFUNDED`(환불 완료), `VACANCY`(빈자리) |
| read_at | DATETIME(6) | NULL | 알림함에서 읽은 시각. NULL이면 읽지 않음 (V8) |
| status | VARCHAR(20) | NOT NULL | 메일을 보내는 상태. `PENDING`, `SENT`, `SKIPPED`, `FAILED`, `NO_MAIL`(알림함에만 남김) |
| attempts | INT | NOT NULL | 보내 본 횟수 |
| next_attempt_at | DATETIME(6) | NOT NULL | 다음에 보낼 시각. 보내기 전에 먼저 미뤄 두어 서버 두 대가 같은 메일을 보내지 않게 함 |

- 손님의 알림함이면서, 보낼 메일의 할 일 목록이에요 (V5, V8). 받는 주소와 내용은 저장하지 않고 보낼 때 읽어요 (정규화).
- `member_id`를 따로 두는 이유: 빈자리 알림에는 예약이 없어서, 없애면 예약과 신청 두 표를 거쳐 받는 사람을 찾아야 해요. 알림 25만 건에서 안 읽은 개수를 세는 데 약 130ms가 걸렸고, 이 칸으로 찾으면 0.03ms예요. 화면을 열 때마다 하는 조회예요. 예약의 주인은 바뀌지 않아 두 값이 어긋나지 않아요.

### vacancy_watch
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK | |
| time_slot_id | BIGINT | NOT NULL, FK → time_slot | |
| member_id | BIGINT | NOT NULL, FK → member | |
| party_size | INT | NOT NULL | 이만큼 자리가 나면 알림 |

- 마감된 시간대의 빈자리 알림 신청이에요 (V9). 기다리는 동안만 있고, 알림을 보내면 지워요. 지난 날짜의 신청은 매일 0시 10분에 지워요.
- 신청한 뒤 그 시간을 예약한 손님에게는 보내지 않아요. 예약할 때 신청을 지우지 않고 찾을 때 걸러서, 가장 몰리는 예약 트랜잭션에 쿼리를 더하지 않아요.

## 인덱스

MySQL InnoDB는 외래키 컬럼에 인덱스를 자동으로 만들어요. 아래는 그 외에 추가하는 것과 이유예요.

| 테이블 | 인덱스 | 이유 |
|---|---|---|
| member | UNIQUE(email) | 로그인할 때마다 이메일로 조회. 중복 가입 방지 |
| time_slot | UNIQUE(store_id, slot_date, start_time) | 가게 날짜별 슬롯 조회(`WHERE store_id = ? AND slot_date = ?`)가 가장 잦은 조회. 같은 슬롯을 두 번 만드는 것도 막음. `store_id` 외래키 인덱스 역할도 함 |
| store_logo | UNIQUE(store_id) | 가게마다 하나만. 가게 목록에서 파일을 읽지 않고 번호만 찾음. `store_id` 외래키 인덱스 역할도 함 |
| reservation | (time_slot_id, status) | 예약할 때마다 실행하는 정원 합계 쿼리(`WHERE time_slot_id = ? AND (status = 'CONFIRMED' OR (status = 'HOLD' AND hold_expires_at > :now))`). 사장님 예약 현황 조회에도 쓰임. `time_slot_id` 외래키 인덱스 역할도 함 |
| reservation | (status, hold_expires_at) | 만료 스케줄러가 1분마다 `WHERE status = 'HOLD' AND hold_expires_at <= :now` 실행 |
| payment | UNIQUE(order_id) | 결제 콜백과 결과 화면에서 주문번호로 조회 |
| payment | UNIQUE(tid) | 같은 카카오페이 결제가 두 번 저장되지 않게 함 |
| payment | (status, updated_at) | 결제 뒤처리 작업이 10초마다 환불 대기·멈춘 결제를 찾음. 결제 대부분은 `APPROVED`라 전체를 훑지 않게 함 |
| notice | UNIQUE(reservation_id, type) | 같은 알림을 두 번 만들지 않음. `reservation_id` 외래키 인덱스 역할도 함 |
| notice | (status, next_attempt_at) | 보내기 작업이 10초마다 보낼 메일을 찾음. 대부분은 `SENT`라 전체를 훑지 않게 함 |
| notice | (member_id) | 화면을 열 때마다 안 읽은 알림을 찾음. 외래키 인덱스 |
| vacancy_watch | UNIQUE(time_slot_id, member_id) | 같은 시간대에 한 번만 신청. 시간대별 신청 찾기와 `time_slot_id` 외래키 인덱스 역할도 함. 시간대를 앞에 둔 것은 잠그는 순서를 예약(시간대 → 회원)과 맞춰 데드락을 막으려는 것 |
| vacancy_watch | (member_id) | 내 신청 목록. 외래키 인덱스 |

**추가하지 않은 것**
- `time_slot(slot_date)`: 리마인드 메일 스케줄러가 "내일 슬롯"을 찾을 때 쓰지만 추가하지 않아요. 예약 20만 건, 슬롯 10만 건에서 재보니 75ms이고 하루 11번만 실행해요 (2026-12-23).
- `reservation(member_id, status)`: 노쇼 횟수 계산과 내 예약 목록에 쓰이지만, 회원 한 명의 예약은 많지 않아 `member_id` 외래키 인덱스로 충분하다고 봤어요. (dev-team 검토에서 노쇼 집계용 인덱스 제안이 있었지만 측정 전이라 보류. 8주차 실행 계획에서는 데이터가 적어 `idx_reservations_status_expires`가 선택됐고, 데이터가 많을 때는 재보지 않았어요)

## DB에 두지 않는 것 (Redis)
| 데이터 | 이유 |
|---|---|
| 로그인 세션 | Spring Session + Redis (원칙: 서버 메모리에 사용자 상태 금지) |
| 대기열 순번 (Sorted Set) | 초당 많은 요청이 몰리는 임시 데이터라 DB에 두면 DB가 먼저 버티지 못함 |
| 입장 토큰 (TTL) | 일정 시간 뒤 자동 삭제가 필요한 임시 데이터 |

Redis 데이터는 사라져도 예약과 결제 기록은 MySQL에 그대로 남아요.

## 확인할 점 `[가정]`
1. 요일별 영업 시간을 MVP에서 빼도 되는지 (매주 쉬는 요일은 2026-12-22에 추가)
