# Certificados de finalización: cómo los resuelve el mercado y qué conviene para Aulas Virtuales

Investigación hecha en noviembre de 2026 con documentación oficial y centros de ayuda. Algunos centros de ayuda (TalentLMS, Docebo, LearnUpon) bloquearon la lectura directa, así que en esos casos uso resúmenes de búsqueda de sus propios artículos y foros. Marco con **[inferencia]** lo que es criterio propio y no viene de una fuente.

## 1. Hallazgos por plataforma

**Moodle: Custom certificate (mod_customcert).** La actividad se habilita con las restricciones de acceso de Moodle (por ejemplo, completar otra actividad). También tiene un "tiempo mínimo en el curso", pero se calcula con los logs y la propia documentación advierte que no es 100 % preciso. Las plantillas pueden ser del sitio o de la actividad y se editan en un lienzo con elementos que se arrastran: fondo, nombre, código, fechas, QR y otros; el orden de los elementos define cuál queda encima. Cada emisión recibe un código único. La verificación puede ser pública o exigir permiso. Una tarea programada envía el PDF por correo a estudiantes, profesores u otros destinatarios. El estudiante ve todos sus certificados en "Mis certificados" del perfil. Un fallo conocido: algunos idiomas muestran "?" si no se usa la fuente "Free".

**Moodle: Certificate manager + Course certificate (tool_certificate, mod_coursecertificate; nacen en Workplace).** Las plantillas se definen en el sistema o por categoría, y en Workplace se comparten entre *tenants* o se restringen a uno. El editor maneja tamaño de página en mm, varias páginas y posiciones X/Y. Tiene elementos estáticos (borde, imagen, texto), dinámicos (fecha de emisión o de vencimiento, campos de curso, campos de usuario incluidos los personalizados, foto) y de validación (código mostrado como texto, enlace, URL o QR, y firma digital con un archivo .crt). Hay tres formas de emitir: manual, por reglas dinámicas (solo Workplace) o con la actividad del curso, en modo automático o manual. El vencimiento puede ser absoluto o relativo y la lista de emitidos muestra el estado Válido/Expirado. **Regenerar** reconstruye el PDF cuando cambia la plantilla y conserva el código y la fecha. **Revocar** borra el certificado. Las reglas dinámicas no notifican al usuario; hay que añadir la notificación aparte.

**Canvas.** El núcleo no emite certificados. *Canvas Credentials/Badges* (antes Badgr) otorga insignias al cumplir los requisitos de un módulo. Una trampa documentada: si se cambian los requisitos después, la insignia se **revoca y se vuelve a otorgar**, y si se asocia a un módulo sin requisitos, se otorga a todos. *Canvas Catalog* sí emite PDF al completar todos los módulos, con plantillas HTML/CSS y variables como `{{student_name}}`. Los usuarios matriculados manualmente no reciben certificado.

**Open edX.** El certificado se emite al alcanzar la nota de aprobación, no por progreso. Es una página web (HTML) y el momento en que aparece es configurable. La propia comunidad reconoce en un documento de producto que la funcionalidad es "fundamentalmente" más pobre que la de la competencia. Señala estos problemas: plantillas que solo puede subir un administrador del sistema, no hay editor sin código, el estudiante no recibe aviso, no hay vencimiento, no hay botón directo a LinkedIn, no hay PDF y no hay criterio por progreso.

**Google Classroom.** No encontré una función nativa. Los docentes recurren a complementos como Certify'em o Autocrat. **[inferencia por ausencia de fuente oficial]**

**Blackboard.** No lo investigué a fondo, así que no lo incluyo en la comparación.

**TalentLMS.** La plantilla es HTML con *smart tags* (`{first_name}`, `{organization}`, `{issued_date}`, `{expiration_date}`; los campos personalizados del perfil se convierten en tags). Permite subir un fondo propio (GIF/JPG/PNG de hasta 10 MB) en formato horizontal o vertical. El vencimiento se fija en días o en una fecha (hasta 1 año) y hay una casilla para **reasignar el curso automáticamente al vencer**. En reseñas de G2 se pide poder hacer acciones masivas sobre certificados.

