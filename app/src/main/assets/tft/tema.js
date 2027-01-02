// SPDX-License-Identifier: AGPL-3.0-or-later
// Plancia — «Temi da scambiare»: how «Solo strumenti» looks, as one picture for the group. Whoever gets it shares it to Plancia
// and has the same theme: colours, boxes and background are in the small code, the photo is in the picture itself.
window.Tema=(()=>{'use strict';
const N=window.TFT||null,$=id=>document.getElementById(id),call=(m,...a)=>{try{return N&&N[m]?N[m](...a.map(String)):null}catch(e){console.warn(m,e);return null}},json=(s,or)=>{try{return JSON.parse(s)||or}catch(_){return or}};
const {W,H,theme,over,ground}=Sfondo;
/* Where things go, 1080 points wide. The same numbers are in TftTheme.kt, which cuts the photo out again. */
const A={w:1080,tall:1350,short:868,x:40,top:121,pw:1000,ph:453,photo:833,qx:851,qy:626,qs:168};
let own=null,got=null;
const picture=src=>new Promise((ok,no)=>{const im=new Image();im.onload=()=>ok(im);im.onerror=no;im.src=src});
const fonts=()=>Promise.all(['italic 800 90px Barlow','700 20px Inter','600 20px Inter'].map(f=>document.fonts.load(f,'Aàè'))).catch(()=>{});
/* The TFT with this theme. */
function tft(t,back,img){const c=document.createElement('canvas');c.width=W;c.height=H;const x=c.getContext('2d');if(back==='foto'&&img)x.drawImage(img,0,0,W,H);else ground(x,t,back);over(x,t,back==='foto'&&img?[.55,.30]:back==='tinta'?null:[.62,.34]);return c}
const themeOf=(l,cells)=>({...theme(l.theme,l.frame,l.tint),cells});

/* ---------- to send ---------- */
function rows(c,t,font,room,max){c.font=font;const out=[];let row='';for(const w of t.split(/\s+/)){const m=row?row+' '+w:w;if(row&&c.measureText(m).width>room){out.push(row);row=w}else row=m}out.push(row);return out.slice(0,max)}
async function card(){
  if(!own)return;await fonts();const l=own.look,t=themeOf(l,own.cells),img=l.back==='foto'?await picture('sfondo.jpg?'+Date.now()).catch(()=>null):null;
  const cv=$('tCard'),c=cv.getContext('2d'),tall=!!img;cv.width=A.w;cv.height=tall?A.tall:A.short;
  const bg=t.light?'#e9ede5':Sfondo.deep(t);c.fillStyle=bg;c.fillRect(0,0,cv.width,cv.height);const put=(s,x,y,f,col,al='left')=>{c.font=f;c.fillStyle=col;c.textAlign=al;c.textBaseline='alphabetic';c.fillText(s,x,y)};
  put('PLANCIA',A.x,84,'italic 800 46px Barlow',t.accent);put('Tema per il TFT del Voge SR450X',A.x+A.pw,82,'600 24px Inter',t.muted,'right');
  c.save();c.beginPath();if(c.roundRect)c.roundRect(A.x,A.top,A.pw,A.ph,26);else c.rect(A.x,A.top,A.pw,A.ph);c.clip();c.imageSmoothingQuality='high';c.drawImage(tft(t,l.back,img),A.x,A.top,A.pw,A.ph);c.restore();
  const name=($('tName').value.trim()||$('tName').placeholder),by=$('tBy').value.trim();let z=92,r=rows(c,name,`italic 800 ${z}px Barlow`,770,9);while((r.length>2||r.some(q=>c.measureText(q).width>770))&&z>44){z-=6;r=rows(c,name,`italic 800 ${z}px Barlow`,770,9)}r=r.slice(0,2);
  const mid=A.top+A.ph+130,h=r.length*z*.92+(by?44:0);r.forEach((q,i)=>put(q,A.x-2,mid-h/2+z*.78+i*z*.92,`italic 800 ${z}px Barlow`,t.ink));if(by)put('di '+by,A.x,mid-h/2+r.length*z*.92+34,'600 28px Inter',t.muted);
  const q=own.qr||[],n=q.length;if(n){const k=A.qs/n,m=k*2.6;c.fillStyle='#fff';c.beginPath();if(c.roundRect)c.roundRect(A.qx-m,A.qy-m,A.qs+2*m,A.qs+2*m,12);else c.rect(A.qx-m,A.qy-m,A.qs+2*m,A.qs+2*m);c.fill();c.fillStyle='#000';q.forEach((row,y)=>[...row].forEach((d,x)=>{if(d==='#')c.fillRect(A.qx+x*k,A.qy+y*k,k+.5,k+.5)}))}
  if(tall)c.drawImage(img,A.x,A.photo,A.pw,A.ph);
  put('Condividi questa immagine con Plancia e il tema è tuo',A.w/2,cv.height-22,'600 23px Inter',t.muted,'center')}
function make(){own=json(call('themeOwn'),null);if(!own||!own.look)return false;if(!$('tBy').value)$('tBy').value=own.by||'';const n={plancia:'Verde Plancia',mare:'Aria di mare',corsa:'Rosso corsa',tramonto:'Ora del tramonto',giorno:'Pieno giorno',tuo:'Il mio colore'};$('tName').placeholder=n[own.look.theme]||'Il mio tema';$('tPhotoNote').hidden=own.look.back!=='foto';$('tSay').hidden=true;card();return true}
async function out(how){await card();let u='';try{u=$('tCard').toDataURL('image/jpeg',.94)}catch(e){console.warn(e)}if(u.length<2000)return;const ok=call('themeOut',u.split(',')[1],how);if(how==='save'){$('tSay').textContent=ok===false?'Non riesco a salvarlo. Controlla lo spazio libero sul telefono.':'Salvato nella galleria, album Plancia.';$('tSay').hidden=false}}

/* ---------- received ---------- */
async function show(t){got=t;await fonts();const img=t.back==='foto'?await picture('tema.jpg?'+Date.now()).catch(()=>null):null,c=$('rCard').getContext('2d');c.drawImage(tft(themeOf(t,t.cells),t.back,img),0,0);$('rLost').hidden=!t.lost;$('rErr').hidden=true}
function use(){if(!got)return false;if(call('themeUse',JSON.stringify(got))===false){$('rErr').hidden=false;return false}got=null;return true}

let wait=0;for(const id of['tName','tBy']){$(id).oninput=()=>{clearTimeout(wait);wait=setTimeout(card,300)};$(id).onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();e.target.blur()}}}
$('tSend').onclick=()=>out('send');$('tSave').onclick=()=>out('save');
return{make,show,use,A,card}})();
