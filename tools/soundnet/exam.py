# Экзамен настоящим звуком: сложение волн, эхо помещений, сжатие, AAC. Только записи, которых не было в обучении.
# python exam.py <зерно> <папка> <сколько>.  Начала, концы и середины серий: реклама, заставки, титры, клубные сцены, дикторский текст в кадре.
import numpy as np,subprocess,os,json,sys
from gen import *
from scipy.signal import fftconvolve,butter,sosfilt
SR=16000; r=np.random.default_rng(int(sys.argv[1])); OUT=sys.argv[2]; N0=int(sys.argv[3]); os.makedirs(OUT,exist_ok=True)
B=Bank2(True); print({k:len(v) for k,v in B.k.items()},len(B.sp),flush=True); C={}
def W(f):
    if f not in C:
        if len(C)>150: C.clear()
        q=subprocess.run(['ffmpeg','-loglevel','error','-t','420','-i',f,'-vn','-ac','1','-ar','16000','-f','f32le','-'],capture_output=True); x=np.frombuffer(q.stdout,np.float32); C[f]=x/(np.sqrt((x**2).mean())+1e-6)*.1
    return C[f]
def cut(x,n,st=None):
    if len(x)<n: x=np.tile(x,int(np.ceil(n/len(x))))
    i=int(r.integers(0,len(x)-n+1)) if st is None else min(st,len(x)-n); return x[i:i+n].copy()
spf={}
for a,m,f in B.k['speech']: spf.setdefault(a,[]).append(f)
def env(n,a,b):
    e=np.ones(n); a=int(min(a*SR,n)); b=int(min(b*SR,n))
    if a: e[:a]=np.linspace(0,1,a)
    if b: e[-b:]*=np.linspace(1,0,b)
    return e
G=lambda d:10**(d/20)
def voice(n,dens,v):
    o=np.zeros(n); i=int(r.exponential(min(dens,.5))*SR)
    while i<n: q=v[r.integers(len(v))]; x=W(spf[q][r.integers(len(spf[q]))])[:int(r.uniform(3,10)*SR)]; k=min(len(x),n-i); o[i:i+k]+=x[:k]; i+=len(x)+int(r.exponential(dens)*SR)
    return o
def talk(n,dens): return voice(n,dens,[B.sp[r.integers(len(B.sp))] for _ in range(r.integers(1,5))])
def noise(n): N=B.k['noise']; return cut(W(N[r.integers(len(N))][2]),n)
def tune(p,b=0.): q=r.random(); L=B.k['song'] if q<p else B.k['beat'] if q<p+b else B.k['music']; f=L[r.integers(len(L))][2]; return W(f)
def room(x,t60): n=int(t60*SR); h=r.normal(0,1,n)*np.exp(-6.9*np.arange(n)/n); h/=np.sqrt((h**2).sum()); return fftconvolve(x,h)[:len(x)]
def crowd(n): return sum(room(talk(n,.2),r.uniform(.3,.9))*G(r.normal(0,3)) for _ in range(5))/2.2
def scene(n):
    t=r.random(); o=noise(n)*G(r.uniform(-32,-15))
    for _ in range(r.poisson(n/SR/15)): k=int(r.uniform(.5,4)*SR); i=int(r.integers(0,max(1,n-k))); o[i:i+k]+=(noise(k)*G(r.uniform(-15,3)))[:len(o[i:i+k])]
    if t<.66:
        v=talk(n,r.choice([.4,1.2,3,6])); o+=.7*v+room(v,r.uniform(.2,.8))*r.uniform(.1,.6) if r.random()<.6 else v
        if r.random()<.5: o+=cut(tune(.1),n)*G(r.uniform(-24,-8))*env(n,2,2)
    elif t<.74: o+=voice(n,.6,[B.sp[r.integers(len(B.sp))]])*G(1)+cut(tune(.05),n)*G(r.uniform(-20,-10))*env(n,2,2)   # рассказчик за кадром с музыкой: похоже на рекламу, но это фильм
    elif t<.84:
        o*=G(r.uniform(0,8))
        if r.random()<.5: o+=cut(tune(.1),n)*G(r.uniform(-20,-5))*env(n,2,2)
    else: o=o*G(r.uniform(2,8))+cut(tune(.15),n)*G(r.uniform(-9,-1))*env(n,r.uniform(0,5),r.uniform(0,5))
    return o