**Docebo.** Las plantillas son HTML con *tags* agrupadas (usuario, curso, plan de aprendizaje), incluido `[course_certificate_number]`, y un curso puede tener varias plantillas. Tiene un módulo aparte de "Certifications & Retraining" para vencimiento y renovación. En los foros se repite una queja: para reemitir con datos actualizados hay que **borrar el certificado emitido** y dejar que se genere otro.

**LearnUpon.** Las plantillas tienen nombre y se asignan a cursos o rutas. Estrenó un editor nuevo en 2024. El vencimiento del certificado puede disparar la **rematrícula** automática.

**iSpring Learn.** Usa un PDF con campos de formulario (nombre, curso, fecha y `EXPIRATION_DATE`) y calcula el vencimiento desde la fecha de emisión. No encontré verificación pública.

**Thinkific.** Emite al llegar al 100 % de avance. Tiene unas 7 plantillas y algunos campos fijos y obligatorios (nombre, curso, ID y fecha). Antes delegaba en Accredible; ahora tiene un sistema nativo.

**Teachable.** Emite al marcar todas las lecciones como completadas, de forma automática o manual (individual o **masiva**). Tiene 3 plantillas y la opción de una plantilla propia en Liquid/HTML (800×600) con un número de serie. Limitaciones: un solo certificado activo por curso, hay que revocar antes de reemitir y no existe verificación pública.

**Kajabi.** Emite al 100 % o mediante una automatización (por ejemplo, al aprobar un quiz). El diseño se arma activando o desactivando elementos (logo, fondo, nombre, fecha, serie, vencimiento relativo). El certificado tiene una URL para compartir y se descarga en PDF, y el administrador puede **reenviarlo**. Si se añade contenido al curso, la reemisión sigue reglas propias.

**LearnWorlds.** Distingue un certificado de **finalización** de uno de **conocimiento** (aprobar una evaluación). La plantilla es un PDF con campos (incluido un Certificate ID que no se puede modificar). La página de verificación pública se activa o desactiva y el vencimiento es opcional. Tiene la gestión de administrador más completa del grupo: **revocar** conservando el registro (irreversible) frente a **borrar**, **editar el nombre solo en ese certificado**, acciones masivas y exportación a CSV/XLS o a un ZIP de PDFs.

**Hotmart Club.** Emite al completar los módulos obligatorios. El QR autentica el certificado en una página de Hotmart o del productor.

**Podia.** Se activa por producto y deja elegir si mostrar la fecha y un número de serie. El estudiante lo recibe en su panel y por correo.

**Skool.** No tiene certificados nativos según un competidor; existen complementos de terceros. **[fuente no neutral]**

**Coursera.** Cada certificado tiene una **URL pública que no expira**. Muestra el nombre verificado, en mayúsculas, y los cambios de nombre están restringidos si el usuario pasó la verificación de identidad. Tiene botón "Add to LinkedIn".

**Udemy.** El certificado usa el nombre de la cuenta; para corregirlo, se cambia el perfil y luego se guarda desde la página del certificado.

**Platzi.** Para obtenerlo hay que terminar las clases y aprobar un examen. Con algunos planes envía además un diploma físico. El nombre impreso solo se puede corregir 2 veces por suscripción.

**Domestika.** Emite al marcar todas las unidades, en PDF y en versión en línea para compartir. El QR **solo aparece si el estudiante subió su proyecto final**.

**Estándares y emisores externos.** El botón *LinkedIn Add to Profile* es una URL con parámetros (`name`, `organizationId`, `issueYear`, `certId`, `certUrl`…) y no requiere ninguna integración. Open Badges 3.0 (1EdTech, alineado con W3C Verifiable Credentials 2.0) sustituye la verificación contra el servidor del emisor por una credencial **firmada** y portable. Accredible y Credly ofrecen páginas de verificación con metadatos, vencimiento y *wallet*; varias plataformas (Thinkific, Kajabi, LearnWorlds, Canvas) se integran con ellas para ir más allá de un PDF.

## 2. Tabla comparativa

