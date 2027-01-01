# Сборка «серий» из записей: сцены с речью, фоном и шумами, музыкальные сцены без речи, заставка, титры.
import numpy as np,pickle
FPS=25
class Bank:
    def __init__(s,test):
        R=pickle.load(open('/tmp/tr/src.pkl','rb')); T_M={'vt','fc','mg','flare'}; sp=sorted({r[1] for r in R if r[0]=='speech' and r[1].startswith('p')}); T_S=set(sp[::5])|{'tenvad'}
        so=sorted([r for r in R if r[0]=='song'],key=lambda r:r[2]); T_O={r[2] for r in so[::4]}
        # «instrumental» и вокал одной песни лежат в одной папке: делим по папкам
        d=sorted({r[2].rsplit('/',1)[0] for r in so}); T_D=set(d[::4])
        g=lambda r:(r[1] in T_M) if r[0]=='music' else (r[1] in T_S) if r[0]=='speech' else (r[2].rsplit('/',1)[0] in T_D) if r[0]=='song' else (hash_(r[2])%5==0)
        P=[r for r in R if g(r)==test]
        s.k={k:[(r[1],r[3],r[2]) for r in P if r[0]==k] for k in('music','song','speech','noise')}
        s.by={}
        for a,m,f in s.k['speech']: s.by.setdefault(a,[]).append(m)
        s.sp=[k for k,v in s.by.items() if sum(map(len,v))>200]
def hash_(x):
    h=5381
    for c in x: h=(h*33+ord(c))&0xffffffff
    return h
db=lambda v:10**(v/10)
def take(m,n,rng,start=None):
    m=m.astype(np.float32)**2
    if len(m)>=n:
        i=rng.integers(0,len(m)-n+1) if start is None else min(start,len(m)-n); return m[i:i+n]
    r=int(np.ceil(n/len(m))); return np.tile(m,(r,1))[:n]
def eq(rng,s=4):
    k=np.interp(np.arange(48),np.linspace(0,47,5),rng.normal(0,s,5)); return db(k).astype(np.float32)
def fade(n,a,b):
    e=np.ones(n,np.float32)
    if a>0: a=min(a,n); e[:a]=np.linspace(0,1,a)**2
    if b>0: b=min(b,n); e[-b:]*=np.linspace(1,0,b)**2
    return e[:,None]
