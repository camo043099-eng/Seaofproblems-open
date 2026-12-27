# Extensión de ensayo de guardado

Aplicación independiente para Android 10 o superior. SOP Open no la incluye en su APK. Solo guarda seis variantes de una señal sintética de 12 segundos y un patrón de video. Ignora los enlaces externos recibidos. No es un proveedor comercial.

1. Instala Python, mutagen y ffmpeg o imageio-ffmpeg. Ejecuta `python guardaPrueba/muestras.py` en el equipo.
2. Con un dispositivo de pruebas conectado, ejecuta `adb reverse tcp:18761 tcp:18761` y `./gradlew :guardaPrueba:installDebug`.
3. Abre Guardado de prueba. Elige álbum y formato. La plantilla acepta {artist}, {albumartist}, {title}, {album}, {tracknumber} y {playlist}. Las etiquetas y la imagen vienen del servidor de ensayo.
4. Interrumpe la transferencia y pulsa el mismo formato para reanudar un parcial. Comprueba el estado HTTP 206 en el servidor. Si el contenido cambió se descarta al fallar la suma de comprobación.
5. Retira el túnel con `adb reverse --remove tcp:18761` y comprueba la reproducción local.

El servidor solo escucha en la interfaz local. La suma identifica errores de transferencia y no autentica el servidor. No exponerlo a internet. La interfaz de prueba funciona en primer plano y no incluye cola persistente.
