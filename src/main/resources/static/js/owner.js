// 사장님: 가게 등록, 시간대 만들기, 정원 바꾸기, 쉬는 날, 가게 로고, 방문·노쇼 처리
import {api, ApiError, confirmDialog, onSubmit, run, values} from './app.js';

onSubmit(document.getElementById('store-form'), async form => {
    const store = await api('POST', '/stores', form);
    location.href = '/owner/stores/' + store.id;
});

// 가운데를 정사각형으로 잘라 줄인다. 휴대폰 사진은 한 장에 몇 MB라 그대로 올리면 목록이 느려진다.
// 다시 그리면 사진에 숨어 있는 찍은 위치(GPS) 정보도 사라진다
async function shrink(file) {
    let image;
    try {
        image = await createImageBitmap(file);
    } catch {
        throw new ApiError('LOGO', '열 수 없는 파일입니다. JPG나 PNG 그림을 골라 주세요.');
    }
    const side = Math.min(image.width, image.height);
    const size = Math.min(400, side); // 가장 크게 보일 때가 80픽셀. 화면이 촘촘한 휴대폰에서도 또렷하게 넉넉히 둔다
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = size;
    const context = canvas.getContext('2d');
    context.fillStyle = '#fff'; // PNG의 투명한 부분은 JPG에서 검게 나온다
    context.fillRect(0, 0, size, size);
    context.drawImage(image, (image.width - side) / 2, (image.height - side) / 2, side, side, 0, 0, size, size);
    return new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', .9));
}

const page = document.getElementById('owner-store');
if (page) {
    const {storeId} = page.dataset;
    const error = page.querySelector('.form-error');

    page.addEventListener('click', async event => {
        const button = event.target.closest('[data-status]');
        if (!button) return;
        const {reservationId, customer} = button.closest('li').dataset;
        const status = button.dataset.status;
        const [message, action] = {
            VISITED: [`${customer}님을 방문 완료로 처리할까요? 되돌릴 수 없습니다.`, '방문 완료로 처리'],
            NO_SHOW: [`${customer}님을 노쇼로 처리할까요? 90일 안에 두 번이면 이 손님은 30일 동안 예약할 수 없습니다. 잘못 눌렀다면 나중에 방문으로 고칠 수 있습니다.`, '노쇼로 처리'],
            UNDO: [`${customer}님의 노쇼를 방문 완료로 고칠까요? 이 노쇼 때문에 걸린 예약 제한도 풀립니다. 다시 노쇼로 바꿀 수는 없습니다.`, '방문으로 고치기'],
            CANCELED: [`${customer}님의 예약을 가게 사정으로 취소할까요? 예약금을 모두 돌려드립니다. 손님께 메일로 알립니다. 방문이 얼마 남지 않았다면 전화로도 알려 주세요.`, '예약 취소']
        }['undo' in button.dataset ? 'UNDO' : status];
        if (!await confirmDialog(message, action)) return;
        if (await run(button, error, () => api('PATCH', `/reservations/${reservationId}`, {status}))) location.reload();
    });

    page.querySelector('[data-holiday]')?.addEventListener('click', async event => {
        const button = event.currentTarget;
        const {method, date, day, teams} = button.dataset;
        const [message, action] = method === 'PUT'
            ? [`${day}을 쉬는 날로 할까요? 새 예약을 받지 않습니다.${teams > 0 ? ` 이미 받은 예약 ${teams}팀은 그대로 남으니 필요하면 직접 취소해 주세요.` : ''}`, '이 날 쉬기']
            : [`${day}에 다시 예약을 받을까요?`, '다시 예약받기'];
        if (!await confirmDialog(message, action)) return;
        if (await run(button, error, () => api(method, `/stores/${storeId}/holidays/${date}`))) location.reload();
    });

    page.querySelectorAll('.capacity-form').forEach(form => form.addEventListener('submit', async event => {
        event.preventDefault();
        const slotId = form.closest('[data-slot-id]').dataset.slotId;
        if (await run(form.querySelector('button'), error,
            () => api('PATCH', `/stores/${storeId}/slots/${slotId}`, values(form)))) location.reload();
    }));

    const logoError = document.getElementById('logo-error');
    document.getElementById('logo-file').addEventListener('change', async event => {
        const input = event.currentTarget;
        const [file] = input.files;
        if (!file) return;
        if (await run(input, logoError, async () => api('PUT', `/stores/${storeId}/logo`, await shrink(file)))) location.reload();
        else input.value = ''; // 같은 파일을 다시 골라도 다시 시도하게 한다
    });
    page.querySelector('#logo button')?.addEventListener('click', async event => {
        const button = event.currentTarget;
        if (!await confirmDialog('가게 로고를 지울까요?', '로고 지우기')) return;
        if (await run(button, logoError, () => api('DELETE', `/stores/${storeId}/logo`))) location.reload();
    });

    onSubmit(document.getElementById('store-info-form'), async form => {
        await api('PATCH', `/stores/${storeId}`, form);
        location.reload();
    });

    const slotsForm = document.getElementById('slots-form');
    const result = document.getElementById('slots-result');
    slotsForm.addEventListener('submit', event => {
        event.preventDefault();
        result.hidden = true;
        run(slotsForm.querySelector('button'), document.getElementById('slots-error'), async () => {
            const {from, to} = values(slotsForm);
            const {created} = await api('POST', `/stores/${storeId}/slots`, {from, to});
            result.textContent = created ? `시간대 ${created}개를 만들었습니다. ` : '새로 만들 시간대가 없습니다. 이미 있거나 쉬는 날입니다. ';
            const link = document.createElement('a');
            link.href = `/owner/stores/${storeId}?date=${from}`;
            link.textContent = '만든 날짜 보기';
            result.append(link);
            result.hidden = false;
            slotsForm.querySelector('button').disabled = false;
        });
    });
}
