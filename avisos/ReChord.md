# Reproductor de SOP Open

El 26 de diciembre de 2026 SOP Open modificó y adaptó partes de [ReChord v1.32.5](https://github.com/dabestakoh/ReChord/tree/9f867e437995d933cf0aed4cc83610789883eadf), de dabestakoh y colaboradores. Este código se distribuye bajo [GNU GPL versión 3](../LICENSE) sin garantía. Se conservan los créditos de [NOTICE](https://github.com/dabestakoh/ReChord/blob/9f867e437995d933cf0aed4cc83610789883eadf/NOTICE) relativos a estas partes.

Copyright (C) BitChord Project / Kushagra Singh (@kushagrasinghx) y colaboradores. ReChord deriva de [BitChord](https://github.com/kushagrasinghx/BitChord). Modificaciones de 2026 mantenidas por @dabestakoh y colaboradores. [Mochy Music](https://github.com/realidkroo/Mochy-Music), de @realidkroo, es la inspiración original del vinilo negro y del póster y se distribuye bajo GPL-3.0.

| Código de referencia | Adaptación a Views |
| --- | --- |
| [VinylRecord.kt](https://github.com/dabestakoh/ReChord/blob/9f867e437995d933cf0aed4cc83610789883eadf/sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/VinylRecord.kt) | Radio, posición, alcance y ángulo de la aguja según avance |
| [TapeDeck.kt](https://github.com/dabestakoh/ReChord/blob/9f867e437995d933cf0aed4cc83610789883eadf/sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/TapeDeck.kt) | Geometría de carretes y transferencia de la cinta por área |
| [SpeakerDriver.kt](https://github.com/dabestakoh/ReChord/blob/9f867e437995d933cf0aed4cc83610789883eadf/sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/SpeakerDriver.kt) | Proporciones del altavoz y arco del indicador |
| [AlternateNowPlaying.kt](https://github.com/dabestakoh/ReChord/blob/9f867e437995d933cf0aed4cc83610789883eadf/sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/AlternateNowPlaying.kt) | Curva inferior de la imagen del póster y disposición lateral de controles |

Los cambios viven en GeometriaDisco.kt, Mecanica.kt, EscenaDisco.kt, PanelPortada.kt y MainActivity.kt. Sustituyen los componentes Compose por cálculo Kotlin, Canvas y controles de Android e integran reproducción y navegación de SOP. Se añadió un casete propio a partir de la referencia visual de UMtify, independiente del magnetófono. Las marcas y las carátulas de los ejemplos de los proyectos de origen no forman parte de esta distribución.