def body(n):
    P=[];c=0
    while c<n: k=int(min(n-c,r.uniform(6,80)*SR)); P.append(scene(max(k,1)));c+=k
    return np.concatenate(P)[:n]
def club(n):
    x=cut(tune(.45,.3),n); k=r.choice(['room','wall','film']); lv=r.uniform(-5,4)
    if k=='room': x=x*.6+room(x,r.uniform(.5,1.8))*r.uniform(.4,1)
    elif k=='wall': x=sosfilt(butter(4,r.uniform(250,900),'low',fs=SR,output='sos'),room(x,.8))
    o=x*G(lv)+(crowd(n)*G(lv+r.uniform(-14,-2)) if k!='film' else noise(n)*G(-15))
    if r.random()<.7: o+=talk(n,r.choice([2,5,12]))*G(max(lv,-2)+r.uniform(-1,5))
    return o*env(n,r.choice([0,0,1]),r.choice([0,0,1]))
def advert(n):
    v=voice(n,r.choice([.05,.15,.35]),[B.sp[r.integers(len(B.sp))]]); t=r.random(); o=v
    if t<.85: o=v+cut(tune(.15,.4),n)*G(r.uniform(-15,-4))
    for _ in range(r.poisson(n/SR/8)): k=int(r.uniform(.3,1.5)*SR); i=int(r.integers(0,max(1,n-k))); o[i:i+k]+=noise(k)[:len(o[i:i+k])]*G(r.uniform(-10,3))
    e=np.sqrt(np.convolve(o**2,np.ones(4000)/4000,'same'))+1e-3; o=o/e**r.uniform(.3,.8); o=o/np.sqrt((o**2).mean())*.1   # компрессор
    return o*G(r.uniform(-1,8))*env(n,r.choice([0,0,.3]),r.choice([0,0,.5]))
T=[]
for j in range(N0):
    mode=[0,2,2,0,1][j%5]; sec=300 if mode==1 else 480; o=body(sec*SR); sp=None; cl=None; ads=[]; busy=[]
    def place(k,f,at=None):
        for _ in range(300):
            i=int(r.integers(0,sec-k+1)) if at is None else at
            if all(i+k<=a-3 or i>=b+3 for a,b in busy): o[i*SR:(i+k)*SR]=f(k*SR); busy.append([i,i+k]); return [i,i+k]
            if at is not None: return None
    if mode<2 and r.random()<.75:
        k=int(r.uniform(12,140 if mode else 100)); lv=r.uniform(-3,5); sp=place(k,lambda n:cut(tune(.45),n,0 if r.random()<.35 else None)*G(lv)*env(n,r.choice([0,.3,2]),r.choice([0,1,3])),sec-k if mode else None)
    if r.random()<.4: cl=place(int(r.uniform(20,110)),club)
    for _ in range([0,1,2,1,0,1][j%6]):
        a=place(int(r.choice([r.uniform(7,16),r.uniform(12,35),r.uniform(30,70)])),advert)
        if a: ads.append(a)
    o*=G(r.uniform(-8,3)); o=np.tanh(o*1.2)/1.2; p=f'{OUT}/{j:03d}.raw'
    (o*32767).astype('<i2').tofile(OUT+'/t.r'); subprocess.run(f"ffmpeg -loglevel error -y -f s16le -ar 16000 -ac 1 -i {OUT}/t.r -af aresample=44100 -c:a aac -b:a {['64k','96k','128k'][j%3]} {OUT}/t.m4a && ffmpeg -loglevel error -y -i {OUT}/t.m4a -ac 1 -ar 16000 -f s16le {p}",shell=True,check=True)
    T.append({'f':p,'mode':mode,'span':sp,'club':cl,'ads':ads}); json.dump(T,open(OUT+'/t.json','w'))
print(len(T),'рекламы',sum(len(t['ads']) for t in T))
