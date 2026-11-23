import type { AbstractIntlMessages } from 'next-intl';

/**
 * Zonas de mensajes (ADR-0128). El catálogo de traducciones entero (más de 300 KB) viajaba en el HTML de cada página; ahora cada zona
 * envía al navegador solo los espacios de nombres que usan sus componentes de cliente. Una zona es un directorio de `src/app` con un
 * `layout.tsx` que envuelve lo que devuelve en `<ZoneMessages>` con la clave de la zona; la raíz los pasa a `<Providers>` en `app/layout.tsx`.
 *
 * Cada zona lista solo lo que AÑADE a las zonas que la contienen: el navegador une los mensajes de la cadena (`ZoneMessagesClient`).
 * Los componentes de servidor no dependen de esto: traducen con el catálogo completo.
 *
 * No se edita a ojo. `src/i18n/zones.test.ts` calcula las listas a partir del código y falla si no coinciden: al usar un espacio de
 * nombres nuevo en un componente de cliente, la prueba muestra la lista esperada y se copia aquí. Para una zona nueva (un directorio
 * cuyas traducciones no deben cargar las demás páginas): añadirla aquí con `namespaces: []`, crear su `layout.tsx` y copiar la lista.
 */
interface ZoneDef { dir: string; namespaces: readonly string[] }

export const ZONES = {
  root: { dir: 'app', namespaces: ['common', 'errors'] },
  platform: { dir: 'app/platform', namespaces: ['auth', 'landing', 'register'] },
  console: {
    dir: 'app/platform/console',
    namespaces: [
      'design', 'nav', 'platform', 'platformAi', 'platformAudit', 'platformBilling', 'platformBunny', 'platformMail', 'platformMaintenance',
      'platformPagoPlux', 'platformPagoPluxInbox', 'platformPayPal', 'platformPendingCancellations', 'platformQuota', 'platformRealtimeKit',
      'platformSso', 'platformStorage', 'platformVideo', 'platformVideoService', 'platformWithdrawals',
    ],
  },
  tenant: { dir: 'app/tenant', namespaces: ['auth', 'billingProfiles', 'meet', 'pagar', 'site'] },
  verify: { dir: 'app/tenant/verificar', namespaces: ['certificates'] },
  join: { dir: 'app/tenant/unirse', namespaces: ['membership'] },
  home: { dir: 'app/tenant/(home)', namespaces: ['home', 'nav', 'notifications'] },
  app: { dir: 'app/tenant/(app)', namespaces: ['courses', 'design', 'nav', 'notifications', 'periods'] },
  admin: {
    dir: 'app/tenant/(app)/admin',
    namespaces: ['admin', 'backups', 'categories', 'certificates', 'cohorts', 'coursesAdmin', 'gradebook', 'membership', 'profile', 'userImport'],
  },
  calendar: { dir: 'app/tenant/(app)/calendar', namespaces: ['calendar', 'community', 'material', 'units', 'videoKnowledge'] },
  profile: { dir: 'app/tenant/(app)/profile', namespaces: ['certificates', 'gamification', 'gradebook', 'membership', 'profile'] },
  course: {
    dir: 'app/tenant/(app)/courses/[id]',
    namespaces: [
      'assignment', 'billing', 'calendar', 'certificates', 'community', 'enrol', 'gamification', 'gradebook', 'groups', 'material', 'quiz',
      'scorm', 'units', 'videoComments', 'videoKnowledge',
    ],
  },
} as const satisfies Record<string, ZoneDef>;

export type ZoneKey = keyof typeof ZONES;

export function pickNamespaces(messages: AbstractIntlMessages, namespaces: readonly string[]): AbstractIntlMessages {
  const picked: AbstractIntlMessages = {};
  for (const ns of namespaces) {
    const value = messages[ns];
    if (value !== undefined) picked[ns] = value;
  }
  return picked;
}

export function zoneMessages(messages: AbstractIntlMessages, zone: ZoneKey): AbstractIntlMessages {
  return pickNamespaces(messages, ZONES[zone].namespaces);
}
