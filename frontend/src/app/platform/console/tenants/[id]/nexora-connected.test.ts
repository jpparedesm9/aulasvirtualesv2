import type { NexoraSettings } from '@/lib/api/types';
import { nexoraConnected } from './nexora-connected';

const settings = (over: Partial<NexoraSettings>): NexoraSettings => ({
  configured: true, apiKeySet: true, baseUrl: '', webhookUrl: 'https://api.example/api/webhooks/nexora', connected: true, provider: 'REALTIMEKIT', ...over,
});

describe('nexoraConnected', () => {
  it('needs the key and «Conectar» (the webhook secret), not just the key', () => {
    expect(nexoraConnected(settings({}))).toBe(true);
    expect(nexoraConnected(settings({ connected: false }))).toBe(false);
    expect(nexoraConnected(settings({ configured: false }))).toBe(false);
  });

  it('treats settings that failed to load as not connected', () => {
    expect(nexoraConnected(null)).toBe(false);
  });
});
