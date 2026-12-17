# 安装向导左侧插图：用品牌小鱼和主题色画夜渡（深色）和晨雾（浅色）两版，各出 100/150/200% 三个尺寸。
# 重画：python3 installer/art/make-art.py（需要 Pillow）
import math, sys
from PIL import Image, ImageDraw, ImageFilter
import os
here=os.path.dirname(os.path.abspath(__file__))
brand=os.path.join(here,'..','..','src','TrackFerry.Desktop','Assets','brand')+os.sep
out=here+os.sep
fish=Image.open(brand+'fish.png').convert('RGBA')
themes={
 'dark': dict(top=(23,50,58), bot=(13,20,23), ink=(246,243,236), stone=(244,201,93), glow=(143,211,214)),
 'light':dict(top=(225,236,234), bot=(239,244,243), ink=(21,35,40), stone=(60,124,134), glow=(27,122,133)),
}
def render(t, scale):
    W,H=int(164*scale),int(314*scale); S=4  # supersample
    w,h=W*S,H*S
    im=Image.new('RGBA',(w,h))
    px=ImageDraw.Draw(im)
    for y in range(h):
        k=y/h; c=tuple(int(t['top'][i]*(1-k)+t['bot'][i]*k) for i in range(3))
        px.line([(0,y),(w,y)],fill=c+(255,))
    # 柔光：鱼背后的一团水光
    glow=Image.new('RGBA',(w,h),t['glow']+(0,)); g=ImageDraw.Draw(glow)
    cx,cy=w*0.5,h*0.36; r=w*0.62
    g.ellipse([cx-r,cy-r,cx+r,cy+r],fill=t['glow']+(60,))
    glow=glow.filter(ImageFilter.GaussianBlur(w*0.18)); im=Image.alpha_composite(im,glow)
    ov=Image.new('RGBA',(w,h),(0,0,0,0)); d=ImageDraw.Draw(ov)
    # 水纹：几道很淡的正弦线
    for n in range(7):
        y0=h*(0.62+n*0.052); amp=h*0.008*(1+n*0.25); a=int(26+n*6)
        pts=[(x, y0+amp*math.sin(x/w*math.pi*2.2+n*0.9)) for x in range(0,w+1,8)]
        d.line(pts,fill=t['ink']+(int(a*0.7),),width=int(S*1.1))
    # 金色航线：从左下斜穿到鱼的下方
    pts=[]
    for i in range(0,101):
        k=i/100; x=-w*0.1+k*w*1.2; y=h*0.86-math.sin(k*math.pi)*h*0.16-k*h*0.12
        pts.append((x,y))
    gl=Image.new('RGBA',(w,h),t['stone']+(0,)); ImageDraw.Draw(gl).line(pts,fill=t['stone']+(150,),width=int(9*S*scale))
    ov=Image.alpha_composite(ov,gl.filter(ImageFilter.GaussianBlur(5*S*scale))); d=ImageDraw.Draw(ov)
    d.line(pts,fill=t['stone']+(235,),width=int(2*S*scale))
    # 星点
    import random; random.seed(7)
    star=t['ink'] if t is themes['dark'] else t['stone']
    for _ in range(16):
        x=random.random()*w; y=random.random()*h*0.3; rr=random.choice([1,1,1.4,1.8])*S*scale*0.6
        d.ellipse([x-rr,y-rr,x+rr,y+rr],fill=star+(random.randint(40,120),))
    im=Image.alpha_composite(im,ov)
    # 鱼
    fw=int(w*0.62); f=fish.resize((fw,fw),Image.LANCZOS)
    sh=Image.new('RGBA',(w,h),(0,0,0,0)); sh.paste((0,0,0,90),(int(cx-fw/2),int(cy-fw/2+h*0.012)),f)
    im=Image.alpha_composite(im,sh.filter(ImageFilter.GaussianBlur(w*0.03)))
    im.alpha_composite(f,(int(cx-fw/2),int(cy-fw/2)))
    im=im.resize((W,H),Image.LANCZOS).convert('RGB')
    return im
for name,t in themes.items():
    for sc,suf in [(1,'100'),(1.5,'150'),(2,'200')]:
        render(t,sc).save(f'{out}wizard-{name}-{suf}.png', optimize=True)
print('ok')

# 向导右上角的小图：Inno 会把它顶着标题栏右上角放，图里自己留出透明边，鱼徽不贴边
tile=Image.open(brand+'app-tile.png').convert('RGBA')
for base,suf in [(55,'100'),(69,'125'),(83,'150'),(110,'200')]:
    canvas=Image.new('RGBA',(base,base),(0,0,0,0))
    inner=round(base*0.64)
    canvas.alpha_composite(tile.resize((inner,inner),Image.LANCZOS),(round((base-inner)/2),round((base-inner)/2)))
    canvas.save(f'{out}small-{suf}.png',optimize=True)
print('small ok')
