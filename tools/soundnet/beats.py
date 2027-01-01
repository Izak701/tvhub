# Танцевальные биты: в записях электронной музыки мало, а в клубе и в рекламе она звучит чаще всего.
import numpy as np,soundfile as sf,os
SR=16000; os.makedirs('/tmp/ds/beats',exist_ok=True)
def track(seed):
    g=np.random.default_rng(seed); bpm=g.uniform(95,140); b=60/bpm*SR; n=int(120*SR); o=np.zeros(n+SR); L=int(.3*SR); t=np.arange(L)/SR
    kick=np.sin(2*np.pi*(45*t+g.uniform(30,90)*(1-np.exp(-t*30))/30*4))*np.exp(-t*g.uniform(8,20)); hat=np.diff(g.normal(0,1,L+1))*np.exp(-t*g.uniform(40,120))*.25; clap=g.normal(0,1,L)*np.exp(-t*25)*.35
    root=g.uniform(40,75); sc=[0,3,5,7,10] if g.random()<.7 else [0,2,4,7,9]; bass=[int(g.choice(sc)) for _ in range(8)]; arp=[int(g.choice(sc))+12*int(g.integers(2,4)) for _ in range(16)]; prog=[int(g.choice([0,-2,-4,3,5])) for _ in range(4)]
    four=g.random()<.75; pat=[1,0,0,g.random()<.3,0,0,1,0,g.random()<.5,0,1,0,0,0,0,g.random()<.3]; ab,aa,ah,ac=g.uniform(.2,.6),g.uniform(.05,.3),g.uniform(.3,1.2),g.uniform(.2,1)
    s=b/4; k=0; drop=set(g.integers(1,8,2)*64)
    while k*s<n:
        i=int(k*s); q=k%16; quiet=any(d<=k<d+32 for d in drop); tr=prog[(k//32)%4]
        if not quiet and ((q%4==0) if four else pat[q]): o[i:i+L]+=kick
        if q%4==2 or g.random()<.25: o[i:i+L]+=hat*ah*(.5 if q%2 else 1)
        if not quiet and q in(4,12): o[i:i+L]+=clap*ac
        m=int(s*1.1); u=np.arange(m)/SR; e=np.exp(-u*6)
        f=root*2**((bass[(k//2)%8]+tr)/12); o[i:i+m]+=ab*np.sign(np.sin(2*np.pi*f*u))*e*.5
        f=root*2**((arp[q]+tr)/12); o[i:i+m]+=aa*(2*((f*u)%1)-1)*e
        k+=1
    return np.tanh(o[:n]*.8)*.5
for i in range(90): sf.write(f'/tmp/ds/beats/b{i:03d}.wav',track(i).astype(np.float32),SR)
