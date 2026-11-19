import type { ReactNode } from 'react';
import { getMessages } from 'next-intl/server';
import { zoneMessages, type ZoneKey } from '@/i18n/zones';
import { ZoneMessagesClient } from './zone-messages-client';

/**
 * Envía al navegador las traducciones de una zona (ADR-0128). Va en el `layout.tsx` del directorio de la zona, envolviendo todo lo que
 * devuelve. Qué espacios de nombres lleva cada zona está en `src/i18n/zones.ts` y lo vigila `src/i18n/zones.test.ts`.
 */
export async function ZoneMessages({ zone, children }: { zone: Exclude<ZoneKey, 'root'>; children: ReactNode }) {
  return <ZoneMessagesClient messages={zoneMessages(await getMessages(), zone)}>{children}</ZoneMessagesClient>;
}
