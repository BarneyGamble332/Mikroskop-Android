"""Python-Nachbau von Detector.kt (alt) mit den neuen Regeln (neu=True)."""
import cv2, numpy as np
P=dict(kopfGroesse=1/160, maxRFaktor=4, schaerfe=0.12, minRundHesse=0.35, schwelle=0.3,
       amberB=14, amberA=-4, amberBRel=-1, milchL=72, milchKontrast=8, milchStd=11, milchChroma=14)

def analysiere(rgb, neu=False, p=P):
    h,w=rgb.shape[:2]
    lab=cv2.cvtColor(rgb,cv2.COLOR_RGB2Lab)
    minR=max(3,round(min(w,h)*p['kopfGroesse'])); maxR=minR*p['maxRFaktor']
    fen=max(15,4*maxR)|1
    g=cv2.cvtColor(rgb,cv2.COLOR_RGB2GRAY).astype(np.float32)
    lap=cv2.Laplacian(g,cv2.CV_32F,ksize=3); en=lap*lap
    en=cv2.blur(en,(fen,fen)); en=cv2.GaussianBlur(en,(0,0),fen/2)
    ref=np.percentile(en,99); scharf=en>=p['schaerfe']*ref
    v=rgb.max(2).astype(np.float32)/255
    f640=640/w; n=12
    radien=[3*(40/3)**(i/(n-1))/f640 for i in range(n)]
    st=np.full((h,w),-1,np.float32); idx=np.zeros((h,w),int); rund=np.zeros((h,w),np.float32)
    stG=np.full((h,w),-1,np.float32); idxG=np.zeros((h,w),int); rundG=np.zeros((h,w),np.float32)
    for i,r in enumerate(radien):
        sig=r/np.sqrt(2); gg=cv2.GaussianBlur(v,(0,0),sig)
        xx=cv2.Sobel(gg,cv2.CV_32F,2,0,ksize=3); yy=cv2.Sobel(gg,cv2.CV_32F,0,2,ksize=3); xy=cv2.Sobel(gg,cv2.CV_32F,1,1,ksize=3)
        x=-(sig*sig)*(xx+yy)
        d=np.sqrt(((xx-yy)/2)**2+xy*xy); l1=(xx+yy)/2+d; l2=(xx+yy)/2-d
        ru=np.where(l2<0,np.clip(l1/np.where(l2<0,l2,-1),0,1),0)
        m=x>st; st[m]=x[m]; idx[m]=i; rund[m]=ru[m]
        if neu and i>=6:
            m=x>stG; stG[m]=x[m]; idxG[m]=i; rundG[m]=ru[m]
    def maxima(S,I,R):
        dil=cv2.dilate(S,cv2.getStructuringElement(cv2.MORPH_ELLIPSE,(5,5)))
        ys,xs=np.where((S>0.15)&(S>=dil)&(R>=p['minRundHesse']))
        return [[float(S[y,x]),float(x),float(y),radien[I[y,x]]] for y,x in zip(ys,xs)]
    kand=maxima(st,idx,rund)
    kand=[c if len(c)==5 else c+[0] for c in kand]
    kand.sort(key=lambda c:-c[0])
    alle=[]
    for c in kand:
        frei=True
        for b in alle:
            dx=c[1]-b[1]; dy=c[2]-b[2]; gr=0.8*max(c[3],b[3])
            if dx*dx+dy*dy<=gr*gr:
                # neu: großer Kandidat um einen kleinen, stärkeren herum bleibt vorerst
                if neu and b[3]>=2*c[3] and c[3] < b[3]: pass
                frei=False; break
        if frei: alle.append(c)
    if False:
        # Großer Kopf mit 1–3 kleinen Lichtreflexen drin -> Kopf behalten, Reflexe weg; sonst Großen weg
        weg=set()
        for bi,b in enumerate(alle):
            drin=[si for si,s in enumerate(alle) if si!=bi and s[3]<=0.6*b[3] and (s[1]-b[1])**2+(s[2]-b[2])**2 < (0.85*b[3])**2]
            if not drin: continue
            reflex=all(alle[si][3]<=0.4*b[3] for si in drin) and len(drin)<=3 and b[0]>=0.3*max(alle[si][0] for si in drin)
            if reflex: weg.update(drin); b.append('kopf')
            else: weg.add(bi)
        alle=[c for i,c in enumerate(alle) if i not in weg]
        alle.sort(key=lambda c:-c[0])
    gross=[c for c in alle if c[3]*f640>=4.5]
    beh=[]
    if len(gross)>=5:
        top=gross[:max(8,len(gross)//5)]
        dom=sorted(c[3] for c in top)[len(top)//2]; ref=sorted(c[0] for c in top)[len(top)//2]
        beh=[c for c in alle if (0.5*dom<=c[3]<=1.6*dom and c[0]>=p['schwelle']*ref) or (neu and 'kopf' in c)]
    papier=None
    if neu:
        Lf=lab[...,0].astype(float)*100/255; Cf=np.hypot(lab[...,1].astype(float)-128,lab[...,2].astype(float)-128)
        pm=((Lf>=75)&(Cf<=15)).astype(np.uint8); k=max(5,int(round(21*w/640)))|1
        papier=cv2.morphologyEx(pm,cv2.MORPH_OPEN,cv2.getStructuringElement(cv2.MORPH_ELLIPSE,(k,k)))
    out=[]
    for c in beh:
        x,y,r=int(c[1]),int(c[2]),c[3]
        if not scharf[y,x]: continue
        m=messe(lab,x,y,r*0.9)
        if m is None: continue
        kl,ign=stufe(m,p,neu,orange_anteil(lab,x,y,r*0.9) if neu else 0.0)
        if neu and papier is not None and anteil(papier,x,y,r*0.9,1.5,4.0)>=0.15: ign=True
        out.append((x,y,r*1.1,kl,ign,m))
    return out

def messe(lab,x,y,r):
    h,w=lab.shape[:2]; R=max(round(r),2)
    y0,y1=max(0,y-2*R),min(h,y+2*R+1); x0,x1=max(0,x-2*R),min(w,x+2*R+1)
    sub=lab[y0:y1,x0:x1].astype(np.float32)
    yy,xx=np.mgrid[y0:y1,x0:x1]; d2=(xx-x)**2+(yy-y)**2
    L=sub[...,0]*100/255; A=sub[...,1]-128; B=sub[...,2]-128
    inn=d2<=(0.8*R)**2; ring=(d2>(1.3*R)**2)&(d2<=(1.9*R)**2)
    li,ai,bi=L[inn],A[inn],B[inn]
    if li.size<5: return None
    g90=np.percentile(li,90,method='nearest'); sel=li<g90
    if not sel.any(): sel=np.ones_like(li,bool)
    lK,aK,bK=np.median(li[sel]),np.median(ai[sel]),np.median(bi[sel])
    std=li.std()
    lBg=np.median(L[ring]) if ring.any() else lK; bBg=np.median(B[ring]) if ring.any() else 0
    aBg=np.median(A[ring]) if ring.any() else 0
    return [lK,std,aK,bK,np.hypot(aK,bK),lK-lBg,bK-bBg,aBg,bBg,lBg]

def stufe(m,p,neu,orange=0.0):
    l,lStd,a,b,chroma,kon,bRel,aBg,bBg,lBg=m
    ign=False
    regel=b>=p['amberB'] and a>=p['amberA'] and bRel>=p['amberBRel']
    if neu:
        # Hintergrund selbst orange (Blütenhaare): Kopf muss sich deutlich abheben
        if orange>=0.15:
            regel=regel and bRel>=8 and kon>=5
        # heller, farbloser Hintergrund (Papier): Klar/Milchig nicht beurteilbar
    if regel: return 'B',ign
    pk=(kon>=p['milchKontrast'])+(l>=p['milchL'])+(lStd<=p['milchStd'])+(chroma<=p['milchChroma'])
    return ('M' if pk>=3 else 'K'),ign

def zusammen(o):
    z=[k for k in o if not k[4]]; n=len(z)
    if n==0: return "0 Köpfe"
    c={k:sum(1 for q in z if q[3]==k) for k in 'KMB'}
    return f"{n:3d} Köpfe  klar {100*c['K']/n:3.0f}  milchig {100*c['M']/n:3.0f}  bernstein {100*c['B']/n:3.0f}   (unsicher {len(o)-n})"

def zeichne(rgb,o,pfad):
    bgr=cv2.cvtColor(rgb,cv2.COLOR_RGB2BGR)
    farbe={'K':(255,200,0),'M':(255,255,255),'B':(0,140,255)}
    for x,y,r,k,ign,m in o:
        cv2.circle(bgr,(x,y),int(r),(120,120,120) if ign else farbe[k],1,cv2.LINE_AA)
    cv2.putText(bgr,zusammen(o)[:60],(5,15),cv2.FONT_HERSHEY_SIMPLEX,0.4,(0,255,255),1)
    cv2.imwrite(pfad,bgr)

def anteil(pm,x,y,r,ri,ra):
    h,w=pm.shape; R=int(ra*r)+1
    y0,y1=max(0,y-R),min(h,y+R+1); x0,x1=max(0,x-R),min(w,x+R+1)
    s=pm[y0:y1,x0:x1]; yy,xx=np.mgrid[y0:y1,x0:x1]; d2=(xx-x)**2+(yy-y)**2
    m=(d2>(ri*r)**2)&(d2<=(ra*r)**2); return s[m].mean() if m.any() else 0

def orange_anteil(lab,x,y,r,ri=1.3,ra=2.5):
    h,w=lab.shape[:2]; R=int(ra*r)+1
    y0,y1=max(0,y-R),min(h,y+R+1); x0,x1=max(0,x-R),min(w,x+R+1)
    s=lab[y0:y1,x0:x1].astype(float); yy,xx=np.mgrid[y0:y1,x0:x1]; d2=(xx-x)**2+(yy-y)**2
    m=(d2>(ri*r)**2)&(d2<=(ra*r)**2); A=s[...,1][m]-128; B=s[...,2][m]-128
    return float(np.mean((B>=18)&(A>=-4))) if m.any() else 0.0