| Plataforma | Disparador | Editor de plantilla | Verificación | Vencimiento | Compartir |
|---|---|---|---|---|---|
| Moodle customcert | Restricciones de acceso y tiempo mínimo (impreciso) | Lienzo con arrastre; fondo y elementos | Código y QR; página pública opcional | No nativo | Correo con PDF; "Mis certificados" |
| Moodle tool_certificate | Actividad (auto/manual), manual, reglas (Workplace) | Lienzo en mm, multipágina, X/Y | Código (10 dígitos + iniciales), QR, firma digital | Absoluto o relativo | PDF, "Mis certificados" |
| Canvas Credentials / Catalog | Requisitos del módulo / todos los módulos | Insignia / HTML+CSS | Insignia verificable (Badgr) | Insignias: sí | Wallet y LinkedIn (insignias) |
| Open edX | Nota de aprobación | Solo un administrador (código) | Página web del certificado | No | Manual |
| TalentLMS | Completar el curso | HTML + smart tags + fondo | No confirmada | Sí, con reasignación automática | PDF |
| Docebo | Completar curso o plan | HTML + tags | Número de certificado | Sí (Certifications & Retraining) | PDF |
| LearnUpon | Completar curso o ruta | Editor visual con plantillas | No confirmada | Sí, con rematrícula | PDF |
| iSpring Learn | Completar el curso | PDF con campos | No encontrada | Sí (`EXPIRATION_DATE`) | PDF |
| Thinkific | 100 % de avance | ~7 plantillas | ID; Accredible opcional | Vía Accredible | PDF; Accredible |
| Teachable | Todas las lecciones o manual/masivo | 3 plantillas o Liquid/HTML | Número de serie, sin página pública | No | PDF |
| Kajabi | 100 % o automatización (quiz) | Activar/desactivar elementos + fondo | Número de serie | Relativo | URL y PDF |
| LearnWorlds | Finalización o aprobar evaluación | PDF con campos | Página pública con ID | Opcional | Redes; exportación ZIP |
| Hotmart | Módulos obligatorios completos | Personalización básica | QR a página pública | No | PDF |
| Podia | Completar el producto | Opciones fijas (fecha, serie) | Número de serie | No | Panel y correo |
| Skool | No tiene | — | — | — | — |
| Coursera | Aprobar el curso | Fijo (plataforma) | URL pública permanente | No | Add to LinkedIn |
| Udemy | 100 % del curso | Fijo | URL del certificado | No | URL en LinkedIn |
| Platzi | Clases completas + examen | Fijo | — | No | Redes; diploma físico |
| Domestika | Todas las unidades | Fijo | QR (si subió proyecto) | No | PDF y URL |

## 3. Núcleo común (el MVP de facto) y diferenciadores

**Lo que tienen casi todas:**
1. Emisión automática al completar el curso (100 % o "todo lo obligatorio"), con la opción de exigir una nota mínima.
2. Una plantilla con fondo o logo y variables: nombre, curso, fecha y un código o número único.
3. PDF descargable, un lugar del tipo "Mis certificados" y un correo de aviso.
4. Emisión manual por el administrador, individual o masiva, para casos especiales.
5. Lista de emitidos con la posibilidad de revocar.

**Lo que diferencia a unas de otras:**
- Verificación pública con QR (Moodle, LearnWorlds, Hotmart, Coursera).
- Regenerar sin cambiar el código (Moodle).
- Vencimiento con reasignación o rematrícula (TalentLMS, LearnUpon, Docebo).
- Distinguir finalización de aprobación (LearnWorlds).
- Editar el nombre solo en un certificado, acciones masivas y exportación a ZIP (LearnWorlds).
- Plantillas por *tenant* o categoría (Moodle Workplace).
- Firma digital (Moodle).
- Open Badges y *wallets* (Canvas Credentials, Accredible).

