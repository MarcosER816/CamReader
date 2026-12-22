"""D-058: photos per real object in CaptureReplayTest logs, independent of the app's tracker: links the recorded detections
(score >= 0.4) over time by IoU into objects, then gives each photo's box to the object it overlaps (IoU >= 0.4).

  MOTIONSCOUT_CAPTURE_SEEDS=3 tools/bench/run.sh com.motionscout.capture.CaptureReplayTest@red_light_cyclist ...
  python3 tools/bench/objects.py 'tools/bench/build/logs/*CaptureReplayTest@*.log' "label"
Per clip: different objects / repeats / photos on no detected object.
"""
import json,re,sys,glob,collections,os
ROOT=os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
KIND={"person","bicycle","car","motorcycle","bus","truck"}; VEH={"car","bus","truck"}
def iou(a,b):
    x=min(a[2],b[2])-max(a[0],b[0]); y=min(a[3],b[3])-max(a[1],b[1])
    if x<=0 or y<=0: return 0
    return x*y/((a[2]-a[0])*(a[3]-a[1])+(b[2]-b[0])*(b[3]-b[1])-x*y)
def link(cid):
    d=json.load(open(ROOT + f'/testdata/public/detections/{cid}.json')); k=320/d['width']; live={}; n=0; out=[]
    for f,fr in enumerate(d['detections']):
        ds=[]
        for a in sorted(fr,key=lambda a:-a[2]):
            if a[1] not in KIND or a[2]<.4: continue
            g='v' if a[1] in VEH else a[1]; b=[v*k for v in a[3:7]]
            if any(g==h and iou(b,c)>.6 for h,c in ds): continue
            ds.append((g,b))
        pairs=sorted(((iou(b,l[1]),i,t) for i,(g,b) in enumerate(ds) for t,l in live.items() if l[0]==g and f-l[2]<=10),reverse=True)
        ui,ut={},set()
        for s,i,t in pairs:
            if s<.3: break
            if i in ui or t in ut: continue
            ui[i]=t; ut.add(t)
        row=[]
        for i,(g,b) in enumerate(ds):
            if i not in ui: ui[i]=n; n+=1
            live[ui[i]]=(g,b,f); row.append((ui[i],g,b))
        out.append(row)
    return out
def score(pattern,name):
    tot=collections.Counter(); per={}
    for p in sorted(glob.glob(pattern)):
        cid=re.search('@(.*)\\.log',p)[1]; L=link(cid); v=None; runs=collections.OrderedDict()
        for l in open(p,errors='replace'):
            m=re.match(r'\.*(\w+) +(\S+) +frames +\d+ \(results',l)
            if m: v=m[2] if m[1]==cid else None; 
            if v and v!='clean+ex' and m: runs[v]=[]
            m=re.search(r'captured #(\d+) .*t (\d+) ms box ([-\d]+),([-\d]+),([-\d]+),([-\d]+)',l)
            if m and v and v!='clean+ex': runs[v].append((float(m[2]),[float(x) for x in m.groups()[2:]]))
        c=collections.Counter(runs=len(runs))
        for ph in runs.values():
            seen=set()
            for t,b in ph:
                c['photos']+=1; row=L[min(len(L)-1,round(t*30/1000))]
                best=max(((iou(b,x),i) for i,g,x in row),default=(0,-1))
                if best[0]<.4: c['no object']+=1
                elif best[1] in seen: c['repeats']+=1
                else: seen.add(best[1]); c['objects']+=1
        per[cid]=c; tot+=c
    print(f"{name:34s} runs {tot['runs']:3d} photos {tot['photos']:3d} | different objects {tot['objects']:3d} | repeats {tot['repeats']:2d} | not on an object {tot['no object']:2d} ||",' '.join(f"{k.split('_')[0]+('_w' if 'walk' in k else '')} {c['objects']}/{c['repeats']}/{c['no object']}" for k,c in per.items()))
if __name__=='__main__': score(sys.argv[1],sys.argv[2])
