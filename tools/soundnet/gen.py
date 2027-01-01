# Серии для обучения: пересказы, анонсы, заставки (и короткие), сцены с музыкой внутри (клуб, концерт, машина) и рекламные вставки.
from synth import *
from scipy.signal import lfilter
class Bank2(Bank):
    def __init__(s,test):
        super().__init__(test); R=pickle.load(open('/tmp/tr/src.pkl','rb')); s.k['beat']=[(r[1],r[3],r[2]) for r in R if r[0]=='beat' and (hash_(r[2])%5==0)==test]
class Full(Synth):
    pclub=.13
    def pick(s,p):   # p — доли: песня, бит, иначе музыка
        r=s.r; q=r.random(); L=s.b.k['song' if q<p[0] else 'beat' if q<p[0]+p[1] else 'music']; return L[r.integers(len(L))]
    def tune(s,song=.35): return s.pick((song,.06))
    def smear(s,m,tau): a=np.exp(-1/(tau*FPS)); return lfilter([1-a],[1,-a],m,axis=0).astype(np.float32)
    def low(s,cut,sl=1.2): return db(-np.maximum(0,np.arange(48)-cut)*sl).astype(np.float32)
    def crowd(s,n):
        r=s.r; k=int(r.integers(3,7)); L=min(n,int(r.integers(8,20))*FPS); o=np.zeros((L,48),np.float32)
        for _ in range(k): o+=s.talk(L,.25)[0]*db(r.normal(0,3))
        o=np.tile(o/k,(n//L+1,1))[:n]; o=.6*o+s.smear(o,r.uniform(.2,.8)); N=s.b.k['noise']
        return o+take(N[r.integers(len(N))][1],n,r)*eq(r,3)*db(r.uniform(-18,-6))
    def club(s,n):
        r=s.r; m=s.pick((.45,.35))[1]; st=int(r.integers(0,max(1,len(m)-n))); o=take(m,n,r,st)*eq(r,4)
        if r.random()<.3: # монтаж скачет по песне
            c=0
            while c<n: k=int(min(n-c,r.integers(5,40)*FPS)); o[c:c+k]=take(m,k,r); c+=k
        kind=r.choice(['room','wall','open','clean','small'],p=[.38,.14,.14,.22,.12]); lv=r.uniform(-7,5)
        if kind=='room': o=.5*o+r.uniform(.4,1.3)*s.smear(o,r.uniform(.2,1.))
        elif kind=='wall': o=s.smear(o,.4)*s.low(r.integers(6,18)); lv-=4
        elif kind=='open': # зашли внутрь, вышли на улицу
            q=np.zeros(n,np.float32); a=int(r.integers(0,max(1,n//2))); b=int(r.integers(max(a+1,n//2),n+1)); q[a:b]=1; q=np.convolve(q,np.ones(8)/8,'same')[:,None]; o=o*q+s.smear(o,.4)*s.low(r.integers(6,16))*db(-6)*(1-q)
        elif kind=='small': k=np.arange(48); o=o*(np.exp(-((k-r.uniform(18,28))/r.uniform(7,13))**2)+.003).astype(np.float32); lv-=r.uniform(2,12)
        o=o*db(lv); mu=np.ones(n,np.float32); sp=np.zeros(n,np.float32)
        if r.random()<(.25 if kind in('clean','small') else .85): o+=s.crowd(n)*db(lv+r.uniform(-16,0))
        else: o+=s.amb(n)*db(r.uniform(-2,6))
        if r.random()<.72: # говорят, перекрикивают
            a,sp=s.talk(n,r.choice([1.,3.,8.,16.]))
            if r.random()<.5: d=np.convolve(sp,np.ones(12)/12,'same')[:,None]; o=o*(1-d*(1-db(r.uniform(-10,-2))))
            o+=a*db(max(lv,-3)+r.uniform(-2,7))
        return o*fade(n,int(r.choice([0,0,0,10,50])),int(r.choice([0,0,0,10,50])))+1e-9,sp,mu
    def scene(s,n):
        r=s.r
        if n>=8*FPS and r.random()<s.pclub: return s.club(n)
        o,a,b=super().scene(n)
        if r.random()<.4: o=.65*o+r.uniform(.2,.9)*s.smear(o,r.uniform(.08,.5))   # помещение
        return o,a,b
    def recap(s,n):
        r=s.r; src=[]
        for _ in range(int(r.integers(4,9))): k=int(r.integers(6*FPS,16*FPS)); o,a,b=s.scene(k); src.append((o*eq(r,1.5)*db(r.normal(0,2)),a))
        o=np.full((n,48),1e-8,np.float32); sp=np.zeros(n,np.float32); i=0; mean=r.choice([1.6,2.8,4.5])
        if r.random()<.5: k=int(min(n,r.integers(40,130))); a,l=s.talk(k,.3); o[:k]+=a*db(3); sp[:k]=l; i=int(k*r.uniform(.6,1))
        while i<n:
            q,a=src[r.integers(len(src))]; k=int(min(n-i,np.clip(r.exponential(mean)+.8,.7,9)*FPS,len(q))); st=int(r.integers(0,len(q)-k+1)); e=fade(k,int(r.choice([0,0,3])),int(r.choice([0,0,3,8])))
            o[i:i+k]+=q[st:st+k]*e; sp[i:i+k]=np.maximum(sp[i:i+k],a[st:st+k]); i+=k
            if r.random()<.25: i+=int(r.integers(2,20))
        mu=np.zeros(n,np.float32)
        if r.random()<.8: o+=s.bed(n,r.uniform(-17,-3)); mu[:]=1
        if r.random()<.25: k=int(min(n,r.integers(60,max(61,n)))); i=int(r.integers(0,n-k+1)); a,l=s.talk(k,2.); o[i:i+k]=o[i:i+k]*db(-5)+a*db(2); sp[i:i+k]=np.maximum(sp[i:i+k],l)
        return o,sp,mu
    def voice(s,n,gap):   # один диктор без пауз
        r=s.r; o=np.zeros((n,48),np.float32); l=np.zeros(n,np.float32); L=s.b.by[s.b.sp[r.integers(len(s.b.sp))]]; i=int(r.exponential(.5)*FPS)
        while i<n:
            m=L[r.integers(len(L))]; k=min(len(m),n-i,int(r.integers(60,300))); o[i:i+k]+=m[:k].astype(np.float32)**2; l[i:i+k]=1; i+=k+int(r.exponential(gap)*FPS)
        return o*eq(r,2),l
    def advert(s,n):   # вставка: диктор, плотная музыка под ним, щелчки и отбивки, звук сжат и ровный, комнаты не слышно
        r=s.r; o=np.full((n,48),1e-8,np.float32); sp=np.zeros(n,np.float32); mu=np.zeros(n,np.float32); c=0
        while c<n:
            k=n-c if n-c<16*FPS or r.random()<.55 else int(r.integers(7*FPS,min(n-c-5*FPS,35*FPS)+1)); t=r.random(); q=np.full((k,48),1e-8,np.float32); l=np.zeros(k,np.float32)
            if t<.9:
                q,l=s.voice(k,r.choice([.05,.15,.35]))
                if r.random()<.2: a,b=s.voice(k,1.5); q+=a; l=np.maximum(l,b)
            if t<.8 or t>=.9:
                m=take(s.pick((.15,.4))[1],k,r)*eq(r,4)*db(r.uniform(-15,-3) if t<.8 else r.uniform(-3,2)); mu[c:c+k]=1
                if t<.8 and r.random()<.5: d=np.convolve(l,np.ones(8)/8,'same')[:,None]; m=m*(1-d*(1-db(r.uniform(-9,-2))))
                q=q+m
            for _ in range(r.poisson(k/FPS/8)):   # звон монет, свист, удар
                N=s.b.k['noise']; w=int(r.integers(8,40)); i=int(r.integers(0,max(1,k-w))); q[i:i+w]+=take(N[r.integers(len(N))][1],w,r)[:len(q[i:i+w])]*db(r.uniform(-10,4))
            e=10*np.log10(q.mean(1)+1e-7); e=np.convolve(np.pad(e,6,'edge'),np.ones(13)/13,'valid'); q=q*db(-(e-np.median(e)).clip(-15,15)*r.uniform(.3,.85))[:,None]
            o[c:c+k]=q*fade(k,int(r.choice([0,0,0,8])),int(r.choice([0,0,0,12]))); sp[c:c+k]=l; c+=k
        return o*db(r.uniform(-2,8)),sp,mu
    def episode5(s,sec,mode):   # mode: 0 начало, 1 конец, 2 середина
        r=s.r; n=sec*FPS; o,sp,mu=s.body(n); th,mo,cl,ad=(np.zeros(n,np.float32) for _ in range(4))
        def put(i,k,kind):
            i=int(i);k=int(min(k,n-i))
            if k<50: return
            if kind=='t': a,l=s.theme(k,mode==1); u=1
            elif kind=='c': a,l,u=s.club(k)
            elif kind=='a': a,l,u=s.advert(k)
            else: a,l,u=s.recap(k)
            for v,q in((th,'t'),(mo,'m'),(cl,'c'),(ad,'a')): v[i:i+k]=q==kind
            o[i:i+k]=a; sp[i:i+k]=l; mu[i:i+k]=u
        if r.random()<.45: k=int(r.choice([r.integers(12,40),r.integers(30,110),r.integers(80,200)]))*FPS; put(r.integers(0,max(1,n-k)),k,'c')
        alen=lambda: int(r.choice([r.integers(6,16),r.integers(12,35),r.integers(30,75)],p=[.35,.45,.2])*FPS)
        if mode==0:
            c=0
            if r.random()<.25: c=int(r.integers(2,12)*FPS)
            if r.random()<.22: k=alen(); put(c,k,'a'); c+=k   # реклама до всего
            if r.random()<.35: k=int(r.choice([r.integers(12,35),r.integers(30,75),r.integers(60,130)])*FPS); put(c,k,'m'); c+=k
            if r.random()<.78:
                k=int(r.choice([r.integers(5,13),r.integers(12,30),r.integers(25,60),r.integers(50,100),r.integers(85,130)],p=[.14,.2,.28,.22,.16])*FPS); k=min(k,n//2)
                i=c+(0 if r.random()<.3 else int(r.choice([r.integers(5,90),r.integers(60,300),r.integers(0,sec)])*FPS))
                if i+k*.4<n: put(i,k,'t')
        elif mode==1:
            e=n
            if r.random()<.15: k=alen(); put(e-k,k,'a'); e-=k
            if r.random()<.3: k=int(r.choice([r.integers(10,25),r.integers(20,60)])*FPS); e-=int(r.choice([0,0,r.integers(1,8)])*FPS); put(e-k,k,'m'); e-=k; e-=int(r.choice([0,0,r.integers(1,10)])*FPS)
            elif r.random()<.25: e-=int(r.integers(5,70)*FPS)
            if r.random()<.88: k=int(min(e*.85,r.choice([r.integers(15,45),r.integers(40,100),r.integers(80,220)],p=[.3,.45,.25])*FPS)); put(e-k,k,'t'); e-=k
            if e<n and r.random()<.22: k=int(min(e*.6,r.integers(12,55)*FPS)); put(e-k,k,'m')
        for _ in range(int(r.choice([0,1,2],p=[.55,.35,.1] if mode<2 else [.4,.4,.2]))):
            for _ in range(8):
                k=alen(); i=int(r.integers(0,max(1,n-k)))
                if not (th[i:i+k].any() or mo[i:i+k].any()): put(i,k,'a'); break
        o=o*eq(r,2.5)*db(r.uniform(-14,6))
        if r.random()<.5: o[:,int(r.integers(38,48)):]*=1e-2
        x=10*np.log10(o+db(r.uniform(-75,-60)))
        if r.random()<.4: e=10*np.log10(o.mean(1)+1e-8); e=np.convolve(e,np.ones(25)/25,'same'); x-=(np.maximum(e-np.percentile(e,60),0)*r.uniform(.2,.6))[:,None]
        z=lambda v:v.reshape(sec,FPS).mean(1); b=lambda v:(z(v)>.4).astype(np.float32)
        return x.astype(np.float32),b(sp),b(mu),z(th),z(mo),z(ad),z(cl)
