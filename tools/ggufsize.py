#!/usr/bin/env python3
"""Sizes of a YuE2 GGUF by part: embedding, head, other tensors, and AR/NAR layers (MiB).
Usage: python3 tools/ggufsize.py model.gguf"""
import struct, sys, collections
# type: (block elems, block bytes)
T={0:(1,4),1:(1,2),8:(32,34),12:(256,144),13:(256,176),14:(256,210),30:(1,2),10:(256,84),11:(256,110),2:(32,18),3:(32,20),6:(32,22),7:(32,24),9:(32,36)}
f=open(sys.argv[1],'rb')
def rd(fmt): return struct.unpack('<'+fmt,f.read(struct.calcsize('<'+fmt)))
assert f.read(4)==b'GGUF'; ver,=rd('I'); nt,nkv=rd('QQ')
def rstr(): n,=rd('Q'); return f.read(n).decode('utf8','replace')
SZ={0:1,1:1,2:2,3:2,4:4,5:4,6:4,7:1,10:8,11:8,12:8}
def rval(t):
    if t==8: return rstr()
    if t==9:
        et,n=rd('IQ')
        if et==8:
            for _ in range(n): rstr()
        else: f.seek(SZ[et]*n,1)
        return None
    f.seek(SZ[t],1)
for _ in range(nkv): rstr(); t,=rd('I'); rval(t)
groups=collections.defaultdict(float); per=collections.defaultdict(float); types={}
for _ in range(nt):
    name=rstr(); nd,=rd('I'); dims=rd('Q'*nd); t,o=rd('IQ')
    n=1
    for d in dims: n*=d
    be,bb=T.get(t,(1,0)); mb=n//be*bb/1048576
    if name.startswith('model.layers.'):
        l=int(name.split('.')[2]); kind='nar' if '.nar_' in name else 'ar'
        per[(kind,l)]+=mb
    else:
        groups[name]+=mb; types[name]=t
for k,v in sorted(groups.items(), key=lambda x:-x[1])[:12]: print(f"{k:40s} type {types[k]:3d} {v:8.1f} MB")
ar=[per[('ar',l)] for l in range(28)]; nar=[per[('nar',l)] for l in range(28)]
print("AR layer MB min/max/sum", round(min(ar),1), round(max(ar),1), round(sum(ar),1))
print("NAR layer MB min/max/sum", round(min(nar),1), round(max(nar),1), round(sum(nar),1))
