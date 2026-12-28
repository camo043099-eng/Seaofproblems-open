# Open · Diagnóstico de apertura, 4K y CPU · 28 de diciembre de 2026

POCO X7 Pro con Android 17. Seguimiento de la [tanda de 22](TANDA-MWEB-2026-12-28.md). Caso abierto sin aprobación de Carlos.

## La apertura de 101,1 segundos

Se repitió H14bBuluwB8 (360p). En una ejecución la ruta tardó 13,485 s y el primer aviso marcó 12 s. En la segunda tardó 92,346 s. El nuevo registro permite separar las etapas de esa ejecución.

| Tiempo desde el inicio | Observación |
|---:|---|
| 2,717 s | Sesión preparada |
| 3,330 s | Ficha recibida |
| Entre los segundos 60 y 74 | Se observó do_freezer_trap en el hilo principal y en el de instrumentación mediante /proc y run-as de Open |
| 80,002 s | Tras abrir MainActivity en el mismo proceso terminó la preparación del destino |
| 80,038 s | SABR pidió esperar 12 000 ms en la primera respuesta |
| 92,346 s | Manifiesto listo |
| 92,668 s | Media3 listo |

La suspensión del proceso sin interfaz explica parte de la demora reproducida. No se midió el instante exacto de congelación. No se puede atribuir todo el intervalo de 76,672 s entre ficha y destino a una sola causa ni reconstruir la primera espera de 101,1 s. Se respetó la cuenta del servidor y no se tocaron ajustes de batería. Para validar la experiencia normal conviene separar las tandas con actividad visible de las instrumentadas sin interfaz.

## Repetición sin actividad visible

TandaVideo usó Media3, volumen del reproductor a cero, superficie ImageReader 3840x2160 y control de carga predeterminado de Media3. Las cuatro reproducciones terminaron en MWEB con SABR. Los tiempos están en segundos. El reloj parte de la selección de ruta. La última columna suma las transiciones de BUFFERING a READY posteriores al inicio, incluidas las breves.

| Video | Resolución | Apertura | Reloj anterior | Reloj actual | Posición final | Esperas |
|---|---|---:|---:|---:|---:|---:|
| tO01J-M3g0U | 3840x2160 | 4,924 | 155,9 | 127,265 | 125,973 | 0,399 |
| H14bBuluwB8 | 640x360 | 13,485 | 126,2 | 127,297 | 125,887 | 0,156 |
| 1La4QzGeaaQ | 3840x2160 | 2,562 | 144,2 | 128,272 | 125,325 | 1,795 |
| N1-Jmq7BLFE | 3840x2160 | 2,256 | 146,2 | 128,273 | 125,061 | 2,081 |

En 1La4QzGeaaQ se observaron esperas con 97, 68 y 70 ms de reserva. En las dos primeras, al reanudar había unos 5 s disponibles. En N1-Jmq7BLFE la reserva cayó a 75 ms a los 80,537 s. El decodificador AV1 por hardware no registró descartes en las muestras consultadas de los dos primeros UHD. Hay agotamiento de búfer en algunos episodios. Queda sin explicar cuánto pesaron red, entrega del servidor y procesamiento local en las demoras originales.

## Proceso principal de Open

CPU medida por diferencias de utime y stime en /proc/PID/stat a 100 ticks por segundo. El 100 % representa un núcleo. Memoria media de dumpsys meminfo en MiB. PSS reparte las páginas compartidas y RSS las cuenta completas. Muestras aproximadamente cada 5,5 s.

| Estado | Muestras | CPU | PSS | RSS |
|---|---:|---:|---:|---:|
| Primer UHD | 19 | 80,81 % | 780,1 | 936,8 |
| Pausa tras el primer UHD | 7 | 1,16 % | 837,8 | 994,6 |
| 360p | 21 | 57,80 % | 307,1 | 459,9 |
| Segundo UHD | 22 | 84,51 % | 796,9 | 942,6 |
| Tercer UHD | 22 | 81,72 % | 869,9 | 990,2 |
| Inicio y fondo sin auxiliar, primera muestra | 10 | 97,58 % | 196,7 | 364,3 |
| Fondo en otro arranque, antes del cambio | 11 | 2,99 % | 149,8 | 306,5 |
| Fondo durante el análisis TTML, con muestreo ART breve | 12 | 85,87 % | 193,1 | 360,1 |
| Fondo tras limitar las previas a WebVTT | 12 | 2,94 % | 142,4 | 302,4 |

