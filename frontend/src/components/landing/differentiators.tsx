import { useTranslations } from 'next-intl';
import { cn } from '@/lib/utils/cn';
import { BODY, H2, SECTION, SECTION_TIGHT, WRAP } from './tokens';

/**
 * Diferenciadores: cuatro beneficios en una franja compacta y tipográfica, sin tarjetas ni iconos genéricos (regla superior de marca, titular
 * y una frase). Cada uno enlaza con la sección que lo desarrolla más abajo, para que quien solo mire esta franja entienda la propuesta.
 */
export function Differentiators() {
  const t = useTranslations('landing');
  const items = [
    { title: t('d1Title'), body: t('d1Body'), href: '#funciones' },
    { title: t('d2Title'), body: t('d2Body'), href: '#funciones' },
    { title: t('d3Title'), body: t('d3Body'), href: '#ia' },
    { title: t('d4Title'), body: t('d4Body'), href: '#seguridad' },
  ];
  return (
    <section aria-labelledby="dif-title" className={cn('border-b border-border-subtle bg-bg-surface', SECTION_TIGHT)}>
      <div className={WRAP}>
        <h2 id="dif-title" className="sr-only">{t('difLabel')}</h2>
        <ul className="grid gap-x-9 gap-y-9 sm:grid-cols-2 lg:grid-cols-4">
          {items.map(({ title, body, href }) => (
            <li key={title} className="grid content-start gap-3 border-t-2 border-forest-600 pt-5">
              <h3 className="font-display text-xl font-semibold leading-snug tracking-tight text-fg-primary text-balance">
                <a href={href} className="block rounded-sm py-1 hover:underline hover:underline-offset-4 focus-visible:focus-ring">{title}</a>
              </h3>
              <p className="text-sm leading-relaxed text-fg-muted text-pretty">{body}</p>
            </li>
          ))}
        </ul>
      </div>
    </section>
  );
}

/** «Cómo funciona»: tres pasos sobre una línea de progresión sencilla; los tiempos son órdenes de magnitud, no promesas. */
export function HowItWorks() {
  const t = useTranslations('landing');
  const steps = [
    { n: 1, time: t('step1Time'), title: t('step1Title'), body: t('step1Body') },
    { n: 2, time: t('step2Time'), title: t('step2Title'), body: t('step2Body') },
    { n: 3, time: t('step3Time'), title: t('step3Title'), body: t('step3Body') },
  ];
  return (
    <section id="como-funciona" aria-labelledby="how-title" className={cn('scroll-mt-16', SECTION)}>
      <div className={`${WRAP} grid gap-9`}>
        <div className="grid max-w-2xl gap-4">
          <h2 id="how-title" className={H2}>{t('howTitle')}</h2>
          <p className={BODY}>{t('howText')}</p>
        </div>
        <ol className="grid gap-x-8 gap-y-8 md:grid-cols-3">
          {steps.map((s, i) => (
            <li key={s.n} className="relative grid content-start gap-3 pt-7">
              {/* Línea de progresión: la regla une cada punto con el siguiente; el último termina en un tramo corto. */}
              <span aria-hidden className={cn('absolute left-0 top-2 h-px bg-border-strong', i === steps.length - 1 ? 'w-6' : 'right-0 md:-right-8')} />
              <span aria-hidden className="absolute left-0 top-0 size-4 rounded-full bg-forest-600 ring-4 ring-bg-app" />
              <p className="flex items-baseline gap-4">
                <span className="font-display text-2xl font-semibold leading-none tracking-tighter text-fg-primary">{s.time}</span>
                <span className="text-sm text-fg-muted">{t('stepLabel', { n: s.n })}</span>
              </p>
              <h3 className="text-lg font-semibold tracking-tight text-fg-primary text-balance">{s.title}</h3>
              <p className="max-w-[40ch] text-base leading-relaxed text-fg-muted text-pretty">{s.body}</p>
            </li>
          ))}
        </ol>
      </div>
    </section>
  );
}
