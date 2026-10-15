// Forma del contenido de la portada (spec §4). Espejo de SiteBlockTypes (backend); el esquema zod de ./schema valida lo mismo.

/** Texto localizado: idioma -> texto. */
export type LocalizedText = Record<string, string>;

export type Align = 'left' | 'center' | 'right';

export type SiteIcon =
  | 'book-open' | 'users' | 'award' | 'clock' | 'shield-check' | 'video' | 'message-circle' | 'globe'
  | 'laptop' | 'calendar' | 'star' | 'heart' | 'lightbulb' | 'graduation-cap' | 'file-text' | 'check-circle';

export type SiteImage = { assetId: string; alt?: LocalizedText; decorative?: boolean };
export type SiteButton = { label: LocalizedText; href: string };
export type SiteLink = SiteButton;

type BlockBase = { id: string; hidden?: boolean };

export type HeroBlock = BlockBase & {
  type: 'hero';
  props: {
    title: LocalizedText;
    subtitle: LocalizedText;
    backgroundImage?: SiteImage;
    align?: Align;
    primaryButton?: SiteButton;
    secondaryButton?: SiteButton;
  };
};
export type RichTextBlock = BlockBase & { type: 'richText'; props: { markdown: LocalizedText; align?: Align } };
export type ImageBlock = BlockBase & { type: 'image'; props: { image: SiteImage; caption?: LocalizedText; width?: 'content' | 'full' } };
export type FeaturesBlock = BlockBase & {
  type: 'features';
  props: { columns: { icon: SiteIcon; title: LocalizedText; text: LocalizedText }[] };
};
export type FeaturedCoursesBlock = BlockBase & { type: 'featuredCourses'; props: { courseIds: string[] } };
export type AnnouncementBlock = BlockBase & {
  type: 'announcement';
  props: { tone: 'info' | 'success' | 'warning'; text: LocalizedText; link?: SiteLink };
};
export type FaqBlock = BlockBase & { type: 'faq'; props: { items: { question: LocalizedText; answer: LocalizedText }[] } };
export type CtaBlock = BlockBase & { type: 'cta'; props: { title: LocalizedText; text: LocalizedText; button: SiteButton } };
/** Solo YouTube en esta versión. */
export type VideoBlock = BlockBase & { type: 'video'; props: { youtubeId: string; title: LocalizedText } };
export type LoginCardBlock = BlockBase & { type: 'loginCard'; props: { title?: LocalizedText } };
/** Membresía de la institución: precio y beneficios salen de la oferta pública (`/api/public/membership`); aquí solo el título. */
export type MembershipBlock = BlockBase & { type: 'membership'; props: { title?: LocalizedText } };
export type FooterBlock = BlockBase & { type: 'footer'; props: { text: LocalizedText; links: SiteLink[]; contact?: LocalizedText } };
export type SpacerBlock = BlockBase & { type: 'spacer'; props: { size: 'S' | 'M' | 'L' } };
/** Cifras destacadas (2–4): «25 años», «+3.000 egresados». */
export type StatsBlock = BlockBase & { type: 'stats'; props: { title?: LocalizedText; items: { value: LocalizedText; label: LocalizedText }[] } };
/** Programas o áreas de estudio (1–8) sin depender de cursos reales; sin imagen se pinta el arte del tema. */
export type ProgramItem = { title: LocalizedText; text: LocalizedText; tag?: LocalizedText; image?: SiteImage; link?: SiteLink };
export type ProgramsBlock = BlockBase & { type: 'programs'; props: { title?: LocalizedText; text?: LocalizedText; items: ProgramItem[] } };
/** Texto con imagen a un lado (sin imagen, arte del tema). */
export type SplitBlock = BlockBase & {
  type: 'split';
  props: { title: LocalizedText; markdown: LocalizedText; image?: SiteImage; imageSide?: 'start' | 'end'; button?: SiteButton };
};
export type TestimonialItem = { quote: LocalizedText; name: LocalizedText; role?: LocalizedText };
export type TestimonialsBlock = BlockBase & { type: 'testimonials'; props: { title?: LocalizedText; items: TestimonialItem[] } };

export type SiteBlock =
  | HeroBlock | RichTextBlock | ImageBlock | FeaturesBlock | FeaturedCoursesBlock | AnnouncementBlock
  | FaqBlock | CtaBlock | VideoBlock | LoginCardBlock | MembershipBlock | FooterBlock | SpacerBlock
  | StatsBlock | ProgramsBlock | SplitBlock | TestimonialsBlock;

export type SiteBlockType = SiteBlock['type'];

export type SiteContent = { schemaVersion: 1; blocks: SiteBlock[] };

export type SiteCourse = { id: string; fullName: string; summary: string | null };

/** Respuesta de la portada pública/previsualización. `assets`: assetId -> URL firmada o pública. */
export type SiteHomeResponse = {
  content: SiteContent | null;
  version: number;
  showToSignedIn: boolean;
  assets: Record<string, string>;
  courses: SiteCourse[];
};

/** Texto en el idioma pedido; si falta (o está en blanco), en el idioma de reserva; si no, cadena vacía. */
export function localized(value: LocalizedText | undefined | null, locale: string, fallbackLocale: string): string {
  if (!value) return '';
  const read = (key: string): string => {
    const text = Object.hasOwn(value, key) ? value[key] : undefined;
    return typeof text === 'string' && text.trim() !== '' ? text : '';
  };
  return read(locale) || read(fallbackLocale);
}

/** Respuesta de `GET /api/tenant/site/home` (editor de la portada, `tenant:site:manage`). */
export type SiteHomeAdmin = {
  draft: SiteContent;
  draftVersion: number;
  publishedVersion: number;
  publishedAt: string | null;
  /** El borrador difiere de lo publicado. */
  dirty: boolean;
  showToSignedIn: boolean;
  /** assetId -> URL pública de las imágenes (SITE_IMAGE) que usan el borrador o lo publicado. */
  assets: Record<string, string>;
};
