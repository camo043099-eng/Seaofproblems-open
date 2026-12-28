# SOP Open · Dos tandas en POCO X7 Pro · 28 de diciembre de 2026

En Android 17, los mismos 22 videos distintos se reprodujeron dos veces. En A (`0baeb5c`) llegaron 22 a 125 s, 11 por MWEB con SABR, 8 por respaldo desde el inicio y 3 con relevo a HLS. En B (`e88a39b`) llegaron 22 por MWEB con SABR. La muestra cubre una sesión en un equipo. Sigue pendiente la aprobación de Carlos.

## El fallo a 1080p y el relevo

En la [prueba anterior](PRUEBA-VIDEO-2026-12-28.md), `aircAruvnKk` cambió a HLS a los 61,333 s tras recibir el estado 3 de SABR. En A ocurrió también con otras resoluciones. El patrón apunta a la renovación de la prueba de sesión. Se desconoce la causa exacta del lado del servicio. En ambas tandas nuevas el caso original terminó por SABR a 1920x1080.

A renovaba juntos el visitante, la prueba por video, la respuesta del reproductor y la configuración de entrega, comprobando la compatibilidad de formatos. En B se reutiliza brevemente la sesión anónima entre videos con una prueba nueva por video. También se validan los cambios de servidor, se permite seguir en SABR a menor altura si falta UHD y se leen segmentos UHD desde archivos temporales para acotar la memoria de la aplicación. Los cambios se evaluaron juntos.

En A, HLS retomó desde 60,562 s, 60,522 s y 61,216 s respectivamente en las tres filas HLS. No hubo HTTP 403 observado en estas tandas. El estado 3 de SABR permite evaluar la continuidad del relevo, pero queda pendiente reproducir un 403 real.

## Cómo leer las mediciones

Se actualizó Open en sitio con `adb install -r`. SHA-256 del APK B instalado en el POCO `0A064B26E7F055F1DC58D102C340E42A51D6517CF2ADDDCEAB71920EB5103830`. Pasaron 356 pruebas JVM.

TandaVideo pidió MOVIL (MWEB con SABR) explícitamente, desde cero, sin adelantar, con audio silenciado y salida ImageReader de 3840x2160. El selector pidió la mayor tasa compatible bajo el techo, sin limitarla a la pantalla. Las dimensiones proceden de videoFormat de Media3 y los cuadros del contador de salida renderizada. El ensayo mide decodificación y entrega a la superficie. Quedan fuera la resolución física de pantalla, los controles de la interfaz y la escucha del audio en español.

Solo las rutas finales se muestran para ambas tandas. Las demás mediciones corresponden a B. Preparación va desde solicitar el caso hasta elegir ruta. Tiempo real va desde elegir ruta hasta terminar e incluye el arranque. Posición es tiempo reproducido. Los tiempos están en segundos.

| Video | Techo p | A | B | Tras 61 s | Final | Posición | Cuadros | Preparación | Tiempo real |
|---|---:|---|---|---|---|---:|---:|---:|---:|
| aircAruvnKk | 1080 | MOVIL | MOVIL | 1920x1080 | 1920x1080 | 125.282 | 7504 | 6.6 | 126.3 |
| LXb3EKWsInQ | 2160 | RESPALDO | MOVIL | 3840x2160 | 3840x2160 | 125.143 | 7506 | 2.2 | 127.3 |
| aqz-KE-bpKQ | 720 | MOVIL | MOVIL | 1280x720 | 1280x720 | 125.798 | 7551 | 1.2 | 126.2 |
| YE7VzlLtp-4 | 360 | HLS | MOVIL | 640x360 | 640x360 | 125.869 | 3023 | 1.0 | 126.2 |
| R6MlUcmOul8 | 1080 | HLS | MOVIL | 1920x800 | 1920x800 | 125.151 | 3005 | 1.0 | 126.3 |
| eRsGyueVLvQ | 480 | MOVIL | MOVIL | 854x364 | 854x364 | 125.054 | 3004 | 0.8 | 126.2 |
| WUvTyaaNkzM | 480 | MOVIL | MOVIL | 854x480 | 854x480 | 125.459 | 3762 | 1.0 | 126.2 |
| rfscVS0vtbw | 360 | MOVIL | MOVIL | 640x360 | 640x360 | 125.439 | 3766 | 1.1 | 126.2 |
| 8jLOx1hD3_o | 720 | HLS | MOVIL | 1280x720 | 1280x720 | 125.752 | 3775 | 1.1 | 127.2 |
| Z1Yd7upQsXY | 1080 | MOVIL | MOVIL | 1920x1080 | 1920x1080 | 125.519 | 3015 | 1.1 | 126.2 |
| 6v2L2UGZJAM | 1440 | RESPALDO | MOVIL | 1920x1080 | 1920x1080 | 125.035 | 3749 | 1.3 | 126.2 |
| 0e3GPea1Tyg | 1080 | MOVIL | MOVIL | 1920x1080 | 1920x1080 | 125.034 | 3000 | 1.0 | 126.2 |
| BxV14h0kFs0 | 720 | MOVIL | MOVIL | 1280x720 | 1280x720 | 125.030 | 6255 | 1.1 | 126.2 |
| M7lc1UVf-VE | 480 | MOVIL | MOVIL | 854x480 | 854x480 | 125.540 | 3768 | 1.1 | 126.2 |
| 9No-FiEInLA | 1080 | MOVIL | MOVIL | 1920x1080 | 1920x1080 | 125.048 | 3000 | 1.1 | 126.2 |
| H14bBuluwB8 | 360 | MOVIL | MOVIL | 640x360 | 640x360 | 125.055 | 3754 | 101.1 | 126.2 |
| 1La4QzGeaaQ | 2160 | RESPALDO | MOVIL | 3840x2160 | 3840x2160 | 125.570 | 7531 | 8.6 | 144.2 |
| tO01J-M3g0U | 2160 | RESPALDO | MOVIL | 3840x2160 | 3840x2160 | 125.418 | 7522 | 10.2 | 155.9 |
| N1-Jmq7BLFE | 2160 | RESPALDO | MOVIL | 3840x2160 | 3840x2160 | 125.237 | 7512 | 1.9 | 146.2 |
| WeA7edXsU40 | 2160 | RESPALDO | MOVIL | 1920x1080 | 1920x1080 | 125.041 | 3000 | 1.2 | 126.2 |
| 5e0LxrLSzok | 2160 | RESPALDO | MOVIL | 1920x1080 | 1920x1080 | 125.038 | 3749 | 1.1 | 126.2 |
| eX2qFMC8cFo | 720 | RESPALDO | MOVIL | 720x720 | 720x720 | 125.408 | 3765 | 1.1 | 126.2 |

## Límites observados

Cuatro de seis casos con techo 2160 entregaron 3840x2160 en ambas muestras de B. Los otros dos no ofrecieron UHD y entregaron 1080p. Tres casos UHD tardaron entre 144,2 y 155,9 s desde la selección hasta alcanzar 125 s. H14bBuluwB8 tardó 101,1 s en preparar la ruta. No se aisló la causa de esas demoras ni se midió cada pausa. No se puede garantizar reproducción ininterrumpida.

La prueba anterior con 403 inyectado en el POCO sí verificó que HLS retomaba la posición. No se repitió la inyección en B. Se mantiene Principal por defecto y Auto como opción experimental. Pendientes las sesiones largas, el consumo en pausa y fondo y el Redmi 15C.
