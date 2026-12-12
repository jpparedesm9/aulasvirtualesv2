import type { AbstractIntlMessages } from 'next-intl';

/**
 * Message zones (ADR-0128). The whole translation catalogue (over 300 KB) used to travel in the HTML of every page; now each zone sends
 * the browser only the namespaces its client components use. A zone is a `src/app` directory with a `layout.tsx` that wraps what it
 * returns in `<ZoneMessages>` with the zone's key; the root passes them to `<Providers>` in `app/layout.tsx`.
 *
 * Each zone lists only what it ADDS to the zones that contain it: the browser merges the messages of the chain (`ZoneMessagesClient`).
 * Server components do not depend on this: they translate with the full catalogue.
 *
 * Do not edit by eye. `src/i18n/zones.test.ts` computes the lists from the code and fails if they do not match: when a client component
 * uses a new namespace, the test shows the expected list and it is copied here. For a new zone (a directory whose translations must not
 * load on the other pages): add it here with `namespaces: []`, create its `layout.tsx` and copy the list.
 */
interface ZoneDef { dir: string; namespaces: readonly string[] }

export const ZONES = {
  root: { dir: 'app', namespaces: ['common', 'errors'] },
  platform: { dir: 'app/platform', namespaces: ['auth', 'landing', 'register'] },
  console: {
    dir: 'app/platform/console',
    namespaces: [
      'design', 'nav', 'platform', 'platformAi', 'platformAudit', 'platformBilling', 'platformDesigner', 'platformDocuments', 'platformMail', 'platformMaintenance', 'platformNexora',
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
      'assignment', 'billing', 'calendar', 'certificates', 'community', 'designer', 'enrol', 'gamification', 'gradebook', 'groups', 'material', 'quiz',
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
