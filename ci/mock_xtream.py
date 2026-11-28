#!/usr/bin/env python3
"""
Faux serveur Xtream Codes pour tester l'app sur l'émulateur, sans toucher au vrai abonnement.

Sert : player_api.php (compte, catégories, chaînes, guide, films, séries), des flux vidéo
générés par ffmpeg (TS en direct, HLS, MP4), des logos, et quelques pannes volontaires :
  - chaîne 3  : le serveur refuse (403)
  - chaîne 5  : le flux coupe au bout de quelques secondes (test de reconnexion)
  - chaîne 7  : erreur 500 une fois sur deux
Usage : mock_xtream.py <dossier_medias> [port]
"""
import base64, json, os, re, sys, threading, time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

MEDIA = sys.argv[1] if len(sys.argv) > 1 else "media"
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8080
HOST = f"http://10.0.2.2:{PORT}"  # adresse de l'ordinateur vue depuis l'émulateur
LOG = open(os.path.join(MEDIA, "requests.log"), "a", buffering=1)
flaky = {"n": 0}

def b64(s): return base64.b64encode(s.encode()).decode()

LIVE_CATS = [("1", "Infos"), ("2", "Sport"), ("3", "Cinéma"), ("4", "Jeunesse")]
NAMES = ["Monde 24", "Info Léman", "Chaîne Refus", "Sport Arena", "Chaîne Coupure", "Ciné Club",
         "Chaîne Instable", "Planète Bleue", "Musique+", "Kids TV", "Docu Max", "Météo Live",
         "Arena 2", "Ciné Classic", "Junior", "Actu Monde", "Série Club", "Rire TV", "Cuisine+", "Voyage"]
CHANNELS = []
for i, n in enumerate(NAMES, start=1):
    CHANNELS.append({
        "num": i, "name": n, "stream_type": "live", "stream_id": i,
        "stream_icon": f"{HOST}/img/{i}.png" if i % 4 else None,   # quelques chaînes sans logo
        "epg_channel_id": f"ch{i}", "category_id": LIVE_CATS[(i - 1) % 4][0],
        "tv_archive": 1 if i % 2 else 0, "tv_archive_duration": "3" if i % 2 else None,
    })

TITLES = ["Le journal", "Météo", "Grand reportage", "Débat", "Magazine", "Film du soir", "Documentaire", "Série"]

def epg(stream_id, short=False):
    now = int(time.time())
    start0 = now - (now % 1800) - 6 * 3600
    out = []
    for k in range(40):
        s = start0 + k * 1800; e = s + 1800
        if short and e < now: continue
        lt = time.localtime(s)
        out.append({
            "id": str(k), "epg_id": str(stream_id),
            "title": b64(f"{TITLES[(k + stream_id) % len(TITLES)]} {k}"),
            "description": b64("Description de l'émission de test, avec des accents : é à ç."),
            "start": time.strftime("%Y-%m-%d %H:%M:%S", lt),
            "end": time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(e)),
            "start_timestamp": str(s), "stop_timestamp": str(e),
            "now_playing": 1 if s <= now < e else 0,
            "has_archive": 1 if e < now else 0,
        })
        if short and len(out) >= 4: break
    return {"epg_listings": out}

VOD_CATS = [("10", "Action"), ("11", "Comédie")]
MOVIES = [{"num": i, "name": f"Film test {i}", "stream_id": 100 + i,
           "stream_icon": f"{HOST}/img/p{i % 5}.png", "rating": str(5 + i % 5),
           "category_id": VOD_CATS[i % 2][0], "container_extension": "mp4" if i % 3 else None}
          for i in range(1, 41)]
SER_CATS = [("20", "Drame"), ("21", "Animation")]
SERIES = [{"num": i, "name": f"Série test {i}", "series_id": 200 + i, "cover": f"{HOST}/img/p{i % 5}.png",
           "plot": "Résumé de la série.", "rating": "8.1", "category_id": SER_CATS[i % 2][0]}
          for i in range(1, 21)]

