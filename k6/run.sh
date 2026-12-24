#!/usr/bin/env bash
# 예약 오픈 부하 테스트. 프로젝트 폴더에서 실행한다.
#   k6/run.sh up                      측정용 서버를 띄우고 손님을 만든다. 30분 넘게 쉬면 로그인이 풀리므로 다시 실행한다
#   k6/run.sh 이름 on|off 초당입장수 [손님수] [횟수] [커넥션풀]
#     같은 시각에 여는 인기 가게가 여러 곳이면 앞에 STORES=4, 전체 초당 입장 수는 TOTAL=200
#     이용 시간이 겹치는 시간대에 몰리는 상황은 앞에 STAY=150 TIMES=3
#   k6/run.sh down                    측정용 서버와 데이터를 지운다
set -euo pipefail
export MSYS_NO_PATHCONV=1
COMPOSE="docker compose -p loadtest -f compose.yaml -f compose.loadtest.yaml"
HERE=$(pwd -W 2>/dev/null || pwd)

k6() { docker run --rm --network loadtest_default -v "$HERE/k6:/scripts" "$@"; }
sql() { $COMPOSE exec -T mysql sh -c 'mysql -N -ureservation -p"$MYSQL_PASSWORD" --default-character-set=utf8mb4 reservation 2>/dev/null'; }
start() {
    $COMPOSE up -d --quiet-pull "$@" >build/loadtest.log 2>&1 || { tail -20 build/loadtest.log >&2; exit 1; }
    for _ in $(seq 90); do k6 --entrypoint wget grafana/k6 -qO- http://app:8080/health >/dev/null 2>&1 && return; sleep 1; done
    echo "앱이 켜지지 않음" >&2; exit 1
}
# 초과 예약, 같은 손님의 중복 예약. 둘 다 0이어야 한다. 확인한 뒤 자리를 비워 다음 측정에 영향이 없게 한다
invariants() {
    echo "select concat('초과 예약 ', (select count(*) from (select t.id from time_slots t join stores s on s.id = t.store_id
            join time_slots a on a.store_id = t.store_id and a.slot_date = t.slot_date and a.start_time <= t.start_time
                and time_to_sec(t.start_time) - time_to_sec(a.start_time) < s.stay_minutes * 60
            join reservations r on r.time_slot_id = a.id
            where r.status = 'CONFIRMED' or (r.status = 'HOLD' and r.hold_expires_at > now(6)) group by t.id, t.capacity having sum(r.party_size) > t.capacity) a),
        ', 중복 예약 ', (select count(*) from (select 1 from reservations r where r.status = 'CONFIRMED' or (r.status = 'HOLD' and r.hold_expires_at > now(6))
            group by r.member_id, r.time_slot_id having count(*) > 1) b), ', 유효 예약 ', (select count(*) from reservations where status = 'HOLD' and hold_expires_at > now(6)));
        update reservations set status = 'EXPIRED' where status = 'HOLD';" | sql
}

case "$1" in
    up)   mkdir -p build k6/results; start --build
          docker update --cpus 12 loadtest-app-1 >/dev/null; k6 -e USERS="${2:-2000}" grafana/k6 run -q /scripts/make-users.js; docker update --cpus 2 loadtest-app-1 >/dev/null ;;
    down) $COMPOSE down -v ;;
    *)    export ADMIT=$3 POOL=${6:-10}
          start
          # 막 켠 자바는 느리다. 측정과 같은 크기로 한 번 돌리고 그 결과는 버린다 (200명으로만 달궜더니 첫 측정이 100배 느리게 나왔다)
          k6 -e VUS="${4:-1000}" -e QUEUE="$2" -e STORES="${STORES:-1}" -e STAY="${STAY:-60}" -e TIMES="${TIMES:-1}" grafana/k6 run -q /scripts/booking-open.js >/dev/null 2>&1
          invariants >/dev/null
          for _ in $(seq "${5:-1}"); do
              k6 -e VUS="${4:-1000}" -e QUEUE="$2" -e LABEL="$1" -e STORES="${STORES:-1}" -e STAY="${STAY:-60}" -e TIMES="${TIMES:-1}" grafana/k6 run -q /scripts/booking-open.js 2>&1 | grep -v "^$" | tail -5
              invariants
          done
          echo "서버 ERROR $($COMPOSE logs app 2>/dev/null | grep -c ' ERROR ' || true)" ;;
esac
