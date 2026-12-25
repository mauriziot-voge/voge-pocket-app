/* PLANCIA — shown once, the first time version 4.0 opens: the new name (to who used Voge Pocket) and what is new */
(()=>{'use strict';
const P=window.Pocket,KEY='vogePocket26.welcome40.v1';if(!P.native)return;
try{if(localStorage.getItem(KEY))return;localStorage.setItem(KEY,'1')}catch(_){return}
const li=(ico,b,t)=>`<li><svg><use href="#${ico}"/></svg><span><b>${b}</b><br>${t}</span></li>`,old=window.hadData;
const intro=old?['Voge Pocket ora si chiama Plancia','Stessa app e stessa community, con un nome nuovo. I tuoi dati sono già qui: Garage, scadenze, parcheggio e ricordi.']:['Benvenuto in Plancia','La tua plancia di comando su due ruote, pensata dalla community per chi guida un Voge SR450X.'];
setTimeout(()=>{
  P.sheet.open(`<div class="welcome"><img src="art/plancia.webp" alt=""><h3>${intro[0]}</h3><p class="sb">${intro[1]}</p><ul>`+
    li('i-tft','Android Auto sul TFT','Mappe e «Ehi Google» sullo schermo dello scooter.')+
    li('i-cam','Dashcam sul TFT','Davanti, dietro o accanto alla mappa, quando lo decidi tu.')+
    li('i-pin','Parcheggio automatico','Se lo attivi, salva il posto quando spegni lo scooter.')+
    `</ul><button class="btn pri block" type="button" id="welcomeGo">Inizia</button></div>`);
  document.getElementById('welcomeGo').onclick=()=>P.sheet.close();
},350);
})();
