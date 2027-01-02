/* VOGE POCKET 3 — Dashcam: connection, live view, archive by trip, downloads, saved files */
(()=>{'use strict';
const P=window.Pocket,$=id=>document.getElementById(id),esc=P.esc;
const DEMO=!P.native&&/[?&]demo\b/.test(location.search);
const ORIGIN=location.origin;
const st={folder:'normal',cam:'front',clips:[],loaded:false,busy:false,selecting:false,sel:new Set(),liveCam:'front',liveOn:false,connected:false,savedIds:new Set()};
const ICON=id=>`<svg><use href="#${id}"/></svg>`;

/* ---------- helpers ---------- */
const pad=n=>String(n).padStart(2,'0');
function parseTime(c){let m=String(c.time||'').match(/(\d{4})\D(\d{1,2})\D(\d{1,2})\D+(\d{1,2})\D(\d{1,2})(?:\D(\d{1,2}))?/);if(m)return new Date(+m[1],m[2]-1,+m[3],+m[4],+m[5],+(m[6]||0));
  m=String(c.name||c.path||'').match(/(20\d{2}|\d{2})_?(\d{2})_?(\d{2})[_-]?(\d{2})(\d{2})(\d{2})/);if(m){const y=m[1].length===2?2000+ +m[1]:+m[1];return new Date(y,m[2]-1,+m[3],+m[4],+m[5],+m[6])}return null}
function rearPath(p){return p.replace(/\/F\//i,'/R/').replace(/F(\.MP4)$/i,'R$1')}
function camPath(c,cam){return cam==='rear'?rearPath(c.path):c.path}
function baseName(p){return p.slice(p.lastIndexOf('/')+1)}
function mb(b){if(!b)return'';return b>=1073741824?(b/1073741824).toFixed(1).replace('.',',')+' GB':Math.max(1,Math.round(b/1048576))+' MB'}
function dur(s){if(!s)return'';s=Math.round(s);return Math.floor(s/60)+':'+pad(s%60)}
function dayLabel(d){const t=new Date();const y=new Date(t);y.setDate(t.getDate()-1);if(d.toDateString()===t.toDateString())return'Oggi';if(d.toDateString()===y.toDateString())return'Ieri';const s=d.toLocaleDateString('it-IT',{weekday:'long',day:'numeric',month:'long'});return s.charAt(0).toUpperCase()+s.slice(1)}
const hm=d=>pad(d.getHours())+':'+pad(d.getMinutes());
const hms=d=>hm(d)+':'+pad(d.getSeconds());

/* ---------- demo data (browser preview only) ---------- */
function demoClips(){const out=[];const base=new Date();base.setHours(18,12,0,0);const mk=(d,i,ev)=>{const dt=new Date(d.getTime()+i*60000);const n='FILE'+String(dt.getFullYear()).slice(2)+pad(dt.getMonth()+1)+pad(dt.getDate())+'-'+pad(dt.getHours())+pad(dt.getMinutes())+'00F.MP4';return{path:'/SD/'+(ev?'Event':'Normal')+'/F/'+n,name:n,time:dt.getFullYear()+'-'+pad(dt.getMonth()+1)+'-'+pad(dt.getDate())+' '+pad(dt.getHours())+':'+pad(dt.getMinutes())+':00',seconds:60,size:118e6}};for(let i=0;i<6;i++)out.push(mk(base,i));const b2=new Date(base);b2.setHours(20,41);for(let i=0;i<3;i++)out.push(mk(b2,i));const b3=new Date(base);b3.setDate(b3.getDate()-1);b3.setHours(9,5);for(let i=0;i<4;i++)out.push(mk(b3,i));return out.reverse()}
function demoEvents(){const d=new Date();d.setHours(18,15,30,0);return[{path:'/SD/Event/F/EVT'+pad(d.getHours())+pad(d.getMinutes())+'F.MP4',name:'EVT1815F.MP4',time:d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate())+' 18:15:30',seconds:30,size:59e6}]}

/* ---------- connection ---------- */
function status(){if(DEMO)return{connected:true,network:'wifi',dualSupported:true};return P.call('dcStatus')||{connected:false,dualSupported:false,unsupported:!P.native}}
function renderStatus(){if(window.ProofUI?.busy()||window.FilmUI?.busy())return;const s=status();st.connected=!!s.connected;$('dcDot').classList.toggle('on',st.connected);
  $('dcState').textContent=st.connected?'Dashcam collegata':'Dashcam non collegata';
  $('dcStateSub').textContent=st.connected?(s.network==='tft'?'Ci è entrata solo Plancia: Internet resta sui dati mobili.':s.network==='dual'?'Collegamento rapido attivo: il Wi-Fi di casa resta acceso.':'Il telefono è entrato nel Wi‑Fi della dashcam.'):(P.native?'La collega Plancia: tu resti sui dati mobili.':'Il collegamento funziona nell\'app Android installata.');
  $('dcHelp').hidden=st.connected;$('dcHand').hidden=!(st.connected&&s.network==='wifi'&&P.native);$('dcOff').hidden=!(st.connected&&s.network==='tft'&&!window.TftUI?.state()?.live);$('dcEdit').hidden=!P.native;
  $('dcLoad').disabled=!st.connected&&!DEMO;
  const taken=!!window.TftUI?.state()?.usesCam;
  if(st.connected&&!st.loaded&&!st.busy){if(taken)$('dcList').innerHTML=`<div class="empty">${ICON('i-film')}La dashcam è sul TFT. Premi «Carica elenco» per usarla qui.</div>`;else loadList()}
  if(!st.connected&&!st.loaded){$('dcList').innerHTML=`<div class="empty">${ICON('i-film')}Collega la dashcam per vedere i filmati della microSD.</div>`}}
/* Only the app goes into the dashcam's Wi-Fi: joined from the phone's settings it takes the Internet away from maps and «Ehi Google». */
let joining=false;
function askWifi(w,note){return new Promise(done=>{const h=document.createElement('div'),near=(w.near||[]).slice(0,6);h.innerHTML=`<h3>Wi‑Fi della dashcam</h3><p class="sb">Si scrive una volta sola e resta su questo telefono. Il nome di solito inizia con «wifi_camera_».</p>${note?`<div class="notice warn" style="margin-bottom:12px">${ICON('i-warn')}<span>${esc(note)}</span></div>`:''}<label class="field"><span>Nome della rete</span><input id="dqSsid" value="${esc(w.ssid||near.find(n=>/cam|dvr|voge/i.test(n))||'')}" autocapitalize="off" autocorrect="off" spellcheck="false" maxlength="32"></label>${near.length?`<div class="chips" style="margin-top:10px">${near.map(n=>`<button class="chip" type="button">${esc(n)}</button>`).join('')}</div>`:''}<label class="field" style="margin-top:14px"><span>Password della dashcam</span><input id="dqPass" type="password" autocomplete="off" autocapitalize="off" maxlength="63"></label><p class="hint" id="dqErr" style="color:var(--rd)" hidden></p><button class="btn pri block" type="button" id="dqGo" style="margin-top:16px">Salva e collega</button>`;
  let ok=false;P.sheet.open(h,{onClose:()=>done(ok)});h.querySelectorAll('.chip').forEach(b=>b.onclick=()=>{$('dqSsid').value=b.textContent});
  $('dqGo').onclick=()=>{const r=P.call('dcSaveWifi',$('dqSsid').value.trim(),$('dqPass').value);if(!r?.ok){$('dqErr').textContent=$('dqSsid').value.trim()&&!$('dqPass').value?'Questa rete vuole la password: scrivila qui sopra.':'Controlla il nome della rete. La password ha da 8 a 63 caratteri.';$('dqErr').hidden=false;return}ok=true;P.sheet.close();done(true)}})}
async function join(edit){
  if(!P.native){P.info('Solo nell\'app','Il collegamento alla dashcam funziona nell\'app Plancia per Android.');return false}
  if(!window.VogeNative.dcJoin){P.call('dcOpenWifi');return false}
  if(joining)return false;joining=true;const say=t=>{$('dcMsg').textContent=t};
  try{let w=await P.invoke('dcCameraWifi'),note='';
    for(let i=0;i<3;i++){
      if(edit||!w.saved||note){if(!await askWifi(w,note))return false;edit=false;w=await P.invoke('dcCameraWifi')}
      say('Entro nel Wi‑Fi della dashcam. Se Android chiede conferma, accetta.'+(window.TftUI?.state()?.live?' Il TFT può spegnersi per 10–15 secondi.':''));
      try{await P.invoke('dcJoin');say('');renderStatus();if(st.connected)P.toast('Dashcam collegata');return true}
      catch(e){if(e.why!=='pwd'&&e.why!=='wrong'){say(e.message);return false}say('');note=e.why==='wrong'?'Questa non è la rete della dashcam: lì la dashcam non c\'è. Scegline un\'altra.':'La password manca o è sbagliata. Riscrivila.'}}
    return false}catch(e){say(e.message);return false}finally{joining=false}}
$('dcWifi').onclick=()=>join();$('dcEdit').onclick=()=>join(true);$('dcPhoneWifi').onclick=()=>P.call('dcOpenWifi');
$('dcOff').onclick=()=>{closeLive();P.call('dcLeave');P.toast('Dashcam scollegata')};
$('dcRecheck').onclick=()=>{renderStatus();P.toast(st.connected?'Dashcam collegata':'Dashcam non trovata: controlla il Wi-Fi')};
P.on('dcNetwork',()=>{st.loaded=false;renderStatus()});
P.onShow('dashcam',()=>{renderStatus();loadSaved()});
document.addEventListener('visibilitychange',()=>{if(!document.hidden&&P.current==='dashcam')renderStatus()});

/* ---------- archive ---------- */
function seg(id,key,after){$(id).querySelectorAll('button').forEach(b=>b.onclick=()=>{$(id).querySelectorAll('button').forEach(x=>x.classList.toggle('on',x===b));st[key]=b.dataset.v;after()})}
seg('dcFolder','folder',()=>{st.loaded=false;loadList()});
seg('dcCam','cam',()=>renderList());
$('dcSearch').addEventListener('input',()=>renderList());
$('dcLoad').onclick=()=>{st.loaded=false;loadList()};
async function loadList(){if(st.busy)return;if(window.TftUI&&!await TftUI.freeCam())return;if(!st.connected&&!DEMO){renderStatus();return}st.busy=true;$('dcList').innerHTML=`<div class="empty">${ICON('i-refresh')}Lettura della microSD…</div>`;
  try{if(DEMO){await new Promise(r=>setTimeout(r,250));st.clips=st.folder==='event'?demoEvents():demoClips()}else{const r=await P.invoke('dcList',st.folder);st.clips=Array.isArray(r.clips)?r.clips:[]}st.loaded=true;renderList()}
  catch(e){$('dcList').innerHTML=`<div class="empty">${ICON('i-warn')}${esc(e.message||'Elenco non disponibile.')}</div>`}finally{st.busy=false}}
function groups(){const q=$('dcSearch').value.trim().toLowerCase();const items=st.clips.map(c=>({c,d:parseTime(c)})).filter(x=>{if(!q)return true;const d=x.d;const s=(d?[d.toLocaleDateString('it-IT'),pad(d.getDate())+'/'+pad(d.getMonth()+1),hm(d),hms(d)].join(' '):'')+' '+x.c.name.toLowerCase();return s.includes(q)});
  items.sort((a,b)=>(b.d?.getTime()||0)-(a.d?.getTime()||0));const days=[];
  for(const it of items){const key=it.d?it.d.toDateString():'?';let day=days[days.length-1];if(!day||day.key!==key){day={key,label:it.d?dayLabel(it.d):'Data sconosciuta',trips:[]};days.push(day)}
    let trip=day.trips[day.trips.length-1];const start=it.d?.getTime()||0;
    if(!trip||!it.d||!trip.first||trip.first-(start+(it.c.seconds||60)*1000)>90000){trip={clips:[],first:start,last:start+(it.c.seconds||60)*1000};day.trips.push(trip)}
    trip.clips.push(it);trip.first=start}
  for(const d of days)for(const t of d.trips)t.clips.reverse();return days}
function renderList(){const host=$('dcList');host.classList.toggle('selecting',st.selecting);host.replaceChildren();if(!st.loaded){renderStatus();return}
  const days=groups();if(!days.length){host.innerHTML=`<div class="empty">${ICON('i-film')}${st.clips.length?'Nessun filmato corrisponde alla ricerca.':'Nessun filmato in questa cartella.'}</div>`;return}
  const ev=st.folder==='event',camLbl=st.cam==='rear'?'POST':'ANT';
  for(const day of days){host.insertAdjacentHTML('beforeend',`<div class="day-h">${esc(day.label)}</div>`);
    for(const t of day.trips){const a=t.clips[0].d,b=t.clips[t.clips.length-1];const mins=Math.max(1,Math.round(t.clips.reduce((s,x)=>s+(x.c.seconds||60),0)/60));
      const h=document.createElement('div');h.className='trip-h';h.innerHTML=`<span>${ev?'Eventi':'Viaggio'} ${a?'delle <b>'+hm(a)+'</b>':''} · ${mins} min · ${t.clips.length} ${t.clips.length===1?'filmato':'filmati'}</span>`;const all=document.createElement('button');all.type='button';all.className='linkbtn';all.textContent='Scarica tutto';all.onclick=()=>downloadClips(t.clips.map(x=>x.c),st.cam);h.append(all);host.append(h);
      for(const it of t.clips){const c=it.c,key=c.path;const b=document.createElement('button');b.type='button';b.className='clip'+(st.sel.has(key)?' on':'');const done=st.savedIds.has(baseName(camPath(c,st.cam)).toUpperCase());
        b.innerHTML=`<span class="cth${ev?' ev':''}">${ev?'EVENTO':camLbl}</span><span class="ctx"><b>${it.d?hms(it.d):esc(c.name)}</b><small>${[dur(c.seconds),mb(st.cam==='front'?c.size:0),esc(baseName(camPath(c,st.cam)))].filter(Boolean).join(' · ')}</small></span>${done?'<svg class="done"><use href="#i-check"/></svg>':''}<span class="sel"></span>`;
        b.onclick=()=>{if(st.selecting){st.sel.has(key)?st.sel.delete(key):st.sel.add(key);b.classList.toggle('on');updateSel()}else clipActions(c,it.d)};host.append(b)}}}}
function clipActions(c,d){const name=baseName(camPath(c,st.cam));const w=document.createElement('div');w.innerHTML=`<h3>${d?dayLabel(d)+' · '+hms(d):esc(name)}</h3><p class="sb">${esc(name)} · ${st.cam==='rear'?'Posteriore':'Anteriore'}${c.seconds?' · '+dur(c.seconds):''}</p><div class="list boxed">
  <button class="row" type="button" data-a="play"><span class="ico">${ICON('i-play')}</span><span class="txt"><strong>Guarda in anteprima</strong><small>Si apre nel lettore video del telefono</small></span></button>
  <button class="row" type="button" data-a="save"><span class="ico">${ICON('i-down')}</span><span class="txt"><strong>Scarica sul telefono</strong><small>In Download/Plancia</small></span></button>
  <button class="row" type="button" data-a="both"><span class="ico">${ICON('i-swap')}</span><span class="txt"><strong>Scarica anteriore + posteriore</strong><small>Per il montaggio affiancato nello Studio</small></span></button>
  <button class="row" type="button" data-a="studio"><span class="ico">${ICON('i-cut')}</span><span class="txt"><strong>Scarica e apri nello Studio</strong><small>Entrambe le camere, pronte da montare</small></span></button></div>`;
  P.sheet.open(w);w.querySelectorAll('[data-a]').forEach(b=>b.onclick=()=>{P.sheet.close();const a=b.dataset.a;if(a==='play')playStream(c);else if(a==='save')downloadClips([c],st.cam);else if(a==='both')downloadClips([c],'both');else downloadClips([c],'both',true)})}
async function playStream(c){if(window.TftUI&&!await TftUI.freeCam())return;const path=camPath(c,st.cam),name=baseName(path);if(DEMO){P.toast('Anteprima disponibile nell\'app');return}if(P.native&&window.VogeNative.playVideo){P.call('playVideo',JSON.stringify({path,title:name}));return}openPlayer(ORIGIN+'/dvr'+path,name,null)}
$('dcSelect').onclick=()=>{st.selecting=!st.selecting;st.sel.clear();renderList();updateSel()};
function updateSel(){$('selbar').hidden=!st.selecting;$('selCount').textContent=st.sel.size===1?'1 selezionato':st.sel.size+' selezionati';$('selDownload').disabled=!st.sel.size;$('dcSelect').classList.toggle('soft',st.selecting)}
$('selCancel').onclick=()=>{st.selecting=false;st.sel.clear();renderList();updateSel()};
$('selDownload').onclick=()=>{const list=st.clips.filter(c=>st.sel.has(c.path));st.selecting=false;st.sel.clear();updateSel();renderList();downloadClips(list,st.cam)};
window.DashcamUI={join,cancelSelect(){if(!st.selecting)return false;$('selCancel').click();return true},closeLive};
P.onShow('*',page=>{if(page!=='dashcam'&&st.selecting){st.selecting=false;st.sel.clear();updateSel()}});

/* ---------- downloads ---------- */
let dlSheet=null;
async function downloadClips(clips,cam,thenStudio=false){if(!clips.length)return;if(window.TftUI&&!await TftUI.freeCam())return;if(DEMO){P.toast('Download disponibile nell\'app');return}
  const jobs=[];for(const c of clips){if(cam==='both'){jobs.push({path:c.path,cam:'front'},{path:c.path,cam:'rear'})}else jobs.push({path:c.path,cam})}
  const w=document.createElement('div');w.innerHTML=`<h3>Download in corso</h3><p class="sb" id="dlName">Preparazione…</p><div class="dlprog"><div class="lab"><span id="dlCount">0 / ${jobs.length}</span><span id="dlPct">0%</span></div><div class="progress"><i id="dlBar"></i></div></div><p class="hint">Tieni il telefono vicino allo scooter e lo schermo acceso.</p><button class="btn ghost block" type="button" id="dlStop" style="margin-top:14px">Interrompi</button>`;
  dlSheet=P.sheet.open(w,{onClose:()=>{}});$('dlStop').onclick=()=>{P.call('dcCancel')};
  try{const r=await P.invoke('dcDownload',JSON.stringify(jobs));P.sheet.close();const saved=r.saved||[];P.call('haptic','success');P.toast(saved.length===1?'✓ Filmato salvato':'✓ '+saved.length+' filmati salvati');await loadSaved();renderList();
    if(thenStudio&&saved.length)openStudio(saved.map(x=>x.uri));
    else if(saved.length&&await P.ask({title:'Download completato',text:(saved.length===1?'Il filmato è':'I filmati sono')+' in Download/Plancia. Vuoi aprirli nello Studio?',ok:'Apri nello Studio',cancel:'Più tardi'}))openStudio(saved.map(x=>x.uri))}
  catch(e){P.sheet.close();P.info('Download non completato',e.message||'Errore durante il download.');loadSaved()}}
P.on('dcProgress',d=>{if(!$('dlBar'))return;const pct=d.expected>0?Math.min(100,Math.round(100*d.copied/d.expected)):0;$('dlBar').style.width=pct+'%';$('dlPct').textContent=pct+'%';$('dlCount').textContent=(d.index+1)+' / '+d.total;$('dlName').textContent=(d.cam==='rear'?'Posteriore · ':'Anteriore · ')+(d.name||'')+(d.expected>0?' · '+mb(d.copied)+' di '+mb(d.expected):'')});

/* ---------- saved on phone ---------- */
let saved=[];
function demoSaved(){return[{id:'1',name:'FILE261220-181200F.MP4',size:118e6,date:Date.now()-3600e3,kind:'clip'},{id:'2',name:'FILE261220-181200R.MP4',size:61e6,date:Date.now()-3500e3,kind:'clip'},{id:'3',name:'PLANCIA_Studio_20261220_1902.mp4',size:24e6,date:Date.now()-600e3,kind:'studio'}]}
async function loadSaved(){const host=$('dcSaved');saved=DEMO?demoSaved():(P.call('dcSaved')||[]);if(!Array.isArray(saved))saved=[];st.savedIds=new Set(saved.map(x=>String(x.name).toUpperCase()));host.replaceChildren();
  if(!P.native&&!DEMO){host.innerHTML=`<div class="empty">${ICON('i-down')}I filmati scaricati compaiono qui nell'app Android.</div>`;return}
  if(!saved.length){host.innerHTML=`<div class="empty">${ICON('i-down')}Nessun filmato sul telefono. Scaricali dall'archivio qui sopra.</div>`;return}
  for(const f of saved.slice(0,40)){const b=document.createElement('button');b.type='button';b.className='clip';const studio=f.kind==='studio',photo=f.kind==='photo';
    b.innerHTML=`<span class="cth" style="${studio?'background:linear-gradient(135deg,#3b4d14,#1a2208)':''}">${photo?ICON('i-photo'):studio?ICON('i-cut'):(/R\.MP4$/i.test(f.name)?'POST':'ANT')}</span><span class="ctx"><b>${esc(f.name)}</b><small>${[new Date(f.date).toLocaleString('it-IT',{day:'2-digit',month:'2-digit',hour:'2-digit',minute:'2-digit'}),mb(f.size),studio?'Studio':photo?'Foto':'Dashcam'].filter(Boolean).join(' · ')}</small></span>`;
    b.onclick=()=>savedActions(f);host.append(b)}}
$('dcSavedRefresh').onclick=()=>{loadSaved();P.toast('Elenco aggiornato')};
function savedActions(f){const url=ORIGIN+'/media/'+encodeURIComponent(f.id);const photo=f.kind==='photo';const w=document.createElement('div');w.innerHTML=`<h3>${esc(f.name)}</h3><p class="sb">${mb(f.size)} · ${new Date(f.date).toLocaleString('it-IT')}</p><div class="list boxed">
  <button class="row" type="button" data-a="play"><span class="ico">${ICON(photo?'i-image':'i-play')}</span><span class="txt"><strong>${photo?'Guarda la foto':'Guarda'}</strong></span></button>
  ${photo?'':`<button class="row" type="button" data-a="studio"><span class="ico">${ICON('i-cut')}</span><span class="txt"><strong>Apri nello Studio</strong><small>Con l'altra camera dello stesso momento, se c'è</small></span></button>`}
  <button class="row" type="button" data-a="share"><span class="ico">${ICON('i-share')}</span><span class="txt"><strong>Condividi</strong><small>WhatsApp, Telegram, email…</small></span></button>
  <button class="row" type="button" data-a="del"><span class="ico" style="color:var(--rd)">${ICON('i-trash')}</span><span class="txt"><strong>Elimina dal telefono</strong></span></button></div>`;
  P.sheet.open(w);w.querySelectorAll('[data-a]').forEach(b=>b.onclick=async()=>{const a=b.dataset.a;P.sheet.close();
    if(a==='play'){if(DEMO){P.toast('Riproduzione disponibile nell\'app');return}if(photo)P.sheet.open(`<h3>${esc(f.name)}</h3><img src="${url}" style="width:100%;border-radius:16px" alt=""><button class="btn ghost block" style="margin-top:14px" type="button" onclick="Pocket.sheet.close()">Chiudi</button>`);else if(P.native&&window.VogeNative.playVideo)P.call('playVideo',JSON.stringify({uri:f.uri,title:f.name}));else openPlayer(url,f.name,f)}
    else if(a==='studio'){const mate=saved.find(x=>x!==f&&x.name.toUpperCase()===f.name.toUpperCase().replace(/F(\.MP4)$/,'R$1'))||saved.find(x=>x!==f&&x.name.toUpperCase()===f.name.toUpperCase().replace(/R(\.MP4)$/,'F$1'));openStudio([f.uri].concat(mate?[mate.uri]:[]))}
    else if(a==='share'){if(!DEMO)P.call('shareUri',f.uri,photo?'image/jpeg':'video/mp4')}
    else if(a==='del'){if(await P.ask({title:'Eliminare dal telefono?',text:f.name,ok:'Elimina',danger:true})){if(!DEMO){const r=P.call('dcDelete',f.id);if(r&&r.ok===false)P.toast(r.error||'Eliminazione non riuscita');else P.toast('Eliminato')}loadSaved()}}})}
function openPlayer(url,name,f){const w=document.createElement('div');w.className='player';w.innerHTML=`<h3>${esc(name)}</h3><video controls playsinline preload="metadata" src="${esc(url)}"></video><p class="status" id="plMsg"></p><div class="btn-grid" style="margin-top:12px">${f?`<button class="btn soft" type="button" id="plStudio">${ICON('i-cut')}Studio</button>`:''}<button class="btn ghost" type="button" onclick="Pocket.sheet.close()" ${f?'':'style="grid-column:1/-1"'}>Chiudi</button></div>`;
  P.sheet.open(w);const v=w.querySelector('video');v.onerror=()=>{$('plMsg').textContent='Impossibile riprodurre il filmato. Se la dashcam si è scollegata, ricollegala e riprova.'};v.play().catch(()=>{});if(f)$('plStudio').onclick=()=>{P.sheet.close();openStudio([f.uri])}}
function openStudio(uris){if(P.native&&uris?.length)P.call('armChooser',JSON.stringify(uris));location.href='studio/index.html'+(uris?.length?'?filmato='+uris.length:'')}
$('dcStudio').onclick=()=>openStudio([]);

/* ---------- live view ---------- */
function liveRect(){const r=$('liveVideo').getBoundingClientRect();return[r.left,r.top,r.width,r.height].map(x=>String(Math.round(x)))}
function setLiveMsg(t){$('liveMsg').textContent=t||''}
async function openLive(){if(window.TftUI&&!await TftUI.freeCam())return;if(!P.native&&!DEMO){P.info('Solo nell\'app','La diretta della dashcam funziona nell\'app Plancia per Android, collegata al Wi-Fi della dashcam.');return}
  if(!st.connected&&!DEMO){if(!await join())return}
  $('live').classList.add('on');document.body.classList.add('live-on');document.documentElement.style.overflow='hidden';st.liveOn=true;$('liveSub').textContent='Collegamento…';setLiveMsg('Collegamento alla dashcam…');
  requestAnimationFrame(()=>{if(DEMO){setTimeout(()=>{setLiveMsg('');$('liveSub').textContent=(st.liveCam==='rear'?'Posteriore':'Anteriore')+' · simulazione'},500);return}P.call('keepScreenOn',true);P.call('dcLiveStart',st.liveCam,...liveRect())})}
function closeLive(){if(!st.liveOn)return;st.liveOn=false;P.call('dcLiveStop');P.call('keepScreenOn',false);P.call('setLandscape',false);$('live').classList.remove('on','land');document.body.classList.remove('live-on');document.documentElement.style.overflow=''}
$('dcLiveOpen').onclick=openLive;$('liveClose').onclick=closeLive;
$('liveCam').querySelectorAll('button').forEach(b=>b.onclick=()=>{if(b.dataset.v===st.liveCam)return;$('liveCam').querySelectorAll('button').forEach(x=>x.classList.toggle('on',x===b));st.liveCam=b.dataset.v;setLiveMsg('Cambio camera…');$('liveSub').textContent='Collegamento…';if(DEMO){setTimeout(()=>{setLiveMsg('');$('liveSub').textContent=(st.liveCam==='rear'?'Posteriore':'Anteriore')+' · simulazione'},400);return}P.call('dcLiveSwitch',st.liveCam)});
$('liveShot').onclick=async()=>{if(DEMO){P.toast('Foto disponibile nell\'app');return}try{const r=await P.invoke('dcLiveShot');P.call('haptic','success');P.toast('📸 Foto salvata in Download/Plancia/Foto');loadSaved()}catch(e){P.toast(e.message||'Foto non riuscita')}};
$('liveFull').onclick=()=>{$('live').classList.add('land');P.call('setLandscape',true);setTimeout(()=>P.call('dcLiveRect',...liveRect()),350)};
$('liveExitFull').onclick=()=>{$('live').classList.remove('land');P.call('setLandscape',false);setTimeout(()=>P.call('dcLiveRect',...liveRect()),350)};
window.addEventListener('resize',()=>{if(st.liveOn&&P.native)P.call('dcLiveRect',...liveRect())});
P.on('live',d=>{if(!st.liveOn)return;if(d.state==='playing'){setLiveMsg('');$('liveSub').textContent=(st.liveCam==='rear'?'Posteriore':'Anteriore')+' · in diretta'}else if(d.state==='connecting'){setLiveMsg('Collegamento alla dashcam…')}else if(d.state==='error'){setLiveMsg(d.message||'Diretta non disponibile.');$('liveSub').textContent='Non collegata'}});

renderStatus();loadSaved();
})();
