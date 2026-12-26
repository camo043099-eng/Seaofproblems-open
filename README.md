# SOP Open

Aplicación Android de video y música. La interfaz está hecha en Kotlin con Views. La reproducción utiliza Media3 y el procesamiento de audio de SOP. El proyecto se distribuye bajo [GPL-3.0-only](LICENSE). Consulta las [referencias y atribuciones](CREDITOS.md).

## Probar en Android

Usa un JDK compatible con el wrapper de Gradle, un SDK Android con la plataforma 37 y la variable `ANDROID_HOME` configurada. El daemon de Gradle solicita Java 25. El módulo usa compatibilidad Java 17 y Android 7 o posterior.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

En macOS o Linux, ejecuta `sh gradlew :app:assembleDebug :app:testDebugUnitTest`. La primera resolución de dependencias requiere conexión. El identificador de aplicación es `app.seaofproblems.open`. Las otras instalaciones de SOP mantienen sus datos por separado. Para actualizar una instalación de prueba usa la misma firma.

## Recorrido

- **Video y música**. El inicio de música reúne el catálogo, las escuchas recientes y la biblioteca. En reproducción, la vista de audio conserva la sesión y la posición al alternar con el video compatible.
- **Sonido**. El ecualizador incluye perfiles por salida, presets, bandas y filtros paramétricos. La curva es una estimación digital a 48 kHz. El ajuste de margen reduce la ganancia previa según el pico calculado y reserva 1 dB adicional cuando es posible.
- **Presentación**. Toca la portada para comparar estilos y aplicar uno. Toca el verso para abrir la letra. La precisión del avance depende de las marcas de tiempo recibidas. Puedes ajustar la sincronización de cada canción.
- **Ajustes**. Busca «Wi-Fi», «Datos móviles», «Ruta de audio», «Letra» o «Fuentes». Los límites de resolución se aplican en modo automático.
- **Extensiones**. Añade un manifiesto HTTPS de confianza. Las fuentes tienen permisos de búsqueda y reproducción independientes. Arrastra para cambiar el orden. Tras tres fallos consecutivos se suspenden las consultas hasta que retires la fuente de cuarentena.

## Fuentes y privacidad

La búsqueda en extensiones comunica el texto a las fuentes habilitadas y autorizadas para buscar y reproducir. Cada servidor conoce la dirección de red del cliente. Se aceptan descripciones JSON, sin instalación de scripts. La consulta de catálogos usa un cliente independiente, sin cookies de la cuenta de SOP.

| Solicitud a la base HTTPS | Respuesta esperada |
| --- | --- |
| `GET manifest.json` | Objeto con `name` |
| `GET search?q=…` | Lista `tracks` con `id`, `title`, `artist` y `duration` en segundos |
| `GET stream/{id}` | Objeto con `url` HTTPS del mismo host y puerto. Se contrastan los metadatos disponibles |

Para guardar música o video se necesita una aplicación compatible instalada por el usuario. SOP solicita confirmación antes de enviar el enlace público mediante la acción `app.seaofproblems.plus.GUARDAR`. Utiliza únicamente material para el que tengas permiso.

## Alcance de esta versión de desarrollo

El formato de entrada, el procesamiento y la salida de Android son etapas distintas. Un FLAC con estructura válida puede proceder de una transcodificación con pérdida. Los análisis espectrales son indicios. La frecuencia declarada por el archivo tampoco demuestra la señal entregada por un DAC.

Las fuentes externas pueden rechazar solicitudes o cambiar de formato. Las rutas opcionales que requieren identificadores privados quedan sin configurar. El cambio automático entre proveedores, la salida USB exclusiva, el desfase automático y la compatibilidad con todos los proveedores propuestos siguen pendientes de validación. La distribución requiere revisar los avisos de las dependencias y la procedencia de los recursos.

