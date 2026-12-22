'use strict';
const $ = id => document.getElementById(id);
const fmt = (v,n=1) => Number(v).toLocaleString('en-US',{minimumFractionDigits:n,maximumFractionDigits:n});
const map = L.map('map',{scrollWheelZoom:false}).setView([13.057,103.17],12);
const tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{
  attribution:'© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> · OCHA',maxZoom:18
}).addTo(map);
const marker=L.marker(map.getCenter(),{draggable:true,icon:L.divIcon({className:'',html:'<div class="pin"></div>',iconSize:[32,40],iconAnchor:[16,36]})}).addTo(map);
let all=[],place=null,outline,seq=0,fetchSeq=0,version=0,ready=false,posting=false;
let lastConditions=null,lastResult=null;
const initial=$('estimate').innerHTML;
const escapeText=s=>String(s).replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;');
const point=()=>({lat:marker.getLatLng().lat,lon:marker.getLatLng().lng});
const dates=()=>({planted:$('planted').value,cutoff:$('cutoff').value});
async function api(url,opts={}){
  const r=await fetch(url,{...opts,signal:AbortSignal.timeout(55000)});
  if(!r.ok){
    const body=await r.json().catch(()=>({}));
    throw Error(typeof body.detail==='string'?body.detail:body.detail?.[0]?.msg||'Request failed. Check your inputs.');
  }
  return r.json();
}
function enable(){
  $('predict').disabled=posting||!ready||!place||!$('confirm').checked;
  $('refresh').disabled=!place;
}
function reset(){
  version++; lastResult=null; renderResult(); message('failure',''); enable();
}
function options(id,rows,val,name,selected){
  const pairs=new Map(rows.map(p=>[p[val],p]));
  const opts=[...pairs].map(([v,p])=>{
    const opt=new Option(placeName(p,name),v);
    opt.dataset.enName=p[name];
    return opt;
  });
  $(id).replaceChildren(...opts.sort((a,b)=>a.text.localeCompare(b.text,lang)));
  if(selected!=null) $(id).value=selected;
}
function menus(p){
  $('province').value=p.code;
  const districts=all.filter(i=>i.code===p.code);
  options('district',districts,'district_id','district',p.district_id);
  options('commune',districts.filter(i=>i.district_id===p.district_id),'id','commune',p.id);
}
function clearSite(){
  seq++;fetchSeq++;ready=false;place=null;
  $('confirm').checked=false;$('confirm').disabled=true;
  message('placeError','');message('coords','Checking location…');
  if(outline) map.removeLayer(outline);
  clearConditions();reset();return seq;
}
function clearConditions(){
  lastConditions=null; ready=false; message('status','Loading…');$('where').textContent='';
  for(const id of ['weather','soil','rain','model']) $(id).replaceChildren();
  reset();
}
async function choose(p,lat=p.lat,lon=p.lon,zoom=true){
  const token=clearSite();
  marker.setLatLng([lat,lon]);map.panTo([lat,lon]);
  try{
    if(!p) p=await api('/api/locations?'+new URLSearchParams({lat,lon}));
    if(token!==seq)return;
    menus(p);
    const shape=await api('/api/locations?boundary='+encodeURIComponent(p.id));
    if(token!==seq)return;
    outline=L.geoJSON(shape,{interactive:false,style:{color:'#217650',weight:2,fillOpacity:.10}}).addTo(map);
    if(zoom) map.fitBounds(outline.getBounds(),{padding:[18,18],maxZoom:14});
    place=p; $('confirm').disabled=false;
    renderCoords();
    update();
  }catch(e){
    if(token!==seq)return;
    message('placeError',e.message);message('coords','Location unconfirmed');
    message('status','No location');
    for(const id of ['province','district','commune']) $(id).selectedIndex=-1;
  }
}
function metrics(id,title,items,note=''){
  $(id).innerHTML='<h3><i></i>'+title+'</h3><div class="metrics">'+items.map(([k,v])=>
    '<div><span>'+t(k)+'</span><strong>'+v+'</strong></div>').join('')+'</div>'+note;
}
function renderConditions(data){
    const {weather:w,rain:r,inputs:s,current:c}=data;
    const current=['Current',c?fmt(c.temperature_2m)+' °C':t('Unavailable')];
    if(w){
      const range=data.forecast_start+' – '+data.forecast_end;
      const note=data.forecast_status==='partial'?'<small class="warning">'+t('Only the dates shown have forecast data.')+'</small>':'';
      metrics('weather','Open-Meteo · '+t('Forecast')+' · '+range,[
        current,['Average',fmt(w.mean)+' °C'],['Min / max',fmt(w.low,0)+' / '+fmt(w.high,0)+' °C'],
        ['Humidity',fmt(w.humidity,0)+'%'],['Solar per day',fmt(w.radiation)+' MJ/m²'],['Total ET₀',fmt(w.et)+' mm']],note);
      metrics('rain',t('Forecast rainfall')+' · '+r.days+' '+t('days'),[
        ['Total rain',fmt(r.total)+' mm'],['Daily mean',fmt(r.daily)+' mm'],['Dry / heavy days',r.dry+' / '+r.heavy]]);
      $('rain').hidden=false;
    }else{
      const note=data.forecast_status==='beyond'
        ?'Planting starts beyond the 16-day forecast. You can still estimate yield using historical averages.'
        :'Forecast unavailable. Yield estimates still use historical averages.';
      metrics('weather','Open-Meteo · '+t('Current temperature'),[current],'<small>'+t(note)+'</small>');
      $('rain').hidden=true;
    }
    metrics('soil','SoilGrids · '+t('province')+', 5–15 cm',[
      ['pH',fmt(s.ph,2)],['Clay',fmt(s.clay_pct)+'%'],['Sand',fmt(s.sand_pct)+'%'],
      ['Silt',fmt(s.silt_pct)+'%'],['Organic carbon',fmt(s.carbon_g_kg)+' g/kg'],['Nitrogen',fmt(s.nitrogen_g_kg,2)+' g/kg']]);
    const month=new Intl.DateTimeFormat(lang,{month:'long',timeZone:'UTC'}).format(Date.UTC(2000,data.month-1,1));
    metrics('model',t('Historical averages')+' · '+month+' '+data.years[0]+'–'+data.years.at(-1),[
      ['Mean temp.',fmt(s.temp_c)+' °C'],['Avg. low / high',fmt(s.low_c,0)+' / '+fmt(s.high_c,0)+' °C'],['CHIRPS rain',fmt(s.rain_mm)+' mm']],
      '<small>'+t('Yield uses provincial soil and averages for the month before planting. Forecasts are shown separately.')+'</small>');
}
async function update(){
  const n=++fetchSeq;
  clearConditions();
  if(!place||!$('planted').checkValidity()||!$('cutoff').checkValidity()){
    message('status','Check dates');return;
  }
  renderWhere();
  try{
    const data=await api('/api/environment?'+new URLSearchParams({...point(),...dates()}));
    if(n!==fetchSeq)return;
    if(place.id!==data.location.id)throw Error('Commune mismatch. Select the location again.');
    lastConditions=data; renderConditions(data);
    ready=true;message('status',data.forecast_status==='complete'?'Loaded':data.forecast_status==='beyond'?'Seasonal estimate':'Partial data');
  }catch(e){if(n===fetchSeq){message('status','Unavailable');message('failure',e.message);}}
  finally{enable();}
}
$('province').onchange=()=>choose(all.find(p=>p.code===$('province').value*1));
$('district').onchange=()=>choose(all.find(p=>p.district_id===$('district').value));
$('commune').onchange=()=>choose(all.find(p=>p.id===$('commune').value));
map.on('click',e=>{if(all.length)choose(null,e.latlng.lat,e.latlng.lng,false);});
marker.on('dragstart',clearSite);
marker.on('dragend',()=>choose(null,point().lat,point().lon,false));
$('gps').onclick=()=>{
  if(!navigator.geolocation){message('placeError','GPS needs localhost or HTTPS. Select on the map.');return;}
  const token=seq;
  message('placeError','Fetching GPS…');
  navigator.geolocation.getCurrentPosition(p=>{
    if(token===seq)choose(null,p.coords.latitude,p.coords.longitude,false);
  },e=>{if(token===seq)message('placeError',(e.code===1?'Location permission denied.':'GPS unavailable.')+' Choose a commune or click the map.');},
  {timeout:10000,enableHighAccuracy:true});
};
$('refresh').onclick=update;
for(const id of ['planted','cutoff']){
  $(id).oninput=()=>{fetchSeq++;clearConditions();};
  $(id).onchange=()=>{
    syncDates(id==='planted');
    validateInputs();
    update();
  };
}
for(const id of ['confirm','irrigation','area']) $(id).oninput=reset;
$('farm').onsubmit=async e=>{
  e.preventDefault();
  if(!ready||!place||posting||!$('confirm').checked)return;
  const current=version;
  posting=true;enable();message('failure','');message('predictText','Predicting…');
  try{
    const payload={...point(),...dates(),crop:$('crop').value,area:Number($('area').value),
      irrigation:$('irrigation').value,commune:place.id,confirmed:true};
    const y=await api('/api/predict',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});
    if(current!==version)return;
    lastResult=y;renderResult();
    if(innerWidth<851)$('result').scrollIntoView({behavior:'smooth',block:'center'});
  }catch(e){if(current===version)message('failure',e.message);}
  finally{posting=false;message('predictText','Predict crop yield');enable();}
};
function cambodiaToday(){
  return new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Phnom_Penh',year:'numeric',month:'2-digit',day:'2-digit'}).format(new Date());
}
function syncDates(adjustEnd){
  const today=cambodiaToday();
  $('planted').min=today;
  const start=$('planted').value;
  $('cutoff').min=start>today?start:today;
  if(adjustEnd && start>=today && $('cutoff').value<start){
    const end=new Date(start+'T00:00:00Z');
    end.setUTCDate(end.getUTCDate()+15);
    $('cutoff').value=end.getUTCFullYear()>9999?start:end.toISOString().slice(0,10);
  }
}
$('planted').value=cambodiaToday();
syncDates(true);
function refreshDay(){
  const day=cambodiaToday();
  if($('planted').min===day)return;
  if($('planted').value<day)$('planted').value=day;
  syncDates(true);validateInputs();if(place)update();
}
window.addEventListener('focus',refreshDay);
setInterval(refreshDay,60000);
$('gps').disabled=true;enable();
// Bind static text nodes once, preserving nested controls, links and SVGs.
const labels=[];
const walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);
while(walker.nextNode()){
  const node=walker.currentNode, key=node.data.trim();
  if(Object.hasOwn(translations,key) && !node.parentElement.closest('#map,#estimate,#status,#coords,#predictText')){
    labels.push({node,key,original:node.data});
  }
}
for(const id of ['coords','status','predictText'])message(id,$(id).textContent);
applyLanguage();
api('/api/locations').then(rows=>{
  all=rows;options('province',rows,'code','province');$('gps').disabled=false;
  choose(rows.find(p=>p.id==='KHM.002.003.008')||rows[0]);
}).catch(e=>{message('placeError',e.message);message('status','Unavailable');});

