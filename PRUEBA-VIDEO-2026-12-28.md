# SOP Open · Prueba de video del 28 de diciembre de 2026

Estado abierto. Base `fcfdae1`, rama `codex/open-controles-26`. Sin aprobación de Carlos, merge ni lanzamiento.

## Qué se probó

- POCO X7 Pro, Android 17, Open 4.0-open (1), debug. Una actualización con firma coincidente mediante `adb install -r`. No se desinstaló Open ni se borraron datos. No se conectó un Redmi.
- Código de reproducción de `d87a7cc`. SHA-256 del APK instalado `8b3f0a25b854b36fa419f1df09b5e10b5454fec634a07f32ca50f74542426aa2`. El primer intento de ejecutar la instrumentación en el APK falló por clase ausente. Se trasladó la prueba a androidTest y se ejecutó desde el paquete auxiliar sin reinstalar Open. El APK instalado mantiene la declaración de instrumentación fallida.
- `TandaVideo` usó Media3 en segundo plano, superficie de prueba, volumen del reproductor en cero, idioma preferido español y mayor tasa admitida dentro del techo. Sin saltos. Límite de 125 s de posición por video o fin natural. La altura corresponde al formato de video al final de la medición. No demuestra una altura constante.
- Se prueba el resolvedor y la reproducción, sin pasar por la pantalla de apertura, el extractor de metadatos ni los controles de la actividad. No se escuchó ni comprobó el idioma. No se probaron música, descargas, ajustes ni búsqueda. El logo sigue en `18a34c2`.
- Para repetir con el paquete de pruebas instalado, usar por ejemplo `adb shell am instrument -w -e class app.seaofproblems.TandaVideo -e casos aqz-KE-bpKQ:720,YE7VzlLtp-4:360 app.seaofproblems.open.test/androidx.test.runner.AndroidJUnitRunner`. Revisar `SopTanda` y `SopRelevo`. La finalización de la prueba por sí sola no indica éxito de reproducción.

## Resultados

**22 de 27 cruzaron el minuto**. Cinco terminaron antes. De los 22, uno llegó al final a los 77 s y los demás superaron los 125 s. Todos usaron visionOS. En la tanda no apareció un 403 de reproducción. No hay prueba física del relevo ni de renovación, espera o continuidad de SABR. La mayor altura medida fue 1440p, incluso cuando la respuesta ofrecía 2160p.

MWEB se intentó 20 veces y no llegó a entregar medios. Hubo respuesta HTTP 200 de visitante y reto en los 20 casos. Se observó expiración de la espera de captura del WebView antes del token. No se atribuye a DNS ni a un bloqueo concreto. Los siete casos con techo mayor que 1080 omitieron MWEB. La APK instalada puede demorar la apertura mientras intenta esta ruta.

CPU del proceso según `top` de Android (100 % equivale a un núcleo) y PSS según `dumpsys meminfo`, en MiB. Medianas de muestras aproximadamente cada 15 s durante reproducción, omitiendo extremos y series de menos de cinco muestras. Incluyen el coste de instrumentación y de la superficie de prueba. No son comparables directamente con el uso normal o la medición previa de stock. En pausa de 720p se midieron 236,7 MiB y CPU de 0 a 2,5 % en muestras breves.

