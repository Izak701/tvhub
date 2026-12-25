import json,urllib.request as R,random,string
G='https://youtubei.googleapis.com/youtubei/v1/'; Y='https://www.youtube.com/youtubei/v1/'
C={'VISIONOS':dict(clientName='VISIONOS',clientVersion='1.02',deviceMake='Apple',deviceModel='RealityDevice17,1',osName='visionOS',osVersion='26.6.0.23O770',platform='MOBILE',clientScreen='WATCH'),
'IOS_PRODUCER':dict(clientName='IOS_PRODUCER',clientVersion='0.147.945',deviceMake='Apple',deviceModel='iPhone16,2',osName='iPhone',osVersion='18.3.2.22D82',platform='MOBILE',clientScreen='WATCH')}
UA={'VISIONOS':'Mozilla/5.0','IOS_PRODUCER':'com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)'}
def post(u,b,c,h={}):
    r=R.Request(u,json.dumps(b).encode(),{'Content-Type':'application/json','User-Agent':UA[c],'X-Goog-Api-Format-Version':'2',**h})
    try: return json.load(R.urlopen(r,timeout=20))
    except Exception as e: return {'err':str(e)}
def ctx(c,vd=None):
    d=dict(C[c],hl='ru',gl='RU',utcOffsetMinutes=0)
    if vd: d['visitorData']=vd
    return {'context':{'client':d,'request':{'internalExperimentFlags':[],'useSsl':True},'user':{'lockedSafetyMode':False}}}
def visitor(c): return post(Y+'visitor_id?prettyPrint=false',ctx(c),c).get('responseContext',{}).get('visitorData')
V={c:visitor(c) for c in C}; print({k:bool(v) for k,v in V.items()})
def cpn(): return ''.join(random.choices(string.ascii_letters+string.digits+'-_',k=16))
for vid in ('_WVvPDwCT9g','XqZsoesa55w','dQw4w9WgXcQ'):
    for c,vn in (('VISIONOS','VISIONOS'),('IOS_PRODUCER','VISIONOS'),('IOS_PRODUCER','IOS_PRODUCER'),('IOS_PRODUCER',None)):
        b=ctx(c,V.get(vn)); b.update(videoId=vid,cpn=cpn(),contentCheckOk=True,racyCheckOk=True)
        j=post(G+'player?prettyPrint=false&id='+vid,b,c); p=j.get('playabilityStatus',{}); s=j.get('streamingData',{})
        fs=s.get('adaptiveFormats',[])
        print(vid,c,'visitor=',vn,p.get('status'),p.get('reason'),j.get('err'),'muxed',len(s.get('formats',[])),'adaptive',len(fs),'url',sum('url' in f for f in fs),'hls','hlsManifestUrl' in s)
        if c=='IOS_PRODUCER' and fs and 'url' in fs[0]:
            for f in (fs[0],fs[-1]):
                n=int(f.get('contentLength',0)); a=max(0,n//2)
                r=R.Request(f['url'],headers={'Range':f'bytes={a}-{a+999999}','User-Agent':'Mozilla/5.0'})
                try: q=R.urlopen(r,timeout=20); print('   ',f['itag'],f.get('height'),n,q.status,len(q.read()))
                except Exception as e: print('   ',f['itag'],e)
