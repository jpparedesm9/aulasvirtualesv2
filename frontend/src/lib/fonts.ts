import { Fraunces, Geist, Geist_Mono } from 'next/font/google';

export const geist = Geist({ subsets: ['latin'], variable: '--font-geist', display: 'swap' });
export const geistMono = Geist_Mono({ subsets: ['latin'], variable: '--font-geist-mono', display: 'swap' });
export const fraunces = Fraunces({ subsets: ['latin'], variable: '--font-fraunces', display: 'swap', axes: ['opsz'] });

/** Clases para <html>: exponen las variables de fuente de marca. Las fuentes alternativas se añaden en Task 9. */
export const fontClassNames = `${geist.variable} ${geistMono.variable} ${fraunces.variable}`;
