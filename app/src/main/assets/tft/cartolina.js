// SPDX-License-Identifier: AGPL-3.0-or-later
// Plancia — «Cartolina del giro»: the ride on a real map, with the towns it went through, the stops, the heights and the photos.
// Everything is drawn here, on the phone. The map's sheets are OpenStreetMap data in the OpenMapTiles schema, served by OpenFreeMap.
window.Cartolina=(()=>{'use strict';
const TAU=Math.PI*2,clamp=(v,a,b)=>Math.max(a,Math.min(b,v)),hyp=Math.hypot;

/* ---------- a sheet of the map (Mapbox Vector Tile) ---------- */
const WANTED=new Set(['water','waterway','landcover','landuse','park','boundary','transportation','transportation_name','place','water_name','mountain_peak']);
function sheet(buf){
  const b=new Uint8Array(buf),dv=new DataView(b.buffer,b.byteOffset,b.byteLength),tx=new TextDecoder();let p=0;
  const num=()=>{let r=0,m=1,x;do{x=b[p++];r+=(x&127)*m;m*=128}while(x>127);return r},zig=n=>n%2?-(n+1)/2:n/2;
  const each=(end,f)=>{while(p<end){const t=num(),w=t&7;if(!f(t>>3,w)){if(w===0)num();else if(w===1)p+=8;else if(w===2){const l=num();p+=l}else if(w===5)p+=4;else throw Error('sheet')}}};
  const sub=f=>{const l=num(),e=p+l;f(e);p=e};
  const value=end=>{let v=null;each(end,n=>{if(n===1){const l=num();v=tx.decode(b.subarray(p,p+l));p+=l}else if(n===2){v=dv.getFloat32(p,true);p+=4}else if(n===3){v=dv.getFloat64(p,true);p+=8}else if(n===4||n===5)v=num();else if(n===6)v=zig(num());else if(n===7)v=!!num();else return false;return true});return v};
  const out={};
  each(b.length,n=>{if(n!==3)return false;sub(end=>{
    const from=p;let name='';each(end,k=>{if(k!==1||name)return false;const l=num();name=tx.decode(b.subarray(p,p+l));p+=l;return true});if(!WANTED.has(name))return;
    p=from;const keys=[],vals=[],fs=[];let ext=4096;
    each(end,k=>{if(k===2)sub(e=>{fs.push([p,e])});else if(k===3){const l=num();keys.push(tx.decode(b.subarray(p,p+l)));p+=l}else if(k===4)sub(e=>{vals.push(value(e))});else if(k===5)ext=num();else return false;return true});
    out[name]=fs.map(([a,e])=>{p=a;const o={type:0,tags:{},lines:[]};
      each(e,k=>{if(k===2)sub(z=>{while(p<z){const kk=num(),vv=num();o.tags[keys[kk]]=vals[vv]}});else if(k===3)o.type=num();
        else if(k===4)sub(z=>{let x=0,y=0,cur=null;while(p<z){const c=num(),cmd=c&7,n=c>>3;if(cmd===7){if(cur)cur.push(cur[0],cur[1]);continue}for(let i=0;i<n;i++){x+=zig(num());y+=zig(num());if(cmd===1){cur=[];o.lines.push(cur)}cur.push(x/ext,y/ext)}}});
        else return false;return true});return o})});return true});
  return out}

/* ---------- the earth on the card ---------- */
const mx=lon=>(lon+180)/360,my=lat=>{const s=Math.sin(lat*Math.PI/180);return .5-Math.log((1+s)/(1-s))/(4*Math.PI)};
const metres=(a,b)=>{const k=111195;return hyp((b[0]-a[0])*k,(b[1]-a[1])*k*Math.cos((a[0]+b[0])/2*Math.PI/180))};
/* Around the start and the end: that is where people live. */
function trimmed(t,m=500){if(t.length<3)return[];let a=t.findIndex(q=>metres(t[0],q)>=m),b=-1;const z=t[t.length-1];for(let i=t.length-1;i>=0;i--)if(metres(z,t[i])>=m){b=i;break}return a<0||b-a<8?[]:t.slice(a,b+1)}

/* ---------- colours ---------- */
const LOOKS={
  notte:{land:'#0f1815',wood:'#14261b',grass:'#13211a',farm:'#111c17',town:'#1d2823',water:'#0c2e3d',shore:'#1d566b',sea:'#6fb6cc',park:'#15291c',roads:['#6b7a63','#56655a','#3d4a42','#2b3731','#222d28'],rim:'#0a100e',border:'#55635b',name:'#b9c6be',on:'#ffffff',halo:'#0b1210',route:'#c4f03b',edge:'#0a120c',glow:.5,ink:'#ffffff',mute:'#9fb0a6',panel:'#0c1310',rule:'#2c3a33',accent:'#c4f03b',badge:'#0c1310'},
  carta:{land:'#f4ead3',wood:'#cfdcb0',grass:'#dfe5bd',farm:'#f0e5c8',town:'#e5d3b3',water:'#a7ced8',shore:'#6ea7b6',sea:'#3c7485',park:'#d5e0b4',roads:['#eab877','#efcb86','#f6dfa6','#fffaf0','#fbf3e1'],rim:'#c9a675',border:'#9a7c6a',name:'#5f5241',on:'#2a2118',halo:'#f7efdc',route:'#c9321f',edge:'#fff8ea',glow:0,ink:'#2a2118',mute:'#7a6a55',panel:'#f8f1e0',rule:'#d9c9a8',accent:'#c9321f',badge:'#fffaf0',thin:.8,core:13},
  tramonto:{land:'#2b1636',wood:'#36193c',grass:'#331a3d',farm:'#2e1839',town:'#472446',water:'#5a2f63',shore:'#a5536f',sea:'#f0a58a',park:'#3a1b3f',roads:['#c9726a','#a65a68','#7d4463','#56305a','#472952'],rim:'#1c0d26',border:'#a06a86',name:'#e9c3b5',on:'#fff3e2',halo:'#22102c',route:'#ffc04a',edge:'#22102c',glow:.55,ink:'#fff3e2',mute:'#d3a5a6',panel:'#1d0d27',rule:'#55304f',accent:'#ffb340',badge:'#1d0d27'}};
const NAMES={notte:'Notte',carta:'Carta',tramonto:'Tramonto'};
const alpha=(hex,a)=>{const n=parseInt(hex.slice(1),16);return`rgba(${n>>16},${n>>8&255},${n&255},${a})`};
const BIG=s=>`italic 800 ${s}px Barlow,"Arial Narrow",sans-serif`,TXT=(s,w=700)=>`${w} ${s}px Inter,system-ui,sans-serif`;

/* ---------- where things go ---------- */
function layout(ride,o,n){
  const W=1080,H=o.format==='storia'?1920:1350,tall=H>1500,P=64,L={W,H,P,tall};
  L.foot=H-(tall?96:46);L.stats=L.foot-(tall?232:212);                 // top of the numbers
  L.line=L.stats-(tall?190:166);                                       // top of the heights, with the towns under them
  L.noteRows=o.note?wrapped(o.note,BIG(46),W-2*P,2):[];
  L.note=L.line-L.noteRows.length*52-(L.noteRows.length?10:0);
  L.panel=L.note-26;L.head=tall?96:60;L.headEnd=L.head+(tall?214:196);
  const ph=n?(tall?(n>2?360:430):(n>2?250:280)):0;L.ph=ph;L.photos=n?L.panel-ph-(tall?34:10):0;
  L.zone={x:96,y:L.headEnd+34,w:W-192,h:(n?L.photos-24:L.panel-34)-L.headEnd-34};
  return L}
const pen=document.createElement('canvas').getContext('2d');
function wrapped(t,font,room,max){pen.font=font;const out=[];let row='';for(const w of String(t).trim().split(/\s+/)){const more=row?row+' '+w:w;if(row&&pen.measureText(more).width>room){out.push(row);row=w}else row=more}if(row)out.push(row);
  if(out.length>max){out.length=max;let z=out[max-1];while(z&&pen.measureText(z+'…').width>room)z=z.slice(0,-1);out[max-1]=z+'…'}return out}
function view(ride,o,L){
  const pts=o.hide===false?ride.pts:trimmed(ride.pts);if(pts.length<2)return null;
  let x0=9,x1=-9,y0=9,y1=-9;for(const q of pts){const x=mx(q[1]),y=my(q[0]);x0=Math.min(x0,x);x1=Math.max(x1,x);y0=Math.min(y0,y);y1=Math.max(y1,y)}
  const z=L.zone,k=Math.min(z.w/Math.max(x1-x0,1e-7),z.h/Math.max(y1-y0,1e-7),512*2.5*2**14.6),cx=(x0+x1)/2,cy=(y0+y1)/2;      // k: the whole earth, in pixels of the card
  const ox=cx*k-(z.x+z.w/2),oy=cy*k-(z.y+z.h/2),zoom=clamp(Math.floor(Math.log2(k/820)),0,14),s=k/2**zoom,bottom=L.panel+90,list=[];
  for(let y=Math.floor(oy/s);y*s<oy+bottom;y++)for(let x=Math.floor(ox/s);x*s<ox+L.W;x++)if(y>=0&&y<2**zoom)list.push([zoom,((x%2**zoom)+2**zoom)%2**zoom,y,x]);
  let close=[];if(zoom<10){const n=1024,seen=new Set();const a=(la,lo)=>{const t=[10,Math.floor(mx(lo)*n),Math.floor(my(la)*n)];t.push(t[1]);if(!seen.has(key(t))){seen.add(key(t));close.push(t)}};for(const q of pts)a(q[0],q[1]);if(close.length>12)close=Array.from({length:10},(_,i)=>close[Math.round(i*(close.length-1)/9)]);
    for(const q of[pts[0],pts[pts.length-1]])for(const[i,j]of[[.02,.02],[.02,-.02],[-.02,.02],[-.02,-.02]])a(q[0]+i,q[1]+j)}
  return{pts,k,ox,oy,zoom,s,bottom,list,close,at:q=>[mx(q[1])*k-ox,my(q[0])*k-oy],mpp:40075017*Math.cos(pts[0][0]*Math.PI/180)/k}}
const key=t=>t[0]+'/'+t[1]+'/'+t[2];
function needs(ride,o,n){const L=layout(ride,o,n),v=view(ride,o,L);return v?[...v.list,...v.close].map(key):[]}

/* ---------- the map ---------- */
function ground(c,v,sheets,C,L){
  c.fillStyle=C.land;c.fillRect(0,0,L.W,v.bottom);
  const on=v.list.map(t=>[t[3]*v.s-v.ox,t[2]*v.s-v.oy,sheets.get(key(t))]).filter(t=>t[2]),s=v.s;
  const trace=(X,Y,f)=>{for(const l of f.lines){c.moveTo(X+l[0]*s,Y+l[1]*s);for(let i=2;i<l.length;i+=2)c.lineTo(X+l[i]*s,Y+l[i+1]*s)}};
  const fills=(layer,pick)=>{const by=new Map();for(const[X,Y,t]of on)for(const f of t[layer]||[]){if(f.type!==3)continue;const col=pick(f.tags);if(!col)continue;if(!by.has(col))by.set(col,[]);by.get(col).push([X,Y,f])}for(const[col,a]of by){c.fillStyle=col;for(const q of a){c.beginPath();trace(...q);c.fill('evenodd')}}};
  const strokes=(layer,pick)=>{const by=new Map();for(const[X,Y,t]of on)for(const f of t[layer]||[]){if(f.type!==2)continue;const g=pick(f.tags);if(!g)continue;const id=g.join();if(!by.has(id))by.set(id,[g,[]]);by.get(id)[1].push([X,Y,f])}return[...by.values()].sort((a,b)=>a[0][2]-b[0][2])};
  c.lineJoin='round';c.lineCap='round';
  fills('landcover',t=>({wood:C.wood,grass:C.grass,farmland:C.farm,wetland:C.grass,sand:C.farm}[t.class]));
  fills('landuse',t=>['residential','suburb','neighbourhood','commercial','industrial','retail','quarter'].includes(t.class)?C.town:null);
  for(const[X,Y,t]of on)for(const f of t.water||[]){if(f.type!==3)continue;c.fillStyle=C.water;c.beginPath();trace(X,Y,f);c.fill('evenodd')}
  for(const[g,a]of strokes('waterway',t=>t.brunnel==='tunnel'?null:[t.class==='river'?3.4:t.class==='canal'?2.2:1.3,C.water,1])){c.lineWidth=g[0];c.strokeStyle=g[1];c.beginPath();a.forEach(q=>trace(...q));c.stroke()}
  for(const[g,a]of strokes('boundary',t=>t.maritime||t.admin_level>6?null:[t.admin_level<=2?4:2,C.border,9-t.admin_level])){c.lineWidth=g[0];c.strokeStyle=alpha(g[1],g[0]>3?.8:.45);c.setLineDash([12,9]);c.beginPath();a.forEach(q=>trace(...q));c.stroke();c.setLineDash([])}
  const K={motorway:0,trunk:0,primary:1,secondary:2,tertiary:3,minor:4},near=clamp((Math.log2(v.k/1280)-7)/7,0,1),wide=i=>[5+7*near,4.2+6.5*near,3+5.5*near,1.9+5*near,1+3.6*near][i];
  const roads=strokes('transportation',t=>{const i=K[t.class];if(i===undefined||t.brunnel==='tunnel'&&i>2)return null;return[wide(i)*(C.thin||1)*(t.ramp?.6:1),C.roads[i],5-i]});
  for(const[g,a]of roads){if(g[0]<3)continue;c.lineWidth=g[0]+2.6;c.strokeStyle=alpha(C.rim,.75);c.beginPath();a.forEach(q=>trace(...q));c.stroke()}
  for(const[g,a]of roads){c.lineWidth=g[0];c.strokeStyle=g[1];c.beginPath();a.forEach(q=>trace(...q));c.stroke()}
  return on.length}

/* ---------- names ---------- */
const nameOf=t=>t['name:it']||t['name:latin']||t.name||'';
const REACH={city:4500,town:2400,village:1300};
function points(v,sheets,layer,from=v.list){const out=[];for(const t of from){const sh=sheets.get(key(t));if(!sh)continue;const S=v.k/2**t[0],X=t[3]*S-v.ox,Y=t[2]*S-v.oy;for(const f of sh[layer]||[]){if(f.type!==1)continue;const l=f.lines[0];if(!l)continue;const n=nameOf(f.tags);if(l[0]<0||l[0]>1||l[1]<0||l[1]>1)continue;const px=X+l[0]*S,py=Y+l[1]*S;if(out.some(q=>q.name===n&&hyp(q.x-px,q.y-py)<40))continue;out.push({x:px,y:py,name:n,tags:f.tags,cls:f.tags.class})}}return out}
/* The towns the ride went through, in order: [place, index of the nearest point]. */
function towns(v,places,line){
  const on=[];for(const p of places){const reach=REACH[p.cls];if(!reach||!p.name)continue;let best=1e9,bi=0;for(let i=0;i<line.length;i++){const d=hyp(line[i][0]-p.x,line[i][1]-p.y);if(d<best){best=d;bi=i}}const d=best*v.mpp;p.near=d;p.i=bi;if(d<=reach){p.on=true;on.push(p)}}
  return on.sort((a,b)=>a.i-b.i)}
function endsOf(v,places,line){const at=q=>{let b=null,s=1e9;for(const p of places){const r=REACH[p.cls];if(!r||!p.name)continue;const d=hyp(p.x-q[0],p.y-q[1])*v.mpp/r;if(d<s){s=d;b=p}}return s<4?b:null};return[at(line[0]),at(line[line.length-1])]}
/* What the ride is called, and the town its postmark comes from: the farthest one when it came back home. */
function titleOf(ride,v,ends,on,line){
  const[s,e]=ends||[],plain=ride.today?'Il giro di oggi':'Il mio giro';if(!s)return{t:plain,from:e?.name};
  const a=line[0],z=line[line.length-1],W={city:1.25,town:1.1,village:1};let far=null,d=0,wide=0;for(const q of line)wide=Math.max(wide,hyp(q[0]-a[0],q[1]-a[1]));
  for(const p of on){if(p.name===s.name)continue;const r=hyp(p.x-a[0],p.y-a[1])*(W[p.cls]||1);if(r>d){d=r;far=p}}
  const gap=hyp(z[0]-a[0],z[1]-a[1]),back=gap<wide*.25||gap*v.mpp<1500;
  if(!back&&e&&e.name!==s.name)return{t:`Da ${s.name} ${/^a/i.test(e.name)?'ad':'a'} ${e.name}`,from:e.name};
  if(far&&d>wide*.3)return back?{t:`${s.name}, ${far.name} e ritorno`,from:far.name}:{t:`Da ${s.name} verso ${far.name}`,from:far.name};
  return{t:`Nei dintorni di ${s.name}`,from:s.name}}

/* ---------- the card ---------- */
function draw(canvas,ride,sheets,o={},photos=[]){
  const C=LOOKS[o.look]||LOOKS.notte,L=layout(ride,o,photos.length),v=view(ride,o,L);canvas.width=L.W;canvas.height=L.H;
  const c=canvas.getContext('2d');c.fillStyle=C.panel;c.fillRect(0,0,L.W,L.H);
  const put=(t,x,y,font,col,al='left',room=0)=>{c.font=font;c.fillStyle=col;c.textAlign=al;c.textBaseline='alphabetic';if(room){const w=c.measureText(t).width;if(w>room){const k=room/w;c.font=font.replace(/(\d+(?:\.\d+)?)px/,(_,s)=>s*k+'px')}}c.fillText(t,x,y)};
  const halo=(t,x,y,font,col,al,w=7)=>{c.font=font;c.textAlign=al;c.textBaseline='middle';c.lineJoin='round';c.lineWidth=w;c.strokeStyle=alpha(C.halo,.92);c.strokeText(t,x,y);c.fillStyle=col;c.fillText(t,x,y)};
  const res={line:!!v,map:0,title:'',towns:[]};let on=[],line=[],ends=null,places=[];

  if(v){
    c.save();c.beginPath();c.rect(0,0,L.W,v.bottom);c.clip();res.map=ground(c,v,sheets,C,L);res.missing=v.list.length-res.map;
    line=v.pts.map(v.at);places=points(v,sheets,'place',[...v.list,...v.close]);on=towns(v,places,line);ends=places.length?endsOf(v,places,line):null}
  const named=titleOf(ride,v,ends,on,line),title=res.title=(o.title||'').trim()||named.t;res.auto=named.t;

  /* the ends of the map melt into the card */
  if(v){let g=c.createLinearGradient(0,0,0,L.headEnd+70);g.addColorStop(0,alpha(C.panel,.97));g.addColorStop(.62,alpha(C.panel,.8));g.addColorStop(1,alpha(C.panel,0));c.fillStyle=g;c.fillRect(0,0,L.W,L.headEnd+70);
    g=c.createLinearGradient(0,L.panel-110,0,v.bottom);g.addColorStop(0,alpha(C.panel,0));g.addColorStop(.55,alpha(C.panel,.86));g.addColorStop(1,C.panel);c.fillStyle=g;c.fillRect(0,L.panel-110,L.W,v.bottom-L.panel+111)}

  const busy=[[0,0,L.W,L.headEnd-6],[0,L.panel-30,L.W,400]];if(photos.length)busy.push([0,L.photos-10,L.W,L.ph+60]);
  const hit=(x,y,w,h)=>busy.some(b=>x<b[0]+b[2]&&x+w>b[0]&&y<b[1]+b[3]&&y+h>b[1]);
  let stops=[],top=null,shown=[];
  if(v){
    /* the ride */
    const path=()=>{c.beginPath();line.forEach((q,i)=>i?c.lineTo(q[0],q[1]):c.moveTo(q[0],q[1]))};c.lineJoin=c.lineCap='round';
    if(C.glow){c.save();c.shadowColor=C.route;c.shadowBlur=34;c.globalAlpha=C.glow;c.strokeStyle=C.route;c.lineWidth=14;path();c.stroke();c.restore()}
    const core=C.core||11;c.strokeStyle=C.edge;c.lineWidth=core+9;path();c.stroke();c.strokeStyle=C.route;c.lineWidth=core;path();c.stroke();
    /* which way */
    let run=0,next=150;for(let i=1;i<line.length;i++){const d=hyp(line[i][0]-line[i-1][0],line[i][1]-line[i-1][1]);run+=d;if(run<next||d===0)continue;let j=i;while(j>0&&hyp(line[i][0]-line[j][0],line[i][1]-line[j][1])<16)j--;const a=Math.atan2(line[i][1]-line[j][1],line[i][0]-line[j][0]);next=run+240;
      c.save();c.translate(line[i][0],line[i][1]);c.rotate(a);c.beginPath();c.moveTo(15,0);c.lineTo(-9,-13);c.lineTo(-4,0);c.lineTo(-9,13);c.closePath();c.lineWidth=7;c.strokeStyle=C.edge;c.stroke();c.fillStyle=C.ink;c.fill();c.restore()}
    /* the cells of the card the ride goes through */
    const cells=new Set();for(let i=1;i<line.length;i++){const[a,b]=[line[i-1],line[i]],n=Math.max(1,Math.ceil(hyp(b[0]-a[0],b[1]-a[1])/8));for(let j=0;j<=n;j++)cells.add(Math.round((a[0]+(b[0]-a[0])*j/n)/10)+','+Math.round((a[1]+(b[1]-a[1])*j/n)/10))}
    const crossed=(x,y,w,h)=>{let n=0;for(let X=Math.round(x/10);X<=Math.round((x+w)/10);X++)for(let Y=Math.round(y/10);Y<=Math.round((y+h)/10);Y++)if(cells.has(X+','+Y))n++;return n};
    /* where it stopped */
    if(o.stops!==false){for(let i=1;i<v.pts.length;i++){const a=v.pts[i-1],b=v.pts[i],t=b[3]-a[3];if(t>=600&&t<4*3600&&metres(a,b)<1500)stops.push({i,t,at:a[3]})}stops=stops.sort((a,b)=>b.t-a.t).slice(0,4)}
    const dot=(q,r,fill,rim)=>{c.beginPath();c.arc(q[0],q[1],r+6,0,TAU);c.fillStyle=rim;c.fill();c.beginPath();c.arc(q[0],q[1],r,0,TAU);c.fillStyle=fill;c.fill()};
    const s=line[0],e=line[line.length-1];dot(s,13,C.badge,C.route);if(hyp(s[0]-e[0],s[1]-e[1])>34){dot(e,13,C.route,C.edge);c.beginPath();c.arc(e[0],e[1],5,0,TAU);c.fillStyle=C.edge;c.fill()}
    busy.push([s[0]-18,s[1]-18,36,36],[e[0]-18,e[1]-18,36,36]);
    for(const q of stops){const[x,y]=line[q.i];c.beginPath();c.arc(x,y,23,0,TAU);c.fillStyle=C.route;c.fill();c.beginPath();c.arc(x,y,18,0,TAU);c.fillStyle=C.badge;c.fill();c.fillStyle=C.accent;c.fillRect(x-7,y-8,5,16);c.fillRect(x+2,y-8,5,16);busy.push([x-23,y-23,46,46])}
    /* the photos, where they were taken */
    photos.forEach((p,n)=>{if(!p.at)return;let best=1e9,bi=-1;for(let i=0;i<v.pts.length;i++){let d=Math.abs(v.pts[i][3]-p.at);if(i&&p.at>=v.pts[i-1][3]&&p.at<=v.pts[i][3])d=Math.min(d,60);if(d<best){best=d;bi=i}}if(best>900)return;const[x,y]=line[bi],r=L.zone.h<330?27:34;let X=x,Y=y-62,cost=1e9;for(const d of[r+28,r+58])for(let a=0;a<12;a++){const u=x+Math.cos(a*TAU/12)*d,w=y+Math.sin(a*TAU/12)*d;if(u<r+20||u>L.W-r-20||hit(u-r-4,w-r-4,2*r+8,2*r+8))continue;const k=crossed(u-r,w-r,2*r,2*r)+d/20;if(k<cost){cost=k;X=u;Y=w}}
      c.strokeStyle=C.ink;c.lineWidth=4;c.beginPath();c.moveTo(x,y);c.lineTo(X,Y);c.stroke();dot([x,y],6,C.ink,C.edge);c.beginPath();c.arc(X,Y,r+4,0,TAU);c.fillStyle='#fff';c.fill();c.save();c.beginPath();c.arc(X,Y,r,0,TAU);c.clip();cover(c,p.img,X-r,Y-r,2*r,2*r);c.restore();
      if(photos.length>1){c.beginPath();c.arc(X+r*.78,Y-r*.78,15,0,TAU);c.fillStyle=C.accent;c.fill();c.font=TXT(19);c.textAlign='center';c.textBaseline='middle';c.fillStyle=C.panel;c.fillText(n+1,X+r*.78,Y-r*.78+1);p.pin=n+1}busy.push([X-r-6,Y-r-6,2*r+12,2*r+12])});
    /* the highest point */
    const hs=v.pts.map((q,i)=>[q[2],i]).filter(q=>q[0]!=null),low=Math.min(...hs.map(q=>q[0]));if(hs.length>20){top=hs.reduce((a,b)=>b[0]>a[0]?b:a);if(top[0]-low<60)top=null}
    /* names: first the towns of the ride, then the others as long as there is room */
    const name=(p,t,font,col,size,mark,must,g=mark?15:0)=>{if(mark&&hit(p.x-5,p.y-5,10,10)){if(!p.end)return false;mark=0;g=26;p={...p,x:p.end[0],y:p.end[1]}}c.font=font;const w=c.measureText(t).width,h=size*1.12;let best=null,cost=1e9;
      for(const[X,Y,al,add]of[[p.x+g,p.y-h/2,'left',0],[p.x-g-w,p.y-h/2,'right',1],[p.x-w/2,p.y-h-g*.8,'center',2],[p.x-w/2,p.y+g*.8,'center',3],[p.x+g,p.y-h-4,'left',4],[p.x+g,p.y+4,'left',4],[p.x-g-w,p.y-h-4,'right',5],[p.x-g-w,p.y+4,'right',5]]){if(X<26||X+w>L.W-26||hit(X-5,Y-2,w+10,h+4))continue;const k=crossed(X,Y,w,h)*3+add;if(k<cost){cost=k;best=[X,Y,al]}}
      if(!best||!must&&cost>=(col===C.on?12:4))return false;if(mark){c.beginPath();c.arc(p.x,p.y,mark+3.5,0,TAU);c.fillStyle=C.halo;c.fill();c.beginPath();c.arc(p.x,p.y,mark,0,TAU);c.fillStyle=col;c.fill()}
      const ax=best[2]==='left'?best[0]:best[2]==='right'?best[0]+w:best[0]+w/2;halo(t,ax,best[1]+h/2,font,col,best[2],size>26?9:7);busy.push([best[0]-8,best[1]-3,w+16,h+6]);if(mark)busy.push([p.x-8,p.y-8,16,16]);return true};
    for(const q of stops){const[x,y]=line[q.i],m=Math.round(q.t/60);name({x,y},m<60?m+' min':Math.floor(m/60)+' h'+(m%60?' '+m%60:''),TXT(23),C.accent,23,0,true,30)}
    if(top&&top[1]>0){const[x,y]=line[top[1]];c.beginPath();c.moveTo(x,y-20);c.lineTo(x+17,y+11);c.lineTo(x-17,y+11);c.closePath();c.lineWidth=8;c.lineJoin='round';c.strokeStyle=C.edge;c.stroke();c.fillStyle=C.ink;c.fill();busy.push([x-20,y-22,40,38]);name({x,y:y-4},Math.round(top[0])+' m',TXT(24),C.ink,24,0,false,24)}
    const rank={city:0,town:1,village:2};if(ends){if(ends[1])ends[1].end=e;if(ends[0])ends[0].end=s;for(const p of ends)if(p&&!on.includes(p))on.push(p)}
    for(const p of[...on].sort((a,b)=>(b===ends?.[0]||b===ends?.[1])-(a===ends?.[0]||a===ends?.[1])||rank[a.cls]-rank[b.cls]||(a.tags.rank||99)-(b.tags.rank||99))){if(shown.length>=9)break;if(shown.some(q=>q.name===p.name))continue;const z=p.cls==='city'?36:p.cls==='town'?31:27;if(name(p,p.name,TXT(z),C.on,z,6,false))shown.push(p)}
    let n=0;for(const p of points(v,sheets,'water_name').filter(p=>p.name)){if(n>=2)break;if(p.x<80||p.x>L.W-80||p.y<L.headEnd||p.y>L.panel-60)continue;c.font='italic 700 32px Barlow,sans-serif';if(name(p,p.name,'italic 700 32px Barlow,sans-serif',C.sea,32,0,false))n++}
    n=0;for(const p of points(v,sheets,'mountain_peak').filter(p=>p.name&&p.tags.ele).sort((a,b)=>b.tags.ele-a.tags.ele)){if(n>=3)break;if(p.x<60||p.x>L.W-60)continue;const t=`▴ ${p.name} ${Math.round(p.tags.ele)} m`;if(name(p,t,TXT(20,600),C.name,20,0,false))n++}
    n=0;for(const p of places.filter(p=>!p.on&&REACH[p.cls]).sort((a,b)=>rank[a.cls]-rank[b.cls]||(a.tags.rank||99)-(b.tags.rank||99))){if(n>=(L.tall?16:11))break;const z=p.cls==='city'?28:p.cls==='town'?24:20;if(name(p,p.name,TXT(z,600),C.name,z,3.5,false))n++}
    c.restore()}
  res.towns=on.map(p=>p.name).filter((n,i,a)=>a.indexOf(n)===i);

  /* title */
  const from=new Date(ride.from*1000),to=new Date(ride.to*1000),hm=d=>d.getHours()+':'+String(d.getMinutes()).padStart(2,'0');
  const MARK=92,room=L.W-2*L.P-MARK*2-26;put([ride.to>ride.from?`${from.toLocaleDateString('it-IT',{weekday:'long'}).replace(/^./,x=>x.toUpperCase())}, ${hm(from)} – ${hm(to)}`:'',ride.name].filter(Boolean).join(' · '),L.P,L.head+14,TXT(27,600),C.mute,'left',room);
  let size=104,rows=wrapped(title,BIG(size),room,9);if(rows.length>1){size=86;rows=wrapped(title,BIG(size),room,9);while(rows.length>2&&size>50){size-=4;rows=wrapped(title,BIG(size),room,9)}let w=room;while(w>240&&wrapped(title,BIG(size),w-12,9).length<=2)w-=12;rows=wrapped(title,BIG(size),rows.length>2?room:w,2)}
  rows.forEach((t,i)=>put(t,L.P-3,L.head+(rows.length>1?100:126)+i*size*.92,BIG(size),C.ink));
  postmark(c,L.W-L.P-MARK,L.head+MARK+2,MARK,from,named.from||'In sella',C);

  /* photos */
  const gap=26;if(photos.length){const k=photos.length,w=k===1?(L.tall?640:470):k===2?440:300,x0=(L.W-(w*k+gap*(k-1)))/2;photos.forEach((p,i)=>{const x=x0+i*(w+gap),y=L.photos,m=11;c.save();c.translate(x+w/2,y+L.ph/2);c.rotate([-2.2,1.6,-1.2][i]*Math.PI/180);c.shadowColor='rgba(0,0,0,.5)';c.shadowBlur=26;c.shadowOffsetY=10;c.fillStyle='#fdfbf5';c.fillRect(-w/2,-L.ph/2,w,L.ph);c.shadowColor='transparent';cover(c,p.img,-w/2+m,-L.ph/2+m,w-2*m,L.ph-2*m);
    if(p.pin){c.beginPath();c.arc(-w/2+m+26,-L.ph/2+m+26,18,0,TAU);c.fillStyle=C.accent;c.fill();c.font=TXT(22);c.textAlign='center';c.textBaseline='middle';c.fillStyle=C.panel;c.fillText(p.pin,-w/2+m+26,-L.ph/2+m+27)}c.restore()})}
  L.noteRows.forEach((t,i)=>put(t,L.P,L.note+44+i*52,BIG(46),C.ink));
  heights(c,ride,v,on,ends,top,L,C,put);

  /* numbers */
  const min=Math.round(ride.ms/60000),cells=[['KM',ride.kmText],['IN SELLA',Math.floor(min/60)+':'+String(min%60).padStart(2,'0')],['SALITA',ride.climb,'m'],['CURVE',ride.bends]],cw=(L.W-2*L.P)/4;
  cells.forEach(([n,val,u],i)=>{const x=L.P+i*cw+(i?14:0);if(i){c.fillStyle=C.rule;c.fillRect(x-20,L.stats+12,2,126)}put(n,x,L.stats+34,TXT(23),C.mute);c.font=BIG(104);let s=104;const uw=u?34:0,w=c.measureText(val).width;if(w+uw>cw-34)s=s*(cw-34-uw)/w;put(String(val),x-2,L.stats+136,BIG(s),i?C.ink:C.accent);if(u){c.font=BIG(s);const k=c.measureText(String(val)).width;put(u,x+k+5,L.stats+136,BIG(44),C.mute)}});
  put('PLANCIA',L.P-2,L.foot,BIG(50),C.accent);c.font=BIG(50);const pw=c.measureText('PLANCIA').width;put('Community SR450X Italia',L.P+pw+18,L.foot-3,TXT(22,600),C.mute);
  if(res.map)put('© OpenMapTiles © OpenStreetMap',L.W-L.P,L.foot-3,TXT(17,400),C.mute,'right');
  return res}
function cover(c,img,x,y,w,h){const k=Math.max(w/img.width,h/img.height),sw=w/k,sh=h/k;c.imageSmoothingQuality='high';c.drawImage(img,(img.width-sw)/2,(img.height-sh)/2,sw,sh,x,y,w,h)}

/* The heights from the start to the end, with the towns along the way. */
function heights(c,ride,v,on,ends,top,L,C,put){
  if(!v)return;const x0=L.P,w=L.W-2*L.P,h=L.tall?104:84,y0=L.line+18,y1=y0+h,pts=v.pts;
  const far=[0];for(let i=1;i<pts.length;i++)far.push(far[i-1]+metres(pts[i-1],pts[i]));const all=far[far.length-1]||1,X=i=>x0+w*far[i]/all;
  const a=pts.map(q=>q[2]),known=a.filter(q=>q!=null);
  if(known.length>20){let last=known[0];const s=a.map(q=>last=q==null?last:q),f=s.map((_,i)=>{const r=s.slice(Math.max(0,i-3),i+4);return r.reduce((m,n)=>m+n,0)/r.length}),lo=Math.min(...f),hi=Math.max(...f),span=Math.max(hi-lo,90),Y=m=>y1-4-(h-10)*(m-lo)/span;
    c.beginPath();c.moveTo(x0,y1);f.forEach((m,i)=>c.lineTo(X(i),Y(m)));c.lineTo(x0+w,y1);c.closePath();const g=c.createLinearGradient(0,y0,0,y1);g.addColorStop(0,alpha(C.accent,.5));g.addColorStop(1,alpha(C.accent,.06));c.fillStyle=g;c.fill();
    c.beginPath();f.forEach((m,i)=>i?c.lineTo(X(i),Y(m)):c.moveTo(X(i),Y(m)));c.lineWidth=4;c.lineJoin='round';c.strokeStyle=C.accent;c.stroke();
    if(top){const tx=X(top[1]),ty=Y(f[top[1]]),t='Punto più alto '+Math.round(top[0])+' m',right=tx<L.W/2;c.beginPath();c.arc(tx,ty,7,0,TAU);c.fillStyle=C.ink;c.fill();c.font=TXT(21);c.lineWidth=7;c.strokeStyle=alpha(C.panel,.9);c.textAlign=right?'left':'right';c.textBaseline='alphabetic';c.strokeText(t,tx+(right?14:-14),ty-8);put(t,tx+(right?14:-14),ty-8,TXT(21),C.ink,right?'left':'right')}
  }
  c.fillStyle=C.rule;c.fillRect(x0,y1,w,3);
  /* the first and the last always, the others where they fit */
  const used=[],add=(p,i,al)=>{c.font=TXT(22);const tw=c.measureText(p).width,x=X(i),a=al||(x-tw/2<x0?'left':x+tw/2>x0+w?'right':'center'),l=a==='left'?Math.max(x0,al?x:x0):a==='right'?x0+w-tw:x-tw/2;if(used.some(u=>l<u[1]+22&&l+tw>u[0]-22))return;used.push([l,l+tw]);c.beginPath();c.arc(clamp(x,x0+6,x0+w-6),y1+1.5,6.5,0,TAU);c.fillStyle=C.accent;c.fill();put(p,l,y1+38,TXT(22),C.ink)};
  const[s,e]=ends||[];if(s)add(s.name,0,'left');if(e)add(e.name,pts.length-1,'right');
  const R={city:0,town:1,village:2};for(const p of[...on].sort((a,b)=>R[a.cls]-R[b.cls]||(a.tags.rank||99)-(b.tags.rank||99)))if(p.name!==s?.name&&p.name!==e?.name)add(p.name,p.i)}

/* The mark of the post office: the day, and the town it was sent from. */
function postmark(c,x,y,r,d,town,C){
  c.save();c.translate(x,y);c.rotate(-.21);c.globalAlpha=.9;c.strokeStyle=c.fillStyle=C.accent;c.lineWidth=4;c.beginPath();c.arc(0,0,r,0,TAU);c.stroke();c.lineWidth=2.5;c.beginPath();c.arc(0,0,r-34,0,TAU);c.stroke();
  const ring=(t,top)=>{let s=21;c.font=TXT(s);const R=r-17-(top?7.5:-7.5),sp=2.5,len=()=>[...t].reduce((a,ch)=>a+c.measureText(ch).width+sp,0),most=Math.PI*(top?1.25:.72)*R;while(len()>most&&s>11){s-=.5;c.font=TXT(s)}let a=(top?-1:1)*len()/2/R;c.textAlign='center';c.textBaseline='alphabetic';for(const ch of t){const w=(c.measureText(ch).width+sp)/R;a+=(top?1:-1)*w/2;c.save();c.rotate(a);c.translate(0,top?-R:R+(top?0:0));c.fillText(ch,0,0);c.restore();a+=(top?1:-1)*w/2}};
  ring(town.toUpperCase(),true);ring('SR450X',false);
  c.textAlign='center';c.textBaseline='alphabetic';c.font=BIG(44);c.fillText(d.getDate()+' '+['GEN','FEB','MAR','APR','MAG','GIU','LUG','AGO','SET','OTT','NOV','DIC'][d.getMonth()],0,8);c.font=BIG(30);c.fillText(d.getFullYear(),0,36);c.restore()}

return{sheet,needs,draw,LOOKS,NAMES}})();
