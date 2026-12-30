# Тестовый «сайт с сериями» для e2e: страница на :8000, плеер во вложенном окне другого адреса (:8001),
# серии переключаются внутри плеера, ссылки на видео одноразовые (?tok=), как у настоящих сайтов.
import http.server, socketserver, threading, os, sys, time
ROOT = os.path.dirname(os.path.abspath(__file__))
LOG = open(sys.argv[1] if len(sys.argv) > 1 else "/tmp/mock.log", "a", buffering=1)
PAGE = """<!doctype html><html><head><meta charset=utf-8><title>Тестовый сериал 1 сезон смотреть</title></head>
<body style="background:#222;color:#eee"><header><form action="/search"><input type=search name=story placeholder="Поиск"><button>Найти</button></form></header><h1>Тестовый сериал</h1>
<iframe src="http://10.0.2.2:8001/player.html" width="640" height="420" allowfullscreen></iframe></body></html>"""
PLAYER = """<!doctype html><html><head><meta charset=utf-8></head><body style="margin:0;background:#000">
<video id=v width=640 height=360 playsinline></video>
<div id=list style="display:flex;gap:4px"></div>
<script>
var cur=1, v=document.getElementById('v'), list=document.getElementById('list');
function src(n){return 'http://10.0.2.2:8001/v/ep'+n+'.mp4?tok='+Math.random().toString(36).slice(2)}
for(var i=1;i<=6;i++){(function(n){var b=document.createElement('div');b.className='ep-item'+(n==1?' active':'');
 b.textContent='Серия '+n;b.style.cssText='padding:6px;background:#444;cursor:pointer';
 b.onclick=function(){cur=n;document.querySelectorAll('.ep-item').forEach(function(x){x.classList.remove('active')});
   b.classList.add('active');v.src=src(n);v.play().catch(function(){});};list.appendChild(b);})(i)}
v.onclick=function(){ if(!v.src) v.src=src(cur); v.play().catch(function(){}); };
// как настоящие плееры: сами грузят серию «по умолчанию» (первую) чуть погодя после загрузки
setTimeout(function(){ if(!v.src){ v.src=src(cur); v.play().catch(function(){}); } }, 1200);
</script></body></html>"""
# серии прямо на странице; заголовок с диапазоном, а отмечена при открытии всегда последняя (не та, что смотрели)
RANGE = """<!doctype html><html><head><meta charset=utf-8><title>Второй сериал 1 сезон 1-6 серия смотреть</title></head>
<body style="background:#222;color:#eee"><h1>Второй сериал</h1><video id=v width=640 height=360 playsinline></video>
<div id=list style="display:flex;gap:10px"></div><script>
var cur=6, v=document.getElementById('v'), list=document.getElementById('list');
function src(n){return 'http://10.0.2.2:8001/v/ep'+n+'.mp4?tok=r'+Math.random().toString(36).slice(2)}
for(var i=1;i<=6;i++){(function(n){var b=document.createElement('button');b.className='ep-item'+(n==6?' active':'');b.textContent='Серия '+n;b.style.cssText='padding:22px;font-size:22px';
 b.onclick=function(){cur=n;document.querySelectorAll('.ep-item').forEach(function(x){x.classList.remove('active')});b.classList.add('active');v.src=src(n);v.play().catch(function(){});};list.appendChild(b);})(i)}
v.onclick=function(){ if(!v.src) v.src=src(cur); v.play().catch(function(){}); };
</script></body></html>"""
CUT = set()
class H(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        ua = self.headers.get("User-Agent", "")
        LOG.write("%s %s %s %s\n" % (time.strftime("%H:%M:%S"), self.server.server_address[1], self.path, "web" if self.headers.get("X-Requested-With") else "VLC"))
        p = self.path.split("?")[0]
        if p in ("/", "/series.html"): return self.send_text(PAGE)
        if p == "/range.html": return self.send_text(RANGE)
        if p == "/player.html": return self.send_text(PLAYER)
        if p == "/search":   # выдача поиска: карточки с обложками + боковое «Популярное» (не по запросу)
            cards = "".join('<div class="short"><a href="/film%d.html"><img data-src="/img/%d.png" src="data:image/gif;base64,R0lGODlhAQABAAAAACw="></a><div class="short-title"><a href="/film%d.html">%s</a></div></div>' % (i, i, i, t)
                            for i, t in [(1, "Тестовый сериал (2024)"), (2, "Тестовый сериал 2 сезон"), (3, "Тестовый фильм")])
            side = '<aside><a href="/pop.html"><img src="/img/9.png" alt="Совсем другой фильм"></a></aside>'
            return self.send_text('<!doctype html><html><head><meta charset=utf-8></head><body><nav><a href="/"><img src="/img/0.png">Главная</a></nav><main>%s</main>%s</body></html>' % (cards, side))
        if p.startswith("/img/"):
            import zlib, struct
            n = int(p[5:].split(".")[0] or 0); c = bytes([(n * 70) % 255, 80, 200 - n * 20 % 200])
            raw = b"".join(b"\x00" + c * 40 for _ in range(60))
            def ch(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
            png = b"\x89PNG\r\n\x1a\n" + ch(b"IHDR", struct.pack(">IIBBBBB", 40, 60, 8, 2, 0, 0, 0)) + ch(b"IDAT", zlib.compress(raw)) + ch(b"IEND", b"")
            self.send_response(200); self.send_header("Content-Type", "image/png"); self.send_header("Content-Length", str(len(png))); self.end_headers(); self.wfile.write(png); return
        if p.startswith("/slow/"):   # медленный сервер: продолжение с места, один обрыв на файл
            f = os.path.join("/tmp/mockv", os.path.basename(p))
            if not os.path.exists(f): self.send_error(404); return
            data = open(f, "rb").read(); r = self.headers.get("Range", ""); at = int(r[6:].split("-")[0]) if r.startswith("bytes=") else 0
            LOG.write("SLOW %s from=%d\n" % (p, at))
            self.send_response(206 if r else 200); self.send_header("Content-Type", "video/mp4"); self.send_header("Content-Length", str(len(data) - at))
            if r: self.send_header("Content-Range", "bytes %d-%d/%d" % (at, len(data) - 1, len(data)))
            self.end_headers()
            cut = p not in CUT and len(data) > 2000000; sent = 0
            try:
                for i in range(at, len(data), 40000):
                    if cut and sent > 1500000: CUT.add(p); LOG.write("CUT %s\n" % p); self.close_connection = True; return
                    self.wfile.write(data[i:i + 40000]); sent += 40000; time.sleep(0.1)
            except Exception: pass
            return
        if p.startswith("/stall/"):   # начало отдаём сразу, дальше соединение висит (сеть пропала) — плеер ждёт, экран не должен
            f = os.path.join("/tmp/mockv", os.path.basename(p))
            if not os.path.exists(f): self.send_error(404); return
            data = open(f, "rb").read(); r = self.headers.get("Range", ""); at = int(r[6:].split("-")[0]) if r.startswith("bytes=") else 0
            LOG.write("STALL %s from=%d\n" % (p, at)); stop = len(data) // 3
            self.send_response(206 if r else 200); self.send_header("Content-Type", "video/mp4"); self.send_header("Content-Length", str(len(data) - at)); self.send_header("Accept-Ranges", "bytes")
            if r: self.send_header("Content-Range", "bytes %d-%d/%d" % (at, len(data) - 1, len(data)))
            self.end_headers()
            try:
                if at < stop: self.wfile.write(data[at:stop]); self.wfile.flush()
                time.sleep(40)
            except Exception: pass
            self.close_connection = True; return
        if p.startswith("/hlsc/"):   # непрерывный поток (время не сбрасывается), как у настоящих сайтов
            f = os.path.join("/tmp/mockv/hlsc", os.path.basename(p))
            if not os.path.exists(f): self.send_error(404); return
            b = open(f, "rb").read()
            self.send_response(200); self.send_header("Content-Type", "application/vnd.apple.mpegurl" if f.endswith("m3u8") else "video/mp2t"); self.send_header("Content-Length", str(len(b))); self.end_headers()
            try: self.wfile.write(b)
            except Exception: pass
            return
        if p.startswith("/hls/"):
            n = os.path.basename(p)
            if n == "list.m3u8":
                b = ("#EXTM3U\n#EXT-X-TARGETDURATION:4\n" + "".join("#EXTINF:4,\nseg%d.ts\n" % i for i in range(20)) + "#EXT-X-ENDLIST\n").encode(); t = "application/vnd.apple.mpegurl"
            else: time.sleep(0.4); b = open("/tmp/mockv/seg.ts", "rb").read(); t = "video/mp2t"
            self.send_response(200); self.send_header("Content-Type", t); self.send_header("Content-Length", str(len(b))); self.end_headers()
            try: self.wfile.write(b)
            except Exception: pass
            return
        if p.startswith("/v/"):
            f = os.path.join("/tmp/mockv", os.path.basename(p))
            if not os.path.exists(f): self.send_error(404); return
            data = open(f, "rb").read()
            if os.path.basename(p).startswith("snd"):   # как у настоящих серверов: части файла и свои типы
                r = self.headers.get("Range", ""); at = int(r[6:].split("-")[0] or 0) if r.startswith("bytes=") else 0
                if at >= len(data): self.send_response(416); self.send_header("Content-Range", "bytes */%d" % len(data)); self.send_header("Content-Length", "0"); self.end_headers(); return
                self.send_response(206 if r else 200); self.send_header("Accept-Ranges", "bytes")
                self.send_header("Content-Type", {"m3u8": "application/vnd.apple.mpegurl", "ts": "video/mp2t"}.get(p.rsplit(".", 1)[-1], "video/mp4"))
                if r: self.send_header("Content-Range", "bytes %d-%d/%d" % (at, len(data) - 1, len(data)))
                self.send_header("Content-Length", str(len(data) - at)); self.end_headers()
                try: self.wfile.write(data[at:])
                except Exception: pass
                return
            self.send_response(200); self.send_header("Content-Type", "video/mp4")
            self.send_header("Content-Length", str(len(data))); self.end_headers()
            try: self.wfile.write(data)
            except Exception: pass
            return
        self.send_error(404)
    def send_text(self, t):
        b = t.encode(); self.send_response(200); self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
class S(socketserver.ThreadingMixIn, http.server.HTTPServer): daemon_threads = True; allow_reuse_address = True
for port in (8000, 8001):
    threading.Thread(target=S(("0.0.0.0", port), H).serve_forever, daemon=True).start()
while True: time.sleep(3600)
