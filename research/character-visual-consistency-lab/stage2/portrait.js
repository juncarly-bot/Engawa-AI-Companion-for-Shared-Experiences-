// Static portrait editor, 512 px space. No frame clock.
const styles={
// aperture, lid angle, brow angle, brow lift, pupil scale, gaze x/y,
// mouth curvature, half-width, opening, flush, tears, asymmetry
idle:[1,0,0,0,1,0,0,3,9,0,0,0,0],
curious:[1.38,-1,-3,7,1.14,3,-1,0,5,8,.14,0,3],
angry:[.9,8,11,-8,.97,0,0,-2,21,0,.38,0,0],
confused:[1.17,-3,-10,1,1.05,-3,0,-2,15,0,.08,0,6],
pout:[.78,1,5,-3,1.07,-3,1,-8,10,0,.58,0,1],
smug:[.57,2,1,2,1.04,3,0,7,19,0,.18,0,8],
blink:[0,0,0,0,1,0,0,3,9,0,0,0,0],
blush:[1.06,0,-2,2,1.05,0,0,4,11,0,1,0,0],
cry:[.73,-5,-8,0,1.15,0,2,-4,19,10,.9,1,0],
excited:[1.28,0,-2,6,1.2,0,-1,5,17,15,.84,0,0],
focus:[.74,5,6,-6,.91,0,0,-2,7,0,0,0,0],
happy:[0,0,-2,4,1,0,0,5,11,0,.36,0,0],
laugh:[0,0,-1,5,1,0,0,5,12,13,.5,0,0],
laugh_big:[0,0,-1,6,1,0,0,7,21,16,.9,0,0],
relaxed:[0,0,0,1,1,0,0,3,9,0,.27,0,0],
sad:[.71,-4,-8,-1,1,0,3,-3,11,0,.18,.65,0],
serious:[.88,2,3,-3,.97,0,0,-3,7,0,0,0,0],
shy:[1.01,0,-5,1,1.08,-3,2,3,12,0,.9,0,2],
sleep:[0,0,-1,0,1,0,0,1,8,0,.05,0,0],
sleepy:[.13,-2,-3,-3,1,0,3,0,5,11,.15,0,0],
surprise:[1.45,0,0,7,1,0,0,0,5,10,.08,0,0],
surprise_mild:[1.24,0,-1,5,1.09,0,0,0,5,8,.23,0,0],
talk_large:[1,0,0,0,1,0,0,3,14,14,0,0,0],
talk_small:[1,0,0,0,1,0,0,2,8,8,0,0,0],
tear:[1.05,-2,-5,1,1.07,0,1,-3,12,0,.7,.86,0],
think:[.97,0,1,3,.94,3,-4,-1,4,0,.03,0,4],
worry:[1.1,-1,-7,0,1.04,0,1,-3,12,0,.1,0,0]
}
const art={}
const canvas=(w=512,h=512)=>{let a=document.createElement('canvas');a.width=w;a.height=h;return a.getContext('2d',{willReadFrequently:true})}
async function readPack(){
 await Promise.all(Object.keys(styles).map(async n=>{
  let im=new Image();im.src=pack[n];await im.decode();art[n]=im
 }))
}
const safe='M252 218 L263 211 L273 212 L291 215 L309 225 L326 215 L335 207 L357 205 L371 210 L365 224 L357 233 L354 245 L340 251 L336 263 L317 270 L299 268 L288 260 L285 252 L267 249 L259 238Z'
const hairMask='M249 172 L286 169 L307 185 L314 218 L303 209 L306 222 L286 213 L274 213 L272 194 L272 213 L261 213 L254 218 L250 220 Z M345 171 L371 173 L365 204 L356 206 L345 208 Z'
const mix=(a,b,t)=>a+(b-a)*t
function face(name,power=1,close='auto',speech=0){
 if(!Number.isFinite(power)||!Number.isFinite(speech)||!Object.hasOwn(styles,name))throw Error('invalid')
 let t=Math.min(1,Math.max(0,power)),s=Math.min(1,Math.max(0,speech))
 let [open,slant,brow,lift,size,gx,gy,curve,width,gap,flush,tear,asym]=styles[name].map((z,i)=>mix(styles.idle[i],z,t))
 const smile=close==='smile'||close==='auto'&&['happy','laugh','laugh_big'].includes(name)
 if(close!=='auto')open=0
 let c=canvas(),ink='#300e20',skin='#fee8dd'
 function stroke(path,w,col=ink){c.strokeStyle=col;c.lineWidth=w;c.stroke(new Path2D(path))}
 function fill(path,col){c.fillStyle=col;c.fill(new Path2D(path))}
 function ellipse(x,y,a,b,color){c.beginPath();c.ellipse(x,y,a,b,0,0,7);c.fillStyle=color;c.fill()}
 c.drawImage(art.idle,0,0);c.lineCap='round';c.lineJoin='round'
 fill(safe,skin)
 fill('M317 202 L319 177 L343 181 L342 199Z',skin)
 // Keep colour, contour and hair independent of expression intensity.
 for(let d of [1,-1]){
  const x=d===1?277:343,y=d===1?227:223
  c.save();c.translate(x,y);c.scale(d,1)
  const cheek=c.createRadialGradient(0,16,0,0,16,16)
  cheek.addColorStop(0,'rgba(245,75,112,'+flush*.64+')');cheek.addColorStop(1,'rgba(245,75,112,0)')
  ellipse(0,16,16,7,cheek)
  for(let k=-1;k<=1;k++)stroke('M'+(k*5-2)+' 15 l2 2',1,'#c0687388')
  const a=open*(1+d*asym*(name==="smug"?.035:.018)), top=-10*a, bottom=10*a
  const end=18, rise=(smile?10:['sleep','sleepy'].includes(name)&&close==='auto'?-4:4)*(1-Math.min(1,a))*((close==='auto')?t:1)
  const outer=-slant*Math.min(1,a*2),inner=slant*Math.min(1,a*2)
  const upper='M-19 '+(outer+top*.6)+' Q-5 '+(top*1.45-rise)+' '+end+' '+(inner+top*.55)
  const socket=upper+' Q7 '+(bottom*2.62-rise)+' -19 '+(outer+top*.6)+'Z'
  if(a>0){
   fill(socket,'#fff7ef')
   c.save();c.clip(new Path2D(socket));c.scale(d,1)
   c.translate(gx,gy)
   c.beginPath();c.ellipse(0,0,11.7*size,12.5*size,0,0,7);c.clip()
   c.drawImage(art.curious,330,210,27,27,-12*size,-13*size,24*size,26*size)
   if(name==='surprise'){c.globalAlpha=t;ellipse(0,0,15,16,'#fff7ec');c.beginPath();c.ellipse(0,0,11,12,0,0,7);c.lineWidth=2.1;c.strokeStyle=ink;c.stroke()}
   if(name==='excited'){c.globalAlpha=t;fill('M0 -13 L2 -2 L12 0 L2 2 L0 12 L-2 2 L-12 0 L-2 -2Z','#fff')}
   c.restore()
   stroke('M-9 '+(bottom*.78-rise*.5)+' Q0 '+(bottom-rise*.5+1)+' 9 '+(bottom*.78-rise*.5),a*1.16,'#7b3343')
  }
  stroke(upper,4.2+Math.max(0,1-a)*.7)
  stroke('M-20 '+(outer+top*.6-2)+' l3 5',1.7)
  if(tear>0){
   c.globalAlpha=tear;ellipse(-9,10,6,3,'#fff');stroke('M-15 10 Q-9 17 -3 10',1)
   if(name==='cry')stroke('M-11 12 q2 5 1 11',2,'#b7dbe7')
   c.globalAlpha=1
  }
  c.restore()
 }
 // Locks restored from the neutral donor, then the exposed brow arcs are clipped to skin.
 c.save();c.clip(new Path2D(hairMask));c.drawImage(art.idle,0,0);c.restore()
 c.save();c.clip(new Path2D('M311 170 L343 178 L343 203 L313 210 Z M257 188 L270 186 L270 204 L255 211Z'))
 for(let d of [1,-1]){
  let y=194-lift+d*asym
  c.save();c.translate(d===1?274:340,y);c.scale(d,1)
  stroke('M-19 '+(-brow)+' Q-5 -7 16 '+brow,1.7+Math.abs(brow)*.076,'#482032')
  c.restore()
 }
 c.restore()
 // Guard the right side lock and restore the left edge after compositing.
 c.save();c.clip(new Path2D('M244 200 L251 200 Q254 230 263 245 L246 242Z'));c.drawImage(art.idle,0,0);c.restore()
 fill('M365 197 Q368 214 361 225 Q373 217 373 201 Z','#e7ddeb')
 stroke('M365 197 Q368 214 361 225 Q373 217 373 201',1,'#543641')
 stroke('M316 239 l1 0.45',1.2,'#996566')
 // Mouth-only edit. The corners keep the emotional curvature.
 c.save();c.translate(313,253)
 let w=mix(width,14,s*.72),h=mix(gap,14,s)
 let skew=name==='smug'?5*t:0
 const wave=['angry','confused','cry','worry','sad','tear'].includes(name)?t*3.6:0
 function edge(q,back){
  let path=''
  for(let k=0;k<=48;k++){
   const u=(back?24-k:k-24)/24
   let y=(curve*(.5-u*u)-skew*u+wave*(1-.72*s)*Math.sin(u*3*Math.PI)*(1-u*u)*.6)+q*Math.sqrt(Math.max(0,1-u*u))
   path+=(k===0&&!back?'M':'L')+(w*u)+' '+y+' '
  }return path
 }
 const lips=edge(-h*.5,false)+edge(h*.5,true)+'Z'
 if(h>.01){
  fill(lips,'#842940')
  c.save();c.clip(new Path2D(lips));ellipse(0,4,w*.92,h*.6,'#ec8085')
  if(name==='laugh_big')ellipse(0,-5,17,4,'#fff7eb')
  c.restore()
 }
 stroke(lips,1.5+Math.abs(brow)*.045)
 c.restore()
 return c
}
