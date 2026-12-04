"""Maglev Rail logo: 24x24 pixel art (L0 nose floating over an azure/scarlet coil guideway).
Run from the repo root: python tools/gen_logo.py"""
from PIL import Image
N=24
BG=(20,32,66,255); HI=(30,46,92,255); BEAM=(154,163,184,255); PIER=(98,108,130,255)
AZ=(47,107,255,255); SC=(232,52,74,255); GLOW=(127,227,255,255); WHITE=(242,245,250,255)
UNDER=(190,199,216,255); WIN=(24,44,104,255); STRIPE=(47,107,255,255); TAIL=(232,52,74,255)
img=Image.new('RGBA',(N,N),(0,0,0,0)); p=img.load()
# rounded tile
for y in range(N):
    for x in range(N):
        cx=min(x,N-1-x); cy=min(y,N-1-y)
        if cx+cy<=1 and cx<=1 and cy<=1 and not (cx==1 and cy==1): continue
        if (cx==0 and cy<=2) or (cy==0 and cx<=2):
            if cx+cy<=2: continue
        p[x,y]=BG
# train: rear body + tapered L0 nose pointing right
for x in range(2,22):
    top=5 if x<=10 else 5+round((x-10)*5/11)
    for y in range(top,12): p[x,y]=WHITE
    p[x,11]=UNDER
    if x<=20: p[x,10]=STRIPE
p[22,11]=UNDER
for x in (3,5,7,9): p[x,7]=WIN              # passenger windows
for x in (12,13,14): p[x,7]=WIN             # windscreen just under the nose line
p[2,8]=TAIL; p[2,9]=TAIL                   # tail light
# levitation gap at row 14-15: the field glow (dashed) then nothing
for x in range(3,21,2): p[x,13]=GLOW
# guideway: coil row (azure/scarlet poles), concrete beam, pier
for x in range(2,22): p[x,14]=AZ if (x//2)%2==0 else SC
for x in range(2,22):
    p[x,15]=BEAM; p[x,16]=BEAM
for y in range(17,20):
    p[11,y]=PIER; p[12,y]=PIER
big = Image.new('RGBA', (256, 256), (0, 0, 0, 0)); big.paste(img.resize((240, 240), Image.NEAREST), (8, 8))
big.save('logo.png')                                        # README
big.save('src/main/resources/maglevfix_logo.png')           # mod list
img.resize((48, 48), Image.NEAREST).save('src/main/resources/assets/maglevfix/textures/gui/logo.png')   # the Maglev window
