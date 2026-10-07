import { Fraunces, Geist, Geist_Mono, IBM_Plex_Sans, Inter, Merriweather, Nunito, Source_Sans_3 } from 'next/font/google';

export const geist = Geist({ subsets: ['latin'], variable: '--font-geist', display: 'swap' });
export const geistMono = Geist_Mono({ subsets: ['latin'], variable: '--font-geist-mono', display: 'swap' });
export const fraunces = Fraunces({ subsets: ['latin'], variable: '--font-fraunces', display: 'swap', axes: ['opsz'] });
export const inter = Inter({ subsets: ['latin'], variable: '--font-inter', display: 'swap' });
export const sourceSans = Source_Sans_3({ subsets: ['latin'], variable: '--font-source-sans', display: 'swap' });
export const merriweather = Merriweather({ subsets: ['latin'], variable: '--font-merriweather', display: 'swap', weight: ['400', '700'] });
export const ibmPlexSans = IBM_Plex_Sans({ subsets: ['latin'], variable: '--font-ibm-plex-sans', display: 'swap', weight: ['400', '500', '600'] });
export const nunito = Nunito({ subsets: ['latin'], variable: '--font-nunito', display: 'swap' });

/** Todas las variables de fuente de la lista cerrada: el tema elige cuál usa vía FONT_STACKS. */
export const fontClassNames = [geist, geistMono, fraunces, inter, sourceSans, merriweather, ibmPlexSans, nunito].map((f) => f.variable).join(' ');
