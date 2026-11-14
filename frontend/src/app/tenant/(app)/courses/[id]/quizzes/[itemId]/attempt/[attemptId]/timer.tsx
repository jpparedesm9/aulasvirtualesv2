'use client';
import { Clock } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState } from 'react';
import { cn } from '@/lib/utils/cn';

const FIVE_MINUTES = 5 * 60_000;
const ONE_MINUTE = 60_000;

/** Tiempo restante en `h:mm:ss` o `mm:ss`, redondeado hacia arriba (con medio segundo por delante se ve 00:01, no 00:00). */
export function formatRemaining(ms: number): string {
  const total = Math.max(0, Math.ceil(ms / 1000));
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const pad = (n: number) => String(n).padStart(2, '0');
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
}

/** 0 sin aviso; 1 a 5 minutos o menos; 2 a 1 minuto o menos. */
const levelOf = (ms: number) => (ms <= ONE_MINUTE ? 2 : ms <= FIVE_MINUTES ? 1 : 0);

/**
 * El contador del intento. La hora la da el servidor: al montarse se toma la diferencia `serverNow − Date.now()` y el tiempo restante es
 * `deadlineAt − (Date.now() + diferencia)`, así que un reloj del dispositivo adelantado o atrasado no cambia lo que se ve. A los 5 minutos
 * y a 1 minuto lo anuncia una región `aria-live="polite"` que siempre está montada (solo cambia su texto); a 0 llama a `onExpire` una vez.
 */
export function Timer({ deadlineAt, serverNow, onExpire }: { deadlineAt: string; serverNow: string; onExpire: () => void }) {
  const t = useTranslations('quiz.attempt.timer');
  const labelId = useId();
  const [offset] = useState(() => Date.parse(serverNow) - Date.now());
  const deadline = Date.parse(deadlineAt);
  const [remaining, setRemaining] = useState(() => deadline - (Date.now() + offset));
  // Solo se anuncian los umbrales que se cruzan con la pantalla abierta (al cargar ya se ve el tiempo).
  const announced = useRef(levelOf(remaining));
  const [announcement, setAnnouncement] = useState('');
  const expired = useRef(false);
  const expire = useRef(onExpire);
  useEffect(() => { expire.current = onExpire; }, [onExpire]);

  useEffect(() => {
    const update = () => {
      const left = deadline - (Date.now() + offset);
      setRemaining(left);
      const level = levelOf(left);
      if (left > 0 && level > announced.current) {
        announced.current = level;
        setAnnouncement(t(level === 2 ? 'oneMinute' : 'fiveMinutes'));
      }
      if (left <= 0 && !expired.current) {
        expired.current = true;
        expire.current();
      }
    };
    update();
    const id = setInterval(update, 1000);
    return () => clearInterval(id);
  }, [deadline, offset, t]);

  const urgent = remaining <= FIVE_MINUTES;
  return (
    <div className="flex items-center gap-3">
      <Clock aria-hidden strokeWidth={1.75} className={cn('size-icon', urgent ? 'text-status-danger-fg' : 'text-fg-muted')} />
      <span id={labelId} className="sr-only">{t('label')}</span>
      <span role="timer" aria-labelledby={labelId} className={cn('font-semibold tabular-nums', urgent ? 'text-status-danger-fg' : 'text-fg-primary')}>{formatRemaining(remaining)}</span>
      <span data-testid="timer-announcement" aria-live="polite" aria-atomic="true" className="sr-only">{announcement}</span>
    </div>
  );
}
