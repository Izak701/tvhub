# python train.py <шагов> <куда.pt> <откуда .bin/.pt> <скорость>
import torch,numpy as np,time,sys,torch.nn.functional as F
from torch.utils.data import IterableDataset,DataLoader
from gen import *; from net import *
torch.set_num_threads(2); STEPS=int(sys.argv[1]); out=sys.argv[2]; init=sys.argv[3]; LR=float(sys.argv[4])
BK=Bank2(False); print({k:len(v) for k,v in BK.k.items()},len(BK.sp),flush=True)
class DS(IterableDataset):
    def __iter__(s):
        S=Full(BK,int(time.time())+77); r=S.r
        while True:
            L,n=[(100,20),(300,8),(600,4)][r.choice(3,p=[.2,.5,.3])]; X=[];Y=[];P=[]
            for _ in range(n):
                t=int(r.choice(3,p=[.42,.25,.33])) if L<600 else int(r.choice([0,2])); t=0 if L<300 and t==1 else t
                x,*l=S.episode5(300 if L<300 else L,t); X.append(x[:L*FPS]);Y.append(np.stack([v[:L] for v in l]));P.append(posf(L,t))
            yield torch.from_numpy(np.stack(X).copy()),torch.from_numpy(np.stack(Y).copy()),torch.stack(P)
net=from_bin(init) if init.endswith('.bin') else Net()
if init.endswith('.pt'): net.load_state_dict(torch.load(init))
opt=torch.optim.AdamW(net.parameters(),LR,weight_decay=1e-2); sch=torch.optim.lr_scheduler.OneCycleLR(opt,LR,STEPS,pct_start=.08,div_factor=10)
dl=iter(DataLoader(DS(),batch_size=None,num_workers=1,prefetch_factor=8)); t0=time.time(); A=[]
for i in range(STEPS):
    x,y,p=next(dl); cl=y[:,5]; y=y[:,:5]; net.train(); [b.eval() for b in net.bn]; o=net(norm(x),p)
    l=F.binary_cross_entropy_with_logits(o,y,reduction='none'); th=y[:,2:]; e=torch.zeros_like(th); e[:,:,1:]=(th[:,:,1:]-th[:,:,:-1]).abs(); e=e.amax(1); e=F.max_pool1d(e[:,None],5,1,2)[:,0]
    w=1+2*e+1.0*cl; lt=(l[:,2]*w).mean(); lm=(l[:,3]*w).mean(); la=(l[:,4]*w).mean(); loss=.2*l[:,0].mean()+.2*l[:,1].mean()+2*lt+1.1*lm+2*la
    opt.zero_grad(); loss.backward(); torch.nn.utils.clip_grad_norm_(net.parameters(),1.); opt.step(); sch.step()
    q=torch.sigmoid(o).detach(); m=lambda a,b:((a*b).sum()/b.sum().clamp(1)).item()
    A.append([lt.item(),lm.item(),la.item(),m(q[:,2],cl),m(q[:,2],th[:,0]),m(q[:,4],th[:,2]),m(q[:,4],1-th[:,2])])
    if i%50==49: print(i+1,'%.0fс'%(time.time()-t0),'потери: тема %.3f нарезка %.3f реклама %.3f | клуб за тему %.2f, тема %.2f, реклама %.2f, зря %.3f'%tuple(np.mean(A[-50:],0)),flush=True)
    if i%200==199: torch.save(net.state_dict(),out)
torch.save(net.state_dict(),out)
