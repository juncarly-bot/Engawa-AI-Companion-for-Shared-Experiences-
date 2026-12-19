// Static proofing only. Canvas coordinates stay in the original 512 square.
const names='curious angry blink confused pout smug talk_large talk_small'.split(' ')
const src={},root='../../engawa/app/src/main/assets/engawa/'
const make=()=>{let a=document.createElement('canvas');a.width=a.height=512;return a.getContext('2d',{willReadFrequently:true})}
function clip(c,path,fn){
 c.save();c.clip(new Path2D(path));fn();c.restore()
}
const eyes=['M252 218 L258 213 L274 213 L281 212 L289 216 L299 223 L300 245 L265 245 L259 236 Z',
'M327 216 L335 210 L345 208 L356 206 Q367 207 371 210 Q370 222 360 229 L356 229 L355 240 L327 240 Z']
const mouth='M291 246 L319 242 L335 242 L337 258 L323 264 L299 264 L290 258Z'
const ears='M186 59 L248 86 L233 128 L221 167 L196 145 Z M359 86 L416 51 L418 125 L399 165 L376 122Z'
const fringe='M241 143 L333 119 L373 157 L364 193 L362 205 L358 207 L346 208 L344 208 L345 181 L313 154 L307 154 L304 179 L314 218 L301 211 L305 222 L286 213 L275 213 L272 192 L272 214 L260 214 L256 216 L251 204 L251 226 L235 213Z'
// Native artwork samples in x,y,width,height. Only mouth ink is retained.
const mouthROI={
 angry:[286,241,54,15],confused:[288,249,39,10],curious:[302,250,12,11],
 pout:[300,248,22,13],smug:[286,240,41,11],talk_large:[304,241,31,19],talk_small:[314,246,19,14],idle:[303,251,22,8]
}
function part(c,path,im){clip(c,path,()=>c.drawImage(im,0,0))}
function cut(c,path){clip(c,path,()=>c.clearRect(0,0,512,512))}
function compose(state,closed=false,voice='',gaze=0,fx=''){
 const layers={},add=k=>(layers[k]=make())
 const base=add('body'),ear=add('ears'),white=add('sclera'),iris=add('iris'),lid=add('lids'),brow=add('brows'),lip=add('mouth'),cheek=add('cheeks'),hair=add('fringe')
 base.drawImage(src.idle,0,0)
 // Keep original body beneath locked seams. Use opaque inner ear and forelock masks.
 part(ear,ears,src.idle);part(hair,fringe,src.idle)
 for(let c of [ear,hair]){
  let pixels=c.getImageData(0,0,512,512)
  for(let j=3;j<pixels.data.length;j+=4)if(pixels.data[j]<255)pixels.data[j]=0
  c.putImageData(pixels,0,0)
  base.save();base.globalCompositeOperation='destination-out';base.drawImage(c.canvas,0,0);base.restore()
 }
 const shut=closed||state==='blink'
 const skin='#fee8dd'
 const slope={angry:6,pout:4,smug:1,confused:-4,curious:-2,sad:-6}[state]||0
 for(let i=0;i<2;i++){
  let x=i?341:278,y=i?225:229,d=i?-1:1
  let socket=eyes[i]
  clip(base,socket,()=>{base.fillStyle=skin;base.fillRect(240,200,140,50)})
  if(shut){
   let l=i?322:255,r=i?357:294,top=i?214:218
   let temp=make();temp.drawImage(src.blink,0,0)
   let block=temp.getImageData(l,top,r-l,14);let pix=block.data
   for(let k=0;k<pix.length;k+=4){let u=l+(k/4)%(r-l),v=top+Math.floor(k/4/(r-l));
    if(i&&u>354||!i&&u<257||i&&u<327&&v<217||!i&&v<218||i&&v<215)pix[k+3]=0;else pix[k+3]=Math.min(255,Math.max(0,(182-pix[k+1])*2))}
   lid.putImageData(block,l,top)
  }else{
   part(white,socket,src.idle)
   let orb=i?'M330 224 Q339 215 354 218 L351 236 L334 238Z':'M265 223 Q277 219 292 225 L290 240 L271 242Z'
   clip(white,orb,()=>{white.fillStyle='#fff9f3';white.fillRect(250,208,112,36)})
   clip(iris,orb,()=>iris.drawImage(src.idle,gaze,0))
   if(slope>0){
    clip(lid,socket,()=>{
     lid.translate(x,y);lid.scale(d,1)
     let h=state==='smug'?-2:state==='pout'?-5:-7
     lid.fillStyle=skin
     lid.beginPath();lid.moveTo(-28,-25);lid.lineTo(26,-25);lid.lineTo(26,h+slope);lid.lineTo(-28,h-slope);lid.fill()
     lid.strokeStyle='#310e21';lid.lineWidth=3.5;lid.lineCap='round'
     lid.beginPath();lid.moveTo(-21,h-slope);lid.quadraticCurveTo(-9,h-4,18,h+slope);lid.stroke();lid.lineWidth=1.5;lid.beginPath();lid.moveTo(-21,h-slope);lid.lineTo(-16,h-slope+4);lid.stroke()
    })
   }
  }
 }
 // Remove the exposed brow on skin, preserve the hair above. Left brow mostly hidden.
 clip(base,'M326 196 L332 186 L342 184 L342 191 Z',()=>{base.fillStyle=skin;base.fillRect(320,180,25,20)})
 brow.lineWidth=1.6;brow.lineCap='round';brow.strokeStyle='#4c2332'
 brow.beginPath();brow.moveTo(325,194+slope);brow.quadraticCurveTo(332,189+slope*.5,343,188-slope*.55);brow.stroke()
 // Protect the short side lock over the outer corner in every state.
 {
  hair.save();hair.fillStyle="#e7ddea";hair.strokeStyle="#513341";hair.lineWidth=1.1
  hair.beginPath();hair.moveTo(365,202);hair.quadraticCurveTo(366,213,359,226);hair.quadraticCurveTo(370,217,371,210);hair.lineTo(371,200);hair.fill()
  hair.beginPath();hair.moveTo(365,202);hair.quadraticCurveTo(366,213,359,226);hair.stroke();hair.restore()
 }
 const id=voice||((state==='blink'||state==='sad')?'idle':state)
 const [sx,sy,w,h]=mouthROI[id]
 clip(base,mouth,()=>{base.fillStyle=skin;base.fillRect(287,240,54,28)})
 let dx=314-w/2,dy=254-h/2
 // Only the donor's dark/red mouth strokes, never surrounding jaw or nose.
 let tmp=make();tmp.drawImage(src[id],sx,sy,w,h,0,0,w,h)
 let img=tmp.getImageData(0,0,w,h),p=img.data
 for(let j=0;j<p.length;j+=4){
  let alpha=Math.min(1,Math.max(0,(221-p[j+1])/32))
  p[j+3]=Math.round(p[j+3]*alpha)
 }
 lip.putImageData(img,Math.round(dx),Math.round(dy))
 if(id==='talk_large'){lip.globalCompositeOperation='destination-in';lip.beginPath();lip.ellipse(314,254,14,9,0,0,Math.PI*2);lip.fill()}
 if(fx)cheek.drawImage(src[fx],0,0)
 let out=make()
 Object.values(layers).forEach(c=>out.drawImage(c.canvas,0,0))
 return {out,layers}
}
async function load(){
 await Promise.all(['idle',...names,'blush_cheeks','tear_drops'].map(async n=>{
  let im=new Image();im.src=root+(n.includes('_')&&!n.startsWith('talk')?'expansion/layers/':'webp512/expressions/')+n+'.webp';await im.decode();src[n]=im
 }))
}
