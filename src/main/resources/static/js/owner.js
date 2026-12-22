// 사장님: 가게 등록, 시간대 만들기, 정원 바꾸기, 방문·노쇼 처리
import {api, confirmDialog, onSubmit, run, values} from './app.js';

onSubmit(document.getElementById('store-form'), async form => {
    const store = await api('POST', '/stores', form);
    location.href = '/owner/stores/' + store.id;
});

const page = document.getElementById('owner-store');
if (page) {
    const {storeId} = page.dataset;
    const error = page.querySelector('.form-error');

    page.addEventListener('click', async event => {
        const button = event.target.closest('[data-status]');
        if (!button) return;
        const {reservationId, customer} = button.closest('li').dataset;
        const status = button.dataset.status;
        const message = status === 'NO_SHOW'
            ? `${customer}님을 노쇼로 처리할까요? 되돌릴 수 없고, 90일 안에 두 번이면 이 손님은 30일 동안 예약할 수 없습니다.`
            : `${customer}님을 방문 완료로 처리할까요? 되돌릴 수 없습니다.`;
        if (!await confirmDialog(message, status === 'NO_SHOW' ? '노쇼로 처리' : '방문 완료로 처리')) return;
        if (await run(button, error, () => api('PATCH', `/reservations/${reservationId}`, {status}))) location.reload();
    });

    page.querySelectorAll('.capacity-form').forEach(form => form.addEventListener('submit', async event => {
        event.preventDefault();
        const slotId = form.closest('[data-slot-id]').dataset.slotId;
        if (await run(form.querySelector('button'), error,
            () => api('PATCH', `/stores/${storeId}/slots/${slotId}`, values(form)))) location.reload();
    }));

    const slotsForm = document.getElementById('slots-form');
    const result = document.getElementById('slots-result');
    slotsForm.addEventListener('submit', event => {
        event.preventDefault();
        result.hidden = true;
        run(slotsForm.querySelector('button'), document.getElementById('slots-error'), async () => {
            const {from, to} = values(slotsForm);
            const {created} = await api('POST', `/stores/${storeId}/slots`, {from, to});
            result.textContent = created ? `시간대 ${created}개를 만들었습니다. ` : '이 기간의 시간대는 이미 모두 있습니다. ';
            const link = document.createElement('a');
            link.href = `/owner/stores/${storeId}?date=${from}`;
            link.textContent = '만든 날짜 보기';
            result.append(link);
            result.hidden = false;
        });
    });
}
