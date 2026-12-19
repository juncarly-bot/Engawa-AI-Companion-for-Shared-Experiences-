function qa(){
 const rgba=c=>c.getImageData(0,0,512,512).data
 function outside(a,b,x0,y0,x1,y1){
  let n=0
  for(let j=0;j<a.length;j+=4){
   let x=j/4%512,y=Math.floor(j/2048)
   if(x>=x0&&x<x1&&y>=y0&&y<y1)continue
   if(a[j]!=b[j]||a[j+1]!=b[j+1]||a[j+2]!=b[j+2]||a[j+3]!=b[j+3])n++
  }
  return n
 }
 function feat(a){
  let f=[]
  for(let [x,y,w,h] of [[252,179,114,28],[252,207,117,35],[287,243,52,22]]){
   for(let iy=y;iy<y+h;iy+=5)for(let ix=x;ix<x+w;ix+=5){
    let dark=0,pink=0
    for(let u=ix;u<Math.min(ix+5,x+w);u++)for(let v=iy;v<Math.min(iy+5,y+h);v++){
     let i=(v*512+u)*4
     if(a[i+1]<75)dark++
     if(a[i]-a[i+1]>52)pink++
    }
    f.push(dark,pink)
   }
  }return f
 }
 const dist=(a,b)=>Math.sqrt(a.reduce((k,x,i)=>k+(x-b[i])**2,0))
 const id=rgba(face('idle')),rows=[],vectors={},checks={outside:0,mouth:0,lids:0,zero:0,duplicate:0}
 let times=[]
 for(let n of Object.keys(styles)){
  let v=[]
  for(let t of [0,.25,.5,.75,1]){
   let start=performance.now(),a=rgba(face(n,t));times.push(performance.now()-start)
   if(t===0)checks.zero+=outside(a,id,0,0,0,0)
   let v1=feat(a);v.push(dist(v1,feat(id)))
   if(t===1)vectors[n]=v1
   for(let mode of ['auto','normal','smile']){
    let b=mode==='auto'?a:rgba(face(n,t,mode))
    checks.lids+=outside(a,b,245,198,375,242)
    for(let s of [0,.45,1]){
     let c=s?rgba(face(n,t,mode,s)):b
     checks.mouth+=outside(b,c,284,240,342,270)
     checks.outside+=outside(id,c,236,170,380,275)
    }
   }
  }
  rows.push({name:n,displacement:v.map(x=>+x.toFixed(1))})
 }
 let main=['curious','angry','confused','pout','smug']
 for(let z of rows){
  let n=z.name
  let others=Object.keys(styles).filter(k=>k!==n).map(k=>[k,dist(vectors[n],vectors[k])]).sort((a,b)=>a[1]-b[1])
  z.nearest=others[0][0];z.distance=+others[0][1].toFixed(1)
  if(!z.distance)checks.duplicate++
 }
 let old=Object.fromEntries([...main,'idle'].map(n=>[n,feat(rgba(compose(n).out))]))
 function stats(bank){
  let d=main.map(n=>dist(bank[n],bank.idle))
  let pairs=main.flatMap((n,i)=>main.slice(i+1).map(k=>dist(bank[n],bank[k])))
  return {strength:d,meanPair:pairs.reduce((a,b)=>a+b)/10,minPair:Math.min(...pairs)}
 }
 times.sort((a,b)=>a-b)
 return {checks,rows,stage1:stats(old),stage2:stats(vectors),p95ms:times[128],conditions:27*5*3*3}
}
