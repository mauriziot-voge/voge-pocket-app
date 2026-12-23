/* VOGE POCKET 3 — platform layer: native bridge, router, dialogs */
(function(){'use strict';
const N=window.VogeNative||null;
const $=id=>document.getElementById(id);
const esc=s=>String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
let cbSeq=0;const cbs=new Map(),listeners=new Map();

const Pocket=window.Pocket={
  native:!!N,
  esc,
  /* synchronous call into Android; returns parsed JSON when possible */
  call(method,...args){if(!N||typeof N[method]!=='function')return null;try{const r=N[method](...args.map(a=>a==null?'':String(a)));if(typeof r!=='string')return r;try{return JSON.parse(r)}catch(_){return r}}catch(e){console.warn('native',method,e);return null}},
  /* async call: native receives a callback id as last argument */
  invoke(method,...args){return new Promise((resolve,reject)=>{if(!N||typeof N[method]!=='function'){reject(new Error('Funzione disponibile solo nell\'app Android.'));return}const id='c'+(++cbSeq);cbs.set(id,{resolve,reject});try{N[method](...args.map(a=>a==null?'':String(a)),id)}catch(e){cbs.delete(id);reject(e)}})},
  _cb(id,json){const p=cbs.get(id);if(!p)return;cbs.delete(id);let d;try{d=JSON.parse(json)}catch(_){d={ok:false,error:'Risposta non valida'}}if(d&&d.ok===false)p.reject(Object.assign(new Error(d.error||'Operazione non riuscita'),d));else p.resolve(d)},
  _event(name,json){let d=null;try{d=JSON.parse(json)}catch(_){d=json}(listeners.get(name)||[]).forEach(fn=>{try{fn(d)}catch(e){console.error(e)}})},
  on(name,fn){if(!listeners.has(name))listeners.set(name,[]);listeners.get(name).push(fn)},

  /* ---------- feedback ---------- */
  toast(msg,ms=2600){const t=$('toast');t.textContent=msg;t.classList.add('on');clearTimeout(t._h);t._h=setTimeout(()=>t.classList.remove('on'),ms)},
  sheet:{
    open(content,{onClose}={}){closeFixedSheets();const s=$('sheet'),b=$('sheetBody');b.replaceChildren();if(typeof content==='string')b.innerHTML=content;else b.append(content);s._onClose=onClose;s.classList.add('on');$('scrim').classList.add('on');openSheet=s;return b},
    close(){const s=$('sheet');if(!s.classList.contains('on'))return;s.classList.remove('on');$('scrim').classList.remove('on');openSheet=null;const f=s._onClose;s._onClose=null;setTimeout(()=>{if(!s.classList.contains('on')){$('sheetBody').querySelectorAll('video').forEach(v=>{try{v.pause();v.removeAttribute('src');v.load()}catch(_){}});}},350);if(f)f()}
  },
  openFixed(id){closeAll();const s=$(id);s.classList.add('on');$('scrim').classList.add('on');openSheet=s},
  closeFixed(id){const s=$(id);s.classList.remove('on');if(openSheet===s){openSheet=null;$('scrim').classList.remove('on')}},
  ask({title='Confermi?',text='',ok='Conferma',cancel='Annulla',danger=false}={}){return new Promise(resolve=>{const w=document.createElement('div');w.innerHTML=`<h3>${esc(title)}</h3>${text?`<p class="sb">${esc(text)}</p>`:''}<div class="btn-grid"><button class="btn ghost" type="button" data-a="0">${esc(cancel)}</button><button class="btn ${danger?'danger':'pri'}" type="button" data-a="1">${esc(ok)}</button></div>`;let done=false;const fin=v=>{if(done)return;done=true;resolve(v)};w.querySelectorAll('[data-a]').forEach(b=>b.onclick=()=>{fin(b.dataset.a==='1');Pocket.sheet.close()});Pocket.sheet.open(w,{onClose:()=>fin(false)})})},
  info(title,text){return Pocket.ask({title,text,ok:'Ho capito',cancel:'Chiudi'})},

  /* ---------- files ---------- */
  async saveText(name,text,mime='text/plain'){return Pocket.saveBlob(name,new Blob([text],{type:mime}),mime)},
  async saveBlob(name,blob,mime,folder=''){
    if(N&&N.fileBegin){
      const id=Pocket.call('fileBegin',name,mime||blob.type||'application/octet-stream',folder);
      if(!id||typeof id!=='string'||id.startsWith('ERR'))throw new Error(String(id||'Salvataggio non disponibile').replace(/^ERR:?/,''));
      const CH=3*1024*256; // 768 KB of binary per chunk
      try{for(let o=0;o<blob.size;o+=CH){const b64=await blobToB64(blob.slice(o,o+CH));if(N.fileAppend(id,b64)!=='ok')throw new Error('Scrittura non riuscita.')}}
      catch(e){try{N.fileAbort(id)}catch(_){}throw e}
      const r=Pocket.call('fileFinish',id);if(!r||r.ok===false)throw new Error(r?.error||'Salvataggio non riuscito.');return r;
    }
    const u=URL.createObjectURL(blob),a=document.createElement('a');a.href=u;a.download=name;document.body.append(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(u),2000);return {ok:true,name};
  },
  shareSaved(r,mime){if(N&&r&&r.uri)return Pocket.call('shareUri',r.uri,mime||'*/*')},
  share(text,title='Voge Pocket'){if(N)return Pocket.call('shareText',text,title);if(navigator.share)return navigator.share({title,text}).catch(()=>{});return Pocket.copy(text)},
  async copy(text){if(N){Pocket.call('copyText',text);return true}try{await navigator.clipboard.writeText(text);return true}catch(_){return false}},
  print(title='Voge Pocket'){if(N&&N.printPage){N.printPage(title);return}window.print()},
  openExternal(url){if(N&&N.openExternal){N.openExternal(url);return}window.open(url,'_blank','noopener')},

  /* ---------- router ---------- */
  current:'home',
  hooks:{},
  onShow(page,fn){(this.hooks[page]=this.hooks[page]||[]).push(fn)},
  navigate,back,
};
function blobToB64(blob){return new Promise((res,rej)=>{const r=new FileReader();r.onload=()=>{const s=String(r.result);res(s.slice(s.indexOf(',')+1))};r.onerror=()=>rej(r.error);r.readAsDataURL(blob)})}

let openSheet=null;
function closeFixedSheets(){document.querySelectorAll('.sheet.on').forEach(s=>{if(s.id!=='sheet')s.classList.remove('on')})}
function closeAll(){if($('sheet').classList.contains('on'))Pocket.sheet.close();closeFixedSheets();$('scrim').classList.remove('on');openSheet=null}
$('scrim').addEventListener('click',()=>{if(openSheet&&openSheet.id==='sheet')Pocket.sheet.close();else if(openSheet){openSheet.classList.remove('on');$('scrim').classList.remove('on');const f=openSheet._onClose;openSheet=null;if(f)f()}});

const TAB_OF={home:'home',hub:'hub',parking:'parking',garage:'garage',library:'library',deadline:'garage'};
const ROOTS=new Set(Object.keys(TAB_OF));
const stack=[];
function show(page){
  const el=$(page);if(!el)return;
  document.querySelectorAll('.screen').forEach(s=>s.classList.toggle('active',s===el));
  const tab=TAB_OF[page]||'hub';
  document.querySelectorAll('.tabbar button').forEach(b=>{const on=b.dataset.go===tab;b.classList.toggle('active',on);if(on)b.setAttribute('aria-current','page');else b.removeAttribute('aria-current')});
  Pocket.current=page;window.scrollTo(0,0);updateBar();
  try{history.replaceState(null,'','#'+page)}catch(_){}
  (Pocket.hooks[page]||[]).forEach(fn=>{try{fn()}catch(e){console.error(e)}});
  (Pocket.hooks['*']||[]).forEach(fn=>{try{fn(page)}catch(e){console.error(e)}});
}
function navigate(page,{fromTab=false}={}){
  if(!$(page)||page===Pocket.current){if(page===Pocket.current)window.scrollTo({top:0,behavior:'smooth'});return}
  if(fromTab&&ROOTS.has(page))stack.length=0;else stack.push(Pocket.current);
  if(stack.length>30)stack.shift();
  show(page);
}
function back(){
  if($('live').classList.contains('on')){window.DashcamUI?.closeLive();return true}
  if(openSheet){if(openSheet.id==='sheet')Pocket.sheet.close();else{openSheet.classList.remove('on');$('scrim').classList.remove('on');openSheet=null}return true}
  if(window.DashcamUI?.cancelSelect?.())return true;
  if(stack.length){show(stack.pop());return true}
  if(Pocket.current!=='home'){show('home');return true}
  return false;
}
/* native back button asks the page first */
window.VogeApp={back:()=>back()?'handled':'exit'};

document.addEventListener('click',e=>{
  const go=e.target.closest('[data-go]');if(go){e.preventDefault();navigate(go.dataset.go,{fromTab:!!go.closest('.tabbar')});return}
  const bk=e.target.closest('[data-back]');if(bk){e.preventDefault();back();return}
  const a=e.target.closest('a[href]');if(!a)return;const href=a.getAttribute('href');
  if(/^https?:/i.test(href)){e.preventDefault();Pocket.openExternal(a.href);return}
  if(/^tel:/i.test(href)&&N&&N.dial){e.preventDefault();N.dial(href.slice(4));return}
  if(href==='#'){e.preventDefault()}
});

/* sticky bar becomes solid after the hero */
function updateBar(){const s=$(Pocket.current);if(!s)return;const bar=s.querySelector('.sbar');if(!bar)return;const hero=s.querySelector('.hero');const lim=hero?hero.offsetHeight-70:20;bar.classList.toggle('solid',window.scrollY>lim)}
window.addEventListener('scroll',updateBar,{passive:true});

/* theme → native window colours */
Pocket.syncTheme=function(){const light=document.documentElement.dataset.theme==='light';const bg=light?'#eff2ec':'#0a0e0d';const m=document.querySelector('meta[name=theme-color]');if(m)m.content=bg;Pocket.call('setTheme',bg,light?'light':'dark')};

window.addEventListener('hashchange',()=>{const h=(location.hash||'').slice(1);if(h&&h!==Pocket.current&&$(h)&&$(h).classList.contains('screen'))navigate(h)});
/* start on the page in the address (studio returns to #dashcam) */
document.addEventListener('DOMContentLoaded',()=>{
  if(N)document.documentElement.classList.add('native');
  Pocket.syncTheme();
  const h=(location.hash||'').slice(1);
  if(h&&h!=='home'&&$(h)&&$(h).classList.contains('screen')){stack.push('home');show(h)}else show('home');
});
})();
