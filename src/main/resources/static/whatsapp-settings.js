(() => {
    const endpoint = '/api/admin/settings/whatsapp';
    const panel = document.getElementById('whatsappSettings');
    const form = document.getElementById('whatsappSettingsForm');
    const notice = document.getElementById('whatsappSettingsStatus');
    const button = form.querySelector('button');

    const help = document.getElementById('whatsappProviderHelp');
    const credentials = document.getElementById('whatsappProviderCredentials');
    const providerPanel = document.getElementById('whatsappProviderPanel');
    const title = document.getElementById('whatsappProviderTitle');
    const mark = document.getElementById('whatsappProviderMark');
    const activeState = document.getElementById('whatsappProviderState');
    const callback = document.getElementById('whatsappCallbackUrl');
    const copyCallback = document.getElementById('whatsappCopyCallback');
    const testConnection = document.getElementById('whatsappTestConnection');
    const manageTemplates = document.getElementById('whatsappManageTemplates');
    const enabled = form.elements.enabled;
    const provider = form.elements.provider;
    let savedProvider;
    let savedEnabled = false;
    let publicUrl;
    let missingFields = {};
    let saving = false;
    let canEditCredentials = false;
    const fields = {
        TWILIO: [
            ['accountSid', 'Account SID', 'AC…'],
            ['authToken', 'Auth Token', 'Enter a new token', true],
            ['sender', 'WhatsApp Sender Number', '+ country code and number'],
            ['template', 'Approved Content Template SID', 'HX…']
        ],
        META: [
            ['accessToken', 'Access Token', 'Enter a new token', true],
            ['phoneId', 'Phone Number ID', 'Numeric phone ID'],
            ['businessId', 'WhatsApp Business Account ID', 'Numeric account ID'],
            ['version', 'Graph API Version', 'vNN.0'],
            ['template', 'Approved Template Name', 'visitor_notification'],
            ['language', 'Template Language', 'en_US'],
            ['appSecret', 'App Secret', 'Enter a new app secret', true],
            ['verifyToken', 'Webhook Verify Token', 'Enter a new verify token', true]
        ]
    };

    function renderCredentialFields() {
        const missing = new Set(missingFields[provider.value] || []);
        credentials.replaceChildren(...fields[provider.value].map(([name, title, placeholder, secret]) => {
            const label = document.createElement('label');
            label.className = 'flex min-w-0 flex-col gap-2 text-sm font-bold text-slate-600';
            label.textContent = title + (missing.has(name) ? ' *' : '');
            const box = document.createElement('span');
            box.className = 'relative block';
            const input = document.createElement('input');
            input.name = name;
            input.type = secret ? 'password' : 'text';
            input.placeholder = placeholder;
            input.autocomplete = secret ? 'new-password' : 'off';
            input.spellcheck = false;
            input.maxLength = 4096;
            input.className = 'cyber-input block h-12 w-full rounded-xl px-3 font-normal' + (secret ? ' pr-16' : '');
            input.required = missing.has(name);
            box.append(input);
            if (secret) {
                const show = document.createElement('button');
                show.type = 'button';
                show.className = 'absolute inset-y-0 right-2 px-2 text-xs font-bold text-blue-800';
                show.textContent = 'Show';
                show.setAttribute('aria-label', 'Show ' + title);
                show.addEventListener('click', () => {
                    const visible = input.type === 'password';
                    input.type = visible ? 'text' : 'password';
                    show.textContent = visible ? 'Hide' : 'Show';
                    show.setAttribute('aria-label', show.textContent + ' ' + title);
                });
                box.append(show);
            }
            label.append(box);
            return label;
        }));
    }

    function syncProvider() {
        const isEnabled = enabled.value === 'true';
        provider.disabled = !isEnabled || saving;
        providerPanel.hidden = !isEnabled;
        credentials.hidden = !isEnabled || !canEditCredentials;
        credentials.classList.toggle('grid', !credentials.hidden);
        credentials.disabled = credentials.hidden || saving;
        const meta = provider.value === 'META';
        mark.textContent = meta ? 'Meta' : 'Twilio';
        title.textContent = 'WhatsApp Provider Configuration — ' + (meta ? 'Meta WhatsApp Cloud API' : 'Twilio');
        activeState.hidden = !(isEnabled && savedEnabled && provider.value === savedProvider
            && !(missingFields[provider.value] || []).length);
        testConnection.disabled = !isEnabled || saving;
        callback.value = (publicUrl || window.location.origin) + '/api/whatsapp/' + (meta ? 'meta/webhook' : 'webhook');
        manageTemplates.href = meta ? 'https://business.facebook.com/wa/manage/message-templates/'
            : 'https://console.twilio.com/us1/develop/sms/content-editor';
        help.textContent = canEditCredentials
            ? 'Enter the required details for initial setup. Leave existing fields blank to keep their saved values.'
            : 'Provider credentials can be entered here after the deployment configures a credential encryption key.';
    }

    enabled.addEventListener('change', syncProvider);
    provider.addEventListener('change', () => {
        renderCredentialFields();
        syncProvider();
    });

    function show(settings) {
        form.elements.enabled.value = String(settings.enabled);
        savedProvider = settings.provider;
        savedEnabled = settings.enabled;
        publicUrl = settings.publicUrl;
        missingFields = settings.missingFields || {};
        canEditCredentials = settings.credentialEditingAvailable;
        provider.value = savedProvider;
        renderCredentialFields();
        syncProvider();
    }

    async function load() {
        if (sessionStorage.getItem('userRole') !== 'SUPER_ADMIN') return;
        const response = await fetch(endpoint);
        if (!response.ok) return;
        show(await response.json());
        panel.hidden = false;
    }

    function providerChanges() {
        if (enabled.value !== 'true' || !canEditCredentials) return {};
        return Object.fromEntries([...credentials.querySelectorAll('input')].filter(input => input.value.trim())
            .map(input => [input.name, input.value.trim()]));
    }

    function setBusy(busy) {
        saving = busy;
        enabled.disabled = busy;
        button.disabled = busy;
        syncProvider();
    }

    copyCallback.addEventListener('click', async () => {
        try {
            await navigator.clipboard.writeText(callback.value);
            notice.textContent = 'Webhook URL copied.';
        } catch {
            callback.select();
            notice.textContent = 'Copy the selected webhook URL.';
        }
    });

    testConnection.addEventListener('click', async () => {
        if (!form.reportValidity()) return;
        const payload = {provider: provider.value, credentials: providerChanges()};
        notice.textContent = 'Checking provider configuration…';
        setBusy(true);
        try {
            const response = await fetch(endpoint + '/test', {
                method: 'POST',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify(payload)
            });
            if (!response.ok) {
                notice.textContent = 'Check the selected provider credentials and template, then try again.';
                return;
            }
            const result = await response.json();
            notice.textContent = result.mock
                ? 'Mock validation passed. No provider was contacted.'
                : 'Provider validation passed. No message was sent.';
        } catch {
            notice.textContent = 'Could not run the connection check.';
        } finally {
            setBusy(false);
        }
    });

    form.addEventListener('submit', async event => {
        event.preventDefault();
        const isEnabled = enabled.value === 'true';
        const changes = providerChanges();
        notice.textContent = '';
        setBusy(true);
        try {
            const response = await fetch(endpoint, {
                method: 'PUT',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({
                    enabled: isEnabled,
                    provider: isEnabled ? provider.value : savedProvider,
                    credentials: changes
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
            setBusy(false);
        }
    });

    load().catch(() => {
        if (sessionStorage.getItem('userRole') !== 'SUPER_ADMIN') return;
        panel.hidden = false;
        button.disabled = true;
        notice.textContent = 'Could not load settings.';
    });
})();
