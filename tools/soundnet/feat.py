import numpy as np
SR=16000; N=1024; HOP=640; M=48
def melbank():
    f=lambda h:2595*np.log10(1+h/700); g=lambda m:700*(10**(m/2595)-1)
    p=g(np.linspace(f(50),f(7600),M+2)); k=np.arange(N//2+1)*SR/N; b=np.zeros((M,N//2+1),np.float32)
    for i in range(M):
        b[i]=np.maximum(0,np.minimum((k-p[i])/(p[i+1]-p[i]),(p[i+2]-k)/(p[i+2]-p[i+1])))
        if b[i].sum()<=0: b[i,int(round(p[i+1]*N/SR))]=1
        b[i]/=b[i].sum()
    return b
B=melbank(); W=np.hanning(N+1)[:-1].astype(np.float32)
def mel(x):   # мощность [кадры, 48]
    n=(len(x)-N)//HOP+1
    if n<=0: return np.zeros((0,M),np.float32)
    o=[]
    for i in range(0,n,4000):
        c=min(n,i+4000); idx=np.arange(N)[None]+HOP*np.arange(i,c)[:,None]; s=np.fft.rfft(x[idx]*W,axis=1); o.append(((s.real**2+s.imag**2)@B.T).astype(np.float32))
    return np.concatenate(o)