def series_info(sid):
    eps = {}
    for s in (1, 2):
        eps[str(s)] = [{"id": f"{sid}{s}{e}", "episode_num": e, "title": f"Épisode {e}",
                        "container_extension": "mkv", "season": s,
                        "info": {"plot": "Résumé de l'épisode.", "duration_secs": "120"}} for e in range(1, 5)]
    # une série sur deux renvoie les épisodes sous forme de liste (variante de certains serveurs)
    if sid % 2: eps = [eps["1"], eps["2"]]
    return {"info": {"name": f"Série {sid}", "plot": "Résumé de la série de test.", "genre": "Drame",
                     "releaseDate": "2024-01-01", "rating": "8.1", "backdrop_path": [f"{HOST}/img/p1.png"]},
            "episodes": eps}

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass

    def send_json(self, obj):
        data = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers(); self.wfile.write(data)

    def send_file(self, path, ctype, limit_bytes=None):
        size = os.path.getsize(path)
        rng = self.headers.get("Range")
        start, end = 0, size - 1
        if rng and limit_bytes is None:
            m = re.match(r"bytes=(\d*)-(\d*)", rng)
            if m:
                if m.group(1): start = int(m.group(1))
                if m.group(2): end = int(m.group(2))
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        else:
            self.send_response(200)
        if limit_bytes is not None:
            end = min(end, limit_bytes)
            self.send_header("Connection", "close")
        else:
            self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        with open(path, "rb") as f:
            f.seek(start); left = end - start + 1
            try:
                while left > 0:
                    chunk = f.read(min(65536, left))
                    if not chunk: break
                    self.wfile.write(chunk); left -= len(chunk)
            except (BrokenPipeError, ConnectionResetError):
                pass

    def stream_live(self, path, cut_after=None):
        """Direct TS : envoi à la vitesse réelle, sans longueur connue (comme un vrai serveur)."""
        self.send_response(200)
        self.send_header("Content-Type", "video/mp2t")
        self.send_header("Connection", "close")
        self.end_headers()
        rate = 120_000  # octets/s ~ débit du fichier généré, avec de l'avance au début
        sent, t0 = 0, time.time()
        try:
            with open(path, "rb") as f:
                while True:
                    chunk = f.read(32768)
                    if not chunk: break
                    self.wfile.write(chunk); sent += len(chunk)
                    if cut_after and time.time() - t0 > cut_after: return
                    ahead = sent / rate - (time.time() - t0)
                    if ahead > 6: time.sleep(ahead - 6)
        except (BrokenPipeError, ConnectionResetError):
            pass
        self.close_connection = True

    def do_GET(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        LOG.write(f"{time.strftime('%H:%M:%S')} {self.path}\n")
        p = u.path
        if p == "/player_api.php":
            if q.get("username", [""])[0] != "test" or q.get("password", [""])[0] != "test":
                return self.send_json({"user_info": {"auth": 0}})
            a = q.get("action", [None])[0]
            sid = int(q.get("stream_id", ["0"])[0] or 0)
            if a is None:
                return self.send_json({"user_info": {"username": "test", "auth": 1, "status": "Active",
                    "exp_date": str(int(time.time()) + 30 * 86400), "max_connections": "1",
                    "allowed_output_formats": ["m3u8", "ts"]},
                    "server_info": {"timezone": "Europe/Zurich", "url": "10.0.2.2", "port": str(PORT)}})
            if a == "get_live_categories": return self.send_json([{"category_id": c, "category_name": n, "parent_id": 0} for c, n in LIVE_CATS])
            if a == "get_live_streams": return self.send_json(CHANNELS)
            if a == "get_short_epg": return self.send_json(epg(sid, short=True))
            if a == "get_simple_data_table": return self.send_json(epg(sid))
            if a == "get_vod_categories": return self.send_json([{"category_id": c, "category_name": n} for c, n in VOD_CATS])
            if a == "get_vod_streams":
                cat = q.get("category_id", [None])[0]
                return self.send_json([m for m in MOVIES if cat is None or m["category_id"] == cat])
            if a == "get_vod_info":
                vid = int(q.get("vod_id", ["0"])[0])
                return self.send_json({"info": {"plot": "Résumé du film de test.", "genre": "Action", "releasedate": "2023-06-01",
                    "duration": "00:02:00", "rating": "7.5", "backdrop_path": [f"{HOST}/img/p2.png"], "cast": "Acteur A, Actrice B",
                    "director": "Réalisatrice C"}, "movie_data": {"stream_id": vid, "container_extension": None}})
            if a == "get_series_categories": return self.send_json([{"category_id": c, "category_name": n} for c, n in SER_CATS])
            if a == "get_series":
                cat = q.get("category_id", [None])[0]
                return self.send_json([s for s in SERIES if cat is None or s["category_id"] == cat])
            if a == "get_series_info": return self.send_json(series_info(int(q.get("series_id", ["0"])[0])))
            return self.send_json([])
        m = re.match(r"^/live/test/test/(\d+)\.(ts|m3u8)$", p)
        if m:
            cid, ext = int(m.group(1)), m.group(2)
            if cid == 3: self.send_response(403); self.send_header("Content-Length", "0"); self.end_headers(); return
            if cid == 7:
                flaky["n"] += 1
                if flaky["n"] % 2: self.send_response(500); self.send_header("Content-Length", "0"); self.end_headers(); return
            if ext == "m3u8": return self.send_file(os.path.join(MEDIA, "hls", "index.m3u8"), "application/vnd.apple.mpegurl")
            return self.stream_live(os.path.join(MEDIA, "live.ts"), cut_after=6 if cid == 5 else None)
        m = re.match(r"^/live/test/test/(.+\.ts)$", p) or re.match(r"^/hls/(.+\.ts)$", p)
        if m: return self.send_file(os.path.join(MEDIA, "hls", os.path.basename(m.group(1))), "video/mp2t")
        if re.match(r"^/series/test/test/\w+\.\w+$", p):
            return self.send_file(os.path.join(MEDIA, "episode_ac3.mkv"), "video/x-matroska")
        if re.match(r"^/movie/test/test/\w+\.\w+$", p):
            return self.send_file(os.path.join(MEDIA, "movie.mp4"), "video/mp4")
        if re.match(r"^/timeshift/test/test/\d+/[\d:-]+/\d+\.ts$", p):
            return self.stream_live(os.path.join(MEDIA, "live.ts"))
        m = re.match(r"^/img/(\w+)\.png$", p)
        if m and os.path.exists(os.path.join(MEDIA, "img", m.group(1) + ".png")):
            return self.send_file(os.path.join(MEDIA, "img", m.group(1) + ".png"), "image/png")
        self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers()

if __name__ == "__main__":
    srv = ThreadingHTTPServer(("0.0.0.0", PORT), H)
    srv.daemon_threads = True
    print(f"Faux serveur Xtream sur le port {PORT}", flush=True)
    srv.serve_forever()
