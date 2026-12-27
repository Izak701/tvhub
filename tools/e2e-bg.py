import http.server,os,re,time,socketserver,hashlib,json,glob
A={'kino':glob.glob('kino/app/build/outputs/apk/debug/*.apk')[0],'launcher':glob.glob('launcher/app/build/outputs/apk/debug/*.apk')[0]}
B={k:open(v,'rb').read() for k,v in A.items()}
J=json.dumps({"apps":[{"pkg":p,"code":9999,"name":"99.0","url":f"http://10.0.2.2:8000/apk/{k}","sha256":hashlib.sha256(B[k]).hexdigest(),"notes":"тест"} for k,p in(('kino','com.kino.app'),('launcher','com.example.tvlauncher'))]}).encode()
PAD='<!-- '+'x'*2000+' -->'
card=lambda s,i:f'<div class="item"><a href="/film-{s}-{i}.html" title="Тест фильм {s}{i}"><img src="/i{i}.jpg" alt="x"></a></div>'
class H(http.server.BaseHTTPRequestHandler):
    def log_message(s,*a): pass
    def out(s,b,t='text/html; charset=utf-8'):
        s.send_response(200); s.send_header('Content-Type',t); s.send_header('Content-Length',str(len(b))); s.end_headers(); s.wfile.write(b)
    def do_GET(s):
        h=s.headers.get('Host','')[:1]; p=s.path
        print(time.strftime('%X'),h,p[:60],s.headers.get('Range',''),flush=True)
        if p.startswith('/updates'): return s.out(J,'application/json')
        if p.startswith('/apk/'):
            d=B[p[5:]]; m=re.match(r'bytes=(\d+)-(\d*)',s.headers.get('Range','')); a,z=0,len(d)-1
            if m: a=int(m[1]); z=int(m[2]) if m[2] else z
            s.send_response(206 if m else 200); s.send_header('Content-Length',str(z-a+1))
            if m: s.send_header('Content-Range',f'bytes {a}-{z}/{len(d)}')
            s.end_headers(); step=max(65536,len(d)//400)
            try:
                for q in range(a,z+1,step): s.wfile.write(d[q:min(q+step,z+1)]); time.sleep(.3 if z-a<len(d)*.5 else .08)
            except OSError: pass
            return
        if p.startswith('/s?') and h=='a': return s.out(('<html><body>'+PAD+''.join(card('a',i) for i in range(6))+'</body></html>').encode())
        if p.startswith('/s?'):
            c=json.dumps(''.join(card('b',i) for i in range(6)))
            return s.out(('<html><body>'+PAD+'<input autofocus id=q style="width:100%;height:90px"><div id=r></div><script>document.getElementById("q").focus();setTimeout(function(){document.getElementById("r").innerHTML='+c+'},5500)</script></body></html>').encode())
        s.out(b'<html><body>film</body></html>')
class S(socketserver.ThreadingMixIn,http.server.HTTPServer): daemon_threads=True
S(('',8000),H).serve_forever()