function message(id,key){
  const el=$(id);
  el.dataset.message=key;
  const unknown=lang==='km' && key && !translations[key] && ['failure','placeError'].includes(id);
  el.textContent=unknown?'មិនអាចបំពេញសំណើបានទេ។ សូមពិនិត្យទិន្នន័យ ហើយសាកល្បងម្តងទៀត។':t(key);
}
function renderCoords(){
  const {lat,lon}=point();
  delete $('coords').dataset.message;
  $('coords').textContent=lat.toFixed(5)+(lang==='km'?'° ជើង, ':'° N, ')+lon.toFixed(5)+(lang==='km'?'° កើត':'° E');
}
function renderWhere(){
  $('where').textContent=placeName(place,'commune')+' · '+dates().planted+' '+t('to')+' '+dates().cutoff;
}
function renderResult(){
  const y=lastResult;
  if(!y){
    $('estimate').innerHTML=initial;
    for(const item of $('estimate').children)item.textContent=t(item.textContent);
    return;
  }
  const total=fmt(y.production_tonnes,2);
  const production=lang==='km'?total+' តោន បើប្រមូលផលលើផ្ទៃដីទាំង '+y.area+' ហិកតា':
    total+' tonnes if all '+y.area+' ha are harvested';
  $('estimate').innerHTML='<strong>'+fmt(y.tonnes_ha,2)+'</strong> '+t('t/ha')+' · '+fmt(y.kg_ha,0)+' '+t('kg/ha')+
    '<p>'+escapeText(placeName(y.location,'commune'))+', '+escapeText(placeName(y.location,'province'))+' · '+t('Rice')+' '+y.crop+'</p>'+
    '<p>'+production+'</p><small>'+t('Calculated')+' '+y.predicted_at.slice(0,10)+' · '+t('Based on historical averages, not future observations.')+'</small>';
}
function applyLanguage(){
  document.documentElement.lang=lang;
  document.title=t('Srov · Cambodia yield estimator');
  $('languages').setAttribute('aria-label',lang==='km'?'ភាសា':'Language');
  for(const btn of document.querySelectorAll('[data-lang]')){
    btn.setAttribute('aria-pressed',String(btn.dataset.lang===lang));
    btn.onclick=()=>{
      lang=btn.dataset.lang;
      try{localStorage.setItem('srov.lang',lang);}catch{}
      applyLanguage();
    };
  }
  for(const {node,key,original} of labels)node.data=original.replace(key,t(key));
  for(const el of document.querySelectorAll('[data-message]'))message(el.id,el.dataset.message);
  $('map').setAttribute('aria-label',t('Field location map'));
  for(const [selector,label] of [['.leaflet-control-zoom-in','Zoom in'],['.leaflet-control-zoom-out','Zoom out'],['.leaflet-marker-icon','Marker']]){
    const el=document.querySelector(selector);
    el.title=t(label);el.setAttribute('aria-label',t(label));
  }
  for(const id of ['province','district','commune']){
    const select=$(id);
    for(const option of select.options)option.textContent=lang==='km'?khmerPlaces[id][option.value]||option.dataset.enName:option.dataset.enName;
  }
  if(place){
    renderCoords();
    if($('where').textContent)renderWhere();
  }
  if(lastConditions)renderConditions(lastConditions);
  renderResult();
  validateInputs();
  requestAnimationFrame(()=>map.invalidateSize({pan:false}));
}

function validateInputs(){
  const fields={area:'បញ្ចូលផ្ទៃដីចន្លោះពី 0.0045 ដល់ 44 ហិកតា។',
    planted:t('Choose today or a future planting date.'),
    cutoff:t('The end date must be on or after planting.'),
    confirm:'សូមបញ្ជាក់ទីតាំងស្រែ។'};
  for(const [id,hint] of Object.entries(fields)){
    const field=$(id);
    field.setCustomValidity('');
    if(lang==='km'&&!field.validity.valid)field.setCustomValidity(hint);
  }
}
$('farm').addEventListener('input',validateInputs,true);
