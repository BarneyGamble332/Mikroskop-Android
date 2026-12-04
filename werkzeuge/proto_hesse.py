import cv2, numpy as np
from log2 import kanal
def blobs_h(img, rmin=3, rmax=40, n=12):
    V=kanal(img); f=640/img.shape[1]
    rs=np.geomspace(rmin,rmax,n)/f
    S=[];H=[]
    for r in rs:
        s=r/np.sqrt(2); g=cv2.GaussianBlur(V,(0,0),s)
        dxx=cv2.Sobel(g,cv2.CV_32F,2,0,ksize=3); dyy=cv2.Sobel(g,cv2.CV_32F,0,2,ksize=3); dxy=cv2.Sobel(g,cv2.CV_32F,1,1,ksize=3)
        S.append(-(s*s)*(dxx+dyy)); H.append((dxx,dyy,dxy))
    S=np.stack(S); mx=S.max(0); arg=S.argmax(0)
    dil=cv2.dilate(mx,cv2.getStructuringElement(cv2.MORPH_ELLIPSE,(5,5)))
    ys,xs=np.where((mx>=dil)&(mx>0.15))
    out=[]
    for y,x in zip(ys,xs):
        i=arg[y,x]; dxx,dyy,dxy=(h[y,x] for h in H[i])
        tr=dxx+dyy; det=dxx*dyy-dxy*dxy
        # Eigenwerte der Hesse-Matrix; Blob: beide negativ und ähnlich
        d=np.sqrt(max(((dxx-dyy)/2)**2+dxy*dxy,0)); l1=tr/2+d; l2=tr/2-d   # l2 <= l1
        rund = (l1/l2) if l2<0 else 0.0   # 1 = rund, 0 = Linie/Kante
        out.append((float(mx[y,x]),int(x),int(y),float(rs[i]),float(rund)))
    out.sort(reverse=True); keep=[]
    for b in out:
        if all((b[1]-a[1])**2+(b[2]-a[2])**2 > (0.8*max(b[3],a[3]))**2 for a in keep): keep.append(b)
    return keep
def koepfe(img, empf=0.3, minrund=0.35):
    k=blobs_h(img); f=640/img.shape[1]
    gross=[b for b in k if b[3]*f>=4.5 and b[4]>=minrund]
    if len(gross)<5: return [],[],None
    top=gross[:max(8,len(gross)//5)]
    dom=float(np.median([b[3] for b in top])); ref=float(np.median([b[0] for b in top]))
    kand=[b for b in k if 0.5*dom<=b[3]<=1.6*dom and b[0]>=empf*ref]
    return [b for b in kand if b[4]>=minrund],[b for b in kand if b[4]<minrund],dom
