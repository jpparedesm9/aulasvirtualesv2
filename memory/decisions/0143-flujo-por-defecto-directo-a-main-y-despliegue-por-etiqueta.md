---
tipo: adr
estado: aceptada
fecha: 2026-11-23
tags: [decision, flujo-de-trabajo, despliegue, ci, main, agentes]
---

# ADR-0143: por defecto se trabaja directo a `main`, y «desplegar» es fusionar, empujar y etiquetar

## Contexto
Con la CI de [[0142-ci-de-pruebas-en-github-actions]] un cambio de backend por *pull request* espera dos veces la misma suite: ~40 min en el PR y ~40 min en `main`, porque la fusión crea un commit nuevo y la compuerta de `release.yml` exige una CI verde sobre el **commit exacto** que se etiqueta. Durante los meses de desarrollo seguido, con una sola persona, eso duplica la espera sin revisar nada nuevo. El usuario ya puede empujar directo a `main` (el ruleset tiene salto de administrador y GitHub solo imprime «Bypassed rule violations»).

## Decisión (2026-11-23, a petición del usuario)
1. **Por defecto, el trabajo va directo a `main`**, sin *pull request*. La CI corre **una vez**, sobre `main` (job `CI en verde`), mientras el usuario sigue trabajando. Un PR solo se abre si **el usuario lo pide** («haz un PR», «sube una rama»…). Un agente puede avisar de un riesgo (migración `breaking`, cambio de `ci.yml` o `release.yml`), pero sigue el valor por defecto salvo que el usuario diga otra cosa.
2. **Autorización permanente para fusionar y empujar a `main`.** Cuando el trabajo está terminado y las pruebas de lo que se tocó pasaron en local, el agente fusiona a `main` y empuja **sin volver a preguntar**. Sustituye a la regla de las tareas anteriores («no empujes a `main` sin pedir confirmación»). Sigue valiendo lo demás: nada de `--force`, nada de borrar ramas ajenas.
3. **«Desplegar» es una orden completa.** Si el usuario dice algo como «despliega», «sube esto a producción» o «saca una versión» mientras se trabaja en un cambio, el agente hace la secuencia de [[como-desplegar]]: fusionar a `main`, empujar, esperar la CI verde de ese commit, pedir al usuario el `approve` en el host y empujar la etiqueta. **Empujar `main` no despliega nada**; solo una etiqueta `vX.Y.Z` lo hace.
4. **La etiqueta `v*` solo se empuja con una orden de desplegar del usuario**, y solo después de que él confirme que ejecutó `approve vX.Y.Z` en el host. Empujar una etiqueta no es un ensayo (`image` publica sin aprobación).
5. **La compuerta no se salta.** Si la CI de `main` está en rojo, no se etiqueta: se arregla, se vuelve a empujar y se espera de nuevo. No se desactiva la compuerta de `release.yml` ni se baja el nivel de la CI para desplegar.

## Consecuencias
- **Una espera, no dos:** ~30 a 40 min de CI de backend por cambio, en segundo plano. El despliegue en sí tarda unos 3 a 8 min (`image` ~2,5, `backend` ~1,5, `workers` ~3).
- **`main` puede quedar en rojo** un rato si algo escapa a las pruebas locales; el despliegue sigue protegido por la compuerta. El arreglo cuesta otra ejecución completa.
- **Cada *push* a `main` lanza una CI completa** si toca `backend/` (la de `main` no se cancela). **Agrupar los commits y empujar una sola vez**; no empujar cada commit. El plan Pro da 3000 minutos de Actions al mes: un cambio de backend gasta ~40.
- `CI en verde` **no** se exige en el ruleset de `main` (decisión del usuario: se trabaja directo); si algún día se vuelve a trabajar por PR, se activa sin rehacer nada ([[0142-ci-de-pruebas-en-github-actions]], `docs/deploy.md` §6.5.7).
- Posibles mejoras para acortar la espera, sin hacer: repartir el backend en jobs paralelos (de ~40 a ~15-20 min con el mismo gasto) y una CI de dos niveles (subconjunto rápido y suite completa). Requieren medir antes.

## Enfoques descartados
- **Seguir con PR + `main`:** doble espera por el mismo contenido.
- **Confiar el despliegue a la CI del PR:** la compuerta mira el commit exacto de la etiqueta, y una fusión normal crea uno nuevo.
- **Apagar las pruebas o quitar la compuerta:** la CI encontró un defecto real en producción esta semana (`platform-app` lanzaba tareas de cobros que no debía); un fallo en cobros cuesta más que la espera.
- **Elegir qué pruebas correr según el cambio:** con 5274 pruebas de integración y base compartida, el atajo esconde justo los fallos de estado compartido.

Procedimiento paso a paso: [[como-desplegar]]. Mecanismo del despliegue: [[0141-despliegue-con-github-actions]].