| Video | Techo | Altura | Posición (s) | Cuadros | CPU (%) | PSS (MiB) |
|---|---:|---:|---:|---:|---:|---:|
| `aqz-KE-bpKQ` | 720 | 720 | 125,8 | 7552 | 80,5 | 234,0 |
| `YE7VzlLtp-4` | 360 | 360 | 125,8 | 3021 | 53,5 | 199,8 |
| `R6MlUcmOul8` | 1080 | 800 | 125,1 | 3005 | 54,0 | 248,8 |
| `eRsGyueVLvQ` | 480 | 364 | 125,2 | 3008 | 53,2 | 204,1 |
| `jNQXAC9IVRw` | 360 | 240 | 19,0 | 284 | — | — |
| `LXb3EKWsInQ` | 2160 | 1440 | 125,5 | 7526 | 84,5 | 472,7 |
| `EngW7tLk6R8` | 720 | 720 | 5,0 | 124 | — | — |
| `aircAruvnKk` | 1080 | 1080 | 125,5 | 7535 | 78,5 | 250,2 |
| `WUvTyaaNkzM` | 480 | 480 | 125,1 | 3752 | 54,8 | 204,2 |
| `rfscVS0vtbw` | 360 | 360 | 125,6 | 3772 | 56,2 | 197,1 |
| `8jLOx1hD3_o` | 720 | 720 | 125,4 | 3763 | 55,5 | 220,7 |
| `Z1Yd7upQsXY` | 1080 | 1080 | 125,1 | 3004 | 52,0 | 258,8 |
| `6v2L2UGZJAM` | 1440 | 1080 | 125,3 | 3758 | 59,5 | 268,3 |
| `K4TOrB7at0Y` | 360 | 360 | 18,0 | 449 | — | — |
| `0e3GPea1Tyg` | 1080 | 1080 | 125,8 | 3018 | 51,2 | 274,0 |
| `BxV14h0kFs0` | 720 | 720 | 125,3 | 6267 | 68,0 | 233,0 |
| `M7lc1UVf-VE` | 480 | 480 | 125,8 | 3776 | 59,0 | 206,2 |
| `9No-FiEInLA` | 1080 | 1080 | 125,2 | 3005 | 51,8 | 259,4 |
| `V-_O7nl0Ii0` | 720 | 480 | 55,0 | 1639 | — | — |
| `H14bBuluwB8` | 360 | 360 | 125,3 | 3761 | 56,8 | 200,0 |
| `owGykVbfgUE` | 480 | 480 | 32,0 | 767 | — | — |
| `M7FIvfx5J10` | 1080 | 1080 | 77,0 | 1917 | 51,5 | 258,9 |
| `1La4QzGeaaQ` | 2160 | 1440 | 125,6 | 7533 | 84,0 | 425,2 |
| `tO01J-M3g0U` | 2160 | 1440 | 125,1 | 7504 | 87,5 | 418,4 |
| `N1-Jmq7BLFE` | 2160 | 1440 | 125,3 | 7511 | 88,8 | 422,7 |
| `WeA7edXsU40` | 2160 | 1080 | 125,4 | 3008 | 52,0 | 214,5 |
| `5e0LxrLSzok` | 2160 | 1080 | 125,3 | 3757 | 56,0 | 222,2 |

## Revisión posterior sin instalar

En `e957dd8` el modo Principal conserva el inicio stock. Auto prueba MWEB anónimo con perfil WebView independiente en equipos compatibles, hasta 1080p AVC con audio AAC. Se necesitan ambos índices MP4 y segmentos válidos. La cuenta inicial consume la espera indicada por la respuesta. No se confirmó que el servicio entregue esa señal ni que funcione el perfil nuevo. El selector de calidad puede volver a una ruta convencional.

El relevo de video normal conserva el HLS de la respuesta, prueba el productor y acota el respaldo. Hay pruebas locales de orden, índice variable, selección de audio y altura y clasificación de rechazo. Quedan pendientes un 403 real con verificación de posición, pausa y calidad elegida, la reproducción SABR más allá del minuto, 2160p reales y la validación de interfaz y audio. No se extrapola a Shorts, directos o TV.

Pasaron 353 pruebas JVM sin omisiones. Compiló el código de androidTest. Esta revisión no se instaló para respetar la única actualización de Open solicitada.

## Seguimiento del 28 de diciembre con la revisión posterior instalada

Se actualizó solo Open en el POCO desde `42a3608` con firma coincidente y `adb install -r`. Android conservó la fecha de instalación inicial del 26 de diciembre. SHA-256 del APK debug `6cb89e661cac348b4f8fd11406658752db94f86019a5c51d05e6b2250446eba9`.

### Token MWEB

La asignación del perfil aislado funcionó. Visitante y reto devolvieron HTTP 200. Una sonda temporal confirmó que el WebView sí entregó una respuesta no vacía al callback de intercambio. El proceso Android indicó `solicitudConfigurada=false`. En `PoTokenPropio.intercambiarGenerateIT`, la primera lectura exige la propiedad JVM `sop.requestKey` y lanza una excepción si falta, antes de construir la solicitud de red. El repositorio no contiene un inicializador de esa propiedad. No se leyó ni incorporó ninguna clave privada. No hay evidencia de rechazo del token por el servidor, porque no llegó a emitirse. Las etapas posteriores siguen sin verificar.

El diagnóstico explícito se ejecuta con `-e diagnostico aqz-KE-bpKQ` en TandaVideo y falla si no se genera el par. El ensayo de reproducción normal terminó por respaldo a los 125,305 s en 720p.

### Rechazo de pista

Se inyectó un 403 en la fuente de datos de prueba con Media3 real, sin modificar la red del teléfono. Un único rechazo se recuperó por reintento interno. Para forzar la salida de la pista se limitó el búfer de prueba a 6 s y se rechazaron sus solicitudes HTTPS desde los 59 s de reproducción hasta recibir el error de Media3. Luego se habilitó la red para el relevo. Ejemplo de argumentos para TandaVideo con un solo video por ejecución, `-e rechazo true -e casos aqz-KE-bpKQ:720`.