class Synth:
    def __init__(s,bank,seed): s.b=bank; s.r=np.random.default_rng(seed)
    def tune(s,song=.35): return s.b.k['song' if s.r.random()<song else 'music'][s.r.integers(len(s.b.k['song'] if False else s.b.k['music']))] if False else (lambda L:L[s.r.integers(len(L))])(s.b.k['song'] if s.r.random()<song else s.b.k['music'])
    def talk(s,n,dens=None):   # речь 1–4 голосов с паузами
        r=s.r; o=np.zeros((n,48),np.float32); lab=np.zeros(n,np.float32); v=[s.b.sp[r.integers(len(s.b.sp))] for _ in range(r.integers(1,5))]; e=[eq(r,3)*db(r.normal(0,2.5)) for _ in v]
        dens=dens if dens is not None else r.choice([.4,1.2,3.,6.]); i=int(r.exponential(dens)*FPS*.5)
        while i<n:
            q=r.integers(len(v)); L=s.b.by[v[q]]; m=L[r.integers(len(L))]
            if len(m)>150: m=take(m,150,r)
            else: m=m.astype(np.float32)**2
            k=min(len(m),n-i); o[i:i+k]+=m[:k]*e[q]; lab[i:i+k]=1; i+=len(m)+int(r.exponential(dens)*FPS)
        return o,lab
    def amb(s,n):
        r=s.r; o=np.full((n,48),1e-9,np.float32); 
        if r.random()<.85:
            N=s.b.k['noise']; o+=take(N[r.integers(len(N))][1],n,r)*eq(r,4)*db(r.uniform(-32,-14))
        for _ in range(r.poisson(n/FPS/r.choice([6,15,60]))):   # отдельные звуки
            N=s.b.k['noise']; m=take(N[r.integers(len(N))][1],int(r.integers(10,120)),r); i=r.integers(0,n); k=min(len(m),n-i); o[i:i+k]+=m[:k]*db(r.uniform(-18,4))
        return o
    def bed(s,n,lv):
        r=s.r; m=take(s.tune(.12)[1],n,r)*eq(r,3)*db(lv); return m*fade(n,int(r.choice([0,25,75,150])),int(r.choice([0,25,75,150])))
    def scene(s,n):   # -> мощность, речь, музыка
        r=s.r; t=r.random(); o=s.amb(n); sp=np.zeros(n,np.float32); mu=np.zeros(n,np.float32)
        if t<.66:
            a,sp=s.talk(n); o+=a
            if r.random()<.5: o+=s.bed(n,r.uniform(-24,-7)); mu[:]=1
        elif t<.80: # без речи: шаги, драка, природа
            o*=db(r.uniform(0,8))
            if r.random()<.5: o+=s.bed(n,r.uniform(-20,-4)); mu[:]=1
        elif t<.94: # музыкальная сцена («монтаж»): музыка громкая, но поверх живёт сцена
            o=o*db(r.uniform(2,8))+s.bed(n,r.uniform(-9,0)); mu[:]=1
            if r.random()<.35: a,sp=s.talk(n,r.uniform(5,12)); o+=a
        return o,sp,mu
    def theme(s,n,tail=False):
        r=s.r; L=s.tune(.45); m=L[1]; st=0 if r.random()<.35 else int(r.integers(0,max(1,len(m)-n)))
        o=take(m,n,r,st)*eq(r,3)*db(r.uniform(-4,6)); o=o*fade(n,int(r.choice([0,0,5,25,60])),int(r.choice([0,5,25,60,100])) if not tail else int(r.choice([0,50,150])))+1e-9
        sp=np.zeros(n,np.float32)
        if r.random()<.22:   # закадровый голос поверх («озвучено студией…», название)
            k=int(min(n,r.integers(40,250))); i=int(r.integers(0,n-k+1)); a,l=s.talk(k,.5); o[i:i+k]=o[i:i+k]*db(-5)+a; sp[i:i+k]=l
        if r.random()<.12: o+=s.amb(n)*db(-3)
        return o,sp
    def body(s,n):
        r=s.r; P=[];S=[];U=[];c=0
        while c<n:
            k=int(min(n-c,r.integers(8*FPS,90*FPS))) if r.random()<.8 else int(min(n-c,r.integers(3*FPS,12*FPS)))
            if k<10: k=n-c
            o,a,b=s.scene(k)
            if r.random()<.15: q=min(k,int(r.integers(5,40))); o[-q:]*=1e-3
            P.append(o);S.append(a);U.append(b);c+=k
        return np.concatenate(P),np.concatenate(S),np.concatenate(U)
    def episode(s,sec,tail):
        r=s.r; n=sec*FPS; o,sp,mu=s.body(n); th=np.zeros(n,np.float32); spans=[]
        if not tail:
            if r.random()<.82:
                k=int(r.choice([r.integers(12,30),r.integers(25,60),r.integers(50,100),r.integers(85,130)],p=[.2,.35,.25,.2])*FPS); k=min(k,n//2)
                i=0 if r.random()<.15 else int(min(n-k,r.choice([r.integers(0,60*FPS),r.integers(0,max(1,n-k))])))
                spans.append((i,k))
        elif r.random()<.88:
            k=int(min(n*.85,r.choice([r.integers(15,45),r.integers(40,100),r.integers(80,220)],p=[.3,.45,.25])*FPS)); post=int(r.choice([0,0,0,r.integers(5,60)])*FPS); i=max(0,n-k-post); k=min(k,n-i); spans.append((i,k))
            if r.random()<.35:   # титровая музыка начинается ещё под последней сценой
                q=min(i,int(r.integers(5,40)*FPS)); 
        for i,k in spans:
            t,l=s.theme(k,tail); o[i:i+k]=t; sp[i:i+k]=l; mu[i:i+k]=1; th[i:i+k]=1
        g=db(r.uniform(-14,6)); o=o*eq(r,2.5)*g
        if r.random()<.5: o[:,int(r.integers(38,48)):]*=1e-2
        x=10*np.log10(o+db(r.uniform(-75,-60)))
        if r.random()<.4: # лёгкое сжатие громкости
            e=10*np.log10(o.mean(1)+1e-8); e=np.convolve(e,np.ones(25)/25,'same'); x-=(np.maximum(e-np.percentile(e,60),0)*r.uniform(.2,.6))[:,None]
        z=lambda v:(v[:sec*FPS].reshape(sec,FPS).mean(1)>.4 if v is not th else v.reshape(sec,FPS).mean(1)).astype(np.float32)
        return x.astype(np.float32),z(sp),z(mu),z(th),[(i/FPS,(i+k)/FPS) for i,k in spans]
