/* ODOMETER — the scooter's kilometres that go on by themselves: what the rider wrote plus what the GPS counted with the TFT connected */
(()=>{'use strict';
const P=window.Pocket,$=id=>document.getElementById(id);let o={};
const has=v=>String(v??'').trim()!==''&&Number.isFinite(Number(v))&&Number(v)>=0;
const nice=v=>Number(v).toLocaleString('it-IT');
const MONTHS=['gennaio','febbraio','marzo','aprile','maggio','giugno','luglio','agosto','settembre','ottobre','novembre','dicembre'];
window.Odo={
  get on(){return!!o.on},
  /* «verso metà marzo»: only when the habit is known */
  forecast(target){
    const left=target-Number(P.store.get('gKm'));if(!o.on||!(o.perDay>0)||!(left>0))return'';
    const days=left/o.perDay;if(days>730)return'';const d=new Date();d.setDate(d.getDate()+Math.round(days));
    if(days<10)return'entro pochi giorni';const g=d.getDate();
    return'verso '+(g<=10?'inizio':g<=20?'metà':'fine')+' '+MONTHS[d.getMonth()]+(d.getFullYear()!==new Date().getFullYear()?' '+d.getFullYear():'')},
  offer(){if(P.native&&!o.on)setTimeout(async()=>{if(await P.ask({title:'Tengo io il conto dei km?',text:'Scrivi una volta i km dello scooter: a ogni giro con il TFT collegato aggiungo quelli percorsi, e ti avviso a 500 km, a 100 km e quando ci arrivi.',ok:'Sì',cancel:'No'}))wizard()},420)}
};
function put(v){P.store.set('gKm',v);P.store.set('odoSeen',v);window.dispatchEvent(new Event('pocket-km'))}
/* The Garage and the counter say the same number: the one written last by hand wins, otherwise the counter goes on. */
function sync(){
  if(!P.native)return;o=P.call('odo')||{};
  if(o.on){const cur=P.store.get('gKm')||'',seen=P.store.get('odoSeen')||'';
    if(cur!==seen){P.call('odoSet',has(cur)?cur:'-1','true');P.store.set('odoSeen',cur);o=P.call('odo')||{};window.dispatchEvent(new Event('pocket-km'))}
    else if(o.km>=0&&String(o.km)!==cur)put(String(o.km))}
  render()}
function render(){
  $('odoRow').hidden=!P.native;$('odoOn').checked=!!o.on;
  const need=o.on&&!o.always;$('odoAlways').hidden=!need;
  $('odoText').textContent=!o.on?'Aggiunge i km dei giri con il TFT collegato, con il GPS.':need?'Per contare con il telefono in tasca serve la posizione «Sempre». Il percorso non viene registrato.':'Conta i giri con il TFT collegato. Ogni tanto confronta il numero con quello dello scooter.';
  $('odoAsk').hidden=!o.ask;
  const km=P.store.get('gKm'),to=P.store.get('gNext'),set=o.on&&has(km)&&has(to),left=Number(to)-Number(km);$('odoCard').hidden=!P.native;$('odoPos').hidden=!(set&&need);$('odoStats').hidden=!set;$('odoSet').textContent=set?'Modifica':"Imposta l'avviso";$('odoSet').className='btn block '+(set?'soft':'pri');
  $('odoState').textContent=!set?'Scrivi quanti km segna lo scooter e a quanti va fatto il tagliando: al resto pensa Plancia.':need?'Attivo. Per contare con il telefono in tasca serve la posizione «Sempre». Il percorso non viene registrato.':left<=0?'Chilometri raggiunti: prenota il tagliando.':(f=>f?'Al ritmo di adesso ci arrivi '+f+'.':'Ti avviso a 500 km, a 100 km e quando ci arrivi.')(window.Odo.forecast(Number(to)));
  if(set){$('odoNow').textContent=nice(km);$('odoNext').textContent=nice(to);$('odoLeft').textContent=nice(Math.max(0,left))}}
function set(v,on){P.call('odoSet',v,String(on));if(v!=='-1')put(v);sync()}
/* Asks the number, then does [then]. */
function askKm(title,text,then){const w=document.createElement('form');w.innerHTML=`<h3>${title}</h3><p class="sb">${text}</p><label class="field"><span>Km segnati dallo scooter</span><input id="odoKm" type="number" inputmode="numeric" min="0" max="999999" step="1" required value="${has(P.store.get('gKm'))?P.store.get('gKm'):''}"></label><div class="btn-grid" style="margin-top:16px"><button class="btn ghost" type="button" id="odoNo">Annulla</button><button class="btn pri">Conferma</button></div>`;
  P.sheet.open(w);$('odoNo').onclick=()=>P.sheet.close();w.onsubmit=e=>{e.preventDefault();const v=$('odoKm').value;if(!has(v)){P.toast('Scrivi i km');return}P.sheet.close();then(String(Math.round(Number(v))))}}
/* Everything in one place: what the scooter shows now, when the service is due, and from here on Plancia counts. */
function wizard(){const g=k=>has(P.store.get(k))?P.store.get(k):'';const w=document.createElement('form');
  w.innerHTML=`<h3>Tagliando in base ai km</h3><p class="sb">A ogni giro con il TFT collegato aggiungo i km percorsi. Ti avviso a 500 km, a 100 km e quando ci arrivi.</p><label class="field"><span>Km che segna adesso lo scooter</span><input id="odoKm" type="number" inputmode="numeric" min="0" max="999999" step="1" required placeholder="Es. 5200" value="${g('gKm')}"></label><label class="field" style="margin-top:12px"><span>Prossimo tagliando a km</span><input id="odoTo" type="number" inputmode="numeric" min="1" max="999999" step="1" required placeholder="Es. 6000" value="${g('gNext')}"></label><div class="btn-grid" style="margin-top:16px"><button class="btn ghost" type="button" id="odoNo">Annulla</button><button class="btn pri">Attiva</button></div>`;
  P.sheet.open(w);$('odoNo').onclick=()=>P.sheet.close();
  w.onsubmit=e=>{e.preventDefault();const a=$('odoKm').value,b=$('odoTo').value;if(!has(a)||!has(b)){P.toast('Scrivi tutti e due i numeri');return}
    if(Number(b)<=Number(a)){P.toast('Il tagliando deve essere a più km di quelli attuali');return}
    P.sheet.close();const to=String(Math.round(Number(b)));P.store.set('gNext',to);$('gNext').value=to;window.Deadline?.fromGarage(to);set(String(Math.round(Number(a))),true);P.call('odoPosition');P.toast('✓ Avviso del tagliando attivo')}}
$('odoSet').onclick=wizard;$('odoPos').onclick=()=>P.call('odoPosition');
function start(){askKm('Quanti km segna lo scooter?','Parto da qui e aggiungo i km dei prossimi giri.',v=>{set(v,true);P.call('odoPosition');P.toast('✓ Da ora i km li aggiorno io')})}
$('odoOn').onchange=e=>{if(e.target.checked){e.target.checked=false;start()}else{set(has(P.store.get('gKm'))?P.store.get('gKm'):'-1',false);P.toast('Km automatici spenti')}};
$('odoAlways').onclick=()=>P.call('odoPosition');
$('odoAsk').onclick=()=>askKm('Quanti km segna lo scooter?','Secondo il mio conto sono circa '+nice(P.store.get('gKm')||0)+'. Se hai fatto giri senza TFT saranno di più: scrivi il numero giusto e riparto da lì.',v=>{set(v,true);P.toast('✓ Km aggiornati')});
['home','garage','deadline'].forEach(p=>P.onShow(p,sync));window.addEventListener('pocket-km',render);window.addEventListener('pocket-saved',()=>{sync();if(!o.on&&has(P.store.get('gKm'))&&Number(P.store.get('gNext'))>0&&!P.store.get('odoOffered')){P.store.set('odoOffered','1');Odo.offer()}});window.addEventListener('pocket-garage',()=>{if(o.on&&(P.store.get('gKm')||'')!==(P.store.get('odoSeen')||''))sync()});
document.addEventListener('visibilitychange',()=>{if(!document.hidden)sync()});sync();
})();
