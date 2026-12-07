import type { NexoraSettings } from '@/lib/api/types';

/**
 * Function: nexoraConnected
 * Whether an institution may start relying on Nexora: the platform has the key AND «Conectar» was pressed (the webhook secret is stored).
 * With the key alone no webhook would arrive, so the backend refuses to assign it (409); settings that failed to load count as not connected.
 *
 * Parameters:
 * settings - `GET /api/platform/settings/nexora`, or null if it failed.
 *
 * Returns:
 * True when Nexora is configured and connected.
 */
export function nexoraConnected(settings: NexoraSettings | null): boolean {
  return !!settings && settings.configured && settings.connected;
}
