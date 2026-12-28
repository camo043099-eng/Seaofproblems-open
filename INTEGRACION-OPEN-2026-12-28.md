# SOP Open · Reproductor habitual en POCO X7 Pro

28 de diciembre de 2026, Android 17. Base 5cede31, rama codex/open-controles-26. Sin visor ni paquete de instrumentación. Pendiente del criterio de Carlos.

## Qué queda instalado

Principal, incluida la preferencia ya guardada, y Auto abren los videos convencionales del móvil por RelevoVideo tanto al iniciar como al cambiar de calidad. Se reutiliza la generación local de la prueba por video y la renovación de sesión. No se añadieron claves, cuentas ni servicios. Los modos de prueba explícitos, música, Shorts y directos conservan su tratamiento separado.

La píldora usa el tamaño comunicado por el reproductor. En la revisión final el menú ordena de mayor a menor las alturas disponibles en la ficha móvil compatible y el respaldo, sin escalera fija. Consulta el respaldo al abrir la hoja si aún no se conoce. Si falla esa consulta, conserva las alturas conocidas. El tope del dispositivo sigue aplicándose. El círculo de carga permanece durante la espera impuesta y el video arranca solo. Se retiró el texto de la cuenta por petición posterior de Carlos.

Se instalaron dos actualizaciones en sitio con adb install -r. La segunda incorpora los cambios del aviso y del selector solicitados después de instalar la primera. No se instaló auxiliar. No se borraron los datos.

- Primera integración, SHA-256 192C217D9DEC144E155A180CEF288B0A0C5FAFABB2A55439E6C158021E022C11. 358 pruebas JVM.
- APK final, SHA-256 88138C67C0C1FB9C6AFF9E65C665803FA8F19DC462C5A3539DEB82F35E499891. 359 pruebas JVM, cero fallos, errores u omisiones. Incluye la comprobación de que el menú no inventa alturas.
- Para compilar y ejecutar las pruebas locales en Windows con el SDK y JDK configurados se usó gradlew.bat --offline :app:assembleDebug :app:testDebugUnitTest.

## Mediciones de reproducción en la primera integración

MainActivity y ReproductorService normales. Se abrió un resultado desde Buscar y se introdujeron enlaces en el buscador de Open. Arranque desde el inicio de apertura hasta el primer cuadro, incluida la espera del servidor. CPU del proceso como porcentaje de un núcleo a partir de utime y stime, 100 ticks/s. PSS media de dumpsys meminfo en MiB cada 5–6 s. Las ventanas de consumo de las filas con cambios se separaron por tramo. Las posiciones están en segundos.

| Video | Límite | Ruta | Decodificado | Arranque s | Cuenta s | BUFFERING tras arrancar | CPU % | PSS MiB |
|---|---:|---|---|---:|---:|---|---:|---:|
| L2cylj8ESBY · Motor | 480 | Respaldo | 640x360 | 2,430 | 0 | 0 | 72,3 | 347,6 |
| iG9CE55wbtY · Creatividad | 480 | Respaldo | 640x480 | 3,900 | 0 | 1 de 0,142 s al cambiar la posición | 69,6 | 368,1 |
| Ilg3gGewQ5U · Retropropagación | 480 | MWEB con SABR | 854x480 | 2,759 | 0 | 2 de 0,238 y 0,428 s en cambios de posición antes del tramo continuo | 70,4 | 349,6 |
| 5MgBikgcWnY · Aprendizaje | 720 | MWEB con SABR | 1280x720 | 15,557 | 12 | 0 antes del cambio manual | 67,8 | 391,1 |
| Mismo video tras elegir 2160 | 2160 | Respaldo | 1920x1080 | 1,472 desde aplicar la nueva ruta | 0 | 1 de 1,461 s al cambiar de calidad | 70,9 | 416,1 |
| 1La4QzGeaaQ | 2160 | MWEB con SABR | 3840x2160 | 4,077 | 0 | 0 hasta la pausa manual | 79,1 | 729,8 |

- Motor llegó desde cero a 140,281. Creatividad retomó en 17,898 y llegó a 166,774 tras más de 142 s de reloj. Retropropagación tuvo saltos de posición y una pausa de control. Después avanzó de 205,348 a 341,792 en 136,563 s de reloj sin nuevas esperas.
- En Aprendizaje se vio el aviso a 11 y 4 segundos y el arranque sin intervención. Se eligió 2160 durante la prueba, al llegar a 80,247. MWEB ofrecía como máximo 720 y el respaldo 1080 (itag 248). Se conservó la posición en el cambio. Se llegó a 142,699. No se cuentan como dos verificaciones independientes de 126 s a 720 y 1080.
- El video UHD alcanzó 130,344 desde cero. El tamaño corresponde al video decodificado, no a la resolución física del panel.
- En el resultado de búsqueda qz0aGYrrlhU se cambió de respaldo a SABR con límite 480 estando en pausa. Se observó una renovación SABR y un cuadro 854x480 en la misma posición de 103,612.

## Pistas con límite de 480p

Alturas de las respuestas observadas, agrupadas sin duplicar códecs. Entre paréntesis se indica el identificador de la pista relevante.

| Video | Móvil | Respaldo | Elección |
|---|---|---|---|
| L2cylj8ESBY | 720, 360, 144 | 720, 360, 144 | 360, itag 134 AVC. Ninguna fuente ofreció 480. |
| iG9CE55wbtY | 240, 144 | 720, 480, 360, 240, 144 | 480, itag 244 del respaldo. La pista 134 móvil medía 240. |
| Ilg3gGewQ5U | 1080, 720, 480, 360, 240, 144 | No fue necesario | 480, itag 135 móvil. También se ofrecieron 244 y 397 a esa altura. |

## Pausa y fondo

En 4K la memoria a los 10 s fue 719715 KiB PSS y a los 45 s fue 486379 KiB. Bajó 227,9 MiB (32,4 %). Gráficos pasó de 278577 a 63119 KiB. CPU media del proceso en esa pausa 8,2 % de un núcleo. El video se desactivó a los 15,051 s, ya estabilizado en 130,359. Al reanudar, el primer cuadro volvió en 3,165 s en 130,359 y 3840x2160. La pausa inicial se registró en 130,344.

En el APK final se registraron dos vistas previas automáticas con seis pistas TTML y ninguna WebVTT. Las previas excluyen TTML. El reproductor completo admite ambos formatos. Al salir a Inicio se obtuvieron cinco muestras durante 22,9 s, con 3,4 % de CPU de un núcleo y 173,2 MiB PSS de media. La ventana breve no permite asegurar el comportamiento durante horas.

## Límites

Carlos tomó el control tras la última instalación. Quedan sin verificación física en esa revisión el selector filtrado y el círculo sin texto, así como sesiones separadas de más de 126 s para 720 y 1080. No se recorrieron individualmente Inicio, historial ni listas. Comparten la apertura de video convencional. No se verificaron un 403 natural ni la escucha del idioma. Las mediciones anteriores no sustituyen una tanda en la revisión final.
