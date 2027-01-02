// SPDX-License-Identifier: AGPL-3.0-or-later
// Plancia — the page of «Cartolina del giro». The rides come from RideCard.kt, the map's sheets from RideMap.kt, the drawing is cartolina.js.
window.Giro=(()=>{'use strict';
const N=window.TFT||null,$=id=>document.getElementById(id),$$=q=>[...document.querySelectorAll(q)];
const call=(m,...a)=>{try{return N&&N[m]?N[m](...a.map(String)):null}catch(e){console.warn(m,e);return null}};
const json=(s,or)=>{try{return JSON.parse(s)||or}catch(_){return or}};
let R=null,O={},P=[],ask=0,asked=[],lost=false,later=0,res=null,fonts=null;const sheets=new Map();
const START={look:'notte',format:'post',stops:true,hide:true,title:'',note:''};

const say=(t,retry)=>{$('gSay').textContent=t;$('gSay').hidden=!t;$('gAgain').hidden=!retry};
function paint(){if(!R)return;res=Cartolina.draw($('gCard'),R,sheets,O,P);$('gTitle').placeholder=res.auto||'';if(res.map&&res.auto&&res.auto!==O.auto){O.auto=res.auto;keep(false);list()}}
function keep(mine){if(!R)return;clearTimeout(later);later=0;call('giroEdit',R.id,JSON.stringify(O),!!mine)}
const changed=()=>{clearTimeout(later);later=setTimeout(()=>keep(true),400);render()};

async function render(){
  if(!R)return;await(fonts=fonts||Promise.all(['italic 800 90px Barlow','italic 700 32px Barlow','700 20px Inter','600 20px Inter','400 20px Inter'].map(f=>document.fonts.load(f,'Aàè')))).catch(()=>{});
  if(R.pts.length<20){paint();say('Di questo giro non c\'è il percorso: la cartolina era spenta, o i chilometri sono ancora troppo pochi.');return}
  const need=Cartolina.needs(R,O,P.length).filter(k=>!sheets.has(k));paint();
  if(!need.length){say(res.line?'':'Il giro è troppo corto per nascondere casa: spegni «Nascondi casa» per vederlo sulla mappa.');return}
  if(need.every(k=>asked.includes(k)))return;                       // on their way
  asked=need;say('Scarico la mappa del giro…');call('giroTiles',++ask,JSON.stringify(need))}

/* The map's sheets have come, or as many as could. */
async function arrived(n,missing){
  if(n!==ask||!R)return;const want=asked,id=R.id;asked=[];
  await Promise.all(want.map(async k=>{if(sheets.has(k))return;try{const a=await fetch('mappa/'+k);if(!a.ok)return;const b=await a.arrayBuffer();sheets.set(k,b.byteLength?Cartolina.sheet(b):{})}catch(e){console.warn('sheet',k,e)}}));
  if(!R||R.id!==id)return;while(sheets.size>90)sheets.delete(sheets.keys().next().value);
  paint();lost=Cartolina.needs(R,O,P.length).some(k=>!sheets.has(k));
  say(!lost?'':res.map?'Una parte della mappa non è arrivata.':'La mappa arriva da Internet, e adesso non riesco a prenderla.',lost)}

async function load(){
  P=[];const shots=R.shots||[],id=R.id;for(let i=0;i<shots.length;i++){const im=new Image();im.src=`giro/${id}-${i+1}.jpg?${Date.now()}`;try{await im.decode();P.push({img:im,at:shots[i]})}catch(_){}}
  if(!R||R.id!==id)return;$('gNoPhotos').hidden=!P.length;$('gPhotos').textContent=P.length?'Cambia foto':'Aggiungi foto';render()}

function open(id){
  keepNow();R=json(call('giro',id||'ora'),null);if(!R||!R.pts){R=null;return}
  O={...START,...(json(call('giroStyle'),{})),...(R.edit||{})};asked=[];
  $('gTitle').value=O.title||'';$('gNote').value=O.note||'';$('gStops').checked=O.stops!==false;$('gHide').checked=O.hide!==false;$('gDelete').hidden=R.id==='ora';segs();list();load();scrollTo(0,0)}
const keepNow=()=>{if(later)keep(true)};
function segs(){$$('#gLook button').forEach(b=>b.classList.toggle('on',b.dataset.v===O.look));$$('#gFormat button').forEach(b=>b.classList.toggle('on',b.dataset.v===O.format))}
function list(){
  const all=json(call('giroRides'),[]),box=$('gList');box.textContent='';$('gRides').hidden=all.length<2&&!(all[0]&&R&&all[0].id!==R.id);
  for(const r of all){const b=document.createElement('button'),t=document.createElement('b'),s=document.createElement('small');b.type='button';b.className='giror'+(R&&r.id===R.id?' on':'');
    t.textContent=r.title||(r.id==='ora'?'L\'ultimo giro':'Giro del '+new Date(r.at).toLocaleDateString('it-IT',{day:'numeric',month:'long'}));s.textContent=new Date(r.at).toLocaleDateString('it-IT',{weekday:'short',day:'numeric',month:'short',year:'numeric'})+' · '+r.km+' km';b.append(t,s);b.onclick=()=>{if(!R||R.id!==r.id)open(r.id)};box.append(b)}}

/* out of the app */
function out(how){
  if(!R)return;let u='';try{u=$('gCard').toDataURL('image/jpeg',.94)}catch(e){console.warn(e)}if(u.length<2000)return say('Non riesco a creare l\'immagine.');
  keep(true);const ok=call('giroOut',u.split(',')[1],how);if(how==='save')say(ok===false?'Non riesco a salvarla. Controlla lo spazio libero sul telefono.':'Salvata nella galleria, album Plancia.')}

const fill=(id,o,k)=>{for(const[v,n]of Object.entries(o)){const b=document.createElement('button');b.type='button';b.dataset.v=v;b.textContent=n;b.onclick=()=>{O[k]=v;call('giroSetStyle',JSON.stringify({look:O.look,format:O.format}));segs();changed()};$(id).append(b)}};
fill('gLook',Cartolina.NAMES,'look');fill('gFormat',{post:'Post',storia:'Storia'},'format');
let typing=0;const typed=(id,k)=>$(id).oninput=e=>{O[k]=e.target.value;clearTimeout(typing);typing=setTimeout(changed,350)};typed('gTitle','title');typed('gNote','note');
for(const id of['gTitle','gNote'])$(id).onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();e.target.blur()}};
$('gStops').onchange=e=>{O.stops=e.target.checked;changed()};$('gHide').onchange=e=>{O.hide=e.target.checked;changed()};
$('gPhotos').onclick=()=>{if(R){keepNow();call('giroPhotos',R.id)}};$('gNoPhotos').onclick=()=>{if(R){call('giroNoPhotos',R.id);R.shots=[];load()}};
$('gSend').onclick=()=>out('send');$('gSave').onclick=()=>out('save');$('gAgain').onclick=()=>{asked=[];render()};
let sure=0;$('gDelete').onclick=()=>{if(!R)return;if(!sure){$('gDelete').textContent='Tocca ancora per cancellarlo';sure=setTimeout(()=>{sure=0;$('gDelete').textContent='Cancella questo giro'},4000);return}
  clearTimeout(sure);sure=0;$('gDelete').textContent='Cancella questo giro';clearTimeout(later);later=0;call('giroDelete',R.id);R=null;const all=json(call('giroRides'),[]);if(all.length)open(all[0].id);else window.TftApp.back()};
return{open,sheets:arrived,leave:keepNow,photos(){if(!R)return;const d=json(call('giro',R.id),null);if(d&&d.pts){R.shots=d.shots;load();list()}}}})();
