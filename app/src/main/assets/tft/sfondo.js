// SPDX-License-Identifier: AGPL-3.0-or-later
// Plancia — «Il tuo sfondo»: any photo cut to the shape of the SR450X's TFT, behind «Solo strumenti».
// Used by the app (tft.js) and by the page outside it (sfondi/). Nothing leaves the device: it is all drawn here.
window.Sfondo=(()=>{'use strict';
const W=1024,H=464;                                             // the free part of the TFT, in its own pixels
const clamp=(v,a,b)=>Math.max(a,Math.min(b,v)),paper=(w,h)=>{const c=document.createElement('canvas');c.width=Math.max(1,Math.round(w));c.height=Math.max(1,Math.round(h));return c};
const rgba=(hex,a)=>{const n=parseInt(hex.slice(1),16);return`rgba(${n>>16},${n>>8&255},${n&255},${a})`};
const TONES=[['naturale','Naturale'],['vivace','Vivace'],['bianconero','Bianco e nero'],['tramonto','Tramonto'],['notte','Notte'],['plancia','Tinta Plancia']];
const START={zoom:-1,x:0,y:0,turn:0,light:0,blur:0,tone:'naturale'};

/* ---------- the photo ---------- */
/* Large photos are kept at a size a phone can move under a finger. */
function soften(img){const w=img.naturalWidth||img.width,h=img.naturalHeight||img.height,k=Math.min(1,2600/Math.max(w,h)),c=paper(w*k,h*k);const x=c.getContext('2d');x.imageSmoothingQuality='high';x.drawImage(img,0,0,c.width,c.height);return c}
function turned(c,t){if(!t)return c;const o=paper(t%2?c.height:c.width,t%2?c.width:c.height),x=o.getContext('2d');x.translate(o.width/2,o.height/2);x.rotate(t*Math.PI/2);x.drawImage(c,-c.width/2,-c.height/2);return o}
/* Out of focus: made small in steps, then large again. */
function blurred(src,amount){if(amount<=0)return src;let c=src,w=src.width,h=src.height;const to=Math.max(14,Math.round(W/(1+amount)));while(w/2>to){w/=2;h/=2;const n=paper(w,h),x=n.getContext('2d');x.imageSmoothingQuality='high';x.drawImage(c,0,0,n.width,n.height);c=n}
  const s=paper(to,to*src.height/src.width),y=s.getContext('2d');y.imageSmoothingQuality='high';y.drawImage(c,0,0,s.width,s.height);c=s;w=s.width;h=s.height;
  while(w*2<src.width){w*=2;h*=2;const n=paper(w,h),x=n.getContext('2d');x.imageSmoothingQuality='high';x.drawImage(c,0,0,n.width,n.height);c=n}
  const o=paper(src.width,src.height),z=o.getContext('2d');z.imageSmoothingQuality='high';z.drawImage(c,0,0,o.width,o.height);return o}

/* ---------- where it goes ---------- */
const sizes=p=>({all:Math.min(W/p.width,H/p.height),full:Math.max(W/p.width,H/p.height)});
function place(p,s){const k=s.zoom,w=p.width*k,h=p.height*k,rx=Math.abs(W-w)/2,ry=Math.abs(H-h)/2;s.x=clamp(s.x,-rx,rx);s.y=clamp(s.y,-ry,ry);return[(W-w)/2+s.x,(H-h)/2+s.y,w,h]}
/* The photo on the TFT's sheet. Where it doesn't reach, its own colours out of focus carry on to the edge. */
function paint(c,p,s,accent){
  const[x,y,w,h]=place(p,s),whole=w>=W-1&&h>=H-1;c.save();c.imageSmoothingQuality='high';c.fillStyle='#000';c.fillRect(0,0,W,H);
  const o=paper(W,H),q=o.getContext('2d');q.imageSmoothingQuality='high';q.drawImage(p,x,y,w,h);
  if(!whole){
    const back=paper(W/4,H/4),b=back.getContext('2d'),k=Math.max(back.width/p.width,back.height/p.height)*1.15;b.drawImage(p,(back.width-p.width*k)/2,(back.height-p.height*k)/2,p.width*k,p.height*k);
    c.drawImage(blurred(back,46),0,0,W,H);c.fillStyle='rgba(0,0,0,.30)';c.fillRect(0,0,W,H);
    q.globalCompositeOperation='destination-in';const soft=(x0,y0,x1,y1)=>{const g=q.createLinearGradient(x0,y0,x1,y1);g.addColorStop(0,'rgba(0,0,0,0)');g.addColorStop(.5,'rgba(0,0,0,.5)');g.addColorStop(1,'#000');q.fillStyle=g;q.fillRect(0,0,W,H)},e=Math.min(80,w*.16),f=Math.min(60,h*.16);
    if(x>1)soft(x,0,x+e,0);if(x+w<W-1)soft(x+w,0,x+w-e,0);if(y>1)soft(0,y,0,y+f);if(y+h<H-1)soft(0,y+h,0,y+h-f);
  }
  c.drawImage(o,0,0);
  if(s.blur>0){const t=paper(W,H);t.getContext('2d').drawImage(c.canvas,0,0,c.canvas.width,c.canvas.height,0,0,W,H);c.drawImage(blurred(t,s.blur),0,0,W,H)}
  const all=(mode,fill,a=1)=>{c.globalCompositeOperation=mode;c.globalAlpha=a;c.fillStyle=fill;c.fillRect(0,0,W,H);c.globalAlpha=1;c.globalCompositeOperation='source-over'},down=(...st)=>{const g=c.createLinearGradient(0,0,0,H);st.forEach((v,i)=>g.addColorStop(i/(st.length-1),v));return g};
  if(s.tone==='vivace'){const t=paper(W,H);t.getContext('2d').drawImage(c.canvas,0,0,c.canvas.width,c.canvas.height,0,0,W,H);c.globalCompositeOperation='overlay';c.globalAlpha=.55;c.drawImage(t,0,0);c.globalAlpha=1;c.globalCompositeOperation='source-over';all('soft-light','#fff',.18)}
  if(s.tone==='bianconero'){all('saturation','#808080');all('soft-light','#000',.18)}
  if(s.tone==='tramonto'){all('soft-light',down('#5b2a7a','#ff7a3c','#ffb340'),.85);all('multiply',down('#8c7fb4','#ffd9b0','#ffc98a'),.55)}
  if(s.tone==='notte'){all('saturation','#808080',.45);all('multiply',down('#1c2c66','#41589c','#2a3a70'),.86)}
  if(s.tone==='plancia'){all('saturation','#808080');all('color',accent,.62);all('multiply',accent,.22)}
  if(s.light<0)all('source-over','#000',-s.light*.0078);if(s.light>0){all('soft-light','#fff',s.light*.009);all('screen','#fff',s.light*.0022)}
  c.restore()}

/* ---------- what Plancia draws over it: the same shapes and places as TftScenes.kt ---------- */
function over(c,t){
  const big=s=>`italic 800 ${s}px Barlow,"Barlow Condensed","Arial Narrow",sans-serif`,txt=s=>`700 ${s}px Inter,system-ui,sans-serif`,put=(v,x,y,f,col,al='left')=>{c.font=f;c.fillStyle=col;c.textAlign=al;c.textBaseline='alphabetic';c.fillText(v,x,y)};
  const dark=t.light?'#ffffff':'#000000',g=c.createRadialGradient(512,210,0,512,210,620);g.addColorStop(0,rgba(dark,.55));g.addColorStop(1,rgba(dark,.30));c.fillStyle=g;c.fillRect(0,0,W,H);
  const a0=150*Math.PI/180,sw=240*Math.PI/180;c.lineWidth=22;c.lineCap='butt';c.strokeStyle=t.track;c.beginPath();c.arc(512,236,186,a0,a0+sw);c.stroke();c.strokeStyle=t.accent;c.beginPath();c.arc(512,236,186,a0,a0+sw*72/160);c.stroke();
  c.lineWidth=3;c.strokeStyle=t.light?t.tile:'#0b0b0b';for(let i=0;i<9;i++){const a=(150+30*i)*Math.PI/180;c.beginPath();c.moveTo(512+Math.cos(a)*174,236+Math.sin(a)*174);c.lineTo(512+Math.cos(a)*198,236+Math.sin(a)*198);c.stroke()}
  put('72',508,301,big(210),t.ink,'center');put('KM/H',512,347,txt(24),t.accent,'center');put('DAL GPS',512,372,txt(16),t.ink,'center');
  [['ORA','15:30',t.ink,''],['KM PARZIALI','48,6',t.accent,'km'],['PIEGA DESTRA','21°',t.ink,''],['FUORI','18°',t.ink,'']].forEach(([n,v,col,u],i)=>{const x=i%2?744:18,y=i<2?60:252,w=262,h=150,k=16;
    const shape=()=>{c.beginPath();if(t.frame==='tecnico'){c.moveTo(x+k,y+1);c.lineTo(x+w-1,y+1);c.lineTo(x+w-1,y+h-k);c.lineTo(x+w-k,y+h-1);c.lineTo(x+1,y+h-1);c.lineTo(x+1,y+k);c.closePath()}else if(t.frame==='tondo'&&c.roundRect)c.roundRect(x+1,y+1,w-2,h-2,18);else c.rect(x,y,w,h)};
    c.fillStyle=rgba(t.tile,.8);shape();c.fill();
    if(t.frame==='linea'){c.fillStyle=t.accent;c.fillRect(x,y,w,3)}else{c.lineWidth=2;c.strokeStyle=t.rule;shape();c.stroke()}
    if(t.frame==='tecnico'){c.lineWidth=4;c.strokeStyle=t.accent;c.beginPath();c.moveTo(x+2,y+h*.41);c.lineTo(x+2,y+k);c.lineTo(x+k,y+2);c.lineTo(x+w*.24,y+2);c.stroke();c.strokeStyle=rgba(t.accent,.55);c.beginPath();c.moveTo(x+w-2,y+h*.66);c.lineTo(x+w-2,y+h-k);c.lineTo(x+w-k,y+h-2);c.lineTo(x+w*.82,y+h-2);c.stroke()}
    put(n,x+24,y+36,txt(18),t.muted);c.font=big(92);const vw=c.measureText(v).width;c.font=big(42);const uw=u?c.measureText(u).width+9:0;put(v,x+131-(vw+uw)/2,y+124,big(92),col);if(u)put(u,x+131-(vw+uw)/2+vw+9,y+124,big(42),t.muted)})}

/* Plancia's own colours, as in TftLook.kt. */
const THEMES={plancia:['#C4F03B','#131B17','#2C3A30','#FFFFFF','#AABAB0','#263029'],mare:['#3CD3F2','#0B1E2B','#1F4257','#FFFFFF','#A3BECD'],corsa:['#FF5545','#1E1111','#4E2826','#FFFFFF','#CDB4B1'],tramonto:['#FFB340','#21180E','#4D3A20','#FFFFFF','#D2C1A8'],giorno:['#1B7F3B','#FFFFFF','#BCC7BB','#0E1512','#4C5A52']};
/* The rider's own colour: its shades, as TftLook.own makes them. */
function shades(hex){const n=parseInt(hex.slice(1),16),r=(n>>16)/255,g=(n>>8&255)/255,b=(n&255)/255,mx=Math.max(r,g,b),d=mx-Math.min(r,g,b),s=mx?d/mx:0,h=!d?0:mx===r?((g-b)/d+6)%6:mx===g?(b-r)/d+2:(r-g)/d+4;
  const at=(sat,v)=>'#'+[5,3,1].map(k=>{const q=(k+h)%6;return Math.round(255*(v-v*sat*s*Math.max(0,Math.min(q,4-q,1)))).toString(16).padStart(2,'0')}).join('');return[hex,at(.58,.145),at(.55,.31),'#FFFFFF',at(.18,.79)]}
function theme(id,frame='tecnico',tint){const[accent,tile,rule,ink,muted,track]=THEMES[id]||shades(tint||'#4DA3FF');return{accent,tile,rule,ink,muted,track:track||rule,frame,light:id==='giorno'}}

/* ---------- the editor ---------- */
const I=(d,o='')=>`<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"${o}><path d="${d}"/></svg>`;
function editor(box,opt={}){
  let raw=null,pic=null,s={...START},t=opt.theme||theme('plancia'),show=true,due=0,small=0;
  box.classList.add('sf');box.innerHTML=`<div class="sf-stage"><canvas width="${W}" height="${H}" tabindex="0" role="img" aria-label="Anteprima dello sfondo sul TFT. Sposta la foto con le frecce."></canvas></div>
  <p class="sf-hint">Sposta la foto con un dito, ingrandiscila con due.</p>
  <div class="sf-row"><button type="button" data-do="full">Riempi</button><button type="button" data-do="all">Tutta la foto</button><button type="button" data-do="turn">${I('M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7')}Gira</button></div>
  <label class="sf-range"><span>Ingrandimento</span><input type="range" id="sfZoom" min="0" max="100" step="1"></label>
  <label class="sf-range"><span>Luce</span><input type="range" id="sfLight" min="-100" max="100" step="5"></label>
  <label class="sf-range"><span>Sfocatura</span><input type="range" id="sfBlur" min="0" max="24" step="1"></label>
  <p class="sf-h">Effetto</p><div class="sf-tones">${TONES.map(([id,n])=>`<button type="button" data-tone="${id}"><canvas width="216" height="98"></canvas><span>${n}</span></button>`).join('')}</div>
  <label class="sf-show"><input type="checkbox" id="sfOver" checked><span>Mostra gli strumenti sopra</span></label>`;
  const q=x=>box.querySelector(x),cv=q('.sf-stage canvas'),c=cv.getContext('2d'),zoom=q('#sfZoom'),light=q('#sfLight'),blur=q('#sfBlur'),tones=[...box.querySelectorAll('[data-tone]')];
  const lim=()=>{const z=sizes(pic);return{lo:z.all,full:z.full,hi:z.full*4}};
  const toZoom=v=>{const l=lim();return l.lo*Math.pow(l.hi/l.lo,v/100)},toBar=z=>{const l=lim();return 100*Math.log(z/l.lo)/Math.log(l.hi/l.lo)};
  function draw(){due=0;if(!pic)return;paint(c,pic,s,t.accent);if(show)over(c,t);const l=lim();zoom.value=toBar(s.zoom);light.value=s.light;blur.value=s.blur;
    q('[data-do=full]').classList.toggle('on',Math.abs(s.zoom/l.full-1)<.004);q('[data-do=all]').classList.toggle('on',Math.abs(s.zoom/l.lo-1)<.004&&l.full/l.lo>1.004);tones.forEach(b=>{const on=b.dataset.tone===s.tone;b.classList.toggle('on',on);b.setAttribute('aria-pressed',on)});
    clearTimeout(small);small=setTimeout(thumbs,160)}
  function thumbs(){if(!pic)return;const o=paper(W,H),x=o.getContext('2d');for(const b of tones){paint(x,pic,{...s,tone:b.dataset.tone},t.accent);const k=b.firstElementChild.getContext('2d');k.imageSmoothingQuality='high';k.drawImage(o,0,0,216,98)}}
  const redraw=()=>{if(!due)due=requestAnimationFrame(draw)},changed=()=>{redraw();opt.onchange?.({...s})};
  function zoomTo(z,px=W/2,py=H/2){const l=lim();z=clamp(z,l.lo,l.hi);const k=z/s.zoom,cx=W/2+s.x,cy=H/2+s.y;s.x=px-(px-cx)*k-W/2;s.y=py-(py-cy)*k-H/2;s.zoom=z}
  function load(img,keep){raw=soften(img);s={...START,...(keep||{})};pic=turned(raw,s.turn);const l=lim();s.zoom=s.zoom>0?clamp(s.zoom,l.lo,l.hi):l.full;redraw()}

  /* fingers and mouse */
  const on=new Map();let was=null;const at=e=>{const r=cv.getBoundingClientRect();return[(e.clientX-r.left)*W/r.width,(e.clientY-r.top)*H/r.height]};
  const mid=()=>{const p=[...on.values()];return p.length>1?{x:(p[0][0]+p[1][0])/2,y:(p[0][1]+p[1][1])/2,d:Math.hypot(p[0][0]-p[1][0],p[0][1]-p[1][1])}:{x:p[0][0],y:p[0][1],d:0}};
  cv.onpointerdown=e=>{if(!pic)return;try{cv.setPointerCapture(e.pointerId)}catch(_){}on.set(e.pointerId,at(e));was=mid()};
  cv.onpointermove=e=>{if(!on.has(e.pointerId)||!pic)return;on.set(e.pointerId,at(e));const n=mid();if(was.d&&n.d)zoomTo(s.zoom*n.d/was.d,n.x,n.y);s.x+=n.x-was.x;s.y+=n.y-was.y;was=n;changed()};
  cv.onpointerup=cv.onpointercancel=e=>{on.delete(e.pointerId);was=on.size?mid():null};
  cv.addEventListener('wheel',e=>{if(!pic)return;e.preventDefault();zoomTo(s.zoom*Math.exp(-e.deltaY*.0015),...at(e));changed()},{passive:false});
  cv.onkeydown=e=>{const d={ArrowLeft:[-12,0],ArrowRight:[12,0],ArrowUp:[0,-12],ArrowDown:[0,12]}[e.key];if(!d||!pic)return;e.preventDefault();s.x+=d[0];s.y+=d[1];changed()};
  zoom.oninput=()=>{if(pic){zoomTo(toZoom(+zoom.value));changed()}};light.oninput=()=>{s.light=+light.value;changed()};blur.oninput=()=>{s.blur=+blur.value;changed()};
  tones.forEach(b=>b.onclick=()=>{s.tone=b.dataset.tone;changed()});q('#sfOver').onchange=e=>{show=e.target.checked;redraw()};
  q('[data-do=full]').onclick=()=>{if(pic){const l=lim();s.zoom=l.full;s.x=s.y=0;changed()}};q('[data-do=all]').onclick=()=>{if(pic){const l=lim();s.zoom=l.lo;s.x=s.y=0;changed()}};
  q('[data-do=turn]').onclick=()=>{if(!raw)return;s.turn=(s.turn+1)%4;pic=turned(raw,s.turn);s.zoom=sizes(pic).full;s.x=s.y=0;changed()};
  document.fonts?.load&&Promise.all([document.fonts.load('italic 800 90px Barlow','72'),document.fonts.load('700 18px Inter','ORA')]).then(redraw,()=>{});
  return{load,theme(n){t=n;redraw()},state:()=>({...s}),redraw,
    /* the finished background, without the instruments: Plancia draws them */
    canvas(){const o=paper(W,H);if(pic)paint(o.getContext('2d'),pic,{...s},t.accent);return o}}}
return{W,H,editor,theme,THEMES}})();
