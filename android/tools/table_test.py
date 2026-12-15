#!/usr/bin/env python3
"""Mirror of Table.kt insert/merge/split index math (merge = [r,c,rs,cs])."""
def shift_rows(ms, at):  # shiftMergeRows
    return [[r+1,c,rs,cs] if at <= r else [r,c,rs+1,cs] if at < r+rs else [r,c,rs,cs] for r,c,rs,cs in ms]
def shift_cols(ms, at):
    return [[r,c+1,rs,cs] if at <= c else [r,c,rs,cs+1] if at < c+cs else [r,c,rs,cs] for r,c,rs,cs in ms]
def split_frac(f, at): f=list(f); h=f[at]/2; f[at]=h; f.insert(at+1,h); return f
def join(cells, g):
    t=[cells[k] for r in range(g[0],g[2]+1) for c in range(g[1],g[3]+1) if (k:=(r,c)) in cells and cells[k].strip()]
    out={k:v for k,v in cells.items() if not (g[0]<=k[0]<=g[2] and g[1]<=k[1]<=g[3])}
    if t: out[(g[0],g[1])]=" ".join(t)
    return out
def evenly(f, a, b):
    e=sum(f[a:b+1])/(b-a+1); return [e if a<=i<=b else v for i,v in enumerate(f)]

m=[[1,1,2,2]]
assert shift_rows(m,1)==[[2,1,2,2]]          # above merge origin row: whole merge moves
assert shift_rows(m,2)==[[1,1,3,2]]          # inside merge: grows
assert shift_rows(m,3)==[[1,1,2,2]]          # below: untouched
assert shift_rows(m,0)==[[2,1,2,2]]
assert shift_cols(m,1)==[[1,2,2,2]] and shift_cols(m,2)==[[1,1,2,3]] and shift_cols(m,3)==m
f=split_frac([.5,.5],0); assert f==[.25,.25,.5] and abs(sum(f)-1)<1e-9
cells={(0,0):"a",(0,1):"b",(1,0):"",(1,1):"d"}
assert join(cells,[0,0,1,1])=={(0,0):"a b d"}
assert join({(0,1):"b"},[0,0,0,1])=={(0,0):"b"}
assert join({},[0,0,1,1])=={}
e=evenly([.1,.2,.7],0,2); assert all(abs(x-1/3)<1e-9 for x in e)
e=evenly([.1,.2,.7],0,1); assert abs(e[0]-.15)<1e-9 and e[2]==.7
assert [x for x in m if not (x[0]==1 and x[1]==1)] == []   # split = drop merge entry, text stays on origin
print("table_test ok")
