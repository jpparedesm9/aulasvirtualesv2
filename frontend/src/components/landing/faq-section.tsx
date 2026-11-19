import { ChevronDown } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { H2, SECTION, WRAP } from './tokens';

export interface FaqAnswers {
  /** Respuesta ya compuesta (con los datos reales de los planes cuando los hay) a cada pregunta, en orden. */
  items: { q: string; a: string }[];
}

/**
 * Preguntas frecuentes: la única sección de dudas de la página (reúne las de precios y las generales). Acordeón con `<details>`: se
 * maneja con teclado de serie, el título y el cuerpo van enlazados por semántica nativa y la animación de apertura respeta el movimiento
 * reducido (regla global y `.av-faq`). Las respuestas son políticas verificadas del producto; la composición con datos de planes la hace
 * `LandingPage` (`buildFaq`), porque depende de los planes públicos.
 */
export function FaqSection({ items }: FaqAnswers) {
  const t = useTranslations('landing');
  return (
    <section id="preguntas" aria-labelledby="faq-title" className={`scroll-mt-16 ${SECTION}`}>
      <div className={`${WRAP} grid gap-9 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)] lg:gap-13`}>
        <h2 id="faq-title" className={`${H2} max-w-md`}>{t('faqTitle')}</h2>
        <div>
          {items.map((it) => (
            <details key={it.q} className="av-faq group border-t border-border-default last:border-b">
              <summary className="flex min-h-12 cursor-pointer list-none items-center justify-between gap-6 rounded-sm py-4 text-base font-medium text-fg-primary focus-visible:focus-ring [&::-webkit-details-marker]:hidden">
                <span className="text-balance">{it.q}</span>
                <ChevronDown aria-hidden className="size-icon-lg shrink-0 text-fg-muted transition-transform duration-200 ease-out group-open:rotate-180" />
              </summary>
              <p className="max-w-[64ch] pb-5 text-base leading-relaxed text-fg-muted text-pretty">{it.a}</p>
            </details>
          ))}
        </div>
      </div>
    </section>
  );
}
