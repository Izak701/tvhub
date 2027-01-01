import torch,sys,numpy as np
from net import *
n=Net(); n.load_state_dict(torch.load(sys.argv[1])); n.eval(); o=[]
for c,b in zip(n.cv,n.bn):
    g=b.weight/torch.sqrt(b.running_var+b.eps); w=c.weight*g[:,None,None,None]; o+=[w.permute(0,2,3,1),b.bias-b.running_mean*g]
f=lambda c:[c.weight.permute(0,2,1),c.bias]
o+=f(n.fc)
for a,b in zip(n.tc,n.t2): o+=f(a)+f(b)
o+=f(n.out)
b=b''.join(x.detach().contiguous().numpy().astype('<f4').tobytes() for x in o); open(sys.argv[2],'wb').write(b); print(len(b))
