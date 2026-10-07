---
tipo: adr
estado: aceptada
fecha: 2026-10-06
tags: [decision, seguridad, autenticacion, jwt]
---

# ADR-0015: Autenticación stateless con JWT RS256, refresh rotatorio en BD y SPI `AuthMethod`

## Contexto
Moodle autentica por sesión en servidor y cookie única ([[moodle-autenticacion-sesiones]]); su REST v2 arrastra esa limitación ([[0007-api-rest-contrato]]). Necesitamos N instancias sin sesión compartida y una puerta para OIDC/LDAP/SAML futuros.

## Decisión
- Access token JWT RS256 (15 min) con claims `sub`, `tid`, `kind`, `locale`; clave privada por variable de entorno, `kid` y JWKS público. Un token emitido para un tenant no vale en el host de otro (`tid` ≠ contexto → 401).
- Refresh token opaco (32 bytes) guardado como SHA-256, 30 días, rotación con `family_id` y revocación de la familia al detectar reutilización. Enmienda (2026-10-07): ventana de gracia `app.auth.refresh-reuse-grace` (30 s) —reutilizar un token rotado hace menos de ese tiempo da `TOKEN_INVALID` sin revocar la familia, para no cerrar la sesión por carreras legítimas entre pestañas/prefetch; fuera de la ventana (o con `0s`) se revoca como antes.
- Contraseñas Argon2id con `DelegatingPasswordEncoder` (re-hash transparente); política y bloqueo por intentos (ventana deslizante) configurables por tenant en `tenant.settings`, copiados de Moodle.
- SPI `AuthMethod { code(); authenticate(AuthRequest) }` recorrido en orden como `authenticate_user_login`; solo `local` en esta fase. Administradores de plataforma en tabla aparte con token `kind=platform` sin refresh.
- Límite por IP en login/registro/reset con Caffeine por instancia; pasar a Redis cuando haya clúster.

## Consecuencias
Sin estado de sesión; revocación posible vía refresh; añadir OIDC es implementar un bean. Coste: rotación de clave manual (`kid`), y el límite por IP es por instancia hasta tener Redis.

Relacionado: [[0003-permisos-roles-contextos]] · [[0013-multitenancy-rls]] · [[decisions/README|ADR]]
