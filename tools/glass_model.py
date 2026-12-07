import numpy as np
W,H=1080,2400; dp=2.625
def hexc(h): return np.array([(h>>16)&255,(h>>8)&255,h&255],float)
PAL={'dark':dict(ink=hexc(0x090B10),lift=hexc(0x1A2030),lift2=hexc(0x121722),tint=(hexc(0x121212),0.4)),
     'light':dict(ink=hexc(0xF2F2F7),lift=hexc(0xFBFBFD),lift2=hexc(0xF2F4F8),tint=(hexc(0xFAFAFA),0.6))}
def scene(p, X, Y):
    img=np.zeros(X.shape+(3,))+p['ink']
    big=max(W,H)
    for c,cx,cy,r,a in [(p['lift'],W*.15,H*.08,big*.8,.95),(p['lift2'],W*.9,H*.75,big*.7,.9)]:
        d=np.hypot(X-cx,Y-cy)/r; t=np.clip(d,0,1)
        # Android interpolates gradient colours premultiplied, so fading to Transparent just fades the lift in
        w=(a*(1-t))[...,None]
        img=img*(1-w)+c*w
    return img
def sdrr(x,y,hx,hy,r):
    cx=np.abs(x)-(hx-r); cy=np.abs(y)-(hy-r)
    out=np.hypot(np.maximum(cx,0),np.maximum(cy,0))-r
    ins=np.minimum(np.maximum(cx,cy),0)
    return out+ins
def gradsd(x,y,hx,hy,r):
    cx=np.abs(x)-(hx-r); cy=np.abs(y)-(hy-r)
    corner=(cx>=0)|(cy>=0)
    mx=np.maximum(cx,0); my=np.maximum(cy,0); n=np.hypot(mx,my)+1e-9
    gx=np.where(corner,np.sign(x)*mx/n,np.sign(x)*(cx>=cy)); gy=np.where(corner,np.sign(y)*my/n,np.sign(y)*(cx<cy))
    return gx,gy
def cc(img,brightness,sat):
    inv=1-sat; r,g,b=0.213*inv,0.715*inv,0.072*inv; t=brightness*255
    R=img[...,0]*(r+sat)+img[...,1]*g+img[...,2]*b+t
    G=img[...,0]*r+img[...,1]*(g+sat)+img[...,2]*b+t
    B=img[...,0]*r+img[...,1]*g+img[...,2]*(b+sat)+t
    return np.clip(np.stack([R,G,B],-1),0,255)
def run(theme,bx,by,bw,bh):
    p=PAL[theme]; corner=32*dp; ys,xs=np.mgrid[by:by+bh,bx:bx+bw].astype(float)
    X=xs+0.5;Y=ys+0.5
    flat_scene=scene(p,X,Y)
    # real: colour controls on the whole scene, then lens sampling the boosted scene at a displaced coord
    bright=0.2 if theme=='light' else 0.0
    hx,hy=bw/2,bh/2; cxo=X-bx-hx; cyo=Y-by-hy
    sd=sdrr(cxo,cyo,hx,hy,corner); rh=24*dp; amt=48*dp
    gx,gy=gradsd(cxo,cyo,hx,hy,min(corner*1.5,hx,hy))
    nrm=np.hypot(cxo,cyo)+1e-9
    ax=gx+1.0*cxo/nrm; ay=gy+1.0*cyo/nrm; an=np.hypot(ax,ay)+1e-9; ax/=an; ay/=an
    inl=(-sd<rh)
    sdc=np.minimum(sd,0); u=np.clip(1-(-sdc)/rh,0,1); dd=(1-np.sqrt(1-u*u))*amt
    dd=np.where(inl,dd,0)
    X2=X+dd*ax; Y2=Y+dd*ay
    real_scene=cc(scene(p,X2,Y2),bright,1.5)
    tc,ta=p['tint']
    real=real_scene*(1-ta)+tc*ta
    flat=flat_scene*(1-ta)+tc*ta
    return real,flat,flat_scene,real_scene,sd
if __name__=='__main__':
    # Fits one tint colour per theme so a flat tint over the scene matches the real glass (colour controls + lens + tint) as closely as possible.
    for theme in ('dark','light'):
        p=PAL[theme]; tc,ta=p['tint']; deltas=[]; res=[]
        for bx,by in [(47,y) for y in range(40,2400-700,230)]:
            real,flat,fs,rs,sd=run(theme,bx,by,986,640); inner=sd<0
            res.append((real,flat,inner)); deltas.append((real-flat)[inner].mean(0))
        T2=np.clip(tc+np.mean(deltas,0)/ta,0,255)
        errs=[np.abs(flat+(T2-tc)*ta-real)[inner].mean() for real,flat,inner in res]
        base=[np.abs(flat-real)[inner].mean() for real,flat,inner in res]
        print(theme,'fitted tint #%02X%02X%02X'%tuple(int(round(v)) for v in T2),'alpha',ta,'| mean error flat %.2f -> fitted %.2f levels of 255'%(np.mean(base),np.mean(errs)))
