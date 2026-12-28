import sys, math, zlib; sys.path.insert(0,'/tmp/mr11')
from geo import *
import pymupdf, numpy as np
def build(rot, M, rect, variant, flatten=False, CA=None, hidden=False):
    img = bytes([255,0,0, 0,255,0, 0,0,255, 255,255,0])  # 2x2: TL red, TR green, BL blue, BR yellow
    objs={}
    if variant=='A': bbox=[0,0,1,1]; fm=M; fcont=b"/Im0 Do"
    else: bbox=rect; fm=[1,0,0,1,0,0]; fcont=("q %s cm /Im0 Do Q"%" ".join(map(str,M))).encode()
    fx=lambda l:" ".join(str(v) for v in l)
    objs[5]=b"<</Type/XObject/Subtype/Image/Width 2/Height 2/ColorSpace/DeviceRGB/BitsPerComponent 8/Length %d>>stream\n"%len(img)+img+b"\nendstream"
    objs[6]=("<</Type/XObject/Subtype/Form/BBox[%s]/Matrix[%s]/Resources<</XObject<</Im0 5 0 R>>>>/Length %d>>stream\n"%(fx(bbox),fx(fm),len(fcont))).encode()+fcont+b"\nendstream"
    old=b"0 0 1 rg 0 0 0 RG 2 w 1 0 0 1 50 50 cm"  # deliberately leaves altered CTM/state
    objs[7]=b"<</Length %d>>stream\n"%len(old)+old+b"\nendstream"
    if not flatten:
        flags=4|(2 if hidden else 0)
        ca="" if CA is None else "/CA %g"%CA
        objs[8]=("<</Type/Annot/Subtype/Stamp/Rect[%s]/F %d %s/AP<</N 6 0 R>>/NM(pdfreader-photo-x)>>"%(fx(rect),flags,ca)).encode()
        annots="/Annots[8 0 R]"; contents="7 0 R"; res="<<>>"
    else:
        A=A_of(fm,bbox,rect)
        gs="" if CA is None else "/GS0 gs "
        s=("%sq %s cm /Fx0 Do Q"%(gs," ".join("%.6f"%v for v in A))).encode()
        objs[9]=b"<</Length 2>>stream\nq\nendstream"; objs[10]=b"<</Length 2>>stream\nQ\nendstream"
        objs[11]=b"<</Length %d>>stream\nq "%(len(s)+4)+s+b" Q\nendstream"
        annots=""; contents="[9 0 R 7 0 R 10 0 R 11 0 R]"
        res="<</XObject<</Fx0 6 0 R>>%s>>"%("" if CA is None else "/ExtGState<</GS0<</Type/ExtGState/CA %g/ca %g>>>>"%(CA,CA))
    objs[1]=b"<</Type/Catalog/Pages 2 0 R>>"
    objs[2]=b"<</Type/Pages/Kids[3 0 R]/Count 1>>"
    objs[3]=("<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 842]/CropBox[10 20 610 820]/Rotate %d/Contents %s/Resources %s %s>>"%(rot,contents,res,annots)).encode()
    out=b"%PDF-1.7\n"; offs={}
    for k in sorted(objs): offs[k]=len(out); out+=b"%d 0 obj\n"%k+objs[k]+b"\nendobj\n"
    n=max(objs)+1; x=len(out); out+=b"xref\n0 %d\n0000000000 65535 f \n"%n
    for k in range(1,n): out+=(b"%010d 00000 n \n"%offs[k]) if k in offs else b"0000000000 65535 f \n"
    out+=b"trailer\n<</Size %d/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF\n"%(n,x); return out
def render(pdf, zoom=2):
    d=pymupdf.open("pdf",pdf); pg=d[0]; pm=pg.get_pixmap(matrix=pymupdf.Matrix(zoom,zoom),annots=True)
    return np.frombuffer(pm.samples,np.uint8).reshape(pm.h,pm.w,pm.n), (pg.rect.width,pg.rect.height)
names={(255,0,0):'R',(0,255,0):'G',(0,0,255):'B',(255,255,0):'Y'}
def sample(arr,cx,cy,w,h,th,z=2):
    t=math.radians(th);c,s=math.cos(t),math.sin(t);res=[]
    for u,v in [(-w/4,-h/4),(w/4,-h/4),(-w/4,h/4),(w/4,h/4)]:   # TL TR BL BR quadrants
        x=cx+u*c-v*s;y=cy+u*s+v*c; px=tuple(int(q) for q in arr[int(y*z),int(x*z),:3]); res.append(names.get(px,px))
    return res
def extent(arr,z=2):
    m=(arr[:,:,:3].astype(int).sum(2)<700)&~((arr[:,:,0]==0)&(arr[:,:,1]==0)&(arr[:,:,2]==255)&False)
    ys,xs=np.nonzero(m); return xs.min()/z,ys.min()/z,(xs.max()+1)/z,(ys.max()+1)/z
for rot in (0,90,180,270):
  for th in (0,30):
    P,Q,M,re,ri=stamp(rot,300,250,200,150,th)
    rA,size_=render(build(rot,M,re,'A')); rB,_=render(build(rot,M,ri,'B')); rAi,_=render(build(rot,M,ri,'A'))
    rF,_=render(build(rot,M,ri,'B',flatten=True))
    xs=[p[0] for p in P]; ys=[p[1] for p in P]
    print(f"R{rot} θ{th} size{size_} A:{sample(rA,300,250,200,150,th)} B:{sample(rB,300,250,200,150,th)} ext_B {extent(rB)} expect {min(xs):.2f},{min(ys):.2f},{max(xs):.2f},{max(ys):.2f} | A_intRect ext {extent(rAi)}")
    print("   flatten==annot (max abs diff):", int(np.abs(rF.astype(int)-rB.astype(int)).max()), " A vs B diff:", int(np.abs(rA.astype(int)-rB.astype(int)).max()))
