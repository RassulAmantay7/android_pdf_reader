import sys; sys.path.insert(0,'/tmp/mr11')
from render import *
P,Q,M,re,ri=stamp(90,300,250,200,150,30)
rA,_=render(build(90,M,re,'A')); rB,_=render(build(90,M,ri,'B'))
d=np.abs(rA.astype(int)-rB.astype(int)).max(2); print("A/B differing px:",(d>64).sum(),"of",d.size)
# no-wrap negative test
pdf=build(90,M,ri,'B',flatten=True).replace(b"[9 0 R 7 0 R 10 0 R 11 0 R]",b"[7 0 R 11 0 R]   ")
rN,_=render(pdf); print("no q/Q wrap, diff:",int(np.abs(rN.astype(int)-rB.astype(int)).max()), sample(rN,300,250,200,150,30))
# CA 0.5
ra,_=render(build(0,stamp(0,300,250,200,150,0)[2],[210,495,410,645],'B',CA=0.5)); rf,_=render(build(0,stamp(0,300,250,200,150,0)[2],[210,495,410,645],'B',flatten=True,CA=0.5))
print("CA0.5 annot px",ra[2*200,2*250,:3],"flat px",rf[2*200,2*250,:3])
rh,_=render(build(0,stamp(0,300,250,200,150,0)[2],[210,495,410,645],'B',hidden=True)); print("hidden px",rh[2*200,2*250,:3])
