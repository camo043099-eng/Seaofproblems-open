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
