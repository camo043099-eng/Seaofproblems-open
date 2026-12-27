"""Banco local. Requiere ffmpeg en PATH o imageio-ffmpeg y mutagen."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import hashlib, subprocess, tempfile, re, shutil
from mutagen.flac import FLAC, Picture
from mutagen.mp4 import MP4, MP4Cover

archivos = {}
ff = shutil.which("ffmpeg")
if not ff:
    from imageio_ffmpeg import get_ffmpeg_exe
    ff = get_ffmpeg_exe()


def generar(*args):
    subprocess.run([ff, "-loglevel", "error", "-y", "-f", "lavfi", *args], check=True)


with tempfile.TemporaryDirectory() as temporal:
    raiz = Path(temporal)
    imagen = raiz / "tapa.jpg"
    generar("-i", "testsrc2=size=320x320", "-frames:v", "1", imagen)
    for album in (0, 1):
        for ext in ("flac", "m4a", "mp4"):
            f = raiz / f"{album}.{ext}"
            video = ext == "mp4"
            entrada = ["-i", "testsrc2=size=640x360:rate=24", "-f", "lavfi"] if video else []
            generar(*entrada, "-i", "sine=frequency=330:sample_rate=44100", "-t", "12",
                    "-af", "volume=0.12", "-threads", "2", f)
            if ext == "flac":
                tags = FLAC(f)
                tags.update(title="Pulso", artist="Laboratorio", albumartist="Laboratorio", tracknumber="01")
                if album:
                    tags["album"] = "Señales"
                pic = Picture()
                pic.type, pic.mime, pic.data = 3, "image/jpeg", imagen.read_bytes()
                tags.add_picture(pic)
            else:
                tags = MP4(f)
                tags["©nam"], tags["©ART"], tags["aART"] = ["Pulso"], ["Laboratorio"], ["Laboratorio"]
                tags["trkn"] = [(1, 1)]
                if album:
                    tags["©alb"] = ["Señales"]
                tags["covr"] = [MP4Cover(imagen.read_bytes(), imageformat=MP4Cover.FORMAT_JPEG)]
            tags.save()
            archivos["/" + f.name] = f.read_bytes()


class Servidor(BaseHTTPRequestHandler):
    def do_GET(self):
        datos = archivos.get(self.path)
        if not datos:
            return self.send_error(404)
        rango = self.headers.get("Range")
        inicio = 0
        if rango:
            m = re.fullmatch(r"bytes=([0-9]+)-", rango)
            if not m or int(m[1]) >= len(datos):
                return self.send_error(416)
            inicio = int(m[1])
        self.send_response(206 if rango else 200)
        if rango:
            self.send_header("Content-Range", f"bytes {inicio}-{len(datos)-1}/{len(datos)}")
        self.send_header("Content-Length", str(len(datos)-inicio))
        self.send_header("X-SHA256", hashlib.sha256(datos).hexdigest())
        self.end_headers()
        self.wfile.write(datos[inicio:])


ThreadingHTTPServer(("127.0.0.1", 18761), Servidor).serve_forever()
