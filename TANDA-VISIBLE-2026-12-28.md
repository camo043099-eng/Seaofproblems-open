# Open · Pausa 4K y tanda visible en POCO X7 Pro

28 de diciembre de 2026. Android 17. Solo Open, rama `codex/open-controles-26`. Validación de ingeniería pendiente del criterio de Carlos.

## Primero, liberar el decodificador en pausa

Se usó 1La4QzGeaaQ como control de 2160p, fuera de la tanda. Comparación dentro de la misma pausa visible de 45 s. La [medición anterior](PERFIL-SABR-2026-12-28.md) usaba ImageReader y otra configuración de carga, por lo que sus 837,8 MiB no son una base comparable.

| Tiempo pausado | PSS KiB | Posición ms | Pista de video |
|---:|---:|---:|---|
| 5 s | 713518 | 31845 | 2160p |
| 10 s | 713638 | 31845 | 2160p |
| 15 s | 499049 | 31845 | Suspendida |
| 45 s | 497989 | 31845 | Suspendida |

**210,6 MiB menos (30,2 %) entre los segundos 10 y 45**. La primera variante permitió avanzar 4,2 s sin imagen al reanudar. Se descartó. La versión instalada vuelve a preparar las pistas en la posición de pausa. El primer cuadro reapareció en 1097 ms en 31845 ms. Seis segundos después la posición era 36683 ms a 2160p. Terminó el control en 45136 ms. Se verificó la posición del reproductor con audio silenciado.

El servicio y el ensayo comparten PausaUhd. A los 15 s de pausa suspende la pista de video si la altura es al menos 2160, hay audio y el reproductor está listo. Excluye directos y pistas ya desactivadas. Mantiene la selección y la cola. Puede quedar el último cuadro o perderse la imagen durante la pausa según la superficie. Falta probar la interfaz habitual con mandos externos y búsquedas durante la suspensión.

## Después, 22 videos en una sola sesión visible

De 14:56:49 a 15:45:10, unos 48 minutos. Ningún identificador de la [tanda anterior](TANDA-MWEB-2026-12-28.md) forma parte de esta lista. Se mezclaron videos de pocos minutos, recorridos de varias horas, material antiguo, idiomas y frecuencias de cuadros distintas. Se midieron los primeros 126 s de cada uno desde cero, sin adelantar. El primer intento de abrir la actividad de ensayo falló por el tema del visor antes de reproducir contenido. Se corrigió usando el tema de Open antes del control de pausa.

**22 de 22** superaron 125 s. De ellos, 21 por MWEB con SABR y uno por respaldo desde el inicio. Los seis casos con techo 2160 entregaron 3840x2160 por SABR. Para el bosque, la ficha ofreció formatos UHD 315 y 308 fuera de la selección MP4 del puente. El respaldo entregó 1440p. Hubo 28 cambios de servidor y una renovación de sesión SABR en total. No hubo relevo a HLS ni 403 observado.

Arranque mediano de 3,158 s hasta el primer cuadro. Dos esperas iniciales de 12 s. CPU ponderada por tiempo de 47,82 % de un núcleo y PSS ponderada por muestras de 482,1 MiB. No hubo pérdida de foco en las muestras ni nuevas transiciones a BUFFERING después de READY.

