/* PLANCIA — «Il film del giro»: half a minute with the best moments of the last ride, from the dashcam's two cameras */
(()=>{'use strict';
const P=window.Pocket,$=id=>document.getElementById(id),esc=P.esc;
const ICON=id=>`<svg><use href="#${id}"/></svg>`,pad=n=>String(n).padStart(2,'0'),wait=ms=>new Promise(r=>setTimeout(r,ms)),clamp=(v,a,b)=>Math.max(a,Math.min(b,v)),mix=(a,b,t)=>a+(b-a)*t,ease=t=>{t=clamp(t,0,1);return t*t*(3-2*t)},out=t=>1-Math.pow(1-clamp(t,0,1),3);
const hm=t=>{const d=new Date(t);return pad(d.getHours())+':'+pad(d.getMinutes())},it=(v,d=0)=>Number(v).toLocaleString('it-IT',{minimumFractionDigits:d,maximumFractionDigits:d});
const FPS=30,TITLE=2,SCENE=4,END=4,MANY=6,FEW=3,LEAD=2.1;                 // seconds; the moment itself falls LEAD seconds into its scene
let run=null,made=null,avoid=[];
const ride=full=>{const o=P.call('film',!!full);return o&&typeof o==='object'?o:{}};
const note=t=>P.call('filmLog',t);

/* ---------- which moments ---------- */
/* line: [time, metres, km/h, lean, height] about once a second, only while moving. covered(from,to): the dashcam has that piece whole.
   Nothing from the first and the last 500 metres: that is where people live. */
function moments(line,covered,sets,old=[]){
  if(line.length<60)return[];
  const last=line[line.length-1][1],near=(a,b)=>Math.abs(a-b)<20000,picked=[];
  const pool=line.filter(p=>p[1]>500&&p[1]<last-500&&covered(p[0]-LEAD*1000-300,p[0]+(SCENE-LEAD)*1000+300)&&!old.some(t=>near(t,p[0])));
  const take=(p,title,sub)=>{if(p&&!picked.some(x=>near(x.at,p[0]))){picked.push({at:p[0],m:p[1],title,sub});return true}return false};
  const best=(f,test)=>{let b=null,v=-Infinity;for(const p of pool){if(test&&!test(p)||picked.some(x=>near(x.at,p[0])))continue;const s=f(p);if(s>v){v=s;b=p}}return b};
  const side=p=>p[3]>0?'a destra':'a sinistra',deg=p=>Math.round(Math.abs(p[3]))+'°';
  const b1=best(p=>Math.abs(p[3]),p=>Math.abs(p[3])>=8&&p[2]>20);
  if(b1)take(b1,'La curva più bella','Piega di '+deg(b1)+' '+side(b1));
  const hs=line.map(p=>p[4]).filter(x=>x!=null),top=Math.max(...hs),low=Math.min(...hs);
  if(hs.length&&top-low>=40){const p=best(p=>p[4]==null?-1e9:p[4]);if(p&&p[4]>low+(top-low)*.7)take(p,p[4]>=top-5?'Il punto più alto':'Quasi in cima',it(Math.round(p[4]/5)*5)+' metri')}
  if(sets){const p=best(p=>-Math.abs(p[0]-sets),p=>Math.abs(p[0]-sets)<15*60000);if(p)take(p,'Il tramonto','Ore '+hm(p[0]))}
  /* left, right, left: how many times it leans over in twenty seconds */
  const swings=p=>{let n=0,s=0;for(const q of line){if(q[0]<p[0]-10000)continue;if(q[0]>p[0]+10000)break;const k=q[3]>7?1:q[3]<-7?-1:0;if(k&&k!==s){n++;s=k}}return n};
  const w=best(swings);if(w&&swings(w)>=3)take(w,'Una dietro l\'altra',swings(w)+' curve in venti secondi');
  if(b1){const p=best(p=>Math.abs(p[3]),p=>p[3]*b1[3]<0&&Math.abs(p[3])>=8&&p[2]>20);if(p)take(p,'E dall\'altra parte','Piega di '+deg(p)+' '+side(p))}
  /* the longest straight and quick piece of road */
  let a=-1,len=0,mid=null;for(let i=0;i<line.length;i++){const ok=Math.abs(line[i][3])<5&&line[i][2]>=45&&(i===0||line[i][0]-line[i-1][0]<4000);if(ok&&a<0)a=i;if((!ok||i===line.length-1)&&a>=0){if(line[i][0]-line[a][0]>len){len=line[i][0]-line[a][0];mid=line[(a+i)>>1]}a=-1}}
  if(mid&&len>=25000){const p=best(p=>-Math.abs(p[0]-mid[0]),p=>Math.abs(p[0]-mid[0])<len/3);if(p)take(p,'Strada libera','Chilometro '+it(p[1]/1000,1))}
  const edge=(p,t)=>p&&take(p,t,'Ore '+hm(p[0]));
  const first=pool[0],end=pool[pool.length-1];if(picked.length<MANY&&first&&first[1]<3000)edge(first,'Si parte');if(picked.length<MANY&&end&&end[1]>last-3000)edge(end,'Verso casa');
  for(let k=0;picked.length<MANY&&k<40;k++){                                 // the widest hole in the story
    const t=[pool[0]?.[1]||0,...picked.map(x=>x.m).sort((a,b)=>a-b),pool[pool.length-1]?.[1]||0];let hole=0,at=0;for(let i=1;i<t.length;i++)if(t[i]-t[i-1]>hole){hole=t[i]-t[i-1];at=(t[i]+t[i-1])/2}
    const p=best(p=>-Math.abs(p[1]-at));if(!p||!take(p,'Chilometro '+it(p[1]/1000,p[1]<10000?1:0),'Ore '+hm(p[0])))break}
  return picked.slice(0,MANY).sort((a,b)=>a.at-b.at)}

/* What the last picture tells: bends of at least a second, metres climbed. */
function totals(line){let bends=0,since=0,on=false,top=0,climb=0,ref=null;
  for(const p of line){const l=Math.abs(p[3]);top=Math.max(top,l);if(l>=9){if(!since)since=p[0];if(!on&&p[0]-since>=900){on=true;bends++}}else if(l<6){since=0;on=false}
    if(p[4]!=null){if(ref==null||p[4]<ref)ref=p[4];else if(p[4]>ref+8){climb+=p[4]-ref;ref=p[4]}}}
  return{bends,lean:Math.round(top),climb:Math.round(climb/10)*10}}
/* The ride at a given instant, between one second and the next. */
function at(line,t){let a=0,b=line.length-1;if(t<=line[0][0])return line[0];if(t>=line[b][0])return line[b];while(b-a>1){const m=(a+b)>>1;if(line[m][0]<=t)a=m;else b=m}
  const k=clamp((t-line[a][0])/Math.max(1,line[b][0]-line[a][0]),0,1);return[t,mix(line[a][1],line[b][1],k),mix(line[a][2],line[b][2],k),mix(line[a][3],line[b][3],k),line[a][4]==null||line[b][4]==null?line[a][4]:mix(line[a][4],line[b][4],k)]}

/* ---------- a few seconds of a clip, without taking the whole of it ---------- */
const BLOCK=1<<20;
class Stop extends Error{}
const alive=r=>{if(run!==r||r.stop)throw new Stop()};
function remote(r,path){const blocks=new Map();let total=0;
  const block=async n=>{if(blocks.has(n)){const b=blocks.get(n);blocks.delete(n);blocks.set(n,b);return b}
    const job=(async()=>{for(let k=0;;k++){alive(r);
      try{const a=await fetch('/part'+path+'?from='+n*BLOCK+'&to='+(Math.min((n+1)*BLOCK,total||Infinity)-1));if(a.status===404)throw new Error('404');if(!a.ok)throw new Error('La dashcam non risponde.');
        const t=Number(a.headers.get('X-Total'));if(t>0)total=t;const b=new Uint8Array(await a.arrayBuffer()),want=total?Math.min(BLOCK,total-n*BLOCK):BLOCK;if(b.length<want&&total)throw new Error('Copia interrotta.');r.bytes+=b.length;r.tell?.();return b}
      catch(e){if(e instanceof Stop||e.message==='404'||k>3)throw e;await wait(1200*(k+1))}}})();
    blocks.set(n,job);job.catch(()=>blocks.delete(n));while(blocks.size>10)blocks.delete(blocks.keys().next().value);return job};
  return new Media.CustomSource({getSize:async()=>{await block(0);if(!(total>0))throw new Error('Filmato non leggibile.');return total},
    read:async(a,b)=>{const o=new Uint8Array(b-a);for(let n=Math.floor(a/BLOCK);n*BLOCK<b;n++){const k=await block(n),from=Math.max(a,n*BLOCK);o.set(k.subarray(from-n*BLOCK,Math.min(b,(n+1)*BLOCK)-n*BLOCK),from-a)}return o},maxCacheSize:4*BLOCK})}
/* → {blob, at}: a small film with those seconds, as the camera recorded them, and where they begin in it. */
async function grab(r,path,from,to){
  const input=new Media.Input({source:remote(r,path),formats:Media.FORMATS});
  try{const track=await input.getPrimaryVideoTrack();if(!track)throw new Error('Filmato non leggibile.');
    const t0=await track.getFirstTimestamp()||0,sink=new Media.EncodedPacketSink(track),key=await sink.getKeyPacket(t0+from)||await sink.getFirstKeyPacket();if(!key)throw new Error('Filmato non leggibile.');
    const file=new Media.Output({format:new Media.Mp4OutputFormat({fastStart:'in-memory'}),target:new Media.BufferTarget()}),src=new Media.EncodedVideoPacketSource(await track.getCodec());
    file.addVideoTrack(src);await file.start();const config=await track.getDecoderConfig();let n=0;
    for await(const p of sink.packets(key)){alive(r);if(p.timestamp<key.timestamp)continue;if(p.timestamp>t0+to+.35)break;await src.add(p.clone({timestamp:p.timestamp-key.timestamp}),n++?undefined:{decoderConfig:config})}
    if(n<10)throw new Error('Filmato troppo corto.');await file.finalize();
    return{blob:new Blob([file.target.buffer],{type:'video/mp4'}),at:Math.max(0,t0+from-key.timestamp),w:await track.getDisplayWidth(),h:await track.getDisplayHeight()}}
  finally{try{input.dispose()}catch(_){}}}

/* ---------- the pictures ---------- */
const W=1080,H=1920,LIME='#C4F03B',WHITE='#F6F9F7',MUTED='#A3B0AA',GROUND='#0A0E0D',TILE='#141B18',RULE='#26312C';
const big=s=>`italic 800 ${s}px Barlow`,txt=s=>`700 ${s}px Inter`;
function put(c,t,x,y,font,color,align='left',room=0){c.font=font;c.fillStyle=color;c.textAlign=align;c.textBaseline='alphabetic';let k=1;if(room){const w=c.measureText(t).width;if(w>room)k=room/w}
  if(k<1){c.save();c.translate(x,y);c.scale(k,k);c.fillText(t,0,0);c.restore()}else c.fillText(t,x,y)}
function ground(c){c.fillStyle=GROUND;c.fillRect(0,0,W,H);const g=c.createRadialGradient(W*.15,0,0,W*.15,0,1100);g.addColorStop(0,'rgba(196,240,59,.13)');g.addColorStop(1,'rgba(196,240,59,0)');c.fillStyle=g;c.fillRect(0,0,W,1100)}
/* the camera's picture, cut to fill the box */
function shot(c,img,x,y,w,h,zoom=1){if(!img){c.fillStyle=TILE;c.fillRect(x,y,w,h);return}const k=Math.max(w/img.width,h/img.height)*zoom,sw=w/k,sh=h/k;c.drawImage(img,(img.width-sw)/2,(img.height-sh)/2,sw,sh,x,y,w,h)}
function tag(c,t,x,y){c.font=txt(25);const w=c.measureText(t).width+34;c.fillStyle='rgba(10,14,13,.74)';c.beginPath();c.roundRect(x,y-46,w,46,11);c.fill();put(c,t,x+17,y-14,txt(25),WHITE)}
/* the heights of the whole ride, with the road done so far lit */
function profile(line){const hs=line.filter(p=>p[4]!=null);if(hs.length<20)return null;const last=line[line.length-1][1]||1,N=180,y=[];let k=0;for(let i=0;i<=N;i++){const m=last*i/N;while(k<hs.length-1&&hs[k+1][1]<m)k++;y.push(hs[k][4])}
  const s=y.map((_,i)=>{let a=0,n=0;for(let j=-2;j<=2;j++){const v=y[i+j];if(v!=null){a+=v;n++}}return a/n});let lo=Math.min(...s),hi=Math.max(...s);if(hi-lo<50){const m=(hi+lo)/2;lo=m-25;hi=m+25}return s.map(v=>(v-lo)/(hi-lo))}
function road(c,pr,x,y,w,h,done,dot=true){if(!pr)pr=Array(181).fill(.25);const X=i=>x+w*i/(pr.length-1),Y=i=>y+h-pr[i]*h,n=clamp(done,0,1)*(pr.length-1);
  const trace=(to)=>{c.beginPath();c.moveTo(X(0),Y(0));for(let i=1;i<=Math.floor(to);i++)c.lineTo(X(i),Y(i));const f=Math.floor(to);if(to>f&&f+1<pr.length)c.lineTo(mix(X(f),X(f+1),to-f),mix(Y(f),Y(f+1),to-f))};
  c.lineJoin=c.lineCap='round';c.lineWidth=7;c.strokeStyle=RULE;trace(pr.length-1);c.stroke();
  if(n<=.01)return;const f=Math.min(pr.length-2,Math.floor(n)),px=mix(X(f),X(f+1),n-f),py=mix(Y(f),Y(f+1),n-f);
  trace(n);c.lineTo(px,y+h+36);c.lineTo(X(0),y+h+36);c.closePath();const g=c.createLinearGradient(0,y,0,y+h+36);g.addColorStop(0,'rgba(196,240,59,.34)');g.addColorStop(1,'rgba(196,240,59,0)');c.fillStyle=g;c.fill();
  c.strokeStyle=LIME;c.lineWidth=9;trace(n);c.stroke();if(dot){c.fillStyle=GROUND;c.beginPath();c.arc(px,py,19,0,7);c.fill();c.fillStyle=LIME;c.beginPath();c.arc(px,py,12,0,7);c.fill()}}
function leaning(c,x,y,r,deg){const a=clamp(deg,-45,45),o=-Math.PI/2,q=Math.PI/180*60/45;c.lineCap='round';c.lineWidth=15;c.strokeStyle=RULE;c.beginPath();c.arc(x,y,r,o-Math.PI/3,o+Math.PI/3);c.stroke();
  if(Math.abs(a)>1){c.strokeStyle=LIME;c.beginPath();c.arc(x,y,r,Math.min(o,o+a*q),Math.max(o,o+a*q));c.stroke()}
  c.fillStyle=WHITE;c.beginPath();c.arc(x+r*Math.cos(o+a*q),y+r*Math.sin(o+a*q),14,0,7);c.fill();put(c,Math.round(Math.abs(a))+'°',x+7,y+26,big(104),WHITE,'center')}
const brand=(c,y)=>{put(c,'PLANCIA',60,y,big(50),LIME);put(c,'Community SR450X Italia',W-60,y-5,txt(25),MUTED,'right')};

function drawTitle(c,f,t,img){ground(c);shot(c,img,0,0,W,H,1.04+t*.03);const g=c.createLinearGradient(0,0,0,H);g.addColorStop(0,'rgba(10,14,13,.50)');g.addColorStop(.42,'rgba(10,14,13,.62)');g.addColorStop(1,'rgba(10,14,13,.96)');c.fillStyle=g;c.fillRect(0,0,W,H);
  const s=i=>out((t-.08-i*.14)/.42),row=(k,i,fn)=>{const a=s(i);if(a<=0)return;c.save();c.globalAlpha=a;c.translate((1-a)*-90,0);fn();c.restore()};
  c.fillStyle=LIME;c.fillRect(60,742,150*s(0),12);
  row('',0,()=>put(c,f.today?'IL GIRO':'IL MIO',54,960,big(238),WHITE));row('',1,()=>put(c,f.today?'DI OGGI':'GIRO',54,1158,big(238),WHITE));
  row('',2,()=>put(c,f.when,62,1236,txt(38),'#D6DEDA','left',960));
  const n=out((t-.35)/1.1);c.globalAlpha=s(3);put(c,it(f.km*n,1),54,1500,big(210),LIME);const w=c.measureText(it(f.km*n,1)).width;put(c,'KM',70+w,1500,big(96),WHITE);c.globalAlpha=1;
  road(c,f.profile,60,1620,W-120,110,ease((t-.3)/1.4));brand(c,1846)}

function drawScene(c,f,s,t,front,rear){ground(c);const p=at(f.line,s.at-LEAD*1000+t*1000),a=out(t/.30),b=out((t-.06)/.30);
  put(c,s.title.toUpperCase(),60-(1-a)*120,222,big(122),WHITE,'left',960);c.globalAlpha=b;put(c,s.sub,64,290,txt(39),LIME,'left',940);c.globalAlpha=1;
  const Y=338,V=608;
  if(s.rear){shot(c,front,(1-a)*W,Y,W,V,1);shot(c,rear,-(1-b)*W,Y+V+12,W,V,1);c.globalAlpha=clamp((t-.3)/.2,0,1);tag(c,'DAVANTI',28,Y+V-24);tag(c,'DIETRO',28,Y+2*V-12);c.globalAlpha=1}
  else shot(c,front,(1-a)*W,Y,W,2*V+12,1);
  const B=Y+2*V+12;                                                         // 1566
  put(c,it(p[1]/1000,1),56,B+150,big(132),WHITE);const w=c.measureText(it(p[1]/1000,1)).width;put(c,'km',74+w,B+150,big(62),MUTED);put(c,hm(p[0]),W/2+20,B+128,big(72),MUTED,'center');
  leaning(c,W-196,B+176,136,p[3]);road(c,f.profile,60,B+214,W-400,58,p[1]/f.metres)}

function drawEnd(c,f,t){ground(c);const n=out((t-.1)/1.0);c.fillStyle=LIME;c.fillRect(60,250,150*out(t/.4),12);
  put(c,f.today?'IL GIRO DI OGGI':'IL MIO GIRO',56-(1-out(t/.35))*120,420,big(150),WHITE,'left',960);put(c,f.when,62,486,txt(36),MUTED,'left',950);
  road(c,f.profile,60,590,W-120,190,ease(t/1.5));
  const ms=f.ms*n,cells=[['CHILOMETRI',it(f.km*n,1)],['IN SELLA',Math.floor(ms/36e5)+':'+pad(Math.floor(ms/6e4)%60)],['CURVE',it(Math.round(f.totals.bends*n))],f.totals.climb>=50?['SALITA',it(Math.round(f.totals.climb*n/10)*10)+' m']:['PIEGA PIÙ FORTE',Math.round(f.totals.lean*n)+'°']];
  cells.forEach(([k,v],i)=>{const x=60+(i%2)*500,y=930+(i>>1)*330,a=out((t-.1-i*.12)/.35);c.globalAlpha=a;c.fillStyle=RULE;c.fillRect(x,y,452,4);put(c,k,x,y+62,txt(32),MUTED);put(c,v,x-4,y+236,big(192),i?WHITE:LIME,'left',452);c.globalAlpha=1});
  brand(c,1790)}

/* ---------- putting it together ---------- */
async function library(){if(!window.Media)await new Promise((ok,no)=>{const s=document.createElement('script');s.src='js/media.js';s.onload=ok;s.onerror=()=>no(new Error('Montaggio non disponibile su questo telefono.'));document.head.append(s)});
  if(!window.Media||!window.VideoEncoder||!window.VideoDecoder)throw new Error('Il montaggio video non è disponibile su questo telefono. Aggiorna «Android System WebView» dal Play Store.');
  await Promise.all([document.fonts.load(big(100),'0123456789 KM'),document.fonts.load(txt(30),'Plancia')])}
async function frames(r,piece,secs,width){const input=new Media.Input({source:new Media.BlobSource(piece.blob),formats:Media.FORMATS});r.inputs.push(input);const track=await input.getPrimaryVideoTrack();
  if(!await track.canDecode())throw new Error('Questo telefono non riesce a leggere i filmati della dashcam.');const first=await track.getFirstTimestamp()||0,w=Math.min(width,piece.w);
  const ts=[];for(let i=0;i<Math.round(secs*FPS);i++)ts.push(first+piece.at+i/FPS);let last=null;
  const g=new Media.CanvasSink(track,{width:w,height:Math.round(w*piece.h/piece.w/2)*2,fit:'fill',poolSize:3}).canvasesAtTimestamps(ts);
  return{async next(){const v=await g.next();if(!v.done&&v.value)last=v.value.canvas;return last},async end(){try{await g.return?.()}catch(_){}try{input.dispose()}catch(_){}}}}
async function build(r,f,scenes){
  const n=scenes.length,secs=TITLE+SCENE*n+END;let k=1,codec=null;
  for(const s of[1,2/3]){codec=await Media.getFirstEncodableVideoCodec(['avc','hevc','vp9'],{width:Math.round(W*s/2)*2,height:Math.round(H*s/2)*2});if(codec){k=s;break}}
  if(!codec)throw new Error('Questo telefono non riesce a creare il video.');
  const canvas=document.createElement('canvas');canvas.width=Math.round(W*k/2)*2;canvas.height=Math.round(H*k/2)*2;const c=canvas.getContext('2d',{alpha:false});c.scale(canvas.width/W,canvas.height/H);c.imageSmoothingQuality='high';
  const file=new Media.Output({format:new Media.Mp4OutputFormat({fastStart:'in-memory'}),target:new Media.BufferTarget()}),video=new Media.CanvasSource(canvas,{codec,quality:Media.QUALITY_HIGH,keyFrameInterval:2});file.addVideoTrack(video,{frameRate:FPS});
  // the music is ready made, one for each length: its packets go in as they are
  const song=new Media.Input({source:new Media.BlobSource(await(await fetch('audio/giro-'+n+'.m4a')).blob()),formats:Media.FORMATS});r.inputs.push(song);const at=await song.getPrimaryAudioTrack(),audio=new Media.EncodedAudioPacketSource(await at.getCodec());file.addAudioTrack(audio);
  await file.start();r.file=file;let done=0;const all=Math.round(secs*FPS),t0=performance.now();
  const add=async()=>{alive(r);await video.add(done/FPS,1/FPS);done++;if(done%5===0){r.pct=done/all;const el=(performance.now()-t0)/1000;r.left=r.pct>.06?el/r.pct-el:0;draw()}};
  const music=(async()=>{const conf=await at.getDecoderConfig();let first=true;for await(const p of new Media.EncodedPacketSink(at).packets()){if(r.stop)return;if(p.timestamp<0||p.timestamp>=secs)continue;await audio.add(p,first?{decoderConfig:conf}:undefined);first=false}})();music.catch(()=>{});
  const teaser=await frames(r,scenes[n-1].front,TITLE,1280);for(let i=0;i<TITLE*FPS;i++){drawTitle(c,f,i/FPS,await teaser.next());await add()}await teaser.end();
  for(const s of scenes){const a=await frames(r,s.front,SCENE,1920),b=s.rear?await frames(r,s.rear,SCENE,W):null;
    for(let i=0;i<SCENE*FPS;i++){const[x,y]=await Promise.all([a.next(),b?b.next():null]);drawScene(c,f,s,i/FPS,x,y);await add()}await a.end();await b?.end()}
  for(let i=0;i<END*FPS;i++){drawEnd(c,f,i/FPS);if(i>END*FPS-12){c.fillStyle=`rgba(10,14,13,${(i-END*FPS+12)/12})`;c.fillRect(0,0,W,H)}await add()}
  await music;await file.finalize();return{blob:new Blob([file.target.buffer],{type:'video/mp4'}),secs,w:canvas.width,h:canvas.height}}

/* ---------- the work ---------- */
async function clips(r){let n;for(let k=0;;k++){alive(r);try{n=await P.invoke('proofList','normal');break}catch(e){alive(r);if(k>1)throw e;await wait(2500)}}
  const{clipTime}=window.ProofUI,list=(n.clips||[]).map(c=>({path:c.path,start:clipTime(c),secs:c.seconds})).filter(c=>c.start).sort((a,b)=>a.start-b.start);
  const clock=n.clock?clipTime({time:n.clock}):0,shift=clock?clock-n.at:0;      // what the dashcam's clock says more than the phone's
  const len=list.map(c=>c.secs).filter(s=>s>1).sort((a,b)=>a-b),usual=len.length?len[len.length>>1]:60;
  for(const c of list){if(!(c.secs>1))c.secs=usual;c.end=c.start+c.secs*1000}
  const now=Date.now()+shift;return{list:list.filter(c=>c.end+2000<=now),shift,clock:!!clock}}
function describe(){const o=ride(true),line=(o.line||[]).filter(p=>Array.isArray(p));if(!line.length)return null;const d=new Date(line[line.length-1][0]),today=new Date().toDateString()===d.toDateString();let day=d.toLocaleDateString('it-IT',{weekday:'long',day:'numeric',month:'long'});day=day[0].toUpperCase()+day.slice(1);
  return{line,metres:line[line.length-1][1]||1,km:o.km,ms:o.ms,sets:o.sets,today,when:day+(o.name?' · '+o.name:''),profile:profile(line),totals:totals(line)}}
async function go(other){
  if(run)return;const f=describe();if(!f){P.toast('Non c\'è ancora un giro da raccontare.');return}
  const r=run={step:0,stop:false,pct:0,bytes:0,inputs:[],problem:''};if(!other)avoid=[];P.call('keepScreenOn',true);draw();window.scrollTo({top:0,behavior:'smooth'});
  let why='';
  try{await library();
    for(;;){alive(r);r.step=0;draw();try{await P.invoke('proofConnect');break}catch(e){alive(r);r.problem=e.message||'Dashcam non raggiungibile.';r.why=e.why;draw();await new Promise(ok=>{r.retry=ok});alive(r);r.problem='';draw()}}
    r.step=1;draw();const d=await clips(r),find=(a,b)=>d.list.find(c=>c.start<=a+d.shift&&c.end>=b+d.shift);
    let list=moments(f.line,(a,b)=>!!find(a,b),f.sets,avoid);if(other&&list.length<FEW){avoid=[];list=moments(f.line,(a,b)=>!!find(a,b),f.sets)}
    note(`${f.line.length} seconds, ${d.list.length} clips, clock ${d.clock?Math.round(d.shift/1000)+' s':'not told'}, ${list.length} moments`);
    if(list.length<FEW)throw new Error(d.list.length?'Nella dashcam non trovo abbastanza filmati di questo giro: i più vecchi vengono sovrascritti. Prova appena finito il prossimo.':'La dashcam non ha filmati da leggere.');
    r.step=2;r.list=list;r.got=0;draw();const scenes=[];
    for(const m of list){alive(r);r.now=m;const a=m.at-LEAD*1000,b=a+SCENE*1000,c=find(a,b),from=(a+d.shift-c.start)/1000,to=from+SCENE;r.tell=()=>{r.part=1;draw()};draw();
      try{m.front=await grab(r,c.path,from,to)}catch(e){alive(r);note('front not taken: '+e.message);r.got+=1;continue}
      r.got+=.5;draw();try{m.rear=await grab(r,rearOf(c.path),from,to)}catch(e){alive(r);note('rear not taken: '+e.message);m.rear=null}
      r.got+=.5;scenes.push(m)}
    P.call('proofDone');r.freed=true;note(`${scenes.length} scenes, ${Math.round(r.bytes/1048576)} MB read`);
    if(scenes.length<FEW)throw new Error('La dashcam si è interrotta mentre copiavo le scene. Lascia il quadro acceso e riprova.');
    r.step=3;r.pct=0;r.left=0;draw();const t0=Date.now(),v=await build(r,f,scenes);alive(r);
    const day=new Date(f.line[f.line.length-1][0]),name='Plancia_Giro_'+day.getFullYear()+'-'+pad(day.getMonth()+1)+'-'+pad(day.getDate())+'_'+pad(new Date().getHours())+pad(new Date().getMinutes())+'.mp4';
    const saved=await P.saveBlob(name,v.blob,'video/mp4','Film');note(`film of ${v.secs} s, ${v.w}x${v.h}, ${Math.round(v.blob.size/1048576)} MB, made in ${Math.round((Date.now()-t0)/1000)} s`);
    forget();made={uri:saved.uri,name,url:URL.createObjectURL(v.blob),size:v.blob.size,scenes:scenes.map(s=>({at:s.at,title:s.title,sub:s.sub}))};avoid=avoid.concat(scenes.map(s=>s.at));P.call('haptic','success')
  }catch(e){if(!(e instanceof Stop)&&!r.stop){why=e.message==='404'?'Il filmato non c\'è più nella dashcam.':e.message||'Montaggio non riuscito.';note('stopped: '+why);console.warn(e)}try{await r.file?.cancel()}catch(_){}}
  for(const i of r.inputs)try{i.dispose()}catch(_){}
  if(!r.freed)P.call('proofDone');P.call('keepScreenOn',false);if(run===r)run=null;draw();if(why)P.info('Il film non è pronto',why);else if(made)setTimeout(()=>$('fmDone').scrollIntoView({block:'start',behavior:'smooth'}),80)}
const rearOf=p=>p.replace(/\/F\//i,'/R/').replace(/F(\.MP4)$/i,'R$1');
function forget(){if(made){URL.revokeObjectURL(made.url);made=null}$('fmVideo').removeAttribute('src');$('fmVideo').load?.()}

/* ---------- the page ---------- */
const STEPS=['Entro nella dashcam','Cerco i momenti migliori','Copio le scene','Monto il film'];
function draw(){const r=run,o=ride(false),has=(o.count||0)>=60&&(o.km||0)>=1.5;
  $('fmOn').checked=!!o.on;$('fmRide').hidden=!!r||!o.on;$('fmRun').hidden=!r;$('fmDone').hidden=!!r||!made;$('fmSet').hidden=!!r;
  if(!r){$('fmGo').hidden=!has;$('fmRideT').textContent=has?it(o.km,1)+' km'+(o.from?', dalle '+hm(o.from)+' alle '+hm(o.to):''):'Ancora nessun giro';
    $('fmRideS').textContent=has?(made?'Il film è qui sotto.':'Lascia il quadro acceso e il telefono vicino allo scooter: bastano un paio di minuti.'):'Guida con il TFT collegato: dopo il primo paio di chilometri il film si può fare.'}
  else{const s=i=>i<r.step?'ok':i===r.step?'on':'';$('fmSteps').innerHTML=STEPS.map((t,i)=>`<li class="${s(i)}"><i>${s(i)==='ok'?ICON('i-check'):i+1}</i><span>${t}</span></li>`).join('');
    const n=r.list?.length||1;$('fmNow').textContent=r.problem||(r.step===0?'Se Android chiede conferma, accetta.':r.step===1?'Leggo l\'elenco dei filmati…':r.step===2?(r.now?r.now.title+' · '+hm(r.now.at):'')+(r.bytes?' · '+Math.round(r.bytes/1048576)+' MB':''):Math.round(r.pct*100)+'%'+(r.left>2?' · ancora '+(r.left<60?Math.ceil(r.left/5)*5+' secondi':'circa '+Math.ceil(r.left/60)+' min'):'')+'. Puoi spegnere il quadro, ma tieni l\'app aperta.');
    $('fmNow').classList.toggle('err',!!r.problem);$('fmFix').hidden=!r.problem;const bar=r.step===2?(r.got||0)/n:r.step===3?r.pct:0;$('fmBar').parentElement.hidden=!!r.problem||r.step<2;$('fmBar').style.width=Math.round(100*bar)+'%'}
  if(!r&&made){if($('fmVideo').src!==made.url)$('fmVideo').src=made.url;$('fmList').innerHTML=made.scenes.map(s=>`<li><b>${hm(s.at)}</b><span>${esc(s.title)}<small>${esc(s.sub)}</small></span></li>`).join('')}}

$('fmOn').onchange=async e=>{const on=e.target.checked;if(!on&&(ride(false).count||0)>0&&!await P.ask({title:'Spegnere il film del giro?',text:'Cancello i momenti dell\'ultimo giro. I film già fatti restano sul telefono.',ok:'Spegni'})){e.target.checked=true;return}P.call('filmSet',on);setTimeout(draw,250)};
$('fmGo').onclick=()=>go(false);$('fmStop').onclick=()=>{const r=run;if(!r)return;r.stop=true;P.call('dcCancel');r.retry?.();note('stopped by the rider')};
$('fmWifi').onclick=async()=>{const r=run;if(await window.DashcamUI.join(['setup','pwd','wrong'].includes(r?.why))&&r===run)r?.retry?.()};$('fmRetry').onclick=()=>run?.retry?.();
$('fmShare').onclick=()=>made?.uri?P.call('shareUri',made.uri,'video/mp4'):made&&P.toast('Il video è già nei download.');$('fmOther').onclick=()=>go(true);
$('fmStudio').onclick=()=>{if(P.native&&made?.uri)P.call('armChooser',JSON.stringify([made.uri]));location.href='studio/index.html'+(P.native&&made?.uri?'?filmato=1':'')};
P.on('dcNetwork',()=>{if(run?.problem&&P.call('dcStatus')?.connected)run.retry?.()});
P.onShow('film',draw);draw();
window.FilmUI={busy:()=>!!run,moments,totals,at,profile};
})();
