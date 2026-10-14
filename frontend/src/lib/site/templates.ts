import type { SiteStyle } from './styles';
import type { LocalizedText, SiteBlock, SiteContent, SiteIcon } from './types';

export const TEMPLATE_IDS = ['portada-completa', 'institucion-educativa', 'academia-de-cursos', 'minima'] as const;
export type TemplateId = (typeof TEMPLATE_IDS)[number];

export interface TemplateOptions {
  defaultLocale: string;
  locales: readonly string[];
  tenantName: string;
  /** Título neutro (ya traducido) para cuando el nombre queda en blanco tras sanearlo. */
  fallbackName?: string;
  /** Estilo del tema: la portada completa cambia el orden de las secciones y la alineación del héroe según el tema. */
  style?: SiteStyle;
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
export function buildTemplate(id: TemplateId, { defaultLocale, locales, tenantName: rawName, fallbackName = 'Our institution', style = 'aulas' }: TemplateOptions, idFactory: () => string = randomId): SiteContent {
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

  // ---- Portada completa: textos de ejemplo pensados para editarse, imágenes a cargo del arte del tema (sin subir nada).
  // El bloque de programas lleva un id fijo para que el héroe y el pie enlacen a su sección (ancla `s-<id>` del renderizador).
  used.add('programas');
  type Part = 'hero' | 'stats' | 'programs' | 'split' | 'features' | 'testimonials' | 'faq' | 'cta' | 'footer';
  const showcase: Record<Part, () => SiteBlock> = {
    hero: () => ({
      id: fresh(), type: 'hero',
      props: {
        title: name(),
        subtitle: text({
          es: 'Formación virtual con acompañamiento docente: clases en vivo, materiales siempre disponibles y certificados al terminar.',
          en: 'Online learning with real teachers: live classes, materials available any time and a certificate when you finish.',
        }),
        align: style === 'campus' ? 'center' : 'left',
        primaryButton: { label: text({ es: 'Ingresar al aula', en: 'Enter the classroom' }), href: '/login' },
        secondaryButton: { label: text({ es: 'Conocer los programas', en: 'Explore programs' }), href: '/#s-programas' },
      },
    }),
    stats: () => ({
      id: fresh(), type: 'stats',
      props: {
        items: [
          { value: text({ es: '15', en: '15' }), label: text({ es: 'años formando profesionales', en: 'years of teaching' }) },
          { value: text({ es: '+2.500', en: '2,500+' }), label: text({ es: 'estudiantes en el aula', en: 'students online' }) },
          { value: text({ es: '40', en: '40' }), label: text({ es: 'cursos y programas', en: 'courses and programs' }) },
          { value: text({ es: '96 %', en: '96%' }), label: text({ es: 'recomendaría estudiar aquí', en: 'would recommend us' }) },
        ],
      },
    }),
    programs: () => ({
      id: 'programas', type: 'programs',
      props: {
        title: text({ es: 'Programas', en: 'Programs' }),
        text: text({ es: 'Elige un camino y avanza a tu ritmo, con docentes que te acompañan en cada módulo.', en: 'Pick a path and move at your own pace, with teachers who support you through every module.' }),
        items: [
          {
            title: text({ es: 'Tecnología y datos', en: 'Technology and data' }), tag: text({ es: 'Virtual', en: 'Online' }),
            text: text({ es: 'Programación, análisis de datos y herramientas digitales para el trabajo de hoy.', en: 'Programming, data analysis and digital tools for today’s work.' }),
            link: { label: text({ es: 'Ver el programa', en: 'See the program' }), href: '/login' },
          },
          {
            title: text({ es: 'Gestión y negocios', en: 'Business and management' }), tag: text({ es: 'Semipresencial', en: 'Blended' }),
            text: text({ es: 'Liderazgo, finanzas y emprendimiento con casos reales de la región.', en: 'Leadership, finance and entrepreneurship with real local cases.' }),
            link: { label: text({ es: 'Ver el programa', en: 'See the program' }), href: '/login' },
          },
          {
            title: text({ es: 'Educación y humanidades', en: 'Education and humanities' }), tag: text({ es: 'Virtual', en: 'Online' }),
            text: text({ es: 'Didáctica, comunicación y pensamiento crítico para enseñar y aprender mejor.', en: 'Teaching methods, communication and critical thinking.' }),
            link: { label: text({ es: 'Ver el programa', en: 'See the program' }), href: '/login' },
          },
        ],
      },
    }),
    split: () => ({
      id: fresh(), type: 'split',
      props: {
        title: text({ es: 'Una institución cerca de ti, aunque estudies a distancia', en: 'Close to you, even when you study remotely' }),
        markdown: text({
          es: `${mdName} acompaña a cada estudiante desde la inscripción hasta el certificado.\n\n- Tutorías y foros con respuesta de tus docentes\n- Clases grabadas para repasar cuando quieras\n- Seguimiento de tu progreso en cada curso`,
          en: `${mdName} supports every student from enrolment to certificate.\n\n- Tutoring and forums answered by your teachers\n- Recorded classes to review any time\n- Progress tracking in every course`,
        }),
        imageSide: style === 'aurora' || style === 'slate' ? 'end' : 'start',
        button: { label: text({ es: 'Ingresar al aula', en: 'Enter the classroom' }), href: '/login' },
      },
    }),
    features: () => features([
      feature('video', { es: 'Clases en vivo', en: 'Live classes' }, { es: 'Sesiones con tus docentes y grabaciones para repasar.', en: 'Sessions with your teachers, recorded for later.' }),
      feature('message-circle', { es: 'Comunidad', en: 'Community' }, { es: 'Foros por curso para preguntar y aprender con otros.', en: 'Course forums to ask and learn with others.' }),
      feature('award', { es: 'Certificados', en: 'Certificates' }, { es: 'Al completar cada programa recibes tu certificado.', en: 'Get a certificate when you complete each program.' }),
    ]),
    testimonials: () => ({
      id: fresh(), type: 'testimonials',
      props: {
        title: text({ es: 'Lo que dicen nuestros estudiantes', en: 'What our students say' }),
        items: [
          { quote: text({ es: 'Pude estudiar mientras trabajaba. Las clases grabadas y los foros me salvaron más de una semana.', en: 'I could study while working. Recorded classes and the forums saved me more than one week.' }), name: text({ es: 'Laura M.', en: 'Laura M.' }), role: text({ es: 'Estudiante de Gestión', en: 'Business student' }) },
          { quote: text({ es: 'Los docentes responden rápido y explican con ejemplos reales. Se nota que les importa.', en: 'Teachers answer quickly and explain with real examples. You can tell they care.' }), name: text({ es: 'Andrés R.', en: 'Andrés R.' }), role: text({ es: 'Egresado de Tecnología', en: 'Technology graduate' }) },
          { quote: text({ es: 'Volví a estudiar después de años y el aula es tan clara que no me perdí nunca.', en: 'I went back to studying after years and the classroom is so clear I never got lost.' }), name: text({ es: 'Carmen P.', en: 'Carmen P.' }), role: text({ es: 'Estudiante de Educación', en: 'Education student' }) },
        ],
      },
    }),
    faq: () => ({
      id: fresh(), type: 'faq',
      props: {
        items: [
          { question: text({ es: '¿Cómo ingreso al aula virtual?', en: 'How do I access the virtual classroom?' }), answer: text({ es: 'Pulsa «Ingresar» arriba a la derecha e introduce tus datos de acceso.', en: 'Select “Sign in” at the top right and enter your credentials.' }) },
          { question: text({ es: '¿Necesito horarios fijos?', en: 'Do I need a fixed schedule?' }), answer: text({ es: 'No. Las clases en vivo se graban y los materiales están disponibles siempre.', en: 'No. Live classes are recorded and materials are always available.' }) },
          { question: text({ es: '¿Recibo un certificado?', en: 'Will I get a certificate?' }), answer: text({ es: 'Sí, al completar cada programa con sus evaluaciones.', en: 'Yes, when you complete each program and its assessments.' }) },
          { question: text({ es: '¿Dónde pido ayuda?', en: 'Where can I get help?' }), answer: text({ es: 'Escríbenos con los datos de contacto al final de la página.', en: 'Write to us using the contact details at the bottom of the page.' }) },
        ],
      },
    }),
    cta: () => cta({ es: 'Tu próxima clase empieza aquí', en: 'Your next class starts here' }, { es: 'Entra con tu cuenta y continúa donde lo dejaste.', en: 'Sign in and pick up where you left off.' }, { es: 'Ingresar al aula', en: 'Enter the classroom' }),
    footer: () => ({
      id: fresh(), type: 'footer',
      props: {
        text: text({ es: `© ${cut(tenantName, 120)}. Todos los derechos reservados.`, en: `© ${cut(tenantName, 120)}. All rights reserved.` }),
        contact: text({ es: 'contacto@tuinstitucion.edu · +00 000 000 000', en: 'contact@yourschool.edu · +00 000 000 000' }),
        links: [
          { label: text({ es: 'Programas', en: 'Programs' }), href: '/#s-programas' },
          { label: text({ es: 'Ingresar', en: 'Sign in' }), href: '/login' },
        ],
      },
    }),
  };
  // Cada tema cuenta la portada en otro orden: el institucional abre con cifras, el claustro con su historia, el taller con los programas.
  const ORDER: Record<SiteStyle, Part[]> = {
    aulas: ['hero', 'stats', 'programs', 'split', 'testimonials', 'faq', 'cta', 'footer'],
    aurora: ['hero', 'stats', 'programs', 'split', 'features', 'testimonials', 'cta', 'faq', 'footer'],
    campus: ['hero', 'split', 'programs', 'stats', 'testimonials', 'faq', 'cta', 'footer'],
    slate: ['hero', 'features', 'programs', 'stats', 'split', 'faq', 'cta', 'footer'],
    sunset: ['hero', 'programs', 'split', 'testimonials', 'stats', 'faq', 'cta', 'footer'],
  };

  const blocks: Record<TemplateId, () => SiteBlock[]> = {
    'portada-completa': () => ORDER[style].map((part) => showcase[part]()),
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
