// 예약하기: 줄 서기 → 차례 기다리기 → 예약(10분 맡아두기) → 카카오페이로 이동
import {api, ApiError, duration, goToLogin, goToPayment, serverClock, showError} from './app.js';

const form = document.getElementById('booking');
if (form) setUp();

function setUp() {
    const {storeId, date} = form.dataset;
    const deposit = Number(form.dataset.deposit);
    const opensAt = Number(form.dataset.opensAt);
    const lineOpensAt = Number(form.dataset.lineOpensAt);
    const now = serverClock(form);
    const party = document.getElementById('party-size');
    const submit = form.querySelector('[type=submit]');
    const error = form.querySelector('.form-error');
    const opening = document.getElementById('opening');
    const ticket = document.getElementById('booking-ticket'); // 사장님이나 예약이 제한된 손님에게는 없다
    const when = document.getElementById('booking-when');
    const slots = [...form.querySelectorAll('.slot')];

    const dialog = document.getElementById('queue');
    const label = document.getElementById('queue-label');
    const number = document.getElementById('queue-number');
    const hint = document.getElementById('queue-hint');
    const stop = document.getElementById('queue-stop');
    let attempt = {stopped: false}; // 예약 시도마다 새로 만든다. 하나를 같이 쓰면 그만둔 줄이 되살아나 두 시간대를 모두 예약한다

    // 고른 인원보다 자리가 적은 시간은 고를 수 없게 한다 (최종 확인은 서버가 한다)
    function refreshSlots() {
        for (const slot of slots) {
            const input = slot.querySelector('input');
            input.disabled = Number(slot.dataset.remaining) < Number(party.value);
            if (input.disabled) input.checked = false;
        }
    }

    const chosenSlot = () => form.querySelector('input[name=slotId]:checked');
    const choiceText = () => `${when.dataset.day} ${chosenSlot().closest('.slot').querySelector('strong').textContent}`;

    // 시간을 고르면 회색 식권이 분홍색으로 채워진다
    function refreshTicket() {
        if (!ticket) return;
        const chosen = chosenSlot();
        ticket.classList.toggle('ticket-used', !chosen);
        when.textContent = chosen ? choiceText() : '시간을 골라 주세요';
        const amount = (deposit * Number(party.value)).toLocaleString('ko-KR');
        document.getElementById('booking-cost').textContent = `${party.value}명, 예약금 ${amount}원`;
    }

    function refreshButton() {
        const current = now();
        const early = current < opensAt;
        opening.hidden = !early;
        if (early) opening.textContent = `${duration(opensAt - current)} 뒤에 예약이 열립니다.`
            + (current < lineOpensAt ? ` ${Math.round((opensAt - lineOpensAt) / 60000)}분 전부터 줄을 설 수 있습니다.` : ' 지금 줄을 서면 열리는 순서대로 입장합니다.');
        if (!submit || submit.hasAttribute('data-login-first')) return;
        submit.disabled = current < lineOpensAt;
        submit.textContent = early ? '미리 줄 서기' : '결제하고 예약하기';
    }

    async function loadRemaining() {
        for (const fresh of await api('GET', `/stores/${storeId}/slots?date=${date}`)) {
            const slot = slots.find(s => s.querySelector('input').value === String(fresh.id));
            if (!slot) continue;
            slot.dataset.remaining = fresh.remaining;
            slot.querySelector('.slot-left').textContent = fresh.remaining === 0 ? '마감' : `${fresh.remaining}자리`;
        }
        refreshSlots();
        refreshTicket();
    }

    // 앞사람이 줄어들 때만 숫자가 한 칸 내려오듯 움직여, 줄이 움직인다는 것을 알 수 있게 한다
    function showNumber(text) {
        if (!number.hidden && number.textContent !== text && !matchMedia('(prefers-reduced-motion: reduce)').matches) {
            number.animate([{transform: 'translateY(-.25em)', opacity: 0}, {transform: 'none', opacity: 1}], {duration: 300, easing: 'ease-out'});
        }
        number.textContent = text;
    }

    // 차례가 되면 true, 손님이 그만두면 false.
    // 오픈 전에 받아 둔 입장권이 있으면 바로 입장으로 나오는데, 아직 예약은 안 되므로 열릴 때까지 계속 줄을 확인한다
    async function waitForTurn(mine) {
        let ticket = await api('POST', `/stores/${storeId}/queue-tickets`);
        while (ticket.status === 'WAITING' || now() < opensAt) {
            const early = now() < opensAt;
            label.textContent = '내 앞에 기다리는 사람';
            showNumber(ticket.ahead.toLocaleString('ko-KR'));
            number.hidden = false;
            hint.textContent = early
                ? `${duration(opensAt - now())} 뒤에 입장을 시작합니다. 창을 닫지 마세요.`
                : '차례가 되면 자동으로 예약합니다. 창을 닫지 마세요.';
            // 뒤쪽일수록 덜 자주 물어봐 서버 부담을 줄인다
            await new Promise(resolve => setTimeout(resolve, ticket.ahead > 200 ? 5000 : 2000));
            if (mine.stopped) return false;
            try {
                ticket = ticket.status === 'WAITING'
                    ? await api('GET', `/queue-tickets/${ticket.id}`)
                    : await api('POST', `/stores/${storeId}/queue-tickets`);
            } catch (e) {
                if (e.code === 'NETWORK') continue; // 잠깐 끊긴 것. 순서는 서버에 남아 있다
                if (e.code === 'RESOURCE_NOT_FOUND') e.message = '입장할 차례가 지나갔습니다. 다시 예약하기를 눌러 줄을 서 주세요.';
                throw e;
            }
        }
        return !mine.stopped;
    }

    async function book(slotId, partySize, mine) {
        if (!await waitForTurn(mine)) return;
        label.textContent = '자리를 맡고 있습니다';
        number.hidden = true;
        hint.textContent = '';
        stop.hidden = true; // 여기서부터는 되돌리려면 예약 취소를 해야 한다
        const reservation = await api('POST', '/reservations', {slotId, partySize});
        label.textContent = '카카오페이로 이동합니다';
        const left = Date.parse(reservation.holdExpiresAt + '+09:00') - now(); // 시작 직전 예약은 10분보다 짧다
        hint.textContent = `${duration(left)} 안에 결제하면 예약이 확정됩니다.`;
        try {
            await goToPayment(reservation.id);
        } catch (e) {
            console.error(e);
            location.href = '/reservations#payment-failed'; // 자리는 맡아 뒀으니 내 예약에서 다시 결제할 수 있다
        }
    }

    form.addEventListener('submit', async event => {
        event.preventDefault();
        const chosen = chosenSlot();
        // 모든 시간이 마감이면 브라우저의 필수 입력 검사가 건너뛰어진다
        if (!chosen) return showError(error, new ApiError(null, '고를 수 있는 시간이 없습니다. 다른 날짜나 인원을 골라 주세요.'));
        if (submit.hasAttribute('data-login-first')) {
            sessionStorage.setItem('choice', JSON.stringify({slotId: chosen.value, party: party.value}));
            return goToLogin();
        }
        error.hidden = true;
        const mine = attempt = {stopped: false};
        stop.hidden = false;
        number.hidden = true;
        label.textContent = '줄을 서고 있습니다';
        hint.textContent = '';
        document.getElementById('queue-choice').textContent = `${choiceText()}, ${party.value}명`;
        dialog.showModal();
        try {
            await book(Number(chosen.value), Number(party.value), mine);
        } catch (e) {
            if (mine.stopped) return; // 이미 그만둔 줄의 오류
            dialog.close();
            showError(error, e);
            if (e.code === 'DUPLICATE_RESERVATION' || e.code === 'UNPAID_RESERVATION_EXISTS') {
                const link = document.createElement('a');
                link.href = '/reservations';
                link.textContent = '내 예약에서 확인하거나 결제하기';
                error.append(' ', link);
            }
            error.scrollIntoView({block: 'center'});
            if (e.code === 'SLOT_FULL') await loadRemaining().catch(console.error);
        }
    });
    stop.addEventListener('click', () => {
        attempt.stopped = true;
        dialog.close();
    });
    dialog.addEventListener('cancel', event => { // Esc 키
        if (stop.hidden) event.preventDefault();
        else attempt.stopped = true;
    });
    form.addEventListener('change', () => {
        refreshSlots();
        refreshTicket();
    });
    // 로그인하러 가기 전에 고른 시간과 인원을 되살린다
    const choice = JSON.parse(sessionStorage.getItem('choice'));
    sessionStorage.removeItem('choice');
    const picked = choice && slots.map(s => s.querySelector('input')).find(input => input.value === choice.slotId);
    if (picked) {
        party.value = choice.party;
        picked.checked = true;
    }
    refreshSlots();
    refreshTicket();
    refreshButton();
    setInterval(refreshButton, 1000);
    document.querySelector('.days [aria-current]')?.scrollIntoView({block: 'nearest', inline: 'center'});
}
