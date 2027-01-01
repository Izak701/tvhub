import subprocess,sys,random
repo,maxn=sys.argv[1],int(sys.argv[2]); pat=sys.argv[3] if len(sys.argv)>3 else ''
o=subprocess.run(['git','-C',repo,'-c','core.quotepath=off','ls-tree','-r','HEAD'],capture_output=True,text=True).stdout
f=[p for p in (l.split('\t',1)[1] for l in o.splitlines()) if p.lower().endswith(('.ogg','.mp3','.m4a','.opus','.wav','.flac')) and pat in p]
random.seed(1); random.shuffle(f); f=f[:maxn]
L=f'/tmp/tr/list_{repo}'; open(L,'w').write('\n'.join(f))
r=subprocess.run(['git','-C',repo,'-c','gc.auto=0','checkout','HEAD','--pathspec-from-file='+L],capture_output=True,text=True); print(repo,len(f),r.returncode,r.stderr[-150:],flush=True)
