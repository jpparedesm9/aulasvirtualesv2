# Task 6 report
Status: DONE. Commit 8b5a5a66.
Files: memory/decisions/0091-video-service-cliente-es-el-sdk-oficial.md (new), memory/00-index.md, memory/context/estado-actual.md, memory/knowledge/aprendizajes.md, memory/tasks/backlog.md, docs/integration/video-service/README.md (line 6).
docs/deploy.md §33 does not mention the HTTP client or signatures: left unchanged.
Concerns: the e2e failures (Bunny/S3/material-flows) are recorded as NOT checked against main. Test counts in the note come from the task 4/5 ledger, not re-run.

## Final fix wave

- `VideoServiceClients.call` sanea el `code` de cualquier `VideoServiceException` (regex `^[A-Za-z0-9_.-]{1,64}$`; si no encaja o está vacío, `HTTP_<status>` con mensaje fijo, sin causa; con status 0, `INVALID_RESPONSE`). Los códigos válidos pasan intactos. Prueba nueva en `FakeVideoServiceTest` (roja antes, verde después).
- `MediaService.renewUpload`: quitada la rama muerta `g == null`.
- Notas de memoria corregidas: ADR 0091 (safeDescription/ProblemAdvice, code normalizado), estado-actual (Pendiente: base de la rama), 00-index (provider ya fusionado), backlog (seguimiento resuelto).
- Pruebas: `./mvnw test -Dtest='FakeVideoServiceTest,MediaServiceRemoteViewTest,Media*Test,VideoKnowledge*Test,VideoSdk*Test,VideoService*Test,Platform*Video*Test,VideoChunk*Test,MediaJobs*Test'` -> 212 pruebas, 0 fallos, BUILD SUCCESS.
