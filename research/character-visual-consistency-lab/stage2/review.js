// Static, self-contained rating cards. No invented observations.
function survey(){
 const root=document.getElementById('survey')
 const cases=['curious','angry','confused','pout','smug']
 const shuffle=arr=>{for(let i=arr.length-1;i>0;i--){let j=Math.floor(Math.random()*(i+1));[arr[i],arr[j]]=[arr[j],arr[i]]}return arr}
 const cards=shuffle(cases.flatMap(n=>[1,2].map(v=>[n,v])))
 const form=document.createElement('form')
 form.innerHTML='<h3>匿名の静止画評価</h3>感情を選び、自然さ・表現の強さ・同じ人物に見える度合いを各1（低）〜5（高）で評価します。全10枚。回答は端末内のみに保存されます。'
 root.replaceChildren(form)
 for(let [i,[name,version]] of cards.entries()){
  let row=document.createElement('fieldset')
  row.style.margin='1em'
  let c=canvas(288,216)
  c.drawImage(version===1?compose(name).out.canvas:face(name).canvas,214,132,200,150,0,0,288,216)
  c.canvas.style.width='min(100%,288px)'
  row.append(c.canvas,document.createElement('br'))
  for(let [j,t] of ['感情','自然さ','強さ','同一性'].entries()){
   let z=document.createElement('select');z.required=true;z.name=i+'-'+j
   z.add(new Option(t,''))
   for(let s of j?[1,2,3,4,5]:['好奇心','怒り','困惑','不満','得意げ','判別不能'])z.add(new Option(s,s))
   row.append(z)
  }
  form.append(row)
 }
 let btn=document.createElement('button');btn.textContent='回答をJSONで保存';form.append(btn)
 form.onsubmit=e=>{
  e.preventDefault()
  let a=document.createElement('a')
  a.href=URL.createObjectURL(new Blob([JSON.stringify({cards,responses:Object.fromEntries(new FormData(form))})],{type:'application/json'}))
  a.download='review.json';a.click()
 }
}
