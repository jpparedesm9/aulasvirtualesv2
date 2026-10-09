import type { LocalizedText, SiteBlock } from '@/lib/site/types';

/** Todos los textos localizados que el bloque tiene ahora mismo (los opcionales ausentes no cuentan). */
export function localizedValues(block: SiteBlock): LocalizedText[] {
  const out: (LocalizedText | undefined)[] = [];
  switch (block.type) {
    case 'hero': {
      const p = block.props;
      out.push(p.title, p.subtitle, p.primaryButton?.label, p.secondaryButton?.label);
      if (p.backgroundImage && !p.backgroundImage.decorative) out.push(p.backgroundImage.alt);
      break;
    }
    case 'richText': out.push(block.props.markdown); break;
    case 'image': {
      const p = block.props;
      if (!p.image.decorative) out.push(p.image.alt);
      out.push(p.caption);
      break;
    }
    case 'features': for (const c of block.props.columns) out.push(c.title, c.text); break;
    case 'announcement': out.push(block.props.text, block.props.link?.label); break;
    case 'faq': for (const i of block.props.items) out.push(i.question, i.answer); break;
    case 'cta': out.push(block.props.title, block.props.text, block.props.button.label); break;
    case 'video': out.push(block.props.title); break;
    case 'loginCard': out.push(block.props.title); break;
    case 'footer': out.push(block.props.text, block.props.contact); for (const l of block.props.links) out.push(l.label); break;
    case 'featuredCourses': case 'spacer': break;
  }
  return out.filter((v): v is LocalizedText => v !== undefined);
}

export type LocaleWarning = 'missingDefault' | 'fallback' | null;

/** ¿Falta texto en ese idioma en algún campo localizado del bloque? En el idioma por defecto es un error; en los demás, se usa el por defecto. */
export function localeWarning(block: SiteBlock, locale: string, defaultLocale: string): LocaleWarning {
  const empty = localizedValues(block).some((v) => !v[locale]?.trim());
  if (!empty) return null;
  return locale === defaultLocale ? 'missingDefault' : 'fallback';
}
