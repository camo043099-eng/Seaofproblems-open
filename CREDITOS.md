# Créditos

## SOP Open

Código propio del proyecto SOP, distribuido bajo [GNU GPL versión 3](LICENSE). Los componentes de terceros conservan sus licencias y atribuciones.

## Referencias de arquitectura e interacción

| Proyecto | Autor o comunidad | Licencia del repositorio consultado | Aspectos estudiados |
| --- | --- | --- | --- |
| [BitChord](https://github.com/kushagrasinghx/BitChord) | kushagrasinghx y colaboradores | GPL-3.0 | Fuentes, selección de grabación, ruta de señal y letras |
| [UMtify](https://github.com/UjjalMallik/UMtify) | UjjalMallik y colaboradores | GPL-3.0 | Gestión de extensiones, portada, navegación, transiciones, fuentes integradas (`InternetArchiveProvider`, `JamendoProvider`, salud/cuarentena) y mejora de calidad en segundo plano (`QualityUpgrade`) |
| [ReChord](https://github.com/dabestakoh/ReChord) | dabestakoh y colaboradores | GPL-3.0 | Módulos y sincronización. [Adaptación del código de geometría del reproductor](avisos/ReChord.md) |
| [Morphe](https://github.com/MorpheApp/morphe-patches) (fork de [ReVanced](https://github.com/ReVanced/revanced-patches)) | Proyecto Morphe y ReVanced | GPL-3.0 ([NOTICE §7](avisos/Morphe-NOTICE.txt)) | Tabla experimental de clientes InnerTube, construcción de peticiones y `visitorData` por cliente (`LabRutasClientes.kt`). No se usa la marca Morphe como nombre del proyecto ni se incluye MicroG ni APKs parcheados |

SOP adapta código de geometría de ReChord bajo GPL-3.0. La interfaz Android en Views, el dibujo en Canvas y el enlace al motor de SOP se implementaron en este proyecto. No se incorporan recursos gráficos, marcas ni paquetes de extensiones de estas aplicaciones. También se estudió el [complemento de audio para BitChord](https://github.com/RaulKong878/bitchord-lossless-extension) de RaulKong878. La referencia a un proyecto no implica afiliación ni respaldo.

## Dependencias

El [módulo Android](app/build.gradle.kts) y el [catálogo de versiones](gradle/libs.versions.toml) indican los componentes y versiones solicitados. Entre ellos están AndroidX, Media3, Material, NewPipeExtractor, OkHttp, Kuromoji e IPADIC, LAME, Google ML Kit, JUnit y JSON-java. Gradle incluye su propio wrapper.

Esta lista identifica dependencias directas. Antes de distribuir binarios se debe completar el inventario de dependencias transitivas, revisar los términos aplicables a los servicios y los recursos de pronunciación y adjuntar los avisos que correspondan.


## Diccionarios de pronunciación

El [generador](tools/gen_pron.py) selecciona lecturas por carácter, normaliza los tonos del mandarín y extrae lecturas de palabras que difieren de la lectura individual. Los resultados están en [assets/pron](app/src/main/assets/pron). Las tablas de datos mantienen las condiciones de sus fuentes.

| Tabla | Datos transformados | Atribución y licencia de referencia |
| --- | --- | --- |
| `zh_c.txt` | Lecturas individuales en mandarín y cantonés | [Unihan de Unicode, Inc.](https://www.unicode.org/charts/unihan.html), [Unicode License v3](https://www.unicode.org/license.txt) y [Rime Cantonese](https://github.com/CanCLID/rime-cantonese) de CanCLID, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| `zh_w.txt` | Palabras y tonos en mandarín | Colaboradores de [CC-CEDICT](https://www.mdbg.net/chinese/dictionary?page=cc-cedict), continuación de CEDICT de Paul Denisowski. Adaptación bajo [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) |
| `yue_w.txt` | Palabras cantonesas en jyutping | [CanCLID y colaboradores de Rime Cantonese](https://github.com/CanCLID/rime-cantonese), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |

Se incluye un [aviso de Unicode v3](avisos/Unicode-3.0.txt). Las versiones exactas de los tres diccionarios de entrada deben cotejarse antes de la distribución. Para regenerar las tablas, prepara los archivos indicados en la cabecera del generador y ejecuta `python tools/gen_pron.py entradas salida` en una carpeta de trabajo independiente.

### Catálogos y extensiones de audio

Referencia de diseño de [UMtify de UjjalMallik y colaboradores](https://github.com/UjjalMallik/UMtify/tree/38544936150c8c48ed904368084c6e57a8e3a3f6/app/src/main), GPL-3.0. Se estudiaron el catálogo, el registro y la separación entre búsqueda, resolución y comprobación de la pista. El lector de manifiestos y los controles de SOP son implementaciones propias. [Alcance y pruebas](avisos/CatalogosAudio.md).

Integración activa bajo GPL-3.0 desde [UMtify](https://github.com/UjjalMallik/UMtify) (y base de extensiones [Orpheon](https://github.com/kota-zo/Orpheon)):
- `app/src/main/assets/extensions/curated-catalog.json`, `Qobuz.zip` (1.0.7), `Lossless FLAC.zip` (1.1.1) y `prelude.js`
- `JioSaavnSop.kt` adaptado de `JioSaavnService.kt` (UMtify, GPL-3.0)
- `MotorExtensiones.kt` adaptado de `ExtensionRuntime.kt` (UMtify / Orpheon, GPL-3.0) sobre Mozilla Rhino 1.8.1 (MPL-2.0)

La [extensión de guardado](guardaPrueba/README.md) toma como referencia los sondeos y la reanudación de UMtify (UjjalMallik y colaboradores, GPL-3.0). El tratamiento de cristal en Views es propio, con [Mystify](https://github.com/Angelydapeely56/Stopify) como referencia visual.

### Reproducción móvil

Se consultó [LocalDomPoTokenProvider de PipePipeClient](https://github.com/InfinityLoop1308/PipePipeClient/blob/994c63ddd3596e713557ba0db6caec796c705f24/app/src/main/java/org/schabi/newpipe/youtube/LocalDomPoTokenProvider.kt) para entender la configuración del intercambio de integridad y la vinculación por sesión o contenido. Open obtiene los parámetros de la configuración pública del cliente en tiempo de ejecución. No se incorporaron constantes de acceso ni código de ese archivo.
