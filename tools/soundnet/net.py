import torch,torch.nn as nn,torch.nn.functional as F,numpy as np
OUT=5   # речь, музыка, заставка/титры, нарезка, реклама
class Net(nn.Module):
    def __init__(s,c=(16,32,48,64),d=80):
        super().__init__(); a=[1,*c]; s.cv=nn.ModuleList([nn.Conv2d(a[i],a[i+1],3,stride=(1 if i==0 else 2 if i<3 else 1,2),padding=1,bias=False) for i in range(4)]); s.bn=nn.ModuleList([nn.BatchNorm2d(x) for x in c])
        s.fc=nn.Conv1d(c[3]*3*2,d,1); s.tc=nn.ModuleList([nn.Conv1d(d,d,3,padding=k,dilation=k) for k in(1,2,4,8,16,32,64,1,4,16)]); s.t2=nn.ModuleList([nn.Conv1d(d,d,1) for _ in s.tc]); s.out=nn.Conv1d(d+2,OUT,1); s.dr=nn.Dropout(.15)
    def forward(s,x,pos):   # x [B,T*25,48] дБ, уже нормирован
        B,T,_=x.shape; sec=T//25; h=x[:,None]
        # 25 кадров в секунде: считаем каждую секунду со своим краем → сверху режем по 25
        h=h.reshape(B*sec,1,25,48)
        for c,b in zip(s.cv,s.bn): h=F.relu(b(c(h)))
        h=torch.cat([h.mean(2),h.amax(2)],1).flatten(1).reshape(B,sec,-1).transpose(1,2)   # [B,64*3*2,sec]
        h=F.relu(s.fc(h)); h=s.dr(h)
        for a,b in zip(s.tc,s.t2): h=h+b(F.relu(a(h)))
        return s.out(torch.cat([F.relu(h),pos],1))
def norm(x):   # громкость записи не важна, важна относительно неё самой
    e=x.mean(-1); m=torch.quantile(e,.5,dim=-1,keepdim=True)[...,None]; return ((x-m)/12).clamp(-5,5)
def posf(sec,tail):   # tail: 0 — начало серии, 1 — конец, 2 — кусок из середины (место в серии ни о чём не говорит)
    i=torch.arange(sec)/480.; return torch.stack([torch.full((sec,),1. if tail==1 else 0.),torch.full((sec,),2.) if tail==2 else (i if not tail else (sec-torch.arange(sec))/480.)])
def from_bin(path):   # веса из приложения (BN уже вшит в свёртки) → сеть, которую можно дообучать; новые выходы начинают с «нет»
    n=Net(); w=torch.from_numpy(np.fromfile(path,'<f4').copy()); p=0; d=n.fc.weight.shape[0]
    def t(k):
        nonlocal p; v=w[p:p+k]; p+=k; return v
    with torch.no_grad():
        for c,b in zip(n.cv,n.bn):
            o,i=c.weight.shape[:2]; c.weight.copy_(t(o*9*i).reshape(o,3,3,i).permute(0,3,1,2)); b.weight.fill_(1); b.running_mean.zero_(); b.running_var.fill_(1-b.eps); b.bias.copy_(t(o))
        def f(c): o,i,k=c.weight.shape; c.weight.copy_(t(o*k*i).reshape(o,k,i).permute(0,2,1)); c.bias.copy_(t(o))
        f(n.fc)
        for a,b in zip(n.tc,n.t2): f(a); f(b)
        o=(len(w)-p)//(d+3); n.out.weight.zero_(); n.out.bias.fill_(-4); n.out.weight[:o]=t(o*(d+2)).reshape(o,d+2,1); n.out.bias[:o]=t(o)
    assert p==len(w),(p,len(w)); return n
