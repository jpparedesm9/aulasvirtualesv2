'use client';
import { Check, ChevronDown, Flag } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Button } from '@/components/ui';
import { cn } from '@/lib/utils/cn';

export interface NavItem { position: number; number: number; answered: boolean; flagged: boolean; /** En la página que se ve. */ current: boolean }

const ICON = { 'aria-hidden': true, strokeWidth: 2 } as const;

/**
 * Panel de navegación del intento: una casilla por pregunta con su estado dicho en texto («respondida», «sin responder», «marcada»),
 * además del relleno y los iconos, y «Terminar intento». En pantallas estrechas se pliega tras un botón (el contador ya va fijo arriba).
 */
export function NavPanel({ items, onGo, onFinish, finishDisabled }: { items: NavItem[]; onGo: (position: number) => void; onFinish: () => void; finishDisabled?: boolean }) {
  const t = useTranslations('quiz.attempt');
  const tn = useTranslations('quiz.attempt.nav');
  const id = useId();
  const [open, setOpen] = useState(false);
  const answered = items.filter((i) => i.answered).length;
  return (
    <div className="grid gap-3">
      <Button variant="secondary" className="w-full justify-between lg:hidden" aria-expanded={open} aria-controls={`${id}-panel`} onClick={() => setOpen((o) => !o)}
        trailing={<ChevronDown {...ICON} className={cn('size-icon transition-transform duration-150', open && 'rotate-180')} />}>
        {tn('toggle', { answered, total: items.length })}
      </Button>
      <div id={`${id}-panel`} className={cn('gap-5 rounded-lg border border-border-subtle bg-bg-surface p-5', open ? 'grid' : 'hidden lg:grid')}>
        <nav aria-label={tn('label')}>
          <ul className="grid grid-cols-[repeat(auto-fill,minmax(2.75rem,1fr))] gap-2">
            {items.map((item) => (
              <li key={item.position}>
                {/* El nombre dice el estado en texto y contiene el número visible (WCAG 2.5.3). */}
                <button type="button" onClick={() => onGo(item.position)} aria-current={item.current ? 'true' : undefined}
                  aria-label={`${tn('question')} ${item.number}: ${tn(item.answered ? 'answered' : 'unanswered')}${item.flagged ? `, ${tn('flagged')}` : ''}`}
                  className={cn(
                    'relative flex h-11 w-full items-center justify-center rounded-md border text-sm font-semibold tabular-nums transition-colors duration-150 focus-visible:focus-ring',
                    item.answered ? 'border-accent bg-accent-soft text-fg-primary' : 'border-border-default bg-bg-surface text-fg-muted hover:border-border-strong',
                    item.current && 'ring-2 ring-inset ring-accent',
                  )}>
                  {item.number}
                  {item.answered ? <Check {...ICON} className="absolute bottom-0.5 left-0.5 size-3 text-accent" /> : null}
                  {item.flagged ? <Flag {...ICON} className="absolute right-0.5 top-0.5 size-3 fill-current text-status-warning-fg" /> : null}
                </button>
              </li>
            ))}
          </ul>
        </nav>
        <ul aria-hidden className="grid gap-1 text-xs text-fg-muted">
          <li className="flex items-center gap-2"><span className="flex size-4 items-center justify-center rounded-xs border border-accent bg-accent-soft"><Check {...ICON} className="size-3 text-accent" /></span>{tn('legendAnswered')}</li>
          <li className="flex items-center gap-2"><span className="size-4 rounded-xs border border-border-default" />{tn('legendUnanswered')}</li>
          <li className="flex items-center gap-2"><Flag {...ICON} className="size-4 fill-current text-status-warning-fg" />{tn('legendFlagged')}</li>
        </ul>
        <Button variant="secondary" onClick={onFinish} disabled={finishDisabled}>{t('finish')}</Button>
      </div>
    </div>
  );
}