- `aqz-KE-bpKQ` recibió el error 2004/403 a los 68,101 s. Se pidió HLS de la misma respuesta en ese punto, se observó avance en 69,400 s y terminó la medición en 125,521 s con 720p y 3450 cuadros de la segunda ruta.
- `aircAruvnKk` recibió el error a los 62,913 s. HLS arrancó desde esa posición, se observó avance en 64,136 s y terminó en 125,823 s con 1080p y 3778 cuadros de la segunda ruta.

En ambos casos transcurrieron unos cinco segundos entre el error y la primera muestra con al menos un segundo de avance. La prueba usa el resolvedor de Open y un ExoPlayer de instrumentación, sin pasar por MainActivity. No verifica continuidad sin pausa, un 403 natural, la recuperación posterior si HLS también falla ni el recorrido de la interfaz.

## Segunda sesión del 28 de diciembre. MWEB y SABR en el POCO

Actualización del diagnóstico anterior. En [PipePipeClient, revisión 994c63d](https://github.com/InfinityLoop1308/PipePipeClient/blob/994c63ddd3596e713557ba0db6caec796c705f24/app/src/main/java/org/schabi/newpipe/youtube/LocalDomPoTokenProvider.kt) la solicitud usa constantes del cliente público. Open lee en memoria la configuración publicada por el cliente web, sin la propiedad privada de la versión anterior. Si cambia el formato del script puede fallar la detección. El cambio inicial permitió que el intercambio devolviera HTTP 200, pero todavía faltaba emitir un token útil.

[La inicialización de PipePipe](https://github.com/InfinityLoop1308/PipePipeClient/blob/994c63ddd3596e713557ba0db6caec796c705f24/app/src/main/java/org/schabi/newpipe/youtube/YoutubePageAttestationBootstrap.kt) reúne el visitante, el reto, el evento y la versión. Open ahora obtiene estos datos de una carga anónima y emite una prueba para el video en un perfil aislado. Solo se probó el vínculo por contenido. [El manejo del estado 3](https://github.com/InfinityLoop1308/PipePipeClient/blob/994c63ddd3596e713557ba0db6caec796c705f24/app/src/main/java/org/schabi/newpipe/youtube/SabrAttestationRetryHandler.java) sirvió de referencia para renovar la prueba y reiniciar el estado del protocolo. En Open se admiten como máximo dos intentos en el punto de rechazo, sin ignorar una espera del servidor. Un rechazo persistente deja disponible el relevo HLS.

### Evolución

- Dos ensayos tempranos en 720p pasaron a HLS alrededor de 62,1 s. Tras unificar contexto y versión, tres de cuatro ensayos llegaron a 125 s solo con SABR (360p, 720p y 1080p). El cuarto pasó a HLS en 62,893 s.
- Con una renovación permitida, dos de cuatro llegaron a 125 s solo por SABR. Los otros dos pasaron a HLS en 62,090 y 59,881 s. Las distintas tandas ilustran variabilidad y no permiten atribuir una mejora estadística.

### APK instalado de 2641206

SHA-256 `bc34ba80e0b0dd73293622f158def41d9ec305bc93449337392b7324fd828381`. Android 17, actualización en sitio. 354 pruebas JVM sin errores ni omisiones. TandaVideo con audio silenciado, sin saltos y con MOVIL (MWEB + SABR) solicitado explícitamente. Se reporta la altura observada al final. Solo los casos que terminaron en MOVIL acreditan 125 s continuos de esa ruta.

| Video | Altura | Renovaciones SABR | Posición final | Cuadros de la última ruta | Ruta final |
|---|---:|---:|---:|---:|---|
| aqz-KE-bpKQ | 720p | 2 | 125,884 s | 7556 | MOVIL |
| rfscVS0vtbw | 360p | 1 | 125,839 s | 3777 | MOVIL |
| aircAruvnKk | 1080p | 2 | 125,989 s | 3884 | HLS desde 61,333 s tras estado 3 |
| 9No-FiEInLA | 1080p | 2 | 125,325 s | 3007 | MOVIL |

Tres de cuatro completaron 125 s por SABR. El cuarto conservó la posición al cambiar a HLS. No se observó HTTP 403 en esta tanda, el estado 3 pertenece al protocolo SABR. En la app se conserva Principal por defecto y Auto para probar MWEB hasta 1080p. No se verificaron controles de la actividad, reproducción prolongada, 4K por SABR ni otros equipos. Sigue pendiente la aprobación de Carlos.
