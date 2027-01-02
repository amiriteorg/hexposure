"""Writes the brand kit: the mark as its owner drew it, and the name in Mona Sans as outlines. uv run --with fonttools python tools/brand.py FONT FOLDER"""
import sys, pathlib
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.boundsPen import BoundsPen
MARK="M0 -50L41 -9L11.9 -9L0 -20.9L-20.9 0L0 20.9L11.9 9L22.1 9L0 31.1L-31.1 0L0 -31.1L16.8 -14.3L25.3 -14.3L0 -39.6L-39.6 0L0 39.6L36.4 3.2L9.4 3.2L0 12.6L-12.6 0L0 -12.6L9.4 -3.2L46.8 -3.2L50 0L0 50L-50 0Z"
MICRO="M0 -50L36 -14L20 -14L0 -34L-34 0L0 34L28 6L13 6L0 19L-19 0L0 -19L13 -6L44 -6L50 0L0 50L-50 0Z"
INK,BONE="#0B0B0C","#F2EFEA"
out=pathlib.Path(sys.argv[2]); out.mkdir(exist_ok=True)
font=instantiateVariableFont(TTFont(sys.argv[1]),{"wght":620,"wdth":100})
glyphs,cmap=font.getGlyphSet(),font.getBestCmap(); upm=font["head"].unitsPerEm
def word(text,size,x,base,track=-0.022):
    pen=SVGPathPen(glyphs,ntos=lambda v:f"{v:.2f}".rstrip("0").rstrip(".")); k=size/upm; lo,hi=None,None
    kern={}
    for c in text:
        n=cmap[ord(c)]; b=BoundsPen(glyphs); glyphs[n].draw(b)
        if lo is None: x-=b.bounds[0]*k; lo=x+b.bounds[0]*k
        glyphs[n].draw(TransformPen(pen,(k,0,0,-k,x,base))); hi=x+b.bounds[2]*k
        x+=glyphs[n].width*k+track*size
    return pen.getCommands(),lo,hi
def svg(w,h,box,title,body): return f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="{box}" role="img"><title>{title}</title>{body}</svg>\n'
def save(name,text): (out/name).write_text(text)
for name,ink in (("Mark",INK),("Mark-Bone",BONE)): save(name+".svg",svg(512,512,"-50 -50 100 100","Graven",f'<path fill="{ink}" d="{MARK}"/>'))
for name,ink in (("Mark-Micro",INK),("Mark-Micro-Bone",BONE)): save(name+".svg",svg(32,32,"-50 -50 100 100","Graven",f'<path fill="{ink}" d="{MICRO}"/>'))
cap=font["OS/2"].sCapHeight/upm
size=72; d,lo,hi=word("Graven",size,70,cap*size/2)
width=round(hi+50+6)
for name,ink in (("Horizontal",INK),("Horizontal-Bone",BONE)): save(name+".svg",svg(width*4,106*4,f"-53 -53 {width} 106","Graven",f'<path fill="{ink}" d="{MARK}"/><path fill="{ink}" d="{d}"/>'))
save("Icon.svg",svg(1024,1024,"-60 -60 120 120","Graven",f'<rect x="-60" y="-60" width="120" height="120" rx="27" fill="{BONE}"/><path fill="{INK}" d="{MARK}"/>'))
save("Colors.css",":root {\n  --graven-ink: #0B0B0C;\n  --graven-bone: #F2EFEA;\n  --graven-soft: #B6B1A9;\n  --graven-alarm: #FF705C;\n}\n")
print(width,cap,lo,hi)
