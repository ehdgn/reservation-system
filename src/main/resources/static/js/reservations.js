// 내 예약: 다시 결제하기, 취소하기, 결제 남은 시간
import {api, ApiError, confirmDialog, duration, goToPayment, run, serverClock, showError} from './app.js';

const page = document.getElementById('reservations');
const error = page.querySelector('.form-error');
const now = serverClock(page);
const won = amount => Number(amount).toLocaleString('ko-KR') + '원';

// 새로 읽은 화면에서 보여줄 안내
function reloadWith(message) {
    sessionStorage.setItem('notice', message);
    location.href = '/reservations' + location.search;
}
const notice = sessionStorage.getItem('notice');
if (notice) {
    sessionStorage.removeItem('notice');
    const element = document.getElementById('notice');
    element.textContent = notice;
    element.hidden = false;
}

if (location.hash === '#payment-failed') {
    showError(error, new ApiError(null, '자리는 맡아 두었지만 카카오페이를 열지 못했습니다. 아래에서 다시 결제해 주세요.'));
}

page.addEventListener('click', async event => {
    const button = event.target.closest('[data-action]');
    if (!button) return;
    const {reservationId, refund, deposit, status, fullRefundUntil} = button.closest('.ticket').dataset;

    if (button.dataset.action === 'pay') {
        await run(button, error, () => goToPayment(reservationId));
        return;
    }
    // 화면을 열어 둔 사이 전액 환불 시간이 지났으면 안내한 금액이 틀리다
    const outdated = () => status === 'CONFIRMED' && refund === deposit && now() > Date.parse(fullRefundUntil + '+09:00');
    const changed = '방문까지 24시간이 남지 않아 환불 금액이 바뀌었습니다. 다시 확인하고 취소해 주세요.';
    if (outdated()) return reloadWith(changed);
    const message = status === 'HOLD' ? '맡아 둔 자리를 취소할까요?'
        : refund === deposit ? `예약을 취소할까요? 예약금 ${won(deposit)}을 모두 돌려드립니다.`
        : `예약을 취소할까요? 방문까지 24시간이 남지 않아 예약금 ${won(deposit)} 중 ${won(refund)}만 돌려드립니다.`;
    if (!await confirmDialog(message, '예약 취소')) return;
    if (outdated()) return reloadWith(changed);
    if (await run(button, error, () => api('PATCH', `/reservations/${reservationId}`, {status: 'CANCELED'}))) {
        reloadWith(status === 'HOLD' ? '맡아 둔 자리를 취소했습니다.' : `예약을 취소했습니다. 예약금 ${won(refund)}을 돌려드리는 중입니다.`);
    }
});

// 서버 시간대는 Asia/Seoul로 고정되어 있다 (TimeConfig)
const countdowns = [...document.querySelectorAll('.countdown')].map(element => ({element, until: Date.parse(element.dataset.until + '+09:00')}));
function tick() {
    for (const {element, until} of countdowns) {
        const left = until - now();
        element.textContent = left > 0 ? `${duration(left)} 남음` : '시간이 지났습니다';
        if (left <= 0) element.closest('.ticket').querySelectorAll('button').forEach(b => b.hidden = true);
    }
}
if (countdowns.length) {
    tick();
    setInterval(tick, 1000);
}
