# Catálogos de reproducción

La pantalla de fuentes permite cambiar prioridades. La reproducción base permanece disponible durante la búsqueda. El orden afecta a las consultas implementadas. Una fila de configuración no demuestra que haya un servicio conectado.

| Referencia de UMtify | Alcance en SOP Open |
|---|---|
| curated-catalog.json, ModuleManager.kt | Inspección local de manifest.json y de la entrada principal de un ZIP. No se evalúa JavaScript ni se conceden permisos. |
| SourceRegistry.kt, SourceResolver.kt | Orden persistente con identificadores únicos, conservación del catálogo base y descarte de candidatos con distinta grabación. |
| AddonClient.kt | Las extensiones HTTPS de SOP necesitan un servicio de búsqueda y reproducción. Un manifiesto alojado en un repositorio estático no proporciona ese servicio. |
| LosslessAudioProvider.kt, BuiltInLosslessProvider.kt | Se comprueban cabecera, duración y formato de los candidatos. El bitrate calculado a partir del tamaño total es aproximado e incluye etiquetas. |
| JioSaavnService.kt | No hay conexión comercial ni se importa el descifrado del proveedor. |

La inspección admite hasta 64 entradas, 4 MiB descomprimidos y 64 KiB de manifiesto. El identificador, la versión y las acciones son declaraciones del autor. No sirven como prueba de origen ni de calidad. No se redistribuyen ZIP, credenciales ni proxies de terceros.

Para verificar una integración autorizada hay que registrar la fuente efectiva, la versión de la grabación, el formato leído, los bits y frecuencia disponibles, el bitrate, la latencia y el resultado del cambio. Un archivo FLAC puede proceder de una transcodificación con pérdidas. La cabecera por sí sola no permite certificar el máster.
