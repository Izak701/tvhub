# python check.py <папка экзамена> сеть1.bin сеть2.pt …
import sys,json,torch,numpy as np
from net import *; from feat import mel
torch.set_num_threads(1); D=sys.argv[1]
def g(p,lo,hi,mn=.3,bias=.7):   # как SoundBrain.guess
    p=np.floor(p*100)/100; s=np.clip(np.log((p+1e-4)/(1-p+1e-4)),-3,4)+bias; best=0;c=0;a=b=st=0
    for i,v in enumerate(s):
        if c<=0:c=0;st=i
        c+=v
        if c>best:best=c;a=st;b=i+1
    return (a,b) if lo<=b-a<=hi and p[a:b].mean()>=mn else None
def many(p,hi,mean,gap=4):   # как SoundBrain.guessAds
    o=[];i=0;n=len(p)
    while i<n:
        if p[i]<hi: i+=1; continue
        b=i+1;j=i+1
        while j<n and j-b<gap:
            if p[j]>=hi:b=j+1
            j+=1
        if 6<=b-i<=200 and p[i:b].mean()>=mean:o.append((i,b))
        i=j
    return o
T=json.load(open(D+'/t.json')); F=[]
for t in T:
    x=np.fromfile(t['f'],'<i2').astype(np.float32)/32768; m=mel(np.pad(x,(0,2048))); q=len(m)//25; F.append((torch.from_numpy(10*np.log10(m[:q*25]+1e-9))[None],q))
iou=lambda a,b:max(0,min(a[1],b[1])-max(a[0],b[0]))/(max(a[1],b[1])-min(a[0],b[0]))
for w in sys.argv[2:]:
    n=from_bin(w) if w.endswith('.bin') else Net()
    if w.endswith('.pt'): n.load_state_dict(torch.load(w))
    n.eval(); P=[]
    with torch.no_grad():
        for t,(x,q) in zip(T,F): P.append(torch.sigmoid(n(norm(x),posf(q,t['mode'])[None]))[0].numpy())
    R={}
    def add(k,v): R.setdefault(k,[]).append(bool(v))
    for t,o in zip(T,P):
        if t['mode']==2: continue
        h=g(o[2],12 if t['mode'] else 6,280 if t['mode'] else 170); s=t['span']; k='титры' if t['mode'] else 'заставка'
        if s: add(k+' точно',h and abs(h[0]-s[0])<=5 and abs(h[1]-s[1])<=5)
        else: add('ложная '+k,h)
    print(w,' | '.join(f'{k} {sum(v)}/{len(v)}' for k,v in sorted(R.items())))
    hours=sum(q for _,q in F)/3600; A=sum(len(t['ads']) for t in T)
    for hi,mean in((.5,.6),(.5,.7),(.5,.8),(.5,.9)):
        ok=fine=bad=0
        for t,o in zip(T,P):
            H=many(o[4],hi,mean); ok+=sum(any(iou(a,h)>.5 for h in H) for a in t['ads']); fine+=sum(any(abs(a[0]-h[0])<=2 and abs(a[1]-h[1])<=2 for h in H) for a in t['ads']); bad+=sum(all(iou(a,h)<=.2 for a in t['ads']) for h in H)
        print('   реклама',(hi,mean),f'найдено {ok}/{A}, края до 2 с {fine}, ложных {bad/hours:.1f} в час',flush=True)
