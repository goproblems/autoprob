'use strict';
const $ = (q, root=document) => root.querySelector(q);
const study = JSON.parse($('#data').textContent);
const pairs = study.pairs;
const sides = ['left','right'];
const labels = {publish:'Publish as is',edit:'Needs edits',reject:'Reject'};
const prefs = {left:'Left',right:'Right',equal:'Equally good',bad:'Both bad'};
const issues = {stones:'Extra stones',shape:'Awkward shape',branches:'Questionable variations',incorrect:'Incorrect solution'};
const storage = 'autoprob.review.' + study.id;
const coords = 'ABCDEFGHJKLMNOPQRST';
const coord = i => coords[i%19] + (19-Math.floor(i/19));
const blank = () => ({id:study.id,at:0,revealed:false,votes:{},rates:[]});
let state=blank(), exploring=false, paths={}, box;
function node(tag,text='',cls=''){
  const e=document.createElement(tag);
  e.className=cls;
  e.textContent=text;
  return e;
}
function button(label,action,cls=''){
  const b=node('button',label,cls);
  b.type='button';
  b.onclick=action;
  return b;
}
function complete(v){
  return !!v && Object.hasOwn(prefs,v.pref) && sides.every(s=>Object.hasOwn(labels,v[s]));
}
function valid(data){
  if(!data || data.id!==study.id || !Number.isInteger(data.at) || !pairs[data.at] ||
      !data.votes || typeof data.votes!=='object' || !Array.isArray(data.rates) ||
      typeof data.revealed!=='boolean') return false;
  for(const [id,v] of Object.entries(data.votes)){
    if(!pairs.some(p=>p.id===id) || !v || !sides.every(s=>Array.isArray(v[s+'Flags']) &&
        v[s+'Flags'].every(k=>Object.hasOwn(issues,k)) && (!v[s] || Object.hasOwn(labels,v[s]))) ||
        typeof v.note!=='string' || (v.pref && !Object.hasOwn(prefs,v.pref))) return false;
  }
  return !data.revealed || pairs.every(p=>complete(data.votes[p.id]));
}
function store(){
  try {
    localStorage.setItem(storage,JSON.stringify(state));
    $('#saved').textContent='Saved locally';
  }catch(e){
    $('#saved').textContent='Storage unavailable. Save a file before leaving.';
  }
}
function download(name,obj){
  const url=URL.createObjectURL(new Blob([JSON.stringify(obj,null,2)],{type:'application/json'}));
  const a=node('a');
  a.download=name;a.href=url;a.click();
  setTimeout(()=>URL.revokeObjectURL(url),2000);
}
function confirmAction(title,detail,action,onAccept){
  const dialog=$('#confirmation');
  $('#confirmTitle').textContent=title;
  $('#confirmDetail').textContent=detail;
  $('#accept').textContent=action;
  dialog.returnValue='cancel';
  dialog.onclose=()=>{if(dialog.returnValue==='ok')onAccept();};
  dialog.showModal();
}
$('#backup').onclick=()=>download('autoprob-votes-'+study.id+'.json',state);
$('#restore').onclick=()=>$('#file').click();
$('#file').onchange=async ev=>{
  const f=ev.target.files[0]; if(!f) return;
  ev.target.value='';
  try{
    const data=JSON.parse(await f.text());
    if(!valid(data)) throw Error();
    confirmAction('Load saved review?', 'This replaces the current scores in this browser.', 'Load scores',
      ()=>{state=data;store();openPage();});
  }catch(e){$('#saved').textContent='Choose a votes file from this comparison.';}
};
function extent(pair){
  let x0=18,x1=0,y0=18,y1=0;
  function visit(pos){
    for(let i=0;i<361;i++) if(pos.board[i]!=='.'){
      const x=i%19,y=Math.floor(i/19);
      x0=Math.min(x0,x);x1=Math.max(x1,x);y0=Math.min(y0,y);y1=Math.max(y1,y);
    }
    pos.children.forEach(visit);
  }
  sides.forEach(s=>visit(pair[s]));
  return [Math.max(0,x0-1),Math.min(18,x1+1),Math.max(0,y0-1),Math.min(18,y1+1)];
}
function diagram(s,pos,atRoot){
  const [x0,x1,y0,y1]=box, pad=1.02;
  const xMin=x0===0?0:x0-.5, xMax=x1===18?18:x1+.5;
  const yMin=y0===0?0:y0-.5, yMax=y1===18?18:y1+.5;
  const labels=[], grid=[], stones=[], marks=[];
  const line=(x,y,X,Y,w)=>'<path d="M'+x+' '+y+'L'+X+' '+Y+'" stroke="#6f4e2a" stroke-width="'+w+'"/>';
  const text=(x,y,t,size,fill)=>'<text x="'+x+'" y="'+y+'" text-anchor="middle" dy=".34em" font-size="'+size+'" fill="'+fill+'">'+t+'</text>';
  const circle=(x,y,r,color,stroke='none',w=.025)=>'<circle cx="'+x+'" cy="'+y+'" r="'+r+'" fill="'+color+'" stroke="'+stroke+'" stroke-width="'+w+'"/>';
  for(let x=x0;x<=x1;x++){
    grid.push(line(x,yMin,x,yMax,x===0||x===18 ? .060:.029));
    labels.push(text(x,y0-.73,coords[x],.36,'#654321'),text(x,y1+.73,coords[x],.36,'#654321'));
  }
  for(let y=y0;y<=y1;y++){
    grid.push(line(xMin,y,xMax,y,y===0||y===18 ? .060:.029));
    labels.push(text(x0-.74,y,19-y,.36,'#654321'),text(x1+.74,y,19-y,.36,'#654321'));
    for(let x=x0;x<=x1;x++){
      const i=19*y+x, c=pos.board[i], name=coord(i);
      if([3,9,15].includes(x)&&[3,9,15].includes(y))grid.push(circle(x,y,.098,'#513824'));
      if(c!=='.'){
        const black=c.toUpperCase()==='B', ink=black?'#f8f5ee':'#172f2b';
        stones.push(circle(x+.028,y+.046,.476,'#6136134d'),circle(x,y,.466,
            'url(#'+s+(black?'B':'W')+')',black?'#111c1b':'#9d9381'));
        if(atRoot && c===c.toLowerCase()){
          marks.push('<path d="M'+x+' '+(y-.27)+'l.24 .42h-.48z" fill="none" stroke="'+ink+'" stroke-width=".058"/>');
        }
        if(!atRoot && pos.move===name)marks.push(circle(x,y,.19,'none',ink,.065));
      }
      const k=pos.children.findIndex(child=>child.move===name);
      if(exploring && k>=0){
        const good=leadsToSolution(pos.children[k]);
        marks.push('<g data-move="'+k+'"><title>'+name+'</title>'+
          circle(x,y,.346,good?'#14634c':'#9d452d','#fff6df',.036)+text(x,y,k+1,.395,'white')+'</g>');
      }
    }
  }
  const gradient=(id,a,b)=>'<radialGradient id="'+s+id+'" cx="31%" cy="22%" r="80%"><stop stop-color="'+a+'"/><stop offset="1" stop-color="'+b+'"/></radialGradient>';
  return '<svg viewBox="'+[x0-pad,y0-pad,x1-x0+2*pad,y1-y0+2*pad].join(' ')+'" aria-label="'+s+' Go board" role="img" xmlns="http://www.w3.org/2000/svg">'+
    '<defs>'+gradient('B','#464a48','#0c1110')+gradient('W','#fff','#e9e8e2')+'</defs>'+
    [...grid,...labels,...stones,...marks].join('')+'</svg>';
}
function leadsToSolution(p){return p.right || p.children.some(leadsToSolution);}
function draw(s){
  const card=$('#'+s), path=paths[s], pos=path.at(-1);
  const pic=$('.diagram',card);
  pic.innerHTML=diagram(s,pos,path.length===1);
  $('.play',card).hidden=!exploring;
  $('.status',card).textContent=exploring?(path.length===1?'Start':'Move '+(path.length-1)+' · '+pos.move):'';
  if(!exploring) return;
  const follow=k=>{path.push(pos.children[k]);draw(s);};
  pic.querySelectorAll('[data-move]').forEach(mark=>mark.onclick=()=>follow(+mark.dataset.move));
  $('.root',card).disabled=$('.back',card).disabled=path.length===1;
  $('.root',card).onclick=()=>{path.splice(1);draw(s);};
  $('.back',card).onclick=()=>{path.pop();draw(s);};
  $('.path',card).textContent=path.slice(1).map(p=>p.move).join(' › ');
  const moves=$('.moves',card);
  moves.replaceChildren();
  pos.children.forEach((child,k)=>{
    const good=leadsToSolution(child);
    const b=button((k+1)+' · '+child.move,()=>follow(k),good?'good':'bad');
    b.title=good?'Solution line':'Refutation';
    moves.append(b);
  });
  if(!pos.children.length)moves.append(node('strong',pos.right?'Correct':'Refuted'));
  $('.comment',card).textContent=pos.comment || (pos.children.length?'Green leads to a solution. Rust shows a refutation.':'');
}
function vote(){
  const id=pairs[state.at].id;
  return state.votes[id] ??= {note:'',leftFlags:[],rightFlags:[]};
}
function controls(container,field,items){
  container.replaceChildren();
  for(const [value,name] of Object.entries(items)){
    const b=button(name,()=>{
      vote()[field]=value;controls(container,field,items);update();
      container.children[Object.keys(items).indexOf(value)].focus({preventScroll:true});
    });
    b.setAttribute('aria-pressed',vote()[field]===value);
    container.append(b);
  }
}
function panel(s){
  const card=$('#side').content.firstElementChild.cloneNode(true);
  card.id=s;
  $('h2',card).textContent=prefs[s];
  const rate=$('.segments',card);
  rate.setAttribute('role','group');
  rate.setAttribute('aria-label',prefs[s]+' publication decision');
  controls(rate,s,labels);
  const flags=vote()[s+'Flags'];
  for(const [id,label] of Object.entries(issues)){
    const block=node('label'), cb=node('input');
    cb.type='checkbox';cb.checked=flags.includes(id);
    cb.onchange=()=>{
      if(cb.checked)flags.push(id);
      else flags.splice(flags.indexOf(id),1);
      showFlags();store();
    };
    block.append(cb,label);$('.flags',card).append(block);
  }
  function showFlags(){$('summary',card).textContent='Flag issues'+(flags.length?' ('+flags.length+')':'');}
  showFlags();
  $('#sides').append(card);
  paths[s]=[pairs[state.at][s]];
  draw(s);
}
function update(){
  const num=pairs.filter(p=>complete(state.votes[p.id])).length;
  $('#count').textContent='Pair '+(state.at+1)+' of '+pairs.length+'   ·   '+num+' scored';
  $('#hint').textContent='';
  $('#prev').disabled=state.at===0;
  $('#next').disabled=state.at===pairs.length-1;
  $('#advance').textContent=num===pairs.length?'Reveal results →':'Save & continue →';
  $('#jump').replaceChildren();
  $('#rail').replaceChildren();
  pairs.forEach((p,i)=>{
    const done=complete(state.votes[p.id]);
    const title='Pair '+(i+1)+(done?' ✓':'');
    const b=button('',()=>go(i),done?'done':'');
    b.title=title;b.setAttribute('aria-label',title);
    b.setAttribute('aria-current',i===state.at);
    $('#rail').append(b);
    $('#jump').append(new Option(title,i,false,i===state.at));
  });
  store();
}
function go(i){
  if(i<0||i>=pairs.length)return;
  state.at=i;
  exploring=false;
  const pair=pairs[i];
  box=extent(pair);
  $('#task').textContent=pair.task;
  $('#sides').replaceChildren();
  sides.forEach(panel);
  $('#explore').textContent='Explore moves';
  $('#explore').setAttribute('aria-pressed','false');
  $('#note').value=vote().note;
  controls($('#preference'),'pref',prefs);
  update();
  const locked=state.revealed;
  document.querySelectorAll('#sides .rate button, #sides .rate input,#preference button,#note').forEach(el=>el.disabled=locked);
  $('#revealNote')?.remove();
  if(locked){
    $('#advance').textContent='Return to results';
    const key=study.key[i];
    const info=node('p','#'+key.number+' · '+prefs[key.editedLeft?'left':'right']+' reviewed · '+key.decision+' — '+key.note);
    info.id='revealNote';$('#choice').append(info);
  }
  window.scrollTo(0,0);
}
$('#note').oninput=()=>{vote().note=$('#note').value;store();};
$('#jump').onchange=ev=>go(+ev.target.value);
$('#prev').onclick=()=>go(state.at-1);
$('#next').onclick=()=>go(state.at+1);
$('#explore').onclick=()=>{
  exploring=!exploring;
  $('#explore').setAttribute('aria-pressed',exploring);
  $('#explore').textContent=exploring?'Show starting boards':'Explore moves';
  sides.forEach(s=>{paths[s].splice(1);draw(s);});
};
$('#advance').onclick=()=>{
  if(state.revealed){openPage();return;}
  if(!complete(vote())){$('#hint').textContent='Choose a publication rating on each board and a preference.';return;}
  for(let i=1;i<pairs.length;i++){
    const j=(state.at+i)%pairs.length;
    if(!complete(state.votes[pairs[j].id]))return go(j);
  }
  confirmAction('Reveal the answer key?', 'This locks your blind scores. You can still revisit the boards and explore every line.',
    'Reveal results',()=>{state.revealed=true;store();openPage();});
};
function rows(){
  return pairs.map((p,i)=>{
    const key=study.key[i], v=state.votes[p.id];
    const auto=key.editedLeft?'right':'left',review=key.editedLeft?'left':'right';
    return {pair:i+1,number:key.number,decision:key.decision,reviewSide:review,
      auto:v[auto],review:v[review],autoIssues:v[auto+'Flags'],reviewIssues:v[review+'Flags'],
      preference:v.pref===auto?'automated':v.pref===review?'reviewed':v.pref,
      note:v.note,reason:key.note};
  });
}
function table(head,body){
  const wrapper=node('div','','scroll'), t=node('table');
  [head,...body].forEach((row,i)=>{
    const tr=node('tr');
    for(const text of row){
      const cell=node(i?'td':'th');
      cell.append(text);
      tr.append(cell);
    }
    t.append(tr);
  });
  wrapper.append(t);return wrapper;
}
function results(){
  const data=rows(), res=$('#results'), count=fn=>data.filter(fn).length;
  const edits=count(r=>r.decision==='edit'), rejects=count(r=>r.decision==='reject');
  const gains=count(r=>r.decision==='edit'&&r.auto!=='publish'&&r.review==='publish');
  const losses=count(r=>r.auto==='publish'&&(r.decision==='reject'||r.decision==='edit'&&r.review!=='publish'));
  const net=gains-losses;
  const delivered=r=>r.decision==='reject'?null:r.decision==='edit'?r.review:r.auto;
  const workload=rating=>Object.fromEntries(Object.keys(labels).map(k=>[k,count(r=>rating(r)===k)]));
  const before=workload(r=>r.auto),after=workload(delivered),withheld=workload(r=>r.decision==='reject'?r.auto:null);
  const title=node('div','','row');
  title.append(node('h1','Blind review results'),button('Export results',()=>download('autoprob-results-'+study.id+'.json',
    {study:study.id,metrics:study.metrics,rates:state.rates,before,after,withheld,gains,losses,net,rows:data}),'primary'));
  res.replaceChildren(node('div',data.length+' pairs · scores locked','overline'),title);
  function section(name){
    const block=node('div','','panel');block.append(node('h2',name));res.append(block);return block;
  }
  const overview=section('Publication impact');
  const stats=node('div','','stats');
  function stat(text,value){const el=node('div');el.append(node('b',String(value)),text);stats.append(el);}
  stat('Ready before review',before.publish);
  stat('Ready after review',after.publish);
  stat('Gained',gains);
  stat('Lost',losses);
  stat('Net change',(net>0?'+':'')+net);
  overview.append(stats,
    node('p',edits+' edited · '+(data.length-edits-rejects)+' kept · '+rejects+' recommended for rejection. The impact calculation reuses the original rating for unchanged files. Rejections count as withheld.'),
    node('h3','What would reach moderators?'),
    table(['Draft queue','Publish as is','Needs edits','Reject','Total'],[
      ['Builder only',before.publish,before.edit,before.reject,data.length],
      ['With agent review',after.publish,after.edit,after.reject,data.length-rejects]
    ]),
    node('p','Of the '+rejects+' originals withheld, you would publish '+withheld.publish+' as is, edit '+withheld.edit+' and reject '+withheld.reject+'. '+
      count(r=>r.decision!=='edit'&&r.auto!==r.review)+' identical pairs received different publication ratings.'));
  const pref=section('Preference');
  const groups=[['All',()=>true],['Edited',r=>r.decision==='edit'],['Identical',r=>r.decision!=='edit']];
  const preferences=groups.map(([name,filter])=>{
    const counts=['automated','reviewed','equal','bad'].map(k=>count(r=>filter(r)&&r.preference===k));
    return [name,...counts];
  });
  pref.append(table(['Pairs','Automated','Reviewed','Equally good','Both bad'],preferences),
    node('p','The two copies of an unchanged or withheld position measure how consistently you scored it. Use the edited row to judge the changes themselves.'));
  const details=section('Raw scores');
  details.append(table(['Rating or flag','Automated','Reviewed'],
    [...Object.entries(labels).map(([k,name])=>[name,...['auto','review'].map(s=>count(r=>r[s]===k))]),
     ...Object.entries(issues).map(([k,name])=>[name,...['auto','review'].map(s=>count(r=>r[s+'Issues'].includes(k)))])]),
    node('p','These are your ratings of the two boards as shown, including identical controls. Flags are optional and can overlap.'));
  if(study.metrics){
    const m=study.metrics, cost=section('Review effort');
    const time=t=>Math.floor(t/3600)+'h '+Math.floor(t/60)%60+'m '+Math.floor(t%60)+'s';
    const totals=[['Original tree builds',time(m.baselineSeconds)],['Editorial review time',time(m.agentSeconds)],
      ['Edit validation',time(m.validationSeconds)],['Uncached input',m.input.toLocaleString()],
      ['Cached input',m.cached.toLocaleString()],['Output',m.output.toLocaleString()]];
    cost.append(table(['Measure','Total'],totals),node('p',m.note));
    const rates=node('div','','buttons');rates.id='rates';
    const estimate=node('p');
    function recalc(){
      const r=state.rates;
      if(![0,1,2].every(i=>r[i]!=null && r[i]!=='' && Number.isFinite(+r[i]) && +r[i]>=0)){
        estimate.textContent='Enter your three rates per million tokens to estimate the model cost in your currency.';return;
      }
      const total=(m.input*r[0]+m.cached*r[1]+m.output*r[2])/1e6;
      estimate.textContent='Estimated cost '+total.toFixed(2)+' total, '+(total/data.length).toFixed(2)+' per pair. '+
        (net>0?(total/net).toFixed(2)+' per net additional publishable problem.':'No net gain in publishable problems.');
    }
    ['Uncached input','Cached input','Output'].forEach((name,i)=>{
      const l=node('label',name), f=node('input');
      f.type='number';f.min=0;f.step='any';f.value=state.rates[i]??'';
      f.oninput=()=>{state.rates[i]=f.value;store();recalc();};
      l.append(f);rates.append(l);
    });
    recalc();cost.append(rates,estimate);
  }
  const list=section('Answer key');
  list.append(node('p','Open a pair to revisit the moves and see your flags.'),
    table(['Pair','Candidate','Reviewed side','Decision','Preference','Review notes'],
      data.map((r,i)=>[button(''+r.pair,()=>revisit(i)),'#'+r.number,prefs[r.reviewSide],r.decision,
        ({reviewed:'Reviewed',automated:'Automated',equal:'Equal',bad:'Both bad'})[r.preference],
        r.reason+(r.note?' · Your note — '+r.note:'')])));
}
function revisit(i){
  $('#results').hidden=true;$('#study').hidden=false;
  go(i);
}
function openPage(){
  $('#study').hidden=state.revealed;$('#results').hidden=!state.revealed;
  if(state.revealed)results();
  else go(state.at);
  window.scrollTo(0,0);
}
try{
  const data=JSON.parse(localStorage.getItem(storage));
  if(valid(data))state=data;
}catch(e){}
openPage();
