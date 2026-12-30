/* PLANCIA — shown once: the welcome to who is new, what is new in 4.1 to who had the app already */
(()=>{'use strict';
const P=window.Pocket,KEY='vogePocket26.welcome40.v1',NEWS='vogePocket26.news41.v1';if(!P.native)return;
let known=false;
try{if(localStorage.getItem(NEWS))return;known=!!localStorage.getItem(KEY)||!!window.hadData;localStorage.setItem(NEWS,'1');localStorage.setItem(KEY,'1')}catch(_){return}
const li=(ico,b,t)=>`<li><svg><use href="#${ico}"/></svg><span><b>${b}</b><br>${t}</span></li>`;
const news=known?['novita41','Novità della 4.1','Le trovi nella sezione Android Auto sul TFT.',
    li('i-tft','Il tuo quadro','Accanto alla mappa scegli tu cosa vedere: ora e km, viaggio, piega, Race, meteo o quattro dati a tua scelta.')+
    li('i-user','Partenza e arrivo con il tuo nome','Il saluto quando il TFT si collega. Alla fine premi «Scollega»: km percorsi e arrivederci.')+
    li('i-bell','Tagliando in base ai km','L\u2019app conta i km con il GPS e ti avvisa prima. Si accende in Deadline.')+
    li('i-share','Cartolina del giro','Un\u2019immagine con forma e numeri del giro da mandare a chi vuoi. La accendi tu.')+
    li('i-cam','Dashcam sul TFT più stabile','Si collega meglio e, se l\u2019immagine si ferma, riparte da sola.'),'Ho capito']
  :['plancia','Benvenuto in Plancia','La tua plancia di comando su due ruote, pensata dalla community per chi guida un Voge SR450X.',
    li('i-tft','Android Auto sul TFT','Mappe e «Ehi Google» sullo schermo dello scooter.')+
    li('i-cam','Dashcam sul TFT','Davanti, dietro o accanto alla mappa, quando lo decidi tu.')+
    li('i-pin','Parcheggio automatico','Se lo attivi, salva il posto quando spegni lo scooter.'),'Inizia'];
setTimeout(()=>{
  P.sheet.open(`<div class="welcome"><img src="art/${news[0]}.webp" alt=""${known?' style="aspect-ratio:2/1"':''}><h3>${news[1]}</h3><p class="sb">${news[2]}</p><ul>${news[3]}</ul><button class="btn pri block" type="button" id="welcomeGo">${news[4]}</button></div>`);
  document.getElementById('welcomeGo').onclick=()=>P.sheet.close();
},350);
})();
