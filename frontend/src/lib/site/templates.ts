import type { LocalizedText, SiteBlock, SiteContent, SiteIcon } from './types';

export const TEMPLATE_IDS = ['institucion-educativa', 'academia-de-cursos', 'minima'] as const;
export type TemplateId = (typeof TEMPLATE_IDS)[number];

export interface TemplateOptions {
  defaultLocale: string;
  locales: readonly string[];
  tenantName: string;
  /** Título neutro (ya traducido) para cuando el nombre queda en blanco tras sanearlo. */
  fallbackName?: string;
}

/** Texto en español e inglés; el resto de idiomas no tiene plantilla propia. */
type Pair = { es: string; en: string };

const INVISIBLE = /[\u0000-\u001F\u007F-\u009F­؜᠎​-‏‪-‮⁠-⁯﻿￹-￻\u{E0000}-\u{E007F}]/gu;
const LONE_SURROGATE = /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/g;
const cut = (text: string, max: number) => Array.from(text).slice(0, max).join('').trim();
/** Una línea, sin caracteres de control, invisibles ni de dirección (suplantación visual) y sin sustitutos sueltos. */
const clean = (name: string) => name.replace(/\s+/g, ' ').replace(INVISIBLE, '').replace(LONE_SURROGATE, '').replace(/\s+/g, ' ').trim();
/** Nombre dentro de un texto Markdown: sin marcas de lista/cita/título al principio ni caracteres que abren enlaces, HTML o énfasis (el renderizador no interpreta escapes con barra). */
const markdownName = (name: string) => cut(clean(name).replace(/[<>[\]*_`\\]/g, '').replace(/^(?:(?:[-+>#]|\d+[.)])\s*)+/, ''), 120);

const randomId = () => {
  const bytes = new Uint8Array(4);
  crypto.getRandomValues(bytes);
  return 'b_' + Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
};

/**
 * Plantillas de arranque (sin imágenes, que necesitan subida, ni cursos destacados, que necesitan ids). Cada texto sale en los idiomas de la
 * institución que tienen traducción (es/en) y SIEMPRE en el idioma por defecto (en inglés si no es ninguno de los dos); nunca en idiomas
 * que la institución no admite. Los ids de bloque son nuevos en cada llamada (`idFactory` permite fijarlos en pruebas).
 */
export function buildTemplate(id: TemplateId, { defaultLocale, locales, tenantName: rawName, fallbackName = 'Our institution' }: TemplateOptions, idFactory: () => string = randomId): SiteContent {
  const tenantName = clean(rawName) || clean(fallbackName) || 'Our institution';
  const mdName = markdownName(tenantName) || markdownName(fallbackName) || 'Our institution';
  const wanted = new Set<string>(locales);
  wanted.add(defaultLocale);
  const text = (p: Pair): LocalizedText => {
    const out: LocalizedText = {};
    for (const l of wanted) {
      if (l === 'es') out.es = p.es;
      else if (l === 'en') out.en = p.en;
      else if (l === defaultLocale) out[l] = p.en;
    }
    return out;
  };
  const name = (): LocalizedText => text({ es: cut(tenantName, 200), en: cut(tenantName, 200) });
  const used = new Set<string>();
  const fresh = () => {
    for (;;) {
      const candidate = idFactory();
      if (!used.has(candidate)) { used.add(candidate); return candidate; }
    }
  };

  const hero = (subtitle: Pair, button: Pair): SiteBlock => ({
    id: fresh(), type: 'hero',
    props: { title: name(), subtitle: text(subtitle), align: 'center', primaryButton: { label: text(button), href: '/login' } },
  });
  const feature = (icon: SiteIcon, title: Pair, body: Pair) => ({ icon, title: text(title), text: text(body) });
  const features = (columns: ReturnType<typeof feature>[]): SiteBlock => ({ id: fresh(), type: 'features', props: { columns } });
  const loginCard = (title: Pair): SiteBlock => ({ id: fresh(), type: 'loginCard', props: { title: text(title) } });
  const cta = (title: Pair, body: Pair, button: Pair): SiteBlock => ({
    id: fresh(), type: 'cta', props: { title: text(title), text: text(body), button: { label: text(button), href: '/login' } },
  });
  const footer = (): SiteBlock => ({
    id: fresh(), type: 'footer',
    props: {
      text: text({ es: `© ${cut(tenantName, 120)}. Todos los derechos reservados.`, en: `© ${cut(tenantName, 120)}. All rights reserved.` }),
      links: [{ label: text({ es: 'Iniciar sesión', en: 'Sign in' }), href: '/login' }],
    },
  });

  const blocks: Record<TemplateId, () => SiteBlock[]> = {
    'institucion-educativa': () => [
      hero({ es: 'Aprende con nuestros docentes, a tu ritmo y desde cualquier lugar.', en: 'Learn with our teachers, at your own pace and from anywhere.' }, { es: 'Ingresar al aula', en: 'Enter the classroom' }),
      features([
        feature('graduation-cap', { es: 'Docentes expertos', en: 'Expert teachers' }, { es: 'Acompañamiento cercano en cada asignatura.', en: 'Close support in every subject.' }),
        feature('laptop', { es: 'Aprende donde quieras', en: 'Learn anywhere' }, { es: 'Accede a tus clases desde el ordenador o el móvil.', en: 'Access your classes from your computer or phone.' }),
        feature('award', { es: 'Resultados reconocidos', en: 'Recognised results' }, { es: 'Evaluaciones claras y certificados al terminar.', en: 'Clear assessments and certificates on completion.' }),
      ]),
      {
        id: fresh(), type: 'richText',
        props: {
          markdown: text({
            es: `**Quiénes somos**\n\n${mdName} es una institución educativa comprometida con la formación de sus estudiantes. Cuenta aquí tu historia, tu misión y tus valores.`,
            en: `**About us**\n\n${mdName} is an educational institution committed to its students. Tell your story, your mission and your values here.`,
          }),
        },
      },
      {
        id: fresh(), type: 'faq',
        props: {
          items: [
            { question: text({ es: '¿Cómo ingreso al aula virtual?', en: 'How do I access the virtual classroom?' }), answer: text({ es: 'Pulsa «Iniciar sesión» e introduce tus datos de acceso.', en: 'Select “Sign in” and enter your credentials.' }) },
            { question: text({ es: '¿Qué hago si olvidé mi contraseña?', en: 'What if I forgot my password?' }), answer: text({ es: 'Usa el enlace de recuperación de la pantalla de acceso.', en: 'Use the recovery link on the sign-in page.' }) },
            { question: text({ es: '¿Dónde pido ayuda?', en: 'Where can I get help?' }), answer: text({ es: 'Escríbenos desde los datos de contacto al final de la página.', en: 'Write to us using the contact details at the bottom of the page.' }) },
          ],
        },
      },
      cta({ es: 'Empieza hoy', en: 'Start today' }, { es: 'Entra con tu cuenta y continúa tus cursos.', en: 'Sign in with your account and pick up your courses.' }, { es: 'Iniciar sesión', en: 'Sign in' }),
      footer(),
    ],
    'academia-de-cursos': () => [
      hero({ es: 'Cursos prácticos para avanzar en tu carrera.', en: 'Practical courses to move your career forward.' }, { es: 'Ver mis cursos', en: 'See my courses' }),
      features([
        feature('book-open', { es: 'Contenido práctico', en: 'Practical content' }, { es: 'Lecciones breves y ejercicios aplicados.', en: 'Short lessons and hands-on exercises.' }),
        feature('clock', { es: 'A tu ritmo', en: 'At your pace' }, { es: 'Sin horarios fijos: estudia cuando puedas.', en: 'No fixed schedule: study when you can.' }),
        feature('users', { es: 'Comunidad', en: 'Community' }, { es: 'Aprende junto a otros estudiantes.', en: 'Learn alongside other students.' }),
        feature('award', { es: 'Certificado', en: 'Certificate' }, { es: 'Recibe un certificado al completar cada curso.', en: 'Get a certificate when you complete each course.' }),
      ]),
      { id: fresh(), type: 'announcement', props: { tone: 'info', text: text({ es: 'Nuevos cursos disponibles este mes.', en: 'New courses available this month.' }) } },
      loginCard({ es: 'Accede a tu cuenta', en: 'Sign in to your account' }),
      cta({ es: '¿Listo para aprender?', en: 'Ready to learn?' }, { es: 'Entra y retoma donde lo dejaste.', en: 'Sign in and pick up where you left off.' }, { es: 'Iniciar sesión', en: 'Sign in' }),
      footer(),
    ],
    minima: () => [
      hero({ es: 'Bienvenido al aula virtual.', en: 'Welcome to the virtual classroom.' }, { es: 'Iniciar sesión', en: 'Sign in' }),
      loginCard({ es: 'Accede a tu cuenta', en: 'Sign in to your account' }),
      footer(),
    ],
  };
  return { schemaVersion: 1, blocks: blocks[id]() };
}
