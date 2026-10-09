-- platform_audit también registra acciones de personas de una institución (p. ej. publicar la portada): el actor puede ser un
-- platform_user o un app_user, así que ya no referencia solo a platform_user. recentAudit() sigue mostrando el correo cuando es de plataforma.
ALTER TABLE platform_audit DROP CONSTRAINT platform_audit_actor_fkey;
