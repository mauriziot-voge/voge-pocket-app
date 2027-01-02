/* PLANCIA — «Salva la prova»: the dashcam's last clips, front and rear, with time and place, on the phone */
(()=>{'use strict';
const P=window.Pocket,$=id=>document.getElementById(id),esc=P.esc,K='vogePocket26.proofs.v1',MIN=60000;
const ICON=id=>`<svg><use href="#${id}"/></svg>`,pad=n=>String(n).padStart(2,'0'),wait=ms=>new Promise(r=>setTimeout(r,ms));
/* minutes before the tap: from, to. The longer ago it was, the less exact the memory of it */
const WINDOWS={0:[-3,.2],5:[-8,-3],10:[-14,-7],30:[-36,-25]},PER_CAMERA=12;
let list=[],run=null,shown='',off=0;
try{const v=JSON.parse(localStorage.getItem(K)||'[]');if(Array.isArray(v))list=v.filter(x=>x&&x.id&&Array.isArray(x.files))}catch(_){}
function keep(){try{localStorage.setItem(K,JSON.stringify(list.slice(0,30)))}catch(_){P.toast('Memoria piena: la scheda resta nei file, non in questo elenco.')}}

/* ---------- words ---------- */
const day=t=>new Date(t).toLocaleDateString('it-IT',{day:'2-digit',month:'2-digit',year:'numeric'}),hm=t=>{const d=new Date(t);return pad(d.getHours())+':'+pad(d.getMinutes())},hms=t=>hm(t)+':'+pad(new Date(t).getSeconds());
const mb=b=>b?Math.max(1,Math.round(b/1048576))+' MB':'';
const count=n=>n===1?'1 filmato':n+' filmati';
function clipTime(c){const m=String(c.time||'').match(/(\d{4})\D(\d{1,2})\D(\d{1,2})\D+(\d{1,2})\D(\d{1,2})(?:\D(\d{1,2}))?/)||String(c.name||'').match(/(20\d{2})_?(\d{2})_?(\d{2})[_-]?(\d{2})(\d{2})(\d{2})/)||String('20'+(String(c.name||'').match(/\d{6}[_-]?\d{6}/)||[''])[0]).match(/(\d{4})(\d{2})(\d{2})[_-]?(\d{2})(\d{2})(\d{2})/);return m?new Date(+m[1],m[2]-1,+m[3],+m[4],+m[5],+(m[6]||0)).getTime():0}
function span(ms){const m=Math.round(Math.abs(ms)/MIN);return m<90?(m<=1?'circa un minuto':m+' minuti'):m<2880?'circa '+Math.round(m/60)+' ore':'circa '+Math.round(m/1440)+' giorni'}

/* ---------- which clips ---------- */
/* What the dashcam's clock says when the phone's says t is t+shift. Known when the dashcam answers with its time; otherwise only
   a clock that runs ahead shows itself: a clip can't begin in the future. */
function shiftOf(clips,clock,at){const c=clock?clipTime({time:clock}):0;if(c)return Math.abs(c-at)<20000?0:c-at;
  const last=Math.max(0,...clips.map(x=>x.end));return last>Date.now()+3*MIN?last+lengthOf(clips)/2-Date.now():0}
function lengthOf(clips){const s=clips.map(c=>c.seconds).filter(x=>x>1).sort((a,b)=>a-b);return(s.length?s[s.length>>1]:60)*1000}
function dress(raw){const len=lengthOf(raw);return raw.map(c=>{const start=clipTime(c);return{...c,start,end:start+(c.seconds>1?c.seconds*1000:len)}}).filter(c=>c.start)}
function choose(rec,normal,event){
  const t=rec.at+rec.shift,[a,b]=WINDOWS[rec.off]||WINDOWS[0],from=t+a*MIN,to=t+b*MIN,when=rec.moment+rec.shift,now=Date.now()+rec.shift;
  const near=(x,y)=>Math.abs((x.start+x.end)/2-when)-Math.abs((y.start+y.end)/2-when);
  let list=normal.filter(c=>c.start<=to&&c.end>=from);rec.guess=!list.length&&normal.length>0;
  let ea=from-MIN,eb=to+MIN;
  if(rec.guess){list=[...normal].sort(near).slice(0,3);ea=Math.min(...list.map(c=>c.start))-MIN;eb=Math.max(...list.map(c=>c.end))+MIN}
  list=list.filter(c=>c.end+2000<=now||now<c.start);                    // the one being recorded comes later, when it is whole
  return[...event.filter(c=>c.start<=eb&&c.end>=ea).sort(near),...list.sort(near)].slice(0,PER_CAMERA)}

/* ---------- the work ---------- */
function newRecord(){const at=Date.now(),d=new Date(at);const day=d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate());let id=day+' '+pad(d.getHours())+'.'+pad(d.getMinutes()),n=2;while(list.some(x=>x.id===id))id=day+' '+pad(d.getHours())+'.'+pad(d.getMinutes())+' ('+(n++)+')';
  let name='';try{name=(localStorage.getItem('vogePocket26.gName')||'').trim()}catch(_){}
  return{id:id.replace(/[()]/g,''),at,off,moment:at-off*MIN,vehicle:'Voge SR450X'+(name?' · '+name:''),notes:'',files:[],missed:[],shift:0,place:'',sheet:''}}
function locate(rec){return new Promise(done=>{if(rec.lat!=null||!navigator.geolocation){done();return}const t=setTimeout(done,20000);
  navigator.geolocation.getCurrentPosition(p=>{clearTimeout(t);rec.lat=p.coords.latitude;rec.lon=p.coords.longitude;rec.acc=Math.round(p.coords.accuracy||0);done()},()=>{clearTimeout(t);done()},{enableHighAccuracy:true,timeout:18000,maximumAge:20000})})}
class Stop extends Error{}
const alive=r=>{if(run!==r||r.stop)throw new Stop()};
async function copy(r,c,cam){alive(r);const rec=r.rec;if(rec.files.some(f=>f.path===c.path&&f.cam===cam))return'';
  r.now=c;r.cam=cam;r.pct=0;r.began=Date.now();draw();
  const a=await P.invoke('proofSave',JSON.stringify({folder:rec.id,jobs:[{path:c.path,cam}]}));
  const f=(a.saved||[])[0];if(f){r.bytes+=f.size||0;r.ms+=Date.now()-r.began;rec.missed=rec.missed.filter(m=>!(m.path===c.path&&m.cam===cam));rec.files.push({uri:f.uri,name:f.name,cam,path:c.path,start:c.start,end:c.end,size:f.size,sha:f.sha,event:!!c.event,part:r.began+rec.shift<c.start+(r.len||0)-1000});store(rec);draw()}
  if(a.stopped)throw a.stopped==='Interrotto.'?new Stop():new Error(a.stopped);
  return f?'':((a.failed||[])[0]?.error||'Filmato non copiato.')}
async function read(r){alive(r);const n=await P.invoke('proofList','normal');alive(r);let e={clips:[]};try{e=await P.invoke('proofList','event')}catch(_){}alive(r);
  const normal=dress(n.clips||[]),event=dress(e.clips||[]).map(c=>({...c,event:true}));if(r.rec.clockAt==null){r.rec.shift=shiftOf(normal,n.clock,n.at||Date.now());r.rec.clockAt=n.clock?1:0}return{normal,event}}
async function pass(r,clips){const rec=r.rec,again=[];
  r.total=rec.files.length+clips.length*2;r.queue=clips.flatMap(c=>[[c,'front'],[c,'rear']]);
  for(const c of clips)for(const cam of['front','rear']){const why=await copy(r,c,cam);r.queue.shift();if(!why)continue;
    if(/404/.test(why))miss(rec,c,cam,cam==='rear'?'Non c\'è nella dashcam.':why);else again.push([c,cam,why])}
  if(again.length)await pause(r,4000);
  for(const[c,cam]of again){const why=await copy(r,c,cam);if(why)miss(rec,c,cam,why)}}
function miss(rec,c,cam,why){if(!rec.missed.some(m=>m.path===c.path&&m.cam===cam))rec.missed.push({path:c.path,cam,start:c.start,why})}
/* How long it still takes, once there is a speed to go by: with the TFT connected the dashcam's Wi-Fi is slow. */
function left(r){if(!r.queue?.length||r.ms<1500)return'';const rear=r.rec.files.filter(f=>f.cam==='rear'),front=r.rec.files.filter(f=>f.cam==='front'),avg=(l,d)=>l.length?l.reduce((s,f)=>s+f.size,0)/l.length:d,F=avg(front,0),R=avg(rear,F*.6);
  const todo=r.queue.reduce((s,[c,cam],i)=>s+(cam==='rear'?R:c.size||F)*(i?1:1-(r.pct||0)),0),min=todo/(r.bytes/r.ms)/MIN;return min<.75?' · meno di un minuto':' · circa '+Math.ceil(min)+' min'}
async function pause(r,ms){const end=Date.now()+ms;while(Date.now()<end){alive(r);await wait(300)}}
async function clips(r){
  const rec=r.rec;r.step=2;draw();let{normal,event}=await read(r);const len=r.len=lengthOf(normal),known=new Set([...normal,...event].map(c=>c.path));
  await pass(r,choose(rec,normal,event));
  /* The minute that matters most may still be in the clip that the dashcam is recording. */
  const when=rec.moment+rec.shift,covered=()=>rec.files.some(f=>f.cam==='front'&&f.start<=when&&f.end>=when-2000);
  if(rec.off===0&&Date.now()-rec.at<6*MIN&&!covered()){const until=Date.now()+Math.min(4*MIN,len+45000);let got=false,next=Math.max(9000,Math.min(len,Math.max(0,...normal.map(c=>c.end))+len+4000-Date.now()-rec.shift));
    while(!got&&Date.now()<until){r.waiting=true;draw();await pause(r,next);next=9000;({normal,event}=await read(r));const now=Date.now()+rec.shift;
      const fresh=[...event,...normal].filter(c=>!rec.files.some(f=>f.path===c.path)&&(!known.has(c.path)||c.start<=when&&c.end>=when-2000)&&(rec.clockAt!==1||c.end+2000<=now));
      if(fresh.length){r.waiting=false;await pass(r,fresh.slice(0,3));got=rec.files.some(f=>fresh.some(c=>c.path===f.path))}}
    r.waiting=false}}
async function go(rec){
  if(run)return;const r=run={rec,step:0,stop:false,problem:'',bytes:0,ms:0};shown='';P.call('keepScreenOn',true);draw();
  const where=locate(rec).then(()=>{r.place=true;draw()});
  let why='';
  try{
    r.step=1;draw();
    for(let tries=0;;tries++){alive(r);
      try{await P.invoke('proofConnect')}catch(e){alive(r);r.problem=e.message||'Dashcam non raggiungibile.';r.why=e.why;draw();
        await new Promise(res=>{r.retry=res});alive(r);r.problem='';r.step=1;draw();continue}
      try{await clips(r);break}catch(e){if(e instanceof Stop||tries>1)throw e;await pause(r,3000);r.step=1;draw()}}
  }catch(e){if(!(e instanceof Stop))why=e.message||'La dashcam non risponde.';else why=r.skip?'':r.waiting?'Fermato prima dell\'ultimo minuto. Se ti serve, premi «Riprova con i filmati» a quadro acceso.':'Salvataggio interrotto prima della fine.'}
  if(run!==r)return;
  P.call('proofDone');r.step=3;r.problem='';r.now=null;r.waiting=false;draw();await where;
  rec.left=why;rec.done=Date.now();await sheet(rec);
  run=null;P.call('keepScreenOn',false);shown=rec.id;P.call('haptic','success');P.toast(rec.files.length?'✓ Prova salvata: '+count(rec.files.length):'Ora e luogo salvati, senza filmati');draw()}
function store(rec){if(!list.includes(rec))list.unshift(rec);keep()}
function clockLine(rec){if(!rec.files.length)return'';const parts=[];
  if(rec.shift)parts.push('L\'orologio della dashcam è '+(rec.shift>0?'avanti':'indietro')+' di '+span(rec.shift)+' rispetto al telefono: ne ho tenuto conto per scegliere i filmati.');
  if(rec.guess)parts.push('Nessun filmato aveva l\'ora indicata: ho salvato i più vicini. Controlla gli orari qui sotto.');return parts.join(' ')}
async function sheet(rec){
  const files=[...rec.files].sort((a,b)=>a.start-b.start||(a.cam<b.cam?-1:1));rec.files=files;
  const o={folder:rec.id,when:day(rec.at)+' alle '+hms(rec.at),moment:rec.off?day(rec.moment)+', '+rec.off+' minuti prima del salvataggio: verso le '+hm(rec.moment)+'.':day(rec.at)+' alle '+hm(rec.at)+', o nei minuti prima.',clock:clockLine(rec),vehicle:rec.vehicle,notes:rec.notes,place:rec.place,old:rec.sheet,
    failed:rec.missed.length?'Non salvati: '+rec.missed.map(m=>(m.cam==='rear'?'posteriore':'anteriore')+' delle '+hms(m.start)).join(', ')+'.':'',
    files:files.map(f=>({name:f.name,cam:f.cam,time:day(f.start)+' '+hms(f.start)+(f.event?' · evento':'')+(f.part?' · copiato mentre la dashcam lo registrava':''),mb:mb(f.size),sha:f.sha}))};
  if(rec.lat!=null){o.lat=rec.lat;o.lon=rec.lon;o.accuracy=rec.acc}
  try{const a=await P.invoke('proofSheet',JSON.stringify(o));rec.sheet=a.uri;rec.place=a.place||rec.place}catch(e){P.toast(e.message)}
  store(rec)}

/* ---------- the page ---------- */
const STEPS=['Ora e posizione','Collegamento alla dashcam','Filmati davanti e dietro','Scheda della prova'];
function draw(){const r=run;$('pfAsk').hidden=!!r||!!shown;$('pfRun').hidden=!r;$('pfDone').hidden=!!r||!shown;
  if(r){const state=i=>i===0?(r.place?'ok':'on'):i<r.step?'ok':i===r.step?'on':'';
    $('pfSteps').innerHTML=STEPS.map((s,i)=>`<li class="${state(i)}"><i>${state(i)==='ok'?ICON('i-check'):i+1}</i><span>${s}</span></li>`).join('');
    const n=r.rec.files.length;$('pfNow').textContent=r.problem||(r.waiting?'La dashcam sta ancora registrando l\'ultimo minuto: lo salvo appena lo chiude.':r.step===1?'Entro nel Wi-Fi della dashcam. Se Android chiede conferma, accetta.':r.step===2?(r.now?(r.cam==='rear'?'Posteriore':'Anteriore')+' delle '+hms(r.now.start)+(n?' · '+(n===1?'1 già salvato':n+' già salvati'):'')+left(r):'Leggo l\'elenco dei filmati…'):'Preparo la scheda…');
    $('pfNow').classList.toggle('err',!!r.problem);$('pfBar').parentElement.hidden=!!r.problem||r.step!==2;$('pfBar').style.width=(r.total?Math.min(100,Math.round(100*(n+(r.pct||0))/Math.max(r.total,n+1))):2)+'%';
    $('pfFix').hidden=!r.problem;$('pfStop').textContent=r.problem?'Salva solo ora e luogo':n?'Basta così':'Interrompi';$('pfStop').hidden=r.step===3}
  else if(shown){const rec=list.find(x=>x.id===shown);if(rec)result(rec);else{shown='';$('pfDone').hidden=true}}
  drawList()}
function result(rec){const n=rec.files.length,host=$('pfDone');
  const where=rec.place||(rec.lat!=null?rec.lat.toFixed(5)+', '+rec.lon.toFixed(5):'Posizione non rilevata');
  host.innerHTML=`<div class="chead"><div class="cico">${ICON(n?'i-check':'i-info')}</div><div class="grow"><h2>${n?'Prova salvata':'Ora e luogo salvati'}</h2><p>${day(rec.at)} alle ${hm(rec.at)} · ${n?count(n):'nessun filmato'}</p></div><button class="iconbtn" type="button" id="pfClose" aria-label="Chiudi" style="background:var(--s2);color:var(--tx)">${ICON('i-close')}</button></div>
  <p class="pfw">${ICON('i-pin')}<span>${esc(where)}</span></p>
  ${rec.left?`<div class="notice warn">${ICON('i-warn')}<span>${esc(rec.left)}</span></div>`:''}${clockLine(rec)?`<div class="notice info">${ICON('i-clock')}<span>${esc(clockLine(rec))}</span></div>`:''}
  <div class="pfl">${rec.files.map((f,i)=>`<button class="clip" type="button" data-i="${i}"><span class="cth${f.event?' ev':''}">${f.cam==='rear'?'POST':'ANT'}</span><span class="ctx"><b>${hms(f.start)}</b><small>${[f.cam==='rear'?'Posteriore':'Anteriore',mb(f.size),f.event?'Evento':'',f.part?'In corso':''].filter(Boolean).join(' · ')}</small></span>${ICON('i-play')}</button>`).join('')}</div>
  ${rec.missed.length?`<p class="hint">Non salvati: ${rec.missed.map(m=>(m.cam==='rear'?'posteriore':'anteriore')+' delle '+hms(m.start)).join(', ')}.</p>`:''}
  <label class="field" style="margin-top:14px"><span>Note: targhe, testimoni, cosa è successo</span><textarea id="pfNotes" rows="4" maxlength="1500">${esc(rec.notes)}</textarea></label>
  <div class="btn-grid" style="margin-top:12px"><button class="btn pri" type="button" id="pfSheet">${ICON('i-doc')}Scheda</button><button class="btn soft" type="button" id="pfShare">${ICON('i-share')}Condividi</button></div>
  ${rec.left||!n||rec.missed.some(m=>!/^Non c'è/.test(m.why))?`<button class="btn ghost block" type="button" id="pfAgain" style="margin-top:10px">${ICON('i-refresh')}Riprova con i filmati</button>`:''}
  <button class="linkbtn" type="button" id="pfDel" style="margin-top:14px;color:var(--rd)">Elimina questa prova</button>`;
  $('pfClose').onclick=()=>{shown='';draw()};
  const notes=$('pfNotes');notes.oninput=()=>{rec.notes=notes.value;rec.dirty=true;keep()};
  const fresh=async()=>{if(rec.dirty||!rec.sheet){await sheet(rec);rec.dirty=false;keep()}};
  $('pfSheet').onclick=async()=>{await fresh();if(rec.sheet)P.call('viewUri',rec.sheet,'application/pdf')};
  $('pfShare').onclick=()=>share(rec,fresh);
  host.querySelectorAll('[data-i]').forEach(b=>b.onclick=()=>{const f=rec.files[+b.dataset.i];P.call('playVideo',JSON.stringify({uri:f.uri,title:f.name}))});
  if($('pfAgain'))$('pfAgain').onclick=()=>{rec.left='';rec.clockAt=null;go(rec)};
  $('pfDel').onclick=async()=>{if(!await P.ask({title:'Eliminare questa prova?',text:'Cancello dal telefono la scheda e '+(n?count(n):'le informazioni')+'. Non si può annullare.',ok:'Elimina',danger:true}))return;P.call('proofDelete',JSON.stringify(rec.files.map(f=>f.uri).concat(rec.sheet?[rec.sheet]:[])));list=list.filter(x=>x!==rec);keep();shown='';draw();P.toast('Prova eliminata')}}
function share(rec,fresh){const n=rec.files.length,w=document.createElement('div');w.innerHTML=`<h3>Condividi la prova</h3><p class="sb">Per la polizia o l'assicurazione. Su WhatsApp invia i filmati come <b>documento</b>, altrimenti li comprime e perdono qualità.</p><div class="list boxed">
  <button class="row" type="button" data-a="sheet"><span class="ico">${ICON('i-doc')}</span><span class="txt"><strong>Solo la scheda</strong><small>PDF con ora, luogo, note ed elenco dei filmati</small></span></button>
  ${n?`<button class="row" type="button" data-a="all"><span class="ico">${ICON('i-film')}</span><span class="txt"><strong>Scheda e filmati</strong><small>${count(n)} · ${mb(rec.files.reduce((s,f)=>s+(f.size||0),0))}</small></span></button>`:''}</div>`;
  P.sheet.open(w);w.querySelectorAll('[data-a]').forEach(b=>b.onclick=async()=>{P.sheet.close();await fresh();if(b.dataset.a==='sheet')P.call('shareUri',rec.sheet,'application/pdf');else P.call('shareUris',JSON.stringify([rec.sheet,...rec.files.map(f=>f.uri)].filter(Boolean)),'*/*')})}
function drawList(){const old=list.filter(x=>x.id!==shown&&x!==run?.rec);$('pfOld').hidden=!old.length;$('pfList').innerHTML=old.map(x=>`<button class="row" type="button" data-p="${esc(x.id)}"><span class="ico">${ICON('i-shield')}</span><span class="txt"><strong>${day(x.at)} · ${hm(x.at)}</strong><small>${esc([x.files.length?count(x.files.length):'Senza filmati',x.place].filter(Boolean).join(' · '))}</small></span><svg class="chev"><use href="#i-chev"/></svg></button>`).join('');
  $('pfList').querySelectorAll('[data-p]').forEach(b=>b.onclick=()=>{if(run)return;shown=b.dataset.p;draw();$('pfDone').scrollIntoView({block:'start',behavior:'smooth'})})}

$('pfWhen').querySelectorAll('button').forEach(b=>b.onclick=()=>{off=+b.dataset.v;$('pfWhen').querySelectorAll('button').forEach(x=>x.classList.toggle('on',x===b))});
$('pfGo').onclick=()=>{if(!P.native||!window.VogeNative.proofSave){P.info('Solo nell\'app','Il salvataggio dei filmati funziona nell\'app Plancia per Android.');return}window.DashcamUI?.closeLive();const rec=newRecord();store(rec);go(rec);window.scrollTo({top:0,behavior:'smooth'})};
$('pfStop').onclick=()=>{const r=run;if(!r)return;r.skip=!!r.problem;r.stop=true;P.call('dcCancel');r.retry?.()};
$('pfWifi').onclick=async()=>{const r=run;if(await window.DashcamUI.join(['setup','pwd','wrong'].includes(r?.why))&&r===run)r?.retry?.()};$('pfRetry').onclick=()=>run?.retry?.();
P.on('dcProgress',d=>{if(!run||run.step!==2)return;const p=d.expected>0?d.copied/d.expected:0;run.pct=p;$('pfBar').style.width=(run.total?Math.min(100,Math.round(100*(run.rec.files.length+p)/run.total)):2)+'%';if(Date.now()-(run.told||0)>3000){run.told=Date.now();draw()}});
/* He has just entered the dashcam's Wi-Fi by hand: it goes on by itself. */
P.on('dcNetwork',()=>{if(run?.problem&&P.call('dcStatus')?.connected)run.retry?.()});
P.onShow('proof',draw);draw();
window.ProofUI={busy:()=>!!run,clipTime};
})();
