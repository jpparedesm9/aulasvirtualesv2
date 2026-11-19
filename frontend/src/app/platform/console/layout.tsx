import type { ReactNode } from 'react';
import { cookies, headers } from 'next/headers';
import { redirect } from 'next/navigation';
import { PlatformShell } from '@/components/app/platform-shell';
import { ZoneMessages } from '@/components/app/zone-messages';
import { COOKIE } from '@/lib/auth/cookies';
import { requireSession } from '@/lib/auth/server';
import { isLocale } from '@/lib/i18n/locale';

export default async function ConsoleLayout({ children }: { children: ReactNode }) {
  const h = await headers();
  const path = h.get('x-pathname') ?? '/console';
  const { me } = await requireSession(path);
  if (me.kind !== 'PLATFORM') redirect(`/login?next=${encodeURIComponent(path)}`);
  // Vista previa de la galería (iframe): solo contenido, sin shell. Únicamente en /console/design: en cualquier otra ruta `?preview=1` se ignora.
  if (h.get('x-preview') === '1' && /^\/console\/design(\/|\?|$)/.test(path)) return <ZoneMessages zone="console">{children}</ZoneMessages>;
  const hasLocaleCookie = Boolean((await cookies()).get(COOKIE.locale)?.value);
  return <ZoneMessages zone="console"><PlatformShell me={me} initialLocale={!hasLocaleCookie && isLocale(me.locale) ? me.locale : undefined}>{children}</PlatformShell></ZoneMessages>;
}
