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
  offer(){if(P.native&&!o.on)setTimeout(async()=>{if(await P.ask({title:'Tengo io il conto dei km?',text:'Scrivi una volta i km dello scooter: a ogni giro con il TFT collegato aggiungo quelli percorsi, e ti avviso a 500 km, a 100 km e quando ci arrivi.',ok:'Sì',cancel:'No'}))start()},420)}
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
  $('odoAsk').hidden=!o.ask}
function set(v,on){P.call('odoSet',v,String(on));if(v!=='-1')put(v);sync()}
/* Asks the number, then does [then]. */
function askKm(title,text,then){const w=document.createElement('form');w.innerHTML=`<h3>${title}</h3><p class="sb">${text}</p><label class="field"><span>Km segnati dallo scooter</span><input id="odoKm" type="number" inputmode="numeric" min="0" max="999999" step="1" required value="${has(P.store.get('gKm'))?P.store.get('gKm'):''}"></label><div class="btn-grid" style="margin-top:16px"><button class="btn ghost" type="button" id="odoNo">Annulla</button><button class="btn pri">Conferma</button></div>`;
  P.sheet.open(w);$('odoNo').onclick=()=>P.sheet.close();w.onsubmit=e=>{e.preventDefault();const v=$('odoKm').value;if(!has(v)){P.toast('Scrivi i km');return}P.sheet.close();then(String(Math.round(Number(v))))}}
function start(){askKm('Quanti km segna lo scooter?','Parto da qui e aggiungo i km dei prossimi giri.',v=>{set(v,true);P.call('odoPosition');P.toast('✓ Da ora i km li aggiorno io')})}
$('odoOn').onchange=e=>{if(e.target.checked){e.target.checked=false;start()}else{set(has(P.store.get('gKm'))?P.store.get('gKm'):'-1',false);P.toast('Km automatici spenti')}};
$('odoAlways').onclick=()=>P.call('odoPosition');
$('odoAsk').onclick=()=>askKm('Quanti km segna lo scooter?','Secondo il mio conto sono circa '+nice(P.store.get('gKm')||0)+'. Se hai fatto giri senza TFT saranno di più: scrivi il numero giusto e riparto da lì.',v=>{set(v,true);P.toast('✓ Km aggiornati')});
['home','garage','deadline'].forEach(p=>P.onShow(p,sync));window.addEventListener('pocket-saved',sync);window.addEventListener('pocket-garage',()=>{if(o.on&&(P.store.get('gKm')||'')!==(P.store.get('odoSeen')||''))sync()});
document.addEventListener('visibilitychange',()=>{if(!document.hidden)sync()});sync();
})();