**Errores conocidos que conviene no repetir:**
- Que un cambio en la plantilla o en los requisitos altere certificados ya emitidos sin aviso (Canvas revoca y reotorga).
- Obligar a borrar para poder reemitir (Docebo, Teachable).
- Basar la emisión solo en la nota e ignorar el avance (Open edX).
- Medir "tiempo en el curso" con logs (Moodle lo reconoce impreciso).
- Que el estudiante no se entere de que ya puede obtener su certificado (Open edX).
- Que las matrículas manuales queden sin certificado (Canvas Catalog).
- Dejar el QR condicionado a algo que el estudiante no controla (Domestika).

## 4. Recomendaciones para la primera versión (capacitaciones, Ecuador)

**Normas regionales encontradas:**
- El Ministerio del Trabajo tiene un trámite para que los **operadores de capacitación calificados** registren la nómina de participantes y sus resultados. La página del trámite no detalla qué debe contener el certificado.
- El SAE distingue un **certificado de participación** (todos los asistentes) de uno de **aprobación** (nota mínima de 70/100). En cursos presenciales exige además un 90 % de asistencia.
- Un curso con aval SETEC de ESPE Innovativa pide 80 % de asistencia y 7/10 de nota.
- **No encontré una norma oficial** que obligue a imprimir las horas o la cédula. Que los certificados ecuatorianos indiquen "duración: N horas" y el número de cédula es práctica habitual. **[inferencia]**
- La mención de un QR verificable en el sistema de SETEC sale de una fuente de baja calidad (Scribd), así que no está confirmada.

**Incluir en la v1:**
1. **Criterios configurables por curso**, que se combinan con "Y":
   - todos los ítems obligatorios completados (ya existe el progreso);
   - nota final mínima (opcional);
   - **% mínimo de asistencia a reuniones en vivo** (opcional; aprovecha la asistencia que ya registramos);
   - **aprobación manual del instructor** (opcional).

   El modo de emisión puede ser automático o manual. Los criterios se pueden marcar por paralelo/período, usando como fechas el inicio y fin del paralelo.
2. **Dos tipos de certificado: participación y aprobación**, siguiendo el patrón SAE/LearnWorlds; cada curso define cuál emite o ambos.
3. **Plantillas por institución (tenant):** un fondo subido como imagen más campos posicionados, en A4 horizontal o vertical. Una plantilla por defecto por institución, que cada curso puede sustituir. Variables:
   - nombre completo y **cédula/documento** (opcional y desactivada por defecto);
   - curso, **horas** (un campo nuevo, "carga horaria", en el curso);
   - fechas de inicio y fin, fecha de emisión;
   - nota y % de asistencia;
   - instructor o firmantes (imágenes de firma con nombre y cargo);
   - logo, código y QR.

   Arrastrar y soltar en el navegador es deseable; si cuesta mucho, basta con coordenadas X/Y y una vista previa. **[inferencia]**
4. **Emisión como fotografía inmutable:** al emitir se guardan los datos usados y el PDF. Un cambio de plantilla no toca lo ya emitido salvo que se **regenere**, y regenerar conserva el código y la fecha (patrón Moodle).
5. **Código único no adivinable + QR + página pública de verificación.** La página muestra nombre, curso, horas, fechas, institución y estado (válido, revocado o vencido). Por privacidad, si se muestra la cédula, va enmascarada. **[inferencia]**
6. **Revocar con motivo, conservando el registro** (sin borrar), y **corregir el nombre** desde el administrador, que regenera el mismo código. Antes de la primera emisión conviene pedir al estudiante que confirme su nombre. **[inferencia]**
7. **Lado del estudiante:** correo de aviso, página "Mis certificados", PDF y botón **LinkedIn Add to Profile** (es solo una URL).
8. **Lado del administrador:** lista de emitidos por curso o paralelo con filtros, exportación a CSV, **emisión masiva manual** (para quienes completaron fuera de la plataforma o fueron matriculados a mano) y regeneración masiva.

**Dejar para después:**
- Vencimiento y recertificación automática (pero dejar desde ya un campo `expira_en` que pueda quedar vacío).
- ZIP de PDFs.
- Plantillas multipágina (por ejemplo, un reverso con el temario, frecuente en la región **[inferencia]**).
- Varios idiomas.
- Firma electrónica del PDF (FirmaEC/.p12) **[inferencia: probable pedido de instituciones calificadas]**.
- Open Badges 3.0, *wallet*, integración con Accredible/Credly y blockchain.
- Integración con el registro del Ministerio del Trabajo.

