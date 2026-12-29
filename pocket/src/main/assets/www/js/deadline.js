/* DEADLINE — scadenzario intelligente, integrato con il Garage */
(()=>{'use strict';
const P=window.Pocket,$=id=>document.getElementById(id),esc=P.esc,KEY='vogePocket26.deadlines.v1';
const TYPES={
  assicurazione:{label:'Assicurazione',emoji:'🛡️',months:12,fields:['company','date','cost'],dateLabel:'Scadenza',costLabel:'Costo (€)'},
  bollo:{label:'Bollo',emoji:'🧾',months:12,fields:['date','cost'],dateLabel:'Data di pagamento',costLabel:'Importo (€)'},
  revisione:{label:'Revisione',emoji:'🔍',months:24,fields:['date'],dateLabel:'Data della prossima revisione'},
  tagliando:{label:'Tagliando',emoji:'🛠️',months:12,fields:['date','km'],dateLabel:'Data prevista',kmLabel:'Chilometraggio previsto'},
  manutenzione:{label:'Manutenzione ordinaria',emoji:'🔧',months:0,fields:['title','date','km'],titleLabel:'Intervento',dateLabel:'Data prevista',kmLabel:'Chilometraggio previsto'},
  garanzia:{label:'Garanzia',emoji:'✅',months:0,fields:['date'],dateLabel:'Data di scadenza'},
  custom:{label:'Scadenza personalizzata',emoji:'📌',months:0,fields:['title','date'],titleLabel:'Descrizione'}
};
const ORDER=['assicurazione','bollo','revisione','tagliando','manutenzione','garanzia','custom'];
const uid=()=>globalThis.crypto?.randomUUID?.()||Date.now().toString(36)+Math.random().toString(36).slice(2);
const today=()=>{const d=new Date();d.setHours(0,0,0,0);return d};
const iso=d=>d.toLocaleDateString('sv-SE');
const parse=s=>{const m=/^(\d{4})-(\d{2})-(\d{2})$/.exec(s||'');return m?new Date(+m[1],m[2]-1,+m[3]):null};
const days=s=>{const d=parse(s);return d?Math.round((d-today())/86400000):null};
const longDate=s=>{const d=parse(s);return d?d.toLocaleDateString('it-IT',{weekday:'long',day:'numeric',month:'long',year:'numeric'}):'—'};
const shortDate=s=>{const d=parse(s);return d?d.toLocaleDateString('it-IT',{day:'numeric',month:'short',year:'numeric'}):'—'};
const money=v=>Number.isFinite(v)?v.toLocaleString('it-IT',{style:'currency',currency:'EUR'}):'';
const num=v=>{const n=Number(String(v??'').replace(',','.'));return String(v??'').trim()!==''&&Number.isFinite(n)?n:null};
function addMonths(s,n){const d=parse(s)||today();const day=d.getDate();const r=new Date(d.getFullYear(),d.getMonth()+n,1);r.setDate(Math.min(day,new Date(r.getFullYear(),r.getMonth()+1,0).getDate()));return iso(r)}
function when(n){if(n===null)return'';if(n<-1)return'Scaduta da '+(-n)+' giorni';if(n===-1)return'Scaduta ieri';if(n===0)return'Scade oggi';if(n===1)return'Scade domani';return'Tra '+n+' giorni'}
function unit(n){return n===null?'':n===0?'oggi':n<0?'gg fa':n===1?'giorno':'giorni'}
function level(n){return n===null?'':n<0?'over':n<=7?'soon':n<=30?'near':'ok'}

/* ---------- storage ---------- */
let data={items:[],history:[]};
function clean(x){const out={items:[],history:[]};if(!x||typeof x!=='object')return out;const ok=i=>i&&typeof i==='object'&&TYPES[i.type]&&typeof i.id==='string';
  out.items=(Array.isArray(x.items)?x.items:[]).filter(i=>ok(i)&&parse(i.date)).slice(0,200).map(i=>({id:i.id,type:i.type,title:String(i.title||'').slice(0,80),company:String(i.company||'').slice(0,80),date:i.date,km:num(i.km),cost:num(i.cost),notes:String(i.notes||'').slice(0,300),notify:i.notify!==false}));
  out.history=(Array.isArray(x.history)?x.history:[]).filter(h=>ok(h)).slice(0,1000).map(h=>({id:h.id,itemId:String(h.itemId||''),type:h.type,title:String(h.title||'').slice(0,80),company:String(h.company||'').slice(0,80),due:parse(h.due)?h.due:'',done:parse(h.done)?h.done:'',km:num(h.km),cost:num(h.cost),notes:String(h.notes||'').slice(0,300)}));return out}
try{data=clean(JSON.parse(localStorage.getItem(KEY)||'null'))}catch(_){}
function save(){try{localStorage.setItem(KEY,JSON.stringify(data));syncNative();renderAll();return true}catch(_){P.toast('Memoria del telefono non disponibile');return false}}
function name(i){const t=TYPES[i.type];return i.type==='manutenzione'||i.type==='custom'?(i.title||t.label):t.label}
function detail(i){const t=TYPES[i.type],bits=[];if(i.company)bits.push(i.company);if(i.type==='manutenzione')bits.push(t.label);if(i.cost!==null&&i.cost!==undefined)bits.push(money(i.cost));const kmLeft=kmInfo(i);if(kmLeft)bits.push(kmLeft);return bits.join(' · ')}
function garageKm(){const v=num(P.store.get('gKm'));return v!==null&&v>=0?v:null}
function kmInfo(i){if(i.km===null||i.km===undefined)return'';const cur=garageKm();if(cur===null)return'a '+i.km.toLocaleString('it-IT')+' km';const left=i.km-cur,f=window.Odo?.forecast(i.km);return left>0?'mancano '+left.toLocaleString('it-IT')+' km'+(f?', '+f:''):'chilometri superati'}
function kmLeft(i){const cur=garageKm();return i.km===null||i.km===undefined||cur===null?Infinity:i.km-cur}
/* The nearer of the two, the day or the kilometres. */
function worst(i){const a=level(days(i.date)),k=kmLeft(i),b=k<=0?'over':k<=100?'soon':k<=500?'near':'';const R=['ok','near','soon','over'];return R.indexOf(b)>R.indexOf(a)?b:a}
/* by date, but a service whose kilometres are nearly there comes first */
const first=i=>kmLeft(i)<=100?0:1;
const sorted=()=>[...data.items].sort((a,b)=>first(a)-first(b)||a.date.localeCompare(b.date));

/* ---------- notifications (Android) ---------- */
function syncNative(){if(!P.native)return;const list=data.items.filter(i=>i.notify).map(i=>({id:i.id,title:name(i),date:i.date,km:i.km??-1}));
  /* only the kilometres written in the Garage, without a deadline: they count too */
  const next=num(P.store.get('gNext'));if(next>0&&!data.items.some(i=>i.type==='tagliando'))list.push({id:'garage',title:'Tagliando',date:'',km:next});
  P.call('deadlinesSet',JSON.stringify(list))}
async function askNotify(){if(!P.native)return;const s=P.call('notifyStatus');if(s&&!s.notifications&&await P.ask({title:'Attiva le notifiche',text:'Deadline ti avvisa una settimana prima, il giorno prima e il giorno della scadenza, anche con l\'app chiusa. Per farlo serve il permesso di mostrare notifiche.',ok:'Attiva',cancel:'Più tardi'}))P.call('requestNotify')}

/* ---------- garage integration ---------- */
function toGarage(i){if(i.type!=='tagliando'||i.km===null)return;P.store.set('gNext',String(i.km));const f=$('gNext');if(f)f.value=String(i.km);window.dispatchEvent(new Event('pocket-garage'))}
window.Deadline={
  export:()=>JSON.parse(JSON.stringify(data)),
  import(x){data=clean(x);save()},
  fromGarage(next){const n=num(next);const t=data.items.find(i=>i.type==='tagliando');if(t&&n!==null&&t.km!==n){t.km=n;save()}else syncNative()},
  render:()=>renderAll()
};

/* ---------- rendering ---------- */
/* What the badge counts: the days, or the kilometres when they are the ones that are running out. */
function badge(i){const k=kmLeft(i),n=days(i.date);return k<=500?[Math.abs(k).toLocaleString('it-IT'),k<0?'km oltre':'km']:[n===null?'—':Math.abs(n),unit(n)]}
function row(i,compact){const n=days(i.date),lv=worst(i),[bn,bu]=badge(i),kms=compact&&kmLeft(i)<=500?' · '+kmInfo(i):'';const el=document.createElement('button');el.type='button';el.className='dl-item '+lv+(compact?' compact':'');
  el.innerHTML=`<span class="dl-cd ${lv}"><b>${bn}</b><small>${bu}</small></span><span class="dl-tx"><strong><span class="dl-em">${TYPES[i.type].emoji}</span>${esc(name(i))}</strong><small>${esc(when(n))} · ${esc(shortDate(i.date))}${esc(kms)}${i.notify?'':' · senza avviso'}</small>${!compact&&detail(i)?`<small>${esc(detail(i))}</small>`:''}</span><svg class="chev"><use href="#i-chev"/></svg>`;
  el.onclick=()=>actions(i);return el}
function renderHome(){const box=$('dlHome');if(!box)return;const list=sorted(),first=list[0];
  if(!first){$('dlHomeTitle').textContent='Le tue scadenze';$('dlHomeSub').textContent='Assicurazione, bollo, revisione, tagliando…';$('dlHomeCount').className='dl-count add';$('dlHomeCount').innerHTML='<svg><use href="#i-plus"/></svg>';box.classList.remove('open');$('dlHomeMore').hidden=true;$('dlHomeChev').style.display='none';return}
  const n=days(first.date),close=kmLeft(first)<=500;$('dlHomeChev').style.display='';$('dlHomeTitle').textContent=TYPES[first.type].emoji+' '+name(first);$('dlHomeSub').textContent=close?kmInfo(first):when(n)+' · '+shortDate(first.date);
  $('dlHomeCount').className='dl-count '+worst(first);$('dlHomeCount').innerHTML=(([v,u])=>`<b>${v}</b><small>${u}</small>`)(badge(first));
  const more=$('dlHomeList');more.replaceChildren();list.slice(1,6).forEach(i=>more.append(row(i,true)));if(list.length===1)more.innerHTML='<p class="small" style="padding:4px 4px 0">Nessun\'altra scadenza in programma.</p>';
  const over=list.filter(i=>days(i.date)<0).length;$('dlHomeBadge').hidden=!over;$('dlHomeBadge').textContent=over===1?'1 scaduta':over+' scadute'}
function renderScreen(){if(!$('dlList'))return;const list=sorted(),host=$('dlList');host.replaceChildren();
  const n0=list.length?days(list[0].date):null;$('dlNext').textContent=list.length&&kmLeft(list[0])<=500?badge(list[0]).join(' '):list.length?(n0<0?'Scaduta':n0===0?'Oggi':n0+' gg'):'—';
  $('dlMonth').textContent=String(list.filter(i=>{const n=days(i.date);return n>=0&&n<=30}).length);$('dlOver').textContent=String(list.filter(i=>days(i.date)<0).length);
  $('dlOverStat').classList.toggle('alert',list.some(i=>days(i.date)<0));
  const f=list[0],fd=f?parse(f.date):today();$('dlHeroMon').textContent=fd.toLocaleDateString('it-IT',{month:'short'}).replace('.','').toUpperCase();$('dlHeroDay').textContent=String(fd.getDate());$('dlHeroLbl').textContent=f?name(f):'Nessuna';
  const km=garageKm();$('dlKm').textContent=km===null?'Km attuali non inseriti nel Garage':'Km attuali (dal Garage): '+km.toLocaleString('it-IT');
  if(!list.length)host.innerHTML=`<div class="empty"><svg><use href="#i-cal"/></svg>Nessuna scadenza. Premi «Aggiungi scadenza» e inizia da assicurazione, bollo e revisione.</div>`;
  else list.forEach(i=>host.append(row(i,false)));
  renderHistory();renderNotify()}
function renderHistory(){const host=$('dlHistory');host.replaceChildren();const hist=[...data.history].sort((a,b)=>(b.done||'').localeCompare(a.done||''));
  if(!hist.length){host.innerHTML='<p class="small">Qui trovi ogni rinnovo registrato, con data, costo e chilometri.</p>';return}
  const years=new Map();hist.forEach(h=>{const y=(h.done||h.due||'').slice(0,4)||'—';if(!years.has(y))years.set(y,[]);years.get(y).push(h)});
  for(const[y,items]of years){const tot=items.reduce((s,h)=>s+(h.cost||0),0);host.insertAdjacentHTML('beforeend',`<div class="dl-year"><b>${esc(y)}</b><span>${tot?money(tot)+' registrati':''}</span></div>`);
    items.forEach(h=>{const b=document.createElement('button');b.type='button';b.className='dl-hist';const bits=[h.done?'Rinnovo del '+shortDate(h.done):'',h.cost!==null?money(h.cost):'',h.km!==null?h.km.toLocaleString('it-IT')+' km':'',h.company].filter(Boolean);
      b.innerHTML=`<span class="dl-em">${TYPES[h.type].emoji}</span><span class="dl-tx"><strong>${esc(h.type==='manutenzione'||h.type==='custom'?(h.title||TYPES[h.type].label):TYPES[h.type].label)}</strong><small>${esc(bits.join(' · '))}</small>${h.notes?`<small>${esc(h.notes)}</small>`:''}</span>`;
      b.onclick=async()=>{if(await P.ask({title:'Eliminare dallo storico?',text:TYPES[h.type].label+(h.done?' · '+shortDate(h.done):''),ok:'Elimina',danger:true})){data.history=data.history.filter(x=>x.id!==h.id);save()}};host.append(b)})}}
function renderNotify(){const el=$('dlNotify');if(!el)return;if(!P.native){el.textContent='Nell\'app Android ricevi un avviso una settimana prima, il giorno prima e il giorno della scadenza, alle 9:00.';return}const s=P.call('notifyStatus');el.innerHTML=s&&s.notifications?'Avvisi attivi: una settimana prima, il giorno prima e il giorno della scadenza, alle 9:00. '+(window.Odo?.on?'Per i tagliandi anche a 500 km, a 100 km e all\'arrivo, alla fine del giro.':'Per essere avvisato in base ai km accendi «Aggiorna i km da sola» nel Garage.'):'Le notifiche sono disattivate. <button class="linkbtn" type="button" id="dlNotifyOn">Attivale</button>';const b=$('dlNotifyOn');if(b)b.onclick=()=>P.call('requestNotify')}
function renderAll(){renderHome();renderScreen();renderGarage()}

/* ---------- forms ---------- */
function typePicker(){const w=document.createElement('div');w.innerHTML=`<h3>Nuova scadenza</h3><p class="sb">Che cosa vuoi tenere sotto controllo?</p><div class="dl-types">${ORDER.map(k=>`<button type="button" class="dl-type" data-t="${k}"><span>${TYPES[k].emoji}</span><b>${TYPES[k].label}</b></button>`).join('')}</div>`;
  P.sheet.open(w);w.querySelectorAll('[data-t]').forEach(b=>b.onclick=()=>{P.sheet.close();setTimeout(()=>edit({type:b.dataset.t}),260)})}
function field(id,label,value,attrs=''){return`<label class="field"><span>${label}</span><input id="${id}" value="${esc(value??'')}" ${attrs}></label>`}
function edit(item){const isNew=!item.id,t=TYPES[item.type],f=t.fields;const w=document.createElement('form');
  const kmDef=item.km??(item.type==='tagliando'?num(P.store.get('gNext')):null);
  w.innerHTML=`<h3>${t.emoji} ${isNew?'Nuova scadenza':'Modifica'} · ${t.label}</h3>
   ${f.includes('title')?field('dfTitle',t.titleLabel,item.title,'maxlength="80" required'):''}
   ${f.includes('company')?field('dfCompany','Compagnia',item.company,'maxlength="80"'):''}
   ${field('dfDate',t.dateLabel||'Data',item.date,'type="date" required')}
   ${f.includes('km')?field('dfKm',t.kmLabel,kmDef,'type="number" inputmode="numeric" min="0" step="1"'):''}
   ${f.includes('cost')?field('dfCost',t.costLabel,item.cost,'type="number" inputmode="decimal" min="0" step="0.01"'):''}
   <label class="field"><span>Note (facoltative)</span><input id="dfNotes" maxlength="300" value="${esc(item.notes||'')}" placeholder="Es. numero di polizza, officina…"></label>
   <label class="toggle" style="margin-top:12px"><input type="checkbox" id="dfNotify" ${item.notify===false?'':'checked'}><span>Avvisami 7 giorni prima, il giorno prima e il giorno stesso${f.includes('km')?'. Con i km automatici del Garage, anche a 500 km, a 100 km e all\'arrivo':''}</span></label>
   ${item.type==='tagliando'?'<p class="hint">Il chilometraggio previsto aggiorna anche il «Prossimo tagliando» del Garage.</p>':''}
   <div class="btn-grid" style="margin-top:16px"><button class="btn ghost" type="button" id="dfCancel">Annulla</button><button class="btn pri">Salva</button></div>`;
  P.sheet.open(w);$('dfCancel').onclick=()=>P.sheet.close();
  w.onsubmit=e=>{e.preventDefault();const date=$('dfDate').value;if(!parse(date)){P.toast('Inserisci una data valida');return}
    const it={id:item.id||uid(),type:item.type,title:$('dfTitle')?.value.trim()||'',company:$('dfCompany')?.value.trim()||'',date,km:$('dfKm')?num($('dfKm').value):null,cost:$('dfCost')?num($('dfCost').value):null,notes:$('dfNotes').value.trim(),notify:$('dfNotify').checked};
    if(f.includes('title')&&!it.title){P.toast('Scrivi '+t.titleLabel.toLowerCase());return}
    const old=data.items;data.items=isNew?[...old,it]:old.map(x=>x.id===it.id?it:x);if(!save()){data.items=old;return}
    toGarage(it);P.sheet.close();P.toast(isNew?'✓ Scadenza aggiunta':'✓ Scadenza aggiornata');if(it.km>0&&it.notify&&P.native&&window.Odo&&!Odo.on)Odo.offer();else if(isNew&&it.notify)setTimeout(askNotify,500)}}
function renew(item){const t=TYPES[item.type],recurring=t.months>0,f=t.fields;const w=document.createElement('form');
  const nextKm=(()=>{if(!f.includes('km'))return null;const prev=data.history.filter(h=>h.itemId===item.id&&h.km!==null).sort((a,b)=>(b.done||'').localeCompare(a.done||''))[0];return item.km!==null&&prev&&prev.km!==null&&item.km>prev.km?item.km+(item.km-prev.km):null})();
  w.innerHTML=`<h3>${t.emoji} ${recurring?'Registra rinnovo':'Segna come fatta'}</h3><p class="sb">${esc(name(item))} · scadenza del ${esc(shortDate(item.date))}</p>
   ${field('rnDone','Data del rinnovo',iso(today()),'type="date" required')}
   ${f.includes('cost')?field('rnCost',t.costLabel,item.cost,'type="number" inputmode="decimal" min="0" step="0.01"'):field('rnCost','Spesa (€, facoltativa)','','type="number" inputmode="decimal" min="0" step="0.01"')}
   ${f.includes('km')?field('rnKm','Chilometri al momento dell\'intervento',garageKm(),'type="number" inputmode="numeric" min="0" step="1"'):''}
   ${field('rnNotes','Note (facoltative)','','maxlength="300"')}
   <label class="toggle" style="margin-top:12px"><input type="checkbox" id="rnNext" ${recurring?'checked':''}><span>Imposta la scadenza successiva</span></label>
   <div id="rnNextBox" ${recurring?'':'hidden'}>${field('rnDate','Prossima scadenza',recurring?addMonths(item.date,t.months):'','type="date"')}${f.includes('km')?field('rnNextKm','Prossimo chilometraggio previsto',nextKm,'type="number" inputmode="numeric" min="0" step="1" placeholder="Da libretto"'):''}</div>
   <div class="btn-grid" style="margin-top:16px"><button class="btn ghost" type="button" id="rnCancel">Annulla</button><button class="btn pri">Registra</button></div>`;
  P.sheet.open(w);$('rnCancel').onclick=()=>P.sheet.close();$('rnNext').onchange=()=>{$('rnNextBox').hidden=!$('rnNext').checked};
  w.onsubmit=e=>{e.preventDefault();const done=$('rnDone').value;if(!parse(done)){P.toast('Inserisci la data del rinnovo');return}const next=$('rnNext').checked;const nd=next?$('rnDate').value:'';if(next&&!parse(nd)){P.toast('Inserisci la prossima scadenza');return}
    const h={id:uid(),itemId:item.id,type:item.type,title:item.title,company:item.company,due:item.date,done,km:$('rnKm')?num($('rnKm').value):null,cost:num($('rnCost').value),notes:$('rnNotes').value.trim()};
    const oldI=data.items,oldH=data.history;data.history=[h,...oldH];
    if(next){const upd={...item,date:nd,km:$('rnNextKm')?num($('rnNextKm').value):item.km,cost:h.cost??item.cost};data.items=oldI.map(x=>x.id===item.id?upd:x);toGarage(upd)}else data.items=oldI.filter(x=>x.id!==item.id);
    if(h.km!==null){const cur=garageKm();if(cur===null||h.km>cur){P.store.set('gKm',String(h.km));const g=$('gKm');if(g)g.value=String(h.km);window.dispatchEvent(new Event('pocket-garage'))}}
    if(!save()){data.items=oldI;data.history=oldH;return}P.sheet.close();P.call('haptic','success');P.toast(next?'✓ Rinnovo registrato, prossima scadenza impostata':'✓ Registrato nello storico')}}
function actions(i){const t=TYPES[i.type],n=days(i.date);const w=document.createElement('div');
  w.innerHTML=`<h3>${t.emoji} ${esc(name(i))}</h3><p class="sb">${esc(when(n))} · ${esc(longDate(i.date))}${detail(i)?'\n'+esc(detail(i)):''}${i.notes?'\n'+esc(i.notes):''}</p><div class="list boxed">
   <button class="row" type="button" data-a="renew"><span class="ico"><svg><use href="#i-check"/></svg></span><span class="txt"><strong>${t.months?'Registra rinnovo':'Segna come fatta'}</strong><small>Salva nello storico e imposta la scadenza successiva</small></span></button>
   <button class="row" type="button" data-a="edit"><span class="ico"><svg><use href="#i-list"/></svg></span><span class="txt"><strong>Modifica</strong><small>Data, importi, chilometri e avvisi</small></span></button>
   <button class="row" type="button" data-a="del"><span class="ico" style="color:var(--rd)"><svg><use href="#i-trash"/></svg></span><span class="txt"><strong>Elimina</strong><small>Lo storico dei rinnovi resta</small></span></button></div>`;
  P.sheet.open(w);w.querySelectorAll('[data-a]').forEach(b=>b.onclick=async()=>{const a=b.dataset.a;P.sheet.close();await new Promise(r=>setTimeout(r,260));
    if(a==='renew')renew(i);else if(a==='edit')edit(i);else if(await P.ask({title:'Eliminare la scadenza?',text:name(i)+' · '+shortDate(i.date),ok:'Elimina',danger:true})){data.items=data.items.filter(x=>x.id!==i.id);save();P.toast('Scadenza eliminata')}})}

/* ---------- wiring ---------- */
$('dlAdd').onclick=typePicker;
$('dlToggle').onclick=()=>{if(!data.items.length){P.navigate('deadline');return}const open=$('dlHome').classList.toggle('open');$('dlHomeMore').hidden=!open};
$('dlHomeOpen').onclick=()=>P.navigate('deadline');
$('dlHomeAdd').onclick=()=>{P.navigate('deadline');setTimeout(typePicker,350)};
function renderGarage(){const gq=$('dlGarageList');if(!gq)return;gq.replaceChildren();const list=sorted().slice(0,3);if(!list.length)gq.innerHTML='<p class="small">Nessuna scadenza inserita.</p>';else list.forEach(i=>gq.append(row(i,true)))}
window.addEventListener('pocket-garage',()=>renderAll());window.addEventListener('pocket-km',()=>renderAll());
P.onShow('deadline',renderAll);P.onShow('home',renderAll);P.onShow('garage',renderGarage);P.on('notify',renderNotify);
document.addEventListener('visibilitychange',()=>{if(!document.hidden)renderAll()});
let lastDay=iso(today());setInterval(()=>{const d=iso(today());if(d!==lastDay){lastDay=d;renderAll()}},60000);
renderAll();syncNative();
})();
