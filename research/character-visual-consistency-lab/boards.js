const board=(w,h)=>{let a=document.createElement('canvas');a.width=w;a.height=h;let c=a.getContext('2d');c.fillStyle='#192032';c.fillRect(0,0,w,h);return c}
function label(c,t,x,y,size=19,color='#f8eff6'){c.fillStyle=color;c.font='600 '+size+'px sans-serif';c.fillText(t,x,y)}
function card(c,x,y,w,h){c.fillStyle='#d6dae2';c.fillRect(x,y,w,h)}
async function catalog(){
 const all='angry blink blush confused cry curious excited focus happy idle laugh laugh_big pout relaxed sad serious shy sleep sleepy smug surprise surprise_mild talk_large talk_small tear think worry'.split(' ')
 let c=board(1610,1630);label(c,'ENGAWA    /    01      全表情  •  512 px 共通座標  /  50% 表示',24,44,26)
 for(let [i,n] of all.entries()){
  let im=new Image();im.src=root+'webp512/expressions/'+n+'.webp';await im.decode()
  let x=16+i%6*264,y=78+Math.floor(i/6)*307
  card(c,x,y,256,256);c.drawImage(im,x,y,256,256);label(c,n,x+4,y+282)
 }
 label(c,'東北イタコ  © SSS LLC    /    非公式・非商用研究',24,1604,17)
 return c.canvas.toDataURL()
}
function compare(){
 let c=board(1240,1190)
 label(c,'ENGAWA    /    02      既存素材   →   固定輪郭の試作',28,45,26)
 for(let [i,n] of names.entries()){
  let x=24+i%2*606,y=79+Math.floor(i/2)*272
  label(c,n,x,y+19,20,'#ffbbcd')
  ;[src[n],compose(n).out.canvas].forEach((im,j)=>{
   let l=x+296*j;card(c,l,y+34,290,220);c.drawImage(im,210,127,203,154,l,y+34,290,220)
  })
 }
 label(c,'東北イタコ  © SSS LLC    /    非公式・非商用研究　　左右とも同じ切り出し位置',24,1174,16)
 return c.canvas.toDataURL()
}
function examine(){
 const data=c=>c.getImageData(0,0,512,512).data
 function count(a,b,exclude){
  let d=0;for(let j=0;j<a.length;j+=4){
   if(a[j]==b[j]&&a[j+1]==b[j+1]&&a[j+2]==b[j+2]&&a[j+3]==b[j+3])continue
   if(!exclude(j/4%512,Math.floor(j/2048)))d++
  }return d
 }
 let ref=make();ref.drawImage(src.idle,0,0)
 let cases=[],times=[],base=data(ref)
 for(let n of names){
  let a=compose(n),v=data(a.out),before=make();before.drawImage(src[n],0,0)
  const face=(x,y)=>x>=238&&x<378&&y>=175&&y<275
  let err=0,blink=0,fringeErr=0,body=0,delta=0
  for(let closed of [false,true]){
   let o=compose(n,closed),z=data(o.out)
   for(let voice of ['','talk_small','talk_large']){
    let start=performance.now(),p=compose(n,closed,voice),r=data(p.out);times.push(performance.now()-start)
    err+=count(z,r,(x,y)=>x>=284&&x<342&&y>=240&&y<269)
    body+=count(base,r,face)
    for(let name of ['mouth','brows','fringe','ears','body'])if(!voice)blink+=count(data(a.layers[name]),data(p.layers[name]),()=>false)
    let hair=data(p.layers.fringe)
    for(let j=0;j<r.length;j+=4)if(hair[j+3]===255&&(r[j]!=hair[j]||r[j+1]!=hair[j+1]||r[j+2]!=hair[j+2]))fringeErr++
   }
  }
  cases.push({n,originalOutside:count(base,data(before),face),body,err,blink,fringeErr})
 }
 times.sort((a,b)=>a-b)
 return {cases,p50:times[23],p95:times[45],calls:times.length}
}
// Static geometric sensitivity test on a single fixed drawing. No playback.
function costs(){
 const draw=make(),face=src.idle
 function mesh(){
  draw.drawImage(face,0,0)
  const v=[[252,210],[368,210],[368,242],[252,242],[310,226]]
  for(let i=0;i<4;i++){
   let a=v[i],b=v[(i+1)%4],h=v[4]
   let det=(a[0]-h[0])*(b[1]-h[1])-(a[1]-h[1])*(b[0]-h[0])
   let dx=(a[1]-b[1])/det,dy=(b[0]-a[0])/det
   draw.save();draw.beginPath();draw.moveTo(...a);draw.lineTo(...b);draw.lineTo(h[0],h[1]+1);draw.closePath();draw.clip()
   draw.transform(1,dx,0,1+dy,0,1-dx*h[0]-dy*h[1]);draw.drawImage(face,0,0);draw.restore()
  }
 }
 const proof=compose('angry',false,'talk_small')
 function cached(){for(let c of Object.values(proof.layers))draw.drawImage(c.canvas,0,0)}
 let result={}
 for(let [k,fn] of Object.entries({fixed:()=>draw.drawImage(face,0,0),cached,mesh})){
  let times=[]
  for(let i=0;i<55;i++){
   let t=performance.now();draw.clearRect(0,0,512,512);fn();draw.getImageData(0,0,512,512)
   if(i>=5)times.push(performance.now()-t)
  }
  times.sort((a,b)=>a-b);result[k]=[times[24],times[47]]
 }
 return result
}
