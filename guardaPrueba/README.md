# Guardar con SOP

Extensión independiente de Android 10 o superior para archivos que la persona tiene permiso de descargar. La APK de SOP no incluye la extensión. No se inicia ninguna transferencia por reproducir un contenido.

1. Abre la extensión desde el menú de SOP o su icono. El título y el artista son referencias para la plantilla.
2. Pega de uno a seis enlaces HTTPS directos a archivos autorizados. La página de un video o un manifiesto de reproducción no son archivos descargables. No se resuelven enlaces comerciales ni se solicitan credenciales.
3. Consulta los formatos. Los sondeos se hacen en paralelo. Se rechazan las redirecciones y los archivos sin tamaño conocido. Sin pérdida prioriza FLAC. Alta y Estándar ordenan por tamaño. No se transcodifica y el tamaño no garantiza calidad.
4. Confirma un archivo. Un parcial puede continuar si conserva su ETag fuerte y el servidor responde al rango solicitado. Sin validador se vuelve a transferir desde el principio. Mantén la pantalla de la extensión abierta. No hay servicio de descarga en segundo plano.
5. El archivo completo se comprueba con MediaExtractor y se publica en Descargas/SOP mediante MediaStore. Las etiquetas y carátulas incrustadas se conservan. No se inventan etiquetas ni se añade una imagen si no viene en el original.

La plantilla reconoce {artist}, {albumartist}, {title}, {album}, {tracknumber} y {playlist}. El nombre de lista se escribe manualmente. Se puede reproducir el último archivo desde la extensión.

La actividad Ensayo y muestras.py pertenecen al banco local anterior. Ensayo es privada y no se anuncia como destino de descargas.

El diseño de los sondeos y la validación de Content-Range toma como referencia DownloadFormatResolver.kt y Downloader.kt de [UMtify](https://github.com/UjjalMallik/UMtify/tree/38544936150c8c48ed904368084c6e57a8e3a3f6/app/src/main/java/com/music/bitchord/download), de UjjalMallik y colaboradores, GPL-3.0.
