import { Fraunces, Geist, Geist_Mono, IBM_Plex_Sans, Inter, Merriweather, Nunito, Source_Sans_3 } from 'next/font/google';

export const geist = Geist({ subsets: ['latin'], variable: '--font-geist', display: 'swap' });
export const geistMono = Geist_Mono({ subsets: ['latin'], variable: '--font-geist-mono', display: 'swap' });
/** Fraunces solo la usan los numerales (`ds-numeral`) y los temas que la eligen: la landing no la necesita, así que no se precarga (menos bytes en el camino crítico). */
export const fraunces = Fraunces({ subsets: ['latin'], variable: '--font-fraunces', display: 'swap', axes: ['opsz'], preload: false });
/**
 * Solo Geist y Geist Mono (la voz de la plataforma) se precargan en cada página. Las demás familias de la lista cerrada
 * llevan `preload: false`: el navegador baja sus archivos solo si los estilos calculados las referencian (tema que las use).
 */
export const inter = Inter({ subsets: ['latin'], preload: false, variable: '--font-inter', display: 'swap' });
export const sourceSans = Source_Sans_3({ subsets: ['latin'], preload: false, variable: '--font-source-sans', display: 'swap' });
export const merriweather = Merriweather({ subsets: ['latin'], preload: false, variable: '--font-merriweather', display: 'swap', weight: ['400', '700'] });
export const ibmPlexSans = IBM_Plex_Sans({ subsets: ['latin'], preload: false, variable: '--font-ibm-plex-sans', display: 'swap', weight: ['400', '500', '600'] });
export const nunito = Nunito({ subsets: ['latin'], preload: false, variable: '--font-nunito', display: 'swap' });

/** Todas las variables de fuente de la lista cerrada: el tema elige cuál usa vía FONT_STACKS. */
export const fontClassNames = [geist, geistMono, fraunces, inter, sourceSans, merriweather, ibmPlexSans, nunito].map((f) => f.variable).join(' ');
