"""Referenz der App-Kopferkennung seit v0.1.x: LoG über mehrere Größen auf dem hellsten Farbkanal,
Kopfgröße automatisch aus den stärksten Treffern (Bereich 0,5–1,6× typische Größe, Stärke >= 0,3× typisch).
Farbeinstufung weiter wie proto_cv.py (messe/stufe)."""
import cv2, numpy as np

def kanal(img):
    return img.max(axis=2).astype(np.float32)/255   # hellster Farbkanal: Bernstein zählt als hell

def blobs(img, rmin=3, rmax=40, n=16):
    V=kanal(img)
    f=640/img.shape[1]
    rs=np.geomspace(rmin,rmax,n)/f
    stack=[]
    for r in rs:
        s=r/np.sqrt(2); g=cv2.GaussianBlur(V,(0,0),s)
        stack.append(-(s*s)*cv2.Laplacian(g,cv2.CV_32F,ksize=3))
    S=np.stack(stack); mx=S.max(0); arg=S.argmax(0)
    dil=cv2.dilate(mx,cv2.getStructuringElement(cv2.MORPH_ELLIPSE,(5,5)))
    ys,xs=np.where((mx>=dil)&(mx>0.15))
    out=sorted([(float(mx[y,x]),int(x),int(y),float(rs[arg[y,x]])) for y,x in zip(ys,xs)],reverse=True)
    keep=[]
    for v,x,y,r in out:
        if all((x-a)**2+(y-b)**2 > (0.8*max(r,rr))**2 for _,a,b,rr in keep): keep.append((v,x,y,r))
    return keep

def koepfe(img, empf=0.3):
    k=blobs(img)
    f=640/img.shape[1]
    gross=[b for b in k if b[3]*f>=4.5]           # winzige Flecken nie als Kopfgröße werten
    if len(gross)<5: return [], None
    top=gross[:max(8,len(gross)//5)]
    dom=float(np.median([b[3] for b in top]))      # typische Kopfgröße
    ref=float(np.median([b[0] for b in top]))
    sel=[b for b in k if 0.5*dom<=b[3]<=1.6*dom and b[0]>=empf*ref]
    return sel, dom

if __name__=="__main__":
    import sys
    for p in sys.argv[1:]:
        img=cv2.imread(p); sel,dom=koepfe(img)
        print(p,len(sel),'Kopfradius',dom)
        vis=img.copy()
        for v,x,y,r in sel: cv2.circle(vis,(x,y),int(r*1.1),(255,255,255),max(1,img.shape[1]//640))
        cv2.imwrite(p.rsplit('.',1)[0]+'_log2.png',cv2.resize(vis,None,fx=960/img.shape[1],fy=960/img.shape[1]))