| Video | Techo p | Decodificado | Ruta | Arranque s | Cuenta s | Pausas / s | Final s | Cuadros | CPU % | PSS MiB |
|---|---:|---|---|---:|---:|---:|---:|---:|---:|---:|
| [Tokio a pie](https://www.youtube.com/watch?v=Ze42hH2GzHc) | 2160 | 3840x2160 | SABR | 7.762 | 0 | 0 / 0.000 | 126.617 | 7594 | 65.9 | 616.2 |
| [MIT, programación](https://www.youtube.com/watch?v=k6U-i4gXkLM) | 360 | 480x360 | SABR | 1.645 | 0 | 0 / 0.000 | 126.774 | 3802 | 47.4 | 478.5 |
| [Bolsa animada](https://www.youtube.com/watch?v=F3QpgXBtDeo) | 720 | 1280x720 | SABR | 1.582 | 0 | 0 / 0.000 | 126.730 | 3170 | 42.6 | 370.9 |
| [Recorrido lunar](https://www.youtube.com/watch?v=nr5Pj6GQL2o) | 2160 | 3840x2160 | SABR | 2.884 | 0 | 0 / 0.000 | 126.850 | 3808 | 51.8 | 628.9 |
| [Reparación de motor](https://www.youtube.com/watch?v=L2cylj8ESBY) | 480 | 640x360 | SABR | 2.526 | 0 | 0 / 0.000 | 126.627 | 3797 | 45.6 | 378.0 |
| [Aprendizaje, charla](https://www.youtube.com/watch?v=5MgBikgcWnY) | 1080 | 1280x720 | SABR | 13.851 | 12 | 0 / 0.000 | 126.744 | 3801 | 40.0 | 317.8 |
| [Bosque y sendero](https://www.youtube.com/watch?v=EAm7zzaRE9w) | 1440 | 2560x1440 | Respaldo | 4.189 | 0 | 0 / 0.000 | 126.605 | 7600 | 69.3 | 443.6 |
| [Harvard CS50](https://www.youtube.com/watch?v=8mAITcNt710) | 720 | 1280x720 | SABR | 3.272 | 0 | 0 / 0.000 | 126.265 | 3032 | 41.1 | 338.1 |
| [Tortilla española](https://www.youtube.com/watch?v=uc8Pwe7alJ8) | 1080 | 1920x1080 | SABR | 2.864 | 0 | 0 / 0.000 | 126.608 | 3797 | 45.2 | 362.6 |
| [Surf en Hawái](https://www.youtube.com/watch?v=OLUk2WvOvGE) | 2160 | 3840x2160 | SABR | 9.162 | 0 | 0 / 0.000 | 126.749 | 3044 | 46.8 | 606.8 |
| [Biología, carbono](https://www.youtube.com/watch?v=QnQe0xW_JY4) | 360 | 640x360 | SABR | 1.465 | 0 | 0 / 0.000 | 126.839 | 3043 | 42.3 | 459.7 |
| [Historia de México](https://www.youtube.com/watch?v=qkw3ujp4DrY) | 1440 | 2560x1440 | SABR | 4.029 | 0 | 0 / 0.000 | 126.870 | 3805 | 45.6 | 546.4 |
| [Redes neuronales](https://www.youtube.com/watch?v=IHZwWFHWa-w) | 1080 | 1920x1080 | SABR | 2.335 | 0 | 0 / 0.000 | 126.624 | 3797 | 43.7 | 408.2 |
| [Tren suizo](https://www.youtube.com/watch?v=kUDxhIyaCEA) | 2160 | 3840x2160 | SABR | 13.013 | 0 | 0 / 0.000 | 126.899 | 7622 | 61.5 | 746.3 |
| [Creatividad, charla](https://www.youtube.com/watch?v=iG9CE55wbtY) | 480 | 320x240 | SABR | 13.647 | 12 | 0 / 0.000 | 126.828 | 3807 | 41.3 | 495.4 |
| [Bucle de eventos](https://www.youtube.com/watch?v=8aGhZQkoFbQ) | 720 | 1280x720 | SABR | 2.569 | 0 | 0 / 0.000 | 126.727 | 3170 | 41.7 | 558.4 |
| [Fauna tropical](https://www.youtube.com/watch?v=RWJGj4Xp_do) | 2160 | 3840x2160 | SABR | 5.309 | 0 | 0 / 0.000 | 126.839 | 3804 | 50.3 | 603.8 |
| [Comparativa de ceras](https://www.youtube.com/watch?v=2Xc9gXyf2G4) | 1080 | 1920x1080 | SABR | 4.443 | 0 | 0 / 0.000 | 126.734 | 3170 | 42.0 | 428.1 |
| [Desarrollo web](https://www.youtube.com/watch?v=Q33KBiDriJY) | 360 | 640x360 | SABR | 2.627 | 0 | 0 / 0.000 | 126.633 | 3798 | 44.2 | 376.2 |
| [Tierra desde el espacio](https://www.youtube.com/watch?v=1wuyI5LSo-s) | 2160 | 3840x2160 | SABR | 3.044 | 0 | 0 / 0.000 | 126.859 | 3173 | 46.4 | 587.2 |
| [Agujeros negros](https://www.youtube.com/watch?v=e-P5IFTqB98) | 720 | 1280x720 | SABR | 1.893 | 0 | 0 / 0.000 | 126.756 | 3171 | 41.8 | 436.1 |
| [HTML](https://www.youtube.com/watch?v=qz0aGYrrlhU) | 1080 | 1920x1080 | SABR | 4.167 | 0 | 0 / 0.000 | 126.573 | 7600 | 55.0 | 374.8 |

## Controles adicionales

Los dos casos con techo 480 en la tanda quedaron en 360p y 240p. Se añadieron dos videos distintos en un segundo proceso.

| Video | Techo p | Decodificado | Ruta | Arranque s | Cuenta s | Pausas / s | Final s | Cuadros | CPU % | PSS MiB |
|---|---:|---|---|---:|---:|---:|---:|---:|---:|---:|
| [Retropropagación](https://www.youtube.com/watch?v=Ilg3gGewQ5U) | 480 | 854x480 | SABR | 3.367 | 0 | 0 / 0.000 | 126.626 | 3798 | 51.2 | 319.4 |
| [JavaScript](https://www.youtube.com/watch?v=W6NZfCO5SIk) | 480 | 854x480 | SABR | 1.680 | 0 | 0 / 0.000 | 126.650 | 3798 | 46.3 | 295.8 |

Ambos mantuvieron el foco y superaron 126 s. En el primero se registraron dos intentos de renovación SABR para la posición de carga de 60,860 s. En conjunto, 24 videos distintos, 23 por SABR y uno por respaldo.

## Cómo interpretar y repetir

PantallaTanda es una actividad visible y no exportada de depuración con PlayerView. Usa el resolvedor de Open, su fábrica de medios, Http.controlCarga() y un ExoPlayer de instrumentación con volumen propio a cero. No cambia el volumen del sistema. Selecciona el mayor bitrate compatible dentro del techo, sin limitarlo al panel. Comprueba decodificación y entrega al visor. No certifica resolución física de pantalla, audio en español ni todos los controles de MainActivity.

- Arranque y cuenta en segundos. El primero mide desde solicitar el caso hasta el primer cuadro renderizado, incluida la cuenta impuesta. Final es la posición de reproducción. Se verificó que la resolución al cruzar 61 s coincidía con la final.
- Pausas muestra número y duración acumulada de intervalos BUFFERING a READY posteriores al primer READY. No detecta cada salto de cuadro o congelación que no cause cambio de estado.
- CPU del proceso de Open desde la apertura hasta el fin del caso, con 100 % equivalente a un núcleo. RAM proporcional media del proceso medida con Debug.getPss aproximadamente cada 10 s. Incluye recursos que quedaron de los videos anteriores. Foco comprobado aproximadamente cada segundo.
- Cada caso empieza desde cero. El objetivo son al menos 126 s. Los datos no cubren la duración completa de los videos largos, otras redes o equipos.

Con el APK debug y el auxiliar instalados, el control de pausa y la sesión principal se pueden ejecutar por separado.

```sh
adb shell am instrument -w -e visible true -e perfil true -e cargaOpen true -e pausa no -e class app.seaofproblems.TandaVideo -e casos 1La4QzGeaaQ:2160 -e medirPausa true app.seaofproblems.open.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e visible true -e perfil true -e cargaOpen true -e pausa no -e class app.seaofproblems.TandaVideo -e casos Ze42hH2GzHc:2160,k6U-i4gXkLM:360,F3QpgXBtDeo:720,nr5Pj6GQL2o:2160,L2cylj8ESBY:480,5MgBikgcWnY:1080,EAm7zzaRE9w:1440,8mAITcNt710:720,uc8Pwe7alJ8:1080,OLUk2WvOvGE:2160,QnQe0xW_JY4:360,qkw3ujp4DrY:1440,IHZwWFHWa-w:1080,kUDxhIyaCEA:2160,iG9CE55wbtY:480,8aGhZQkoFbQ:720,RWJGj4Xp_do:2160,2Xc9gXyf2G4:1080,Q33KBiDriJY:360,1wuyI5LSo-s:2160,e-P5IFTqB98:720,qz0aGYrrlhU:1080 app.seaofproblems.open.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e visible true -e perfil true -e cargaOpen true -e pausa no -e class app.seaofproblems.TandaVideo -e casos Ilg3gGewQ5U:480,W6NZfCO5SIk:480 app.seaofproblems.open.test/androidx.test.runner.AndroidJUnitRunner
```

356 pruebas JVM superadas. APK actualizado en sitio. SHA-256 del APK instalado `745A819C5F9D6134743C7CCE4B59EE331A598505ABD4491E51E692D9594BEDC9`. Se retiró el paquete auxiliar al terminar.
