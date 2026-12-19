function board(type){
 let all=type==='all',list=all?Object.keys(styles):['curious','angry','confused','pout','smug']
 let c=canvas(all?1100:1050,all?918:1000)
 c.fillStyle='#202132';c.fillRect(0,0,1200,1200)
 function text(t,x,y){c.fillStyle='#ffd2dc';c.font='bold 18px sans-serif';c.fillText(t,x,y)}
 text(all?'ENGAWA    /    STAGE 2      27 表情　・　局所合成の試作':'原画　　　　　　　　　　　 Stage 1　　　　　　　　　　 Stage 2   強度 1　　　　　　　 複合指定',22,32)
 list.forEach((n,i)=>{
  let x=all?10+i%5*217:10,y=all?50+Math.floor(i/5)*143:51+i*183
  let items=all?[face(n).canvas]:[art[n],compose(n).out.canvas,face(n).canvas,face(n,1,i===2?'normal':'auto',i===2?0:.74).canvas]
  items.forEach((a,j)=>{let w=all?210:252,h=all?115:149;c.drawImage(a,214,161,190,all?114:114,x+j*259,y,w,h)})
  text(n,x+3,y+(all?135:171))
 })
 text('東北イタコ  © SSS LLC   /   非公式・非商用研究',all?480:20,all?888:984)
 return c.canvas.toDataURL()
}
