-- compat: additive
-- Permiso propio de calificar tareas, separado de editar el curso (course:update).
-- En las instituciones nuevas llega por DefaultRoles; aquí se concede a las existentes por arquetipo:
-- MANAGER (admin), EDITING_TEACHER (teacher) y TEACHER (assistant). Debe coincidir con DefaultRoles.
INSERT INTO capability(code, component, risk) VALUES ('assignment:grade', 'assignment', 2);

-- Las migraciones corren con el rol dueño (SUPERUSER en producción, no sujeto a la RLS): cada consulta filtra por tenant_id.
DO $$
DECLARE
  t record;
  sys bigint;
  r record;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE tenant_id = t.id AND level = 10 ORDER BY id LIMIT 1;
    IF sys IS NULL THEN CONTINUE; END IF;
    FOR r IN SELECT id FROM role WHERE tenant_id = t.id AND archetype IN ('MANAGER', 'EDITING_TEACHER', 'TEACHER') LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'assignment:grade', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
