import numpy as np,subprocess,glob,os,sys,pickle
from multiprocessing import Pool
from feat import mel
def load(f):
    r=subprocess.run(['ffmpeg','-loglevel','error','-t','420','-i',f,'-vn','-ac','1','-ar','16000','-f','f32le','-'],capture_output=True); return np.frombuffer(r.stdout,np.float32)
def one(a):
    kind,src,f=a; x=load(f)
    if len(x)<16000*(1 if kind in('speech','noise') else 40): return None
    x=x/(np.sqrt((x**2).mean())+1e-6)*.1
    return kind,src,f,mel(x).astype(np.float16) if 0 else np.sqrt(mel(x)).astype(np.float16)
if __name__=='__main__':
    D='/tmp/ds/'; J=[]
    for r in 'fc flare gish mg mind pio sol spd supertux uh vt wesnoth wl'.split():
        for f in glob.glob(D+r+'/**/*',recursive=True):
            if f.lower().endswith(('.ogg','.mp3','.opus','.flac')) and os.path.getsize(f)>300000 and ('usic' in f or r in('vt','gish')): J.append(('music',r,f))
    for f in glob.glob(D+'beats/*.wav'): J.append(('beat','beat',f))
    for f in glob.glob(D+'us/**/*',recursive=True):
        if f.lower().endswith(('.ogg','.mp3','.m4a','.opus')): J.append(('song','us',f))
    for f in glob.glob(D+'snsd/clean_train/*.wav'): J.append(('speech',os.path.basename(f).split('_')[0],f))
    for f in glob.glob(D+'tenvad/**/*.wav',recursive=True)+glob.glob(D+'kvad/**/*.wav',recursive=True): J.append(('speech','tenvad',f))
    for f in glob.glob(D+'hw/share/hedgewars/Data/Sounds/voices/**/*.ogg',recursive=True): J.append(('speech','hw',f))
    for f in glob.glob(D+'snsd/noise_train/*.wav')+glob.glob(D+'snsd/noise_test/*.wav'): J.append(('noise','snsd',f))
    for f in glob.glob(D+'esc/audio/*.wav'): J.append(('noise','esc',f))
    with Pool(2) as p: R=[r for r in p.imap_unordered(one,J,chunksize=8) if r]
    pickle.dump(R,open('/tmp/tr/src.pkl','wb'),protocol=4)
    from collections import defaultdict
    c=defaultdict(lambda:[0,0.])
    for k,s,f,m in R: c[k,s if k in('music',) else ''][0]+=1; c[k,s if k=='music' else ''][1]+=len(m)/25/60
    for k,v in sorted(c.items()): print(k,v[0],'шт',round(v[1]),'мин')
