-- Un reclamo sin verificar (PENDING) no prueba que el tenant controle el dominio, así que deja de reservar el hostname:
-- con la unicidad global cualquiera bloqueaba para siempre el dominio de un tercero con solo reclamarlo.
-- El hostname solo es exclusivo entre filas VERIFIED; varios tenants pueden reclamarlo, cada uno con su propio token.
ALTER TABLE tenant_domain DROP CONSTRAINT tenant_domain_hostname_key;
CREATE UNIQUE INDEX tenant_domain_verified_hostname_key ON tenant_domain(hostname) WHERE verification_status = 'VERIFIED';
-- Un mismo tenant no repite hostname. Con hostname por delante sirve además las búsquedas por hostname.
CREATE UNIQUE INDEX tenant_domain_hostname_tenant_key ON tenant_domain(hostname, tenant_id);
