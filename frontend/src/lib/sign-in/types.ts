export type Signup = 'ANYONE' | 'DOMAINS' | 'NONE';

/** Un proveedor externo en la pantalla «Inicio de sesión»: `available` es de la plataforma; el resto, de la institución. */
export interface SignInProvider { provider: 'google' | 'microsoft'; available: boolean; enabled: boolean; signup: Signup; domains: string[] }
export interface SignInView { providers: SignInProvider[] }
export interface UpdateSignIn { enabled: boolean; signup: Signup; domains: string[] }

/** Un error del 422 `VALIDATION` de `PUT /api/tenant/sign-in/{provider}`; `domain` solo viene en los errores de un dominio concreto. */
export interface SignInFieldError { field: 'enabled' | 'signup' | 'domains' | 'provider'; reason: string; domain?: string }

/** Vínculo de una cuenta con un proveedor; el identificador del proveedor nunca llega al navegador. */
export interface ExternalIdentity { provider: string; emailAtLink: string; linkedAt: string; lastUsedAt: string | null }
