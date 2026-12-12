# Тестовый «сайт с сериями» для e2e: страница на :8000, плеер во вложенном окне другого адреса (:8001),
# серии переключаются внутри плеера, ссылки на видео одноразовые (?tok=), как у настоящих сайтов.
import http.server, socketserver, threading, os, sys, time
ROOT = os.path.dirname(os.path.abspath(__file__))
LOG = open(sys.argv[1] if len(sys.argv) > 1 else "/tmp/mock.log", "a", buffering=1)
PAGE = """<!doctype html><html><head><meta charset=utf-8><title>Тестовый сериал 1 сезон смотреть</title></head>
<body style="background:#222;color:#eee"><h1>Тестовый сериал</h1>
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
class H(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        ua = self.headers.get("User-Agent", "")
        LOG.write("%s %s %s %s\n" % (time.strftime("%H:%M:%S"), self.server.server_address[1], self.path, "web" if self.headers.get("X-Requested-With") else "VLC"))
        p = self.path.split("?")[0]
        if p in ("/", "/series.html"): return self.send_text(PAGE)
        if p == "/player.html": return self.send_text(PLAYER)
        if p.startswith("/v/"):
            f = os.path.join("/tmp/mockv", os.path.basename(p))
            if not os.path.exists(f): self.send_error(404); return
            data = open(f, "rb").read()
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
