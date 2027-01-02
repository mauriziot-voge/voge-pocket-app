// SPDX-License-Identifier: AGPL-3.0-or-later
// Plancia — home, guided setup and help. Talks to the engine through window.TFT (TftHome.kt).
(()=>{'use strict';
const N=window.TFT||null,$=id=>document.getElementById(id),$$=(q,r=document)=>[...r.querySelectorAll(q)];
const call=(m,...a)=>{try{return N&&N[m]?N[m](...a.map(String)):null}catch(e){console.warn(m,e);return null}};
const store={get(k){try{return localStorage.getItem('tft.'+k)}catch(_){return null}},set(k,v){try{localStorage.setItem('tft.'+k,v)}catch(_){}}};
let S={},page='home',stack=[],ask=null;
const cellBoxes=()=>$$('#cells select');
/* the boxes of each screen, in the order the app keeps them */
const QUAD=['In alto a sinistra','In alto a destra','In basso a sinistra','In basso a destra'],BOXES={'su-misura':QUAD,strumenti:QUAD,basso:['In basso, a sinistra','In basso, al centro','In basso, a destra','In alto a destra'],lati:['A sinistra, al centro','A sinistra, in basso','A destra, in cima','A destra, secondo','A destra, terzo','A destra, in basso'],orizzonte:['Primo a sinistra','Secondo a sinistra','Primo a destra','Secondo a destra']};
const LOOKS=[['plancia','Plancia','#0C120E','#C4F03B'],['mare','Mare','#06121B','#3CD3F2'],['corsa','Corsa','#120A0A','#FF5545'],['tramonto','Tramonto','#140E08','#FFB340'],['giorno','Giorno','#DDE3DA','#1B7F3B'],['tuo','Il tuo','#12161A','#4DA3FF']],TINTS=['#4DA3FF','#A98BFF','#FF6FB5','#FF8A3D','#E8C468','#35D07F','#2EE6C5','#F2F5F3'];
let cellsOf='';

/* ---------- navigation ---------- */
function show(id,push=true){
  if(id===page)return;if(page==='voce'&&S.mic&&S.mic.testing)call('micTest','false');if(page==='giro')Giro.leave();if(push)stack.push(page);page=id;
  $$('.screen').forEach(s=>s.classList.toggle('active',s.id===id));scrollTo(0,0);call('page',id);
  if(id==='licenze')loadLicences();if(id==='dashcam')openDvr();
}
function back(){if(ask)return notice(null);if(page==='dashcam')want='';show(stack.pop()||'home',false)}
function home(){stack=[];show('home',false)}
async function loadLicences(){for(const [id,f] of [['license','LICENSE.txt']]){const e=$(id);if(!e.textContent)try{e.textContent=await (await fetch(f)).text()}catch(_){e.textContent='Testo non disponibile.'}}}

/* ---------- texts ---------- */
const PHASE={
  STARTING_AA:['Avvio Android Auto','Lascia fare al telefono: Android Auto può aprirsi da solo.'],
  AA_VIDEO_LIVE:['Android Auto è pronto','Ora mi collego al TFT.'],
  JOINING_WIFI:['Wi‑Fi del TFT','Se il telefono propone la rete dello scooter, accettala.'],
  PXC_CONNECTING:['Quasi fatto','Il TFT sta aprendo lo schermo. Può volerci fino a un minuto.'],
  RECONNECTING:['Mi ricollego','Se hai spento il quadro, riaccendilo: rientro da solo, senza rifare il QR.'],
  WAITING_FOR_BIKE:['Aspetto lo scooter','Quando riaccendi il quadro riparto da solo.'],
};
const PERMS=[['location','Posizione','per trovare il Wi‑Fi dello scooter'],['nearby','Dispositivi vicini','per Bluetooth e interfono'],['mic','Microfono','per i comandi vocali'],['camera','Fotocamera','per leggere il QR del TFT'],['notify','Notifiche','per sapere che è collegato']];
const li=(ok,t,s)=>`<li class="${ok?'ok':''}"><svg><use href="#i-check"/></svg><span><b>${t}</b> ${s}</span></li>`;

function todo(){
  const p=S.perms||{},a=S.aa||{},t=[];
  if(!a.installed)t.push('Android Auto');
  if(PERMS.some(([k])=>!p[k]))t.push('permessi');
  if(a.installed&&a.server&&!a.serverSeen&&store.get('hus')!=='1')t.push('server unità principale');
  if(!S.saved)t.push('abbinamento del TFT');
  return t;
}

/* ---------- «Il tuo quadro»: boxes, colours, background ---------- */
function looks(pn,face){
  const l=pn.look||{},names=BOXES[face],some=face!=='off';
  $('raceNote').hidden=!['race','basso','lati','strumenti','orizzonte','nastro','bordo'].includes(face);$('edgeNote').hidden=face!=='bordo'||!!pn.turns;
  $('cells').hidden=!names;
  if(names&&cellsOf!==face){cellsOf=face;const g=$('cells').querySelector('.cgrid');g.textContent='';
    names.forEach((n,i)=>{const e=document.createElement('label'),t=document.createElement('span'),b=document.createElement('select');t.textContent=n;CELLS.forEach(([v,x])=>b.add(new Option(x,v)));if(face==='basso'&&i===3)b.add(new Option('Niente','niente'));b.onchange=()=>call('panelCell',i,b.value);e.append(t,b);g.append(e)})}
  $('backs').hidden=face!=='strumenti';$$('#backSeg button').forEach(b=>b.classList.toggle('on',b.dataset.back===l.back));$('backRow').hidden=l.back!=='foto';
  $('looks').hidden=!some;$('toLooks').hidden=!some;$('toLooks').textContent=names?'Caselle e colori':'Colori';$$('#lookGrid button').forEach(b=>{const on=b.dataset.look===l.theme;b.classList.toggle('on',on);b.setAttribute('aria-pressed',on);if(b.dataset.look==='tuo'&&l.tint)b.firstChild.style.setProperty('--c',l.tint)});
  $('tints').hidden=l.theme!=='tuo';$$('#tints button').forEach(b=>b.classList.toggle('on',b.dataset.tint===l.tint));
  $('frames').hidden=!['basso','strumenti'].includes(face);$$('#frameSeg button').forEach(b=>b.classList.toggle('on',b.dataset.frame===l.frame))}

/* ---------- render ---------- */
const CAMS={front:'Dashcam anteriore',rear:'Dashcam posteriore',both:'Tutte e due le dashcam','inset-front':'Mappa e dashcam anteriore','inset-rear':'Mappa e dashcam posteriore'};
let unlock=0,fast=0,want='';
function render(){
  const s=S,live=!!s.live,busy=!!s.busy,err=s.phase==='ERROR',cam=s.cam||'aa',dv=s.dvr||{},wedged=!!s.wedged&&!live,moving0=busy&&dv.problem==='moving',quiet=busy&&!wedged&&!!s.dashSilent&&!moving0;
  $$('[data-version]').forEach(e=>e.textContent=s.version||'');$('srcBtn').hidden=!s.source;$('srcBtn').dataset.link=s.source||'';
  $('dash').classList.toggle('is-live',live);
  const v=live?(cam==='aa'?'live':'cam'):busy?'busy':'idle';
  $$('.tft>.v').forEach(e=>e.classList.toggle('on',e.dataset.v===v));
  $('camTag').textContent=CAMS[cam]||'Dashcam';
  const st=$('dstat');st.className='dstat'+(live?' is-live':wedged||quiet?' err':busy?' busy':err?' err':'');
  let t,x;
  if(live){t='Collegato al TFT';x=(cam==='aa'?'Android Auto è sullo schermo.':'Sul TFT vedi: '+CAMS[cam].toLowerCase()+'.')+' Puoi mettere il telefono in tasca.'}
  else if(moving0){t='Entro nella dashcam';x='Il TFT torna tra 10–15 secondi, con la mappa e la telecamera anteriore.';$('busyT').textContent='Dashcam';$('busyS').textContent='Torno subito'}
  else if(wedged){t='Android Auto si è bloccato';x='Aprilo, tocca ⋮ in alto, scegli «Arresta server unità principale» e poi «Avvia server unità principale». Riparto da solo.'}
  else if(quiet){t='Il TFT non risponde';x='Apri sul TFT la schermata per collegare il telefono, quella con il QR. Se resta ferma, spegni e riaccendi il quadro: mi ricollego da solo.'}
  else if(busy){[t,x]=PHASE[s.phase]||['Collegamento in corso',s.detail||''];$('busyT').textContent=t;$('busyS').textContent=s.bike||'SR450X'}
  else if(err){t=s.aaFail?'Android Auto non è partito':'Collegamento non riuscito';x=s.aaFail?'Di solito basta riavviare il server unità principale nelle impostazioni di Android Auto.':(s.detail||'Riprova con il TFT acceso e il QR sullo schermo.')}
  else if(!s.saved){t='Abbina il TFT';x='Accendi il quadro e apri sul TFT la schermata con il QR per il telefono. Poi premi il pulsante.'}
  else{t='Pronto a collegarsi';x='Accendi il quadro e premi Collega. '+(s.bike?'Scooter abbinato: '+s.bike+'.':'')}
  $('stTitle').textContent=t;$('stText').textContent=x;
  $('idleSub').textContent=s.saved?'Pronto a partire':'Inquadra il QR per iniziare';
  $('link').hidden=!busy;
  if(busy){
    const P=s.phase,aa=s.aaVideo||P==='AA_VIDEO_LIVE'||P==='PXC_CONNECTING',wifi=P==='PXC_CONNECTING';
    const set=(k,c)=>{$('link').querySelector(`[data-s=${k}]`).className=c};
    set('aa',aa?'done':'now');set('wifi',wifi?'done':(P==='JOINING_WIFI'||P==='AA_VIDEO_LIVE'||aa)?'now':'');set('tft',wifi?'now':'');
  }
  const c=$('cta'),stop=live||busy;
  c.classList.toggle('stop',stop);c.classList.toggle('pri',!stop);
  c.querySelector('use').setAttribute('href',stop?'#i-stop':s.saved?'#i-power':'#i-qr');
  c.querySelector('span').textContent=live?'Scollega':busy?'Interrompi':s.saved?(err?'Riprova':'Collega al TFT'):'Inquadra il QR del TFT';
  const lock=busy?(+s.stopLock||0):0;c.disabled=lock>0;clearTimeout(unlock);if(lock>0)unlock=setTimeout(()=>{c.disabled=false},lock+60);
  $('fix').hidden=!err&&!wedged;$('fix').textContent=wedged?'Apri Android Auto':'Vedi come risolvere';
  if(busy){$('busyT').textContent=(PHASE[s.phase]||['Collegamento'])[0];$('busyS').textContent=s.bike||'SR450X'}

  /* start with the scooter */
  const au=s.auto||{},near=!!(s.perms||{}).nearby;$('auto').hidden=!s.saved;
  $('autoOn').checked=!!au.on;$('autoOn').disabled=!au.on&&(!near||!au.paired);
  $('autoSub').textContent=au.on?'Attivo: parte quando il telefono sente '+(au.name||'lo scooter')+'.':'Accendi il quadro e Android Auto arriva sul TFT, con il telefono in tasca.';
  const [aw,ab,ao]=!au.on&&!near?['Prima serve il permesso «Dispositivi vicini».','Vai ai permessi','go']:!au.paired&&!au.on?['Il Bluetooth dello scooter non è ancora abbinato al telefono. Accendi il quadro, poi scegli VOGE nell\'elenco del Bluetooth.','Apri Bluetooth','bluetooth']:au.on&&!s.overlay?['Manca «Mostra sopra altre app»: senza, all\'accensione ti arriva solo un avviso da toccare.','Consenti','overlay']:au.on&&!s.wifi?['Il Wi‑Fi del telefono è spento: accendilo, altrimenti non posso partire.','Accendi il Wi‑Fi','wifiPanel']:[''];
  $('autoAA').hidden=!au.on||!!aw;$('autoWhy').hidden=!aw;$('autoWhy').textContent=aw;$('autoFix').hidden=!aw;$('autoFix').textContent=ab||'';
  if(ao==='go'){$('autoFix').dataset.go='prepara';delete $('autoFix').dataset.open}else{delete $('autoFix').dataset.go;if(ao)$('autoFix').dataset.open=ao}

  const td=todo();$('prep').hidden=!td.length||stop;
  $('prepSub').textContent=td.length===1?'Manca: '+td[0]:'Mancano '+td.length+' passaggi: '+td.join(', ');

  /* voice */
  const m=s.mic||{};
  $('voiceText').textContent=s.noNet?'Ora non può rispondere: manca Internet.':!m.bt?'Collega l\'interfono al telefono.':m.scooter?'Il telefono è collegato allo scooter, non all\'interfono.':live?'Dillo quando vuoi, senza toccare nulla.':'Pronto appena c\'è Android Auto sul TFT.';
  const src=$('micSrc');src.classList.toggle('ok',!!m.bt&&!m.scooter);
  const sp=src.querySelector('span');sp.textContent='';
  if(m.bt){sp.append(m.scooter?'Il telefono sta usando lo scooter come cuffia: ':'Collegato al telefono: ');const b=document.createElement('b');b.textContent=m.name;sp.append(b)}
  else sp.textContent='Nessun interfono collegato al telefono.';
  $('v-bt').classList.toggle('ok',!!m.bt&&!m.scooter);
  $('vBt').textContent=!m.bt?'Abbina l\'interfono al telefono sul primo canale, come cuffia per le chiamate.':m.scooter?'Il telefono usa lo scooter ('+m.name+') al posto dell\'interfono. Nelle opzioni Bluetooth dello scooter spegni «Chiamate», così resta attivo l\'interfono.':'Collegato: '+m.name+'.';
  const vd=$('verdict');$('meter').hidden=!m.testing;$('meter').firstElementChild.style.width=(m.level||0)+'%';const tr=m.testing?m:m.last;vd.hidden=!tr;
  if(tr){
    const from=tr.device&&tr.device!=='telefono'?tr.device:tr.route,ph=tr.route==='telefono'||tr.device==='telefono',sc=!ph&&(tr.device?/^voge/i.test(tr.device):!!m.scooter),fix=' Collega l\'interfono al telefono, poi spegni «Chiamate» nelle opzioni Bluetooth dello scooter.',end=m.testing?'':' Prova finita, il microfono è di nuovo libero.';
    vd.className='verdict'+(tr.voice?(sc||ph&&m.bt?' warn':' ok'):end?' warn':'');
    vd.textContent=(!tr.voice?(end?'Non ho sentito la tua voce. Controlla che l\'interfono sia acceso e collegato, poi riprova.':!tr.works?'Cerco il microfono: '+(tr.route||'…')+'.':'Microfono aperto: '+from+'. Parla come quando dai un comando.'):sc?'Ti sento dallo scooter'+(tr.device?' ('+tr.device+')':'')+', non dall\'interfono.'+fix:ph&&m.scooter?'Ti sento solo dal microfono del telefono. Il Bluetooth collegato è quello dello scooter, non l\'interfono.'+fix:ph&&m.bt?'Ti sento solo dal microfono del telefono. L\'interfono non mi passa la voce: mandami il rapporto.':ph?'Ti sento dal microfono del telefono.':'Ti sento da: '+from+'. L\'interfono funziona.')+(tr.voice?end:'');
  }
  $('intercomMic').checked=!!m.intercom;$('intercomMic').disabled=!m.bt&&!m.intercom;
  $('srcText').textContent=m.intercom?'Quando dici «Ehi Google», l\'app chiede anche il microfono dell\'interfono. Se l\'Assistente si chiude subito, torna da sola a quello del telefono.':'Mentre l\'Assistente ascolta, Android usa il microfono del telefono. Da fermo va bene, in tasca può sentirti poco: accendi qui sotto per provare quello dell\'interfono.';
  const sst=m.trouble?'Con l\'interfono l\'Assistente si è chiuso subito: ho rimesso il microfono del telefono.':m.command?'Ultimo comando sentito da: '+m.command+'.':'';
  $('srcState').textContent=sst;$('srcState').hidden=!sst;$('srcState').className='why'+(m.trouble?' bad':'');
  $('testText').textContent=m.testing?'Parla normalmente: la barra deve muoversi. Non dire «Ehi Google», durante la prova il microfono è occupato.':'Con il casco in testa e l\'interfono acceso. Dura pochi secondi e si ferma da sola.';
  const tb=$('testBtn');tb.textContent=m.testing?'Ferma la prova':'Inizia la prova';tb.classList.toggle('pri',!m.testing);tb.classList.toggle('soft',!!m.testing);
  clearInterval(fast);if(m.testing&&page==='voce')fast=setInterval(()=>{const j=call('get');if(j)window.TftApp.state(j)},200);

  $$('.nonet').forEach(e=>e.hidden=!s.noNet);

  /* cameras */
  const moving=dv.problem==='moving',con=!!dv.on&&(live||moving);
  $('camOn').hidden=con;$('camOn').disabled=!live;$('cams').hidden=!con;$('camOff').hidden=!con;
  $('camSub').textContent=con?'Scegli cosa vedere sul TFT.':live?'Ora sul TFT c\'è solo Android Auto.':'Prima collega il TFT.';
  $$('#cams button').forEach(b=>{b.classList.toggle('on',live&&b.dataset.cam===cam);b.disabled=!live});
  $('camWhy').textContent=dv.trying?'Provo se la dashcam può mandare le due telecamere insieme. Resta fermo: può volerci un minuto, una volta sola.':moving?'Cerco la dashcam. Il TFT può spegnersi per 10–15 secondi, poi torna con la mappa e la telecamera.':dv.problem==='lost'?'La dashcam non risponde'+(dv.ssid?': il telefono non vede «'+dv.ssid+'»':'')+'. Se questo nome è giusto non devi fare niente: la mappa resta sul TFT, io la cerco e la telecamera torna da sola.':dv.problem==='wifi'?(dv.why==='pwd'?'La password della dashcam manca o è sbagliata. Riscrivila in «Wi‑Fi della dashcam».':dv.why==='wrong'?'«'+dv.ssid+'» non è la rete della dashcam: il telefono ci entra, ma la dashcam lì non c\'è. Scegli quella giusta in «Wi‑Fi della dashcam».':(dv.why==='notfound'?'Il telefono non vede il Wi‑Fi della dashcam'+(dv.ssid?' «'+dv.ssid+'»':'')+'. Se hai appena acceso il quadro, aspetta mezzo minuto e riprova. Se continua, controlla il nome salvato: di solito inizia con «wifi_camera_».':dv.why==='refused'?'Android non ha avuto la tua conferma per il Wi‑Fi della dashcam.':'Non riesco a entrare nel Wi‑Fi della dashcam'+(dv.ssid?' «'+dv.ssid+'»':'')+'.')+' Puoi anche entrarci tu qui sotto: la telecamera parte da sola.'):dv.wifi==='JOINING'?'Entro nel Wi‑Fi della dashcam. Se Android lo chiede, conferma la rete.':live&&!con?'Attivala da fermo: mentre il telefono entra nella dashcam il TFT può spegnersi per 10–15 secondi.':'';
  $('camHand').hidden=!(live&&dv.problem==='wifi'&&dv.why!=='pwd'&&dv.why!=='wrong');
  $('camWhy').className='why'+(dv.problem==='wifi'?' bad':'');
  $('bothText').textContent=dv.trying?'Prova in corso: guarda il TFT e aspetta, può volerci un minuto.':dv.both==='yes'?'La tua dashcam le manda nello stesso momento: con «Tutte e due» le vedi in diretta, una accanto all\'altra.':'Con «Tutte e due» si alternano ogni 2 secondi: quella ferma è più scura e dice da quanto.'+(dv.both==='no'?' Ho già provato a tenerle in diretta insieme: la tua dashcam ne manda una per volta.':' Se vuoi, l\'app prova una volta a tenerle in diretta insieme. Fallo da fermo: la dashcam potrebbe bloccarsi per qualche secondo.');
  $('bothRetry').hidden=!!dv.trying||!live;
  $('dvrRow').textContent=dv.saved?'Wi‑Fi: '+dv.ssid:'Wi‑Fi da scrivere una volta';
  $('dvrState').textContent=dv.saved?'Salvato: '+dv.ssid+'. L\'app ci entra da sola.':'Serve una volta sola.';
  $('dvrForget').hidden=!dv.saved;$('dvrNeed').hidden=!want;
  $('askOn').checked=dv.ask!==false;$('mirrorOn').checked=dv.mirror!==false;
  $('sizeCard').hidden=!s.saved;$('sizeText').textContent=live?'Se la cambi adesso, il TFT riparte: ci vogliono circa 10 secondi.':'Con «Piccola» vedi più mappa.';
  $$('#sizeSeg button').forEach(b=>b.classList.toggle('on',b.dataset.size===(s.size||'small')));
  const mp=s.map||{};$('mapCard').hidden=!s.saved;$('mapNow').disabled=!live;$('mapFull').checked=mp.full!==false;$$('#mapSeg button').forEach(b=>b.classList.toggle('on',b.dataset.theme===(mp.theme||'auto')));
  $('mapText').textContent=mp.theme==='day'?'Sempre chiara.':mp.theme==='night'?'Sempre scura.':'Chiara di giorno, scura dopo il tramonto.';
  $$('#insetSeg button').forEach(b=>b.classList.toggle('on',b.dataset.top===String(!!dv.top)));

  /* «Il tuo quadro» and the greeting */
  const pn=s.panel||{face:'off'},he=s.hello||{},face=pn.face||'off',some=face!=='off';
  $('panelCard').hidden=!s.saved;$('helloCard').hidden=!s.saved;
  $$('#faces button').forEach(b=>{const on=b.dataset.face===face;b.classList.toggle('on',on);b.setAttribute('aria-pressed',on)});
  $('panelText').textContent=cam!=='aa'&&live&&some?'Torna intero sul TFT quando spegni la dashcam.':'Cosa vedere insieme alla mappa. Con la dashcam accesa i dati principali restano sopra l\'immagine.';
  $('panelMore').hidden=!some;$('panelKm').textContent=pn.km||'0,0';$('panelAlways').hidden=pn.always!==false;
  $('panelWhy').textContent=pn.always===false?'Per contare i chilometri con il telefono in tasca serve la posizione «Sempre»: Plancia la usa solo con il TFT collegato'+(s.giro&&s.giro.on?'.':' e non registra il percorso.'):face==='piega'||face==='orizzonte'?'L\'inclinazione è una stima, dal GPS e dai sensori del telefono. Tieni sempre gli occhi sulla strada.':'Li conta il GPS del telefono: possono differire un po\' da quelli dello scooter. Dopo 4 ore di sosta ripartono da zero.';
  looks(pn,face);cellBoxes().forEach((b,i)=>{const v=(pn.cells||[])[i];if(v&&document.activeElement!==b)b.value=v});$('turnsOn').checked=!!pn.turns;
  const gi=s.giro||{};$('giroCard').hidden=!s.saved;$('filmCard').hidden=!s.saved;$('giroOn').checked=!!gi.on;$('giroOpen').hidden=!gi.on||!gi.ready&&!gi.past;if(!gi.on)$('giroSure').hidden=true;
  $('giroText').textContent=!gi.on?'Il ricordo del giro, da condividere.':gi.ready?gi.km+' km fin qui.'+(gi.past?gi.past===1?' Ne hai un\'altra da rivedere.':' Ne hai altre '+gi.past+' da rivedere.':''):gi.past?'Hai '+(gi.past===1?'un giro':gi.past+' giri')+' da rivedere.':'Si prepara da sola dopo il primo chilometro con il TFT collegato.';
  if(gi.open){call('rideCardSeen');card()}
  $('helloOn').checked=he.on!==false;$('helloShow').textContent=he.name||'RIDER';$('helloNow').disabled=!live||cam!=='aa';$('byeOn').checked=he.bye!==false;$('byeNow').disabled=!live;$('voiceOn').checked=!!he.voice;
  $('themeCard').hidden=$('panelCard').hidden;$('themeBack').hidden=!pn.look?.undo;
  if(S.arrived&&!arrived){arrived=true;call('arrivedOpen')}else if(!S.arrived)arrived=false;
  if(document.activeElement!==$('helloName'))$('helloName').value=he.name||'';
  $('srcBtn').hidden=!s.source;$('srcBtn').dataset.link=s.source||'';

  /* dash clock */
  const ck=s.clock||{way:'full',res:{}},res=ck.res||{},WAY={full:'Ora completa',silent:'Nessuna risposta',short:'Ora breve',steady:'Ora continua'};
  $$('#ways button').forEach(b=>{const w=b.dataset.way,e=b.querySelector('i');b.classList.toggle('on',w===ck.way);e.className=res[w]||'';e.textContent=res[w]==='ok'?'Giusto':res[w]==='bad'?'Azzerato':''});
  $('wayWhy').textContent=live?'Vale dal prossimo collegamento: scollega e collega di nuovo.':'';
  $('clockRow').textContent=res[ck.way]==='ok'?'A posto: '+WAY[ck.way].toLowerCase():'Se riparte da 00:00';
  const left=Object.keys(WAY).filter(w=>!res[w]);
  $('clockSaid').textContent=res[ck.way]==='ok'?'Bene: l\'app userà sempre «'+WAY[ck.way]+'».':res[ck.way]==='bad'?(left.length?'Segnato. Ora prova «'+WAY[left[0]]+'».':'Li hai provati tutti: condividi il rapporto con un amministratore.'):'';

  /* prepare */
  const a=s.aa||{},p=s.perms||{},ok=(id,on)=>$(id).classList.toggle('ok',!!on);
  ok('s-aa',a.installed);$('aaText').textContent=a.installed?'Installato'+(a.version?', versione '+a.version:'')+'. Tienilo aggiornato dal Play Store.':a.stub?'Sul telefono c\'è solo la versione di fabbrica, che non basta. Aggiornalo dal Play Store e aprilo una volta.':'Non lo trovo su questo telefono. Installalo dal Play Store e aprilo una volta.';$('aaBtn').hidden=!!a.installed;
  const pall=PERMS.every(([k])=>p[k]);ok('s-perm',pall);$('plist').innerHTML=PERMS.map(([k,t,d])=>li(p[k],t,d)).join('');$('permBtn').hidden=pall;
  const hus=!a.server||a.serverSeen||store.get('hus')==='1';ok('s-hus',a.installed&&hus);
  $('husText').textContent=!a.installed?'Prima installa Android Auto.':a.server?'La tua versione di Android Auto lo richiede per mandare le immagini al TFT. Dopo un riavvio del telefono può fermarsi: in quel caso ripeti l\'ultimo passaggio.':'Con la tua versione di Android Auto di solito non serve. Se non dovesse partire, segui questi passaggi.';
  $('husDone').hidden=!a.server;$('husDone').textContent=store.get('hus')==='1'?'Segna da rifare':'L\'ho avviato';
  ok('s-bt',m.bt&&!m.scooter);$('btText').textContent=m.bt?'Collegato: '+m.name+(m.scooter?'. È lo scooter: abbina l\'interfono anche al telefono.':'.'):'Collega l\'interfono al telefono come cuffia per le chiamate. Riconosce lui «Ehi Google», con il telefono in tasca.';$('btBtn').hidden=!!m.bt;
  ok('s-bg',s.battery&&s.overlay);$('bgList').innerHTML=li(s.battery,'Batteria senza limitazioni','')+li(s.overlay,'Mostra sopra altre app','');$('batBtn').hidden=!!s.battery;$('ovBtn').hidden=!!s.overlay;
  ok('s-qr',s.saved);$('qrText').textContent=s.saved?'Abbinato'+(s.bike?': '+s.bike:'')+'. Da ora ti basta premere Collega.':'Accendi il quadro, apri sul TFT la schermata con il QR per collegare il telefono e inquadralo.';$('scanBtn').querySelector('span').textContent=s.saved?'Abbina di nuovo':'Inquadra il QR';
  $('scanBtn').classList.toggle('pri',!s.saved);$('scanBtn').classList.toggle('ghost',!!s.saved);
  $('bikeRow').textContent=s.saved?(s.bike||'Abbinato'):'Nessuno';
  $('rival').hidden=!s.rival;
}

/* ---------- actions ---------- */
document.addEventListener('click',e=>{
  const b=e.target.closest('button');if(!b)return;const d=b.dataset;
  if('exit' in d)call('exit');
  if('back' in d)back();
  else if(d.go){if(d.go==='home')home();else show(d.go)}
  else if(d.open){if(d.open==='clips'&&call('dvrNeedsSetup')===true){want='clips';show('dashcam')}else call('open',d.open)}
  else if(d.link)call('link',d.link);
  else if(d.cam)view(d.cam);
  else if(d.top)call('insetTop',d.top);
  else if(d.size)call('aaSize',d.size);
  else if(d.way)call('clockWay',d.way);
  else if(d.clock)call('clockResult',d.clock);
  else if(d.net){$('dvrSsid').value=d.net;$('dvrPwd').focus()}
});
$('cta').onclick=()=>{if(S.live||S.busy||S.saved)call('connect');else call('scan')};
$('autoOn').onchange=e=>{if(call('autoScooter',e.target.checked)===false)render()};
$('intercomMic').onchange=e=>call('intercomMic',String(e.target.checked));
$('fix').onclick=()=>{if(S.wedged)call('open','aa');else show(S.aaFail?'prepara':'aiuto')};
$('permBtn').onclick=()=>call('permissions');
$('scanBtn').onclick=()=>call('scan');
$('logBtn').onclick=()=>call('shareLog');
$('husDone').onclick=()=>{store.set('hus',store.get('hus')==='1'?'0':'1');render()};
$('prepDone').onclick=()=>{call('seen');home()};

/* ---------- dashcam ---------- */
/* Every time the live view is switched on: only with the scooter standing still. */
function notice(go){ask=go;if(go)$('nNever').checked=false;$('notice').classList.toggle('on',!!go);$('nScrim').classList.toggle('on',!!go);call('page',go?'notice':page)}
function warned(go){const on=(S.cam||'aa')!=='aa'||(S.dvr||{}).problem==='moving';if((S.dvr||{}).ask===false||on)go();else notice(go)}
$('nYes').onclick=()=>{const go=ask;call('camNotice',$('nNever').checked);notice(null);if(go)go()};
$('nNo').onclick=$('nScrim').onclick=()=>notice(null);
$('askOn').onchange=e=>call('camAsk',e.target.checked);
$$('#mapSeg button').forEach(b=>b.onclick=()=>call('mapTheme',b.dataset.theme));$('mapFull').onchange=e=>call('mapFull',e.target.checked);$('mapNow').onclick=()=>call('mapNow');
$$('#faces button').forEach(b=>b.onclick=()=>call('panel',b.dataset.face));$('toLooks').onclick=()=>$([...$$('#cells,#backs,#looks')].find(e=>!e.hidden)?.id||'looks').scrollIntoView({block:'center',behavior:'smooth'});$('filmGo').onclick=()=>call('film');$('kmZero').onclick=()=>call('panelZero');$('serviceLink').onclick=()=>call('service');$('panelAlways').onclick=()=>call('panelAlways');
const CELLS=[['ora','Ora'],['km','Km parziali'],['sella','In sella'],['media','Media km/h'],['velocita','Km/h GPS'],['batteria','Batteria'],['fuori','Temperatura'],['pioggia','Pioggia'],['tramonto','Tramonto'],['altitudine','Altitudine'],['direzione','Direzione'],['piega','Piega'],['totali','Km totali'],['tagliando','Tagliando tra']];
LOOKS.forEach(([id,n,g,c])=>{const b=document.createElement('button'),i=document.createElement('i');b.type='button';b.dataset.look=id;i.style.background=g;i.style.setProperty('--c',c);b.append(i,n);b.onclick=()=>call('look','theme',id);$('lookGrid').append(b)});
TINTS.forEach((c,n)=>{const b=document.createElement('button');b.type='button';b.dataset.tint=c;b.style.setProperty('--c',c);b.setAttribute('aria-label','Colore '+(n+1));b.onclick=()=>call('look','tint',c);$('tints').append(b)});
$$('#frameSeg button').forEach(b=>b.onclick=()=>call('look','frame',b.dataset.frame));
$$('#backSeg button').forEach(b=>b.onclick=()=>b.dataset.back==='foto'&&!S.panel?.look?.photo?call('lookPhoto'):call('look','back',b.dataset.back));$('backPick').onclick=()=>call('lookPhoto');$('backEdit').onclick=()=>photo(false);

/* ---------- «Il tuo sfondo» ---------- */
let bg=null,bgNew=false;
function photo(fresh,faces){
  const l=S.panel?.look||{},t=Sfondo.theme(l.theme,l.frame,l.tint),im=new Image();let keep=null;if(!fresh&&l.edit)try{keep=JSON.parse(l.edit)}catch(_){}
  bgNew=!!fresh;if(!bg)bg=Sfondo.editor($('sfBox'),{theme:t});else bg.theme(t);
  $('sfErr').hidden=true;$('sfSave').disabled=true;
  im.onload=()=>{bg.load(im,keep,faces);$('sfSave').disabled=false};im.onerror=()=>{$('sfErr').textContent='Non riesco ad aprire questa foto. Provane un\'altra.';$('sfErr').hidden=false};
  im.src=(fresh?'foto-nuova.jpg?':'foto.jpg?')+Date.now();show('sfondo');scrollTo(0,0);
}
$('sfOther').onclick=()=>call('lookPhoto');
$('sfSave').onclick=()=>{const j=bg.canvas().toDataURL('image/jpeg',.92).split(',')[1];
  if(call('lookPhotoSave',j,JSON.stringify(bg.state()),bgNew)===false){$('sfErr').textContent='Non riesco a salvarlo. Controlla lo spazio libero sul telefono e riprova.';$('sfErr').hidden=false;return}back()};
$('turnsOn').onchange=e=>call('turns',e.target.checked);$('giroOpen').onclick=()=>card();
/* Switching it off throws the rides away: not with a single touch. */
$('giroOn').onchange=e=>{const n=((S.giro||{}).past||0)+((S.giro||{}).ready?1:0);if(e.target.checked||!n)return call('rideCard',e.target.checked);e.target.checked=true;$('giroCount').textContent=n===1?'il giro conservato':'i '+n+' giri conservati';$('giroSure').hidden=false};
$('giroNo').onclick=()=>{$('giroSure').hidden=true};$('giroYes').onclick=()=>{$('giroSure').hidden=true;call('rideCard',false)};
function card(){const g=S.giro||{};let id='ora';if(!g.ready)try{id=JSON.parse(call('giroRides')||'[]')[0].id}catch(_){return}if(page!=='giro'){if(page!=='home')home();show('giro')}Giro.open(id)}
$('helloOn').onchange=e=>call('hello',e.target.checked);$('helloNow').onclick=()=>call('helloNow');$('byeOn').onchange=e=>call('bye',e.target.checked);$('byeNow').onclick=()=>call('byeNow');
$('voiceOn').onchange=e=>call('voice',e.target.checked);for(const[id,end]of[['voiceA',false],['voiceB',true]])$(id).onclick=()=>{$('voiceA').disabled=$('voiceB').disabled=true;call('voiceNow',end);setTimeout(said,25000)};
function said(){$('voiceA').disabled=$('voiceB').disabled=false}

/* ---------- «Temi da scambiare» ---------- */
let arrived=false;
$('themeMine').onclick=()=>{if(Tema.make()){show('tema');scrollTo(0,0)}};$('themePick').onclick=()=>call('themePick');$('themeUndo').onclick=()=>call('themeUndo');$('themeKeep').onclick=()=>call('themeSettled');
function received(t){Tema.show(t);show('temain');scrollTo(0,0)}
$('rNo').onclick=()=>back();$('rUse').onclick=()=>{if(Tema.use()){home();setTimeout(()=>$('panelCard').scrollIntoView({block:'start',behavior:'smooth'}),350)}};
$('helloForm').onsubmit=e=>{e.preventDefault();call('helloName',$('helloName').value);$('helloName').blur()};
$('mirrorOn').onchange=e=>call('camMirror',e.target.checked);
function view(v){if(v==='aa'||v==='off')call('camera',v);else warned(()=>{if(call('camera',v)===false){want=v;show('dashcam')}})}
function openDvr(){
  const dv=S.dvr||{};$('dvrSsid').value=dv.ssid||'';$('dvrPwd').value='';$('dvrPwd').placeholder=dv.saved?'Già salvata':'';$('dvrErr').hidden=true;render();
  let near=[];try{near=JSON.parse(call('dvrNearby')||'[]')}catch(_){}
  const box=$('dvrNear');box.textContent='';near.slice(0,6).forEach(n=>{const b=document.createElement('button');b.type='button';b.className='chip';b.dataset.net=n;b.textContent=n;box.append(b)});
}
$('dvrEye').onclick=()=>{const p=$('dvrPwd'),on=p.type==='password';p.type=on?'text':'password';$('dvrEye').textContent=on?'Nascondi la password':'Mostra la password'};
$('dvrForm').onsubmit=e=>{
  e.preventDefault();const n=$('dvrSsid').value.trim(),p=$('dvrPwd').value,er=$('dvrErr');
  const bad=!n?'Scrivi il nome della rete o toccalo nell\'elenco.':p&&p.length<8?'La password di un Wi‑Fi ha almeno 8 caratteri.':!p&&S.dvr&&S.dvr.saved&&n===S.dvr.ssid?'È già salvata. Scrivi la password solo se è cambiata.':'';
  er.hidden=!bad;er.textContent=bad;if(bad)return;
  if(call('dvrSave',n,p)===false){er.hidden=false;er.textContent=p?'Non riesco a salvarla: controlla nome e password.':'Questa rete vuole la password: scrivila qui sopra.';if(!p)$('dvrPwd').focus();return}
  document.activeElement&&document.activeElement.blur();const w=want;want='';back();
  if(w==='clips')call('open','clips');else if(w)call('camera',w);
};
$('dvrForget').onclick=()=>{call('dvrForget');$('dvrSsid').value='';$('dvrPwd').value='';$('dvrPwd').placeholder=''};
$('camOn').onclick=()=>view('on');$('camOff').onclick=()=>call('camera','off');
$('takeOver').onclick=()=>call('dvrTakeOver');
$('bothRetry').onclick=()=>warned(()=>call('dvrRetry'));
$('testBtn').onclick=()=>call('micTest',String(!(S.mic&&S.mic.testing)));

window.TftApp={back,photo,said,theme:received,state(j){try{S=JSON.parse(j)}catch(_){return}render()},go:show};
try{S=JSON.parse(call('get')||'{}')}catch(_){}
render();
if(location.hash==='#avvio-prepara'){stack=['home'];page='home';show('prepara',false);stack=[]}
/* devices and permissions can change with the page open (intercom switched on, settings changed) */
setInterval(()=>{if(document.hidden)return;const j=call('get');if(j)window.TftApp.state(j)},3000);
})();
