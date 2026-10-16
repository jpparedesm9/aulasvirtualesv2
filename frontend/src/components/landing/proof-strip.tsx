import { getTranslations } from 'next-intl/server';
import type { DirectoryItem } from '@/lib/landing/directory';
import { initials } from '@/lib/landing/slug';
import { cn } from '@/lib/utils/cn';

const MAX = 8;
/** En pantallas pequeñas la franja se acorta a las primeras cuatro para que no se vuelva una lista. */
const MOBILE_MAX = 4;
const TONES = ['iris', 'leaf', 'coral', 'sky'] as const;

/** Franja de prueba bajo el hero: las instituciones públicas del directorio (logo o monograma y nombre) con enlace al directorio completo. */
export async function ProofStrip({ items }: { items: DirectoryItem[] }) {
  if (items.length === 0) return null;
  const t = await getTranslations('landing');
  const shown = items.slice(0, MAX);
  return (
    <div className="flex flex-wrap items-center gap-x-8 gap-y-5">
      <p className="text-sm text-fg-muted">{t('proofTitle')}</p>
      <ul className="flex flex-wrap items-center gap-x-7 gap-y-4">
        {shown.map((i, n) => (
          <li key={i.hostname}>
            <a href={`https://${i.hostname}`} rel="noopener" className={cn('flex items-center gap-4 rounded-sm text-sm font-medium text-fg-primary hover:text-fg-link focus-visible:focus-ring', n >= MOBILE_MAX && 'max-sm:hidden')}>
              {i.logoUrl ? (
                <img src={i.logoUrl} alt="" loading="lazy" className="size-icon-lg rounded-sm object-contain" />
              ) : (
                <span aria-hidden data-brand={TONES[n % TONES.length]} className="grid size-7 place-items-center rounded-sm bg-accent-soft text-2xs font-semibold text-accent">{initials(i.name)}</span>
              )}
              {i.name}
            </a>
          </li>
        ))}
      </ul>
      {items.length > shown.length ? (
        <a href="#instituciones" className="rounded-sm text-sm font-medium text-fg-link underline-offset-4 hover:underline focus-visible:focus-ring">{t('proofAll', { count: items.length })}</a>
      ) : null}
    </div>
  );
}
