import numpy as np, math
L,B,R,T = 10,20,610,820   # C = CropBox ∩ MediaBox
def size(rot): return (R-L,T-B) if rot in (0,180) else (T-B,R-L)
def page2pdf(rot,x,y):
    return {0:(L+x,T-y),90:(L+y,B+x),180:(R-x,B+y),270:(R-y,T-x)}[rot]
def pdf2page(rot,X,Y):
    return {0:(X-L,T-Y),90:(Y-B,X-L),180:(R-X,Y-B),270:(T-Y,R-X)}[rot]
def snap(th):
    k=round(th/90); return (90*k)%360 if abs(th-90*k)<=5 else th%360
def corners(cx,cy,w,h,th):
    t=math.radians(th); c,s=math.cos(t),math.sin(t)
    out=[]
    for u,v in [(-w/2,-h/2),(w/2,-h/2),(w/2,h/2),(-w/2,h/2)]:  # TL TR BR BL
        out.append((cx+u*c-v*s, cy+u*s+v*c))
    return out
def floor3(v): return math.floor(v*1000+1e-9)/1000
def ceil3(v): return math.ceil(v*1000-1e-9)/1000
def stamp(rot,cx,cy,w,h,th):
    P=corners(cx,cy,w,h,th); Q=[page2pdf(rot,*p) for p in P]
    TL,TR,BR,BL=Q
    a,b=TR[0]-TL[0],TR[1]-TL[1]; c,d=TL[0]-BL[0],TL[1]-BL[1]; e,f=BL
    M=[round(z,4) for z in (a,b,c,d,e,f)]
    a,b,c,d,e,f=M
    pts=[(e,f),(e+a,f+b),(e+c,f+d),(e+a+c,f+b+d)]
    xs=[p[0] for p in pts]; ys=[p[1] for p in pts]
    rect_exact=[min(xs),min(ys),max(xs),max(ys)]
    rect_int=[math.floor(min(xs)),math.floor(min(ys)),math.ceil(max(xs)),math.ceil(max(ys))]
    return P,Q,M,rect_exact,rect_int
def mat(m): a,b,c,d,e,f=m; return np.array([[a,b,0],[c,d,0],[e,f,1.]])
def A_of(M,BBox,Rect):
    pts=[np.array([x,y,1])@mat(M) for x in (BBox[0],BBox[2]) for y in (BBox[1],BBox[3])]
    x0=min(p[0] for p in pts);x1=max(p[0] for p in pts);y0=min(p[1] for p in pts);y1=max(p[1] for p in pts)
    sx=(Rect[2]-Rect[0])/(x1-x0); sy=(Rect[3]-Rect[1])/(y1-y0)
    return [sx,0,0,sy,Rect[0]-sx*x0,Rect[1]-sy*y0]
def AA_of(M,BBox,Rect):
    m=mat(M)@mat(A_of(M,BBox,Rect)); return [m[0,0],m[0,1],m[1,0],m[1,1],m[2,0],m[2,1]]
def inverse(rot,AA):
    a,b,c,d,e,f=AA
    BL=pdf2page(rot,e,f); BR=pdf2page(rot,e+a,f+b); TL=pdf2page(rot,e+c,f+d); TR=pdf2page(rot,e+a+c,f+b+d)
    U=np.subtract(TR,TL); V=np.subtract(BL,TL)
    w=np.hypot(*U); h=np.hypot(*V)
    th=math.degrees(math.atan2(U[1],U[0]))%360
    cross=U[0]*V[1]-U[1]*V[0]; cosuv=float(np.dot(U,V)/(w*h))
    cx,cy=(np.add(TL,BR))/2
    return round(cx,2),round(cy,2),round(w,2),round(h,2),round(th,2)%360,cross>0,round(cosuv,6)
if __name__=='__main__':
    for rot in (0,90,180,270):
        for th in (0,30):
            P,Q,M,re,ri=stamp(rot,300,250,200,150,th)
            print(f"R{rot} θ{th}: page {[(round(x,4),round(y,4)) for x,y in P]}")
            print(f"   pdf TL,TR,BR,BL {[(round(x,4),round(y,4)) for x,y in Q]}")
            print(f"   Matrix {M}  Rect_exact {[round(z,4) for z in re]}  Rect_int {ri}")
            print(f"   A(int Rect) {[round(z,5) for z in A_of(M,[0,0,1,1],ri)]}")
            print(f"   inv(exact) {inverse(rot,AA_of(M,[0,0,1,1],re))}  inv(intRect) {inverse(rot,AA_of(M,[0,0,1,1],ri))}")
    print([snap(t) for t in (88,95,95.01,-4,356,184.9,30)])
