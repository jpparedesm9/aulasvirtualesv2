import { getTranslations } from 'next-intl/server';
import type { DirectoryItem } from '@/lib/landing/directory';
import { initials } from '@/lib/landing/slug';
import { cn } from '@/lib/utils/cn';

const MAX = 8;
/** En pantallas pequeñas la franja se acorta a las primeras cuatro para que no se vuelva una lista. */
const MOBILE_MAX = 4;
/** Con menos de tres instituciones la franja parecería inventada: se oculta y el directorio habla por sí solo. */
const MIN = 3;

/** Franja de prueba bajo el hero: las instituciones públicas del directorio (logo o monograma y nombre) con enlace al directorio completo. */
export async function ProofStrip({ items }: { items: DirectoryItem[] }) {
  if (items.length < MIN) return null;
  const t = await getTranslations('landing');
  const shown = items.slice(0, MAX);
  return (
    <div className="flex flex-wrap items-center gap-x-8 gap-y-5">
      <p className="text-sm text-fg-muted">{t('proofTitle')}</p>
      <ul className="flex flex-wrap items-center gap-x-7 gap-y-4">
        {shown.map((i, n) => (
          <li key={i.hostname}>
            <a href={`https://${i.hostname}`} rel="noopener" className={cn('flex items-center gap-4 min-h-control-lg rounded-sm text-sm font-medium text-fg-primary hover:text-fg-link focus-visible:focus-ring', n >= MOBILE_MAX && 'max-sm:hidden')}>
              {i.logoUrl ? (
                <img src={i.logoUrl} alt="" loading="lazy" className="size-icon-lg rounded-sm object-contain" />
              ) : (
                <span aria-hidden className="grid size-7 place-items-center rounded-sm bg-fill-subtle text-2xs font-semibold text-fg-muted">{initials(i.name)}</span>
              )}
              {i.name}
            </a>
          </li>
        ))}
      </ul>
      {items.length > shown.length ? (
        <a href="#instituciones" className="inline-flex min-h-control-lg items-center rounded-sm text-sm font-medium text-fg-link underline-offset-4 hover:underline focus-visible:focus-ring">{t('proofAll', { count: items.length })}</a>
      ) : null}
    </div>
  );
}
