/* PLANCIA 4 — Android Auto on the TFT: its state in Home, Strumenti and Dashcam, and who may use the dashcam */
(()=>{'use strict';
const P=window.Pocket,$=id=>document.getElementById(id);
const read=()=>{const s=P.call('tftState');return s&&typeof s==='object'?s:null};
const VIEW={aa:'Android Auto',front:'dashcam anteriore',rear:'dashcam posteriore',both:'tutte e due le telecamere','inset-front':'mappa e dashcam anteriore','inset-rear':'mappa e dashcam posteriore'};
let last='';
function render(){
  const s=read();if(!s)return;const key=JSON.stringify(s);if(key===last)return;last=key;
  document.querySelectorAll('[data-tft-only],#tftHome').forEach(e=>e.hidden=false);
  const on=VIEW[s.cam]||'dashcam',pill=$('tftState');
  pill.className='tftst '+(s.live?'on':s.busy?'busy':'');pill.hidden=!s.live&&!s.busy;
  pill.lastElementChild.textContent=s.live?'Collegato':'Collegamento…';
  $('tftText').textContent=s.live?'Ora vedi: '+on+'.':s.busy?'Aspetto il TFT dello scooter.':s.saved?'Mappe, «Ehi Google» e dashcam sullo schermo dello scooter.':'Si prepara una volta sola: poi basta un tocco.';
  $('tftCta').textContent=s.live?'Cambia vista':s.busy?'Segui':s.saved?'Collega':'Prepara';
  $('tftRow').textContent=s.live?'Collegato · '+on:s.busy?'Collegamento in corso…':'Mappe, «Ehi Google» e dashcam';
  $('dcTftText').textContent=s.usesCam?'Adesso la dashcam è sul TFT: '+on+'.':s.live?'Il TFT è collegato: puoi attivare la dashcam accanto alla mappa.':'Guarda le telecamere sullo schermo dello scooter, anche accanto alla mappa.';
  (P.hooks.tft||[]).forEach(f=>f(s));
}
document.addEventListener('click',e=>{if(e.target.closest('[data-tft]')){e.preventDefault();P.call('tftOpen')}});
/* The dashcam feeds one screen at a time: ask before taking it away from the TFT. */
async function freeCam(){
  if(window.ProofUI?.busy()){P.toast('Sto salvando la prova: aspetta che finisca.');return false}
  if(window.FilmUI?.busy()){P.toast('Sto preparando il film: aspetta che finisca.');return false}
  const s=read();if(!s||!s.usesCam)return true;
  if(!await P.ask({title:'La dashcam è sul TFT',text:'Manda le immagini a uno schermo alla volta. La tolgo dal TFT e la uso qui? Sul TFT resta Android Auto.',ok:'Usala qui',cancel:'Lasciala sul TFT'}))return false;
  P.call('tftReleaseCam');P.toast('Libero la dashcam…',3200);await new Promise(r=>setTimeout(r,3500));render();return true;
}
window.TftUI={state:read,freeCam};
if(P.native&&window.VogeNative.tftState){render();setInterval(()=>{if(!document.hidden)render()},1500);document.addEventListener('visibilitychange',()=>{if(!document.hidden)render()})}
})();