## Fuentes
- Moodle Custom certificate: https://docs.moodle.org/en/Custom_certificate_module ; changelog del QR: https://moodle.org/plugins/pluginversion.php?id=22974
- Moodle certificados (Workplace / tool_certificate): https://docs.moodle.org/500/en/Certificates_Configuration , https://docs.moodle.org/500/en/Certificate_issuing , https://docs.moodle.org/en/Certificates , https://marketplace.moodle.com/plugins/tool_certificate , https://marketplace.moodle.com/plugins/mod_coursecertificate
- Canvas Credentials: https://www.usu.edu/teach/help-topics/teaching-softwares/canvas-credentials ; Canvas Catalog: https://community.canvaslms.com/t5/Canvas-Catalog/How-do-I-create-a-custom-template-for-a-certificate-of/ta-p/594595 , https://learningsystems.vcu.edu/canvas/canvas-catalog/canvas-catalog/catalog-requests/add-certificate-of-completion-in-catalog-course/
- Open edX: https://docs.openedx.org/en/ulmo/educators/how-tos/configure_certificate_timing.html , https://openedx.atlassian.net/wiki/spaces/OEPM/pages/3903291427/Certificates+-+Current+State+Gaps+and+Opportunities
- TalentLMS: https://help.talentlms.com/hc/en-us/articles/9651309522588-How-to-choose-a-specific-date-for-the-certificate-expiration , https://www.talentlms.com/blog/custom-certificate-backgrounds-google-fonts-and-more-features-to-personalize-your-lms/ , https://www.talentlms.com/blog/talentlms-certifications-lms-feature/ , https://www.g2.com/products/talentlms/reviews?page=5
- Docebo: https://help.docebo.com/hc/en-us/articles/360020084280-Creating-and-managing-certificates , https://help.docebo.com/hc/en-us/articles/360020083240 , https://community.docebo.com/content-management-96/how-to-reissue-an-updated-certificate-4471
- LearnUpon: https://support.learnupon.com/hc/en-us/articles/360004041157 , https://support.learnupon.com/hc/en-us/articles/360004011698
- iSpring: https://www.ispringsolutions.com/docs/display/ispringlearn/Creating+a+Certificate
- Thinkific: https://support.thinkific.com/hc/en-us/articles/360046149913 ; Teachable: https://support.teachable.com/en/articles/11682466 ; Kajabi: https://help.kajabi.com/en/articles/12695136-course-completion-certificates
- LearnWorlds: https://support.learnworlds.com/support/solutions/articles/12000041910
- Hotmart: https://help.hotmart.com/es/article/115003666771/ ; Podia: https://help.podia.com/en/articles/230-how-to-issue-certificates-for-course-completion ; Skool: https://www.heightsplatform.com/blog/can-you-offer-certificates-in-skool-how-to-create-automated-personalized-completion-certificates
- Coursera: https://www.coursera.support/s/article/learner-000001329?language=en_US , https://www.coursera.support/s/article/learner-000002203?language=en_US ; Udemy: https://support.udemy.com/hc/articles/360059188593 ; Platzi: https://platzi.com/blog/todo-lo-que-debes-saber-sobre-certificados-en-platzi/ ; Domestika: https://support.domestika.org/hc/en-us/articles/360020349097-All-about-Domestika-s-certificates
- LinkedIn Add to Profile: https://addtoprofile.linkedin.com ; Open Badges 3.0: https://www.1edtech.org/standards/open-badges , https://www.imsglobal.org/spec/ob/v3p0/impl ; Accredible: https://www.accredible.com/verification
- Ecuador: https://www.gob.ec/mt/tramites/registro-certificados-capacitacion-certificacion , https://www.gob.ec/sae/tramites/registro-difusion-cursos-normativas-acreditacion , https://espe-innovativa.edu.ec/wp-content/uploads/2024/11/C_GCP_APLICACIONES_PRACTICAS_PROVEEDORES_P_VN.pdf
