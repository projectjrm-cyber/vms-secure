(() => {
    const endpoint = '/api/admin/settings/whatsapp';
    const panel = document.getElementById('whatsappSettings');
    const form = document.getElementById('whatsappSettingsForm');
    const notice = document.getElementById('whatsappSettingsStatus');
    const button = form.querySelector('button');

    function show(settings) {
        form.elements.enabled.value = String(settings.enabled);
        form.elements.provider.value = settings.provider;
    }

    async function load() {
        if (sessionStorage.getItem('userRole') !== 'SUPER_ADMIN') return;
        const response = await fetch(endpoint);
        if (!response.ok) return;
        show(await response.json());
        panel.hidden = false;
    }

    form.addEventListener('submit', async event => {
        event.preventDefault();
        notice.textContent = '';
        button.disabled = true;
        try {
            const response = await fetch(endpoint, {
                method: 'PUT',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({
                    enabled: form.elements.enabled.value === 'true',
                    provider: form.elements.provider.value
                })
            });
            if (!response.ok) {
                notice.textContent = response.status === 400
                    ? 'Check the selected provider credentials and templates. Settings were not saved.'
                    : 'Could not save settings. Refresh to check the current values.';
                return;
            }
            show(await response.json());
            notice.textContent = 'Settings saved.';
        } catch {
            notice.textContent = 'Could not confirm the update. Refresh to check the current values.';
        } finally {
            button.disabled = false;
        }
    });

    load().catch(() => {
        if (sessionStorage.getItem('userRole') !== 'SUPER_ADMIN') return;
        panel.hidden = false;
        button.disabled = true;
        notice.textContent = 'Could not load settings.';
    });
})();