La pausa duró 45 s. Una muestra durante la pausa atribuyó 519,6 MiB a gráficos. Al detener el reproductor para cambiar de video, el proceso bajó a unos 282 MiB. Es compatible con que la superficie y el decodificador conserven memoria en pausa. No prueba una fuga. No se midió la reproducción de audio en segundo plano desde el servicio normal.

En la primera salida a Inicio se observó el hilo de carga de ExoPlayer al 93–100 % en muestras puntuales. El registro interno del minuto indicaba 11 %. Las ventanas no coinciden exactamente. El medidor sumaba solo los hilos que seguían vivos al cerrar la ventana, por lo que podía perder trabajo de hilos terminados. VigiaCpu usa ahora el tiempo de CPU acumulado del proceso y mantiene el desglose de los hilos visibles. El pico ya había desaparecido en otro arranque anterior al cambio. La corrección es de medición, no demuestra una reducción de consumo.

## Segunda prueba con el control de carga de Open

Se usó Http.controlCarga() en el reproductor de instrumentación, con el mismo volumen silenciado y salida ImageReader. Se abrió la actividad para reanudar el proceso, sin cambiar ajustes de energía. La prueba siguió usando su propio reproductor. H14bBuluwB8 terminó por SABR a 125,886 s con 3779 cuadros. Para 1La4QzGeaaQ el manifiesto se preparó en 2,843 s. La primera respuesta tardó 262 ms hasta las cabeceras y 1761 ms en lectura y procesamiento. El primer estado listo tenía 10,076 s de búfer.

El caso UHD llegó por SABR a 125,898 s, con 7551 cuadros y 3840x2160 al minuto y al final. Pasaron 126,209 s desde la selección de ruta. No hubo otra transición a BUFFERING tras el arranque. En las siguientes seis solicitudes, las cabeceras tardaron entre 11 y 26 ms y la lectura con procesamiento entre 1408 y 1699 ms. Es una ejecución con condiciones distintas. No permite concluir que el control de carga por sí solo resuelva las demoras.

## Identificación del pico de CPU

Tras repetir el arranque en frío y volver a Inicio, una traza ART de tres segundos a intervalos de 10 ms identificó el hilo de carga de una fuente progresiva. La pila pasa de SubtitleExtractor a TtmlParser y TtmlNode, con recorridos repetidos de texto, estilos e imágenes. Se observó aun después de soltar la vista previa. El contador corregido de Open registró 60 289 ms de CPU en el primer minuto en reposo (100,5 %). El hilo ya no figuraba en el desglose al cerrar ese minuto.

La tarjeta automática ahora adjunta solo pistas WebVTT. Si se ofrece únicamente TTML, la tarjeta no muestra subtítulos. El reproductor completo conserva ambas opciones. En el arranque de verificación el registro confirmó dos previas con cero pistas WebVTT y una y seis pistas TTML respectivamente. En el primer minuto el contador de Open midió 1680 ms de CPU (2,8 %). Las muestras externas empezaron unos nueve segundos después de volver a Inicio. El cambio de vistas previas es posterior a las mediciones de SABR.

## Repetición

Con la compilación debug y su auxiliar de instrumentación, los dos casos se ejecutan con el siguiente comando. Para comprobar el efecto de la congelación, observar desde fuera del proceso el estado de espera del hilo principal con run-as del paquete de depuración. Si se abre la actividad, registrar el momento. No alterar las políticas de energía del equipo.

```sh
adb shell am instrument -w -e perfil true -e cargaOpen true -e pausa no -e casos H14bBuluwB8:360,1La4QzGeaaQ:2160 -e class app.seaofproblems.TandaVideo app.seaofproblems.open.test/androidx.test.runner.AndroidJUnitRunner
```

Pasaron 356 pruebas JVM. Se actualizó Open en sitio y se retiró el auxiliar. SHA-256 final del APK instalado `BBFEADD1B7D62101868938CF1555D64A2DF385180452D438D12FD5D72AF2D9D8`. Pendiente una tanda más larga con actividad visible, la validación de la experiencia de subtítulos y la aprobación de Carlos.
