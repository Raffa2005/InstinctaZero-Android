/* Display only: raw account/game data never passes through this policy on save or export. */
(function () {
  'use strict';
  let enabled=false,names=[],matcher=null,failed=false,signature='';
  const raw=value=>String(value==null?'':value);
  function refresh(){
    const before=signature;
    try {
      const bridge=window.InstinctaZeroNative;
      const config=bridge?.getDisplayPrivacy?JSON.parse(bridge.getDisplayPrivacy()):{enabled:false,names:[]};
      enabled=config.enabled!==false;failed=false;
      names=(Array.isArray(config.names)?config.names:[]).filter(n=>typeof n==='string'&&/^[a-zA-Z0-9_-]{2,40}$/.test(n)).slice(-128);
      matcher=names.length?new RegExp('(^|[^a-z0-9])(?:'+names.slice().sort((a,b)=>b.length-a.length).map(n=>n.replace(/[.*+?^${}()|[\]\\]/g,'\\$&')).join('|')+')(?=$|[^a-z0-9])','gi'):null;
    }catch(_){enabled=true;names=[];matcher=null;failed=true;}
    signature=JSON.stringify([enabled,names,failed]);return before!==signature;
  }
  function text(value){
    const input=raw(value);if(!enabled)return input;
    if(failed)return input?'[Private text unavailable]':'';
    if(!matcher)return input;
    const clean=s=>s.replace(matcher,'$1Player');
    const links=input.replace(/https?:\/\/[^\s<>"]+|(?:www\.)?lichess\.org\/[^\s<>"]+/gi,url=>clean(url)===url?url:'[link hidden]');
    return clean(links);
  }
  function linked(name){
    return enabled && (failed || names.some(n=>n.toLowerCase()===raw(name).trim().toLowerCase()));
  }
  function field(tags,key){
    const value=tags[key];
    if(!enabled)return value;
    if(failed)return 'Hidden';
    const side=/^(White|Black)(?:Elo|Rating|RatingDiff|Title|ID|FideId|URL|Team|NA|USCF)$/i.exec(key);
    if(side && linked(tags[side[1][0].toUpperCase()+side[1].slice(1).toLowerCase()]))return 'Hidden';
    if((/^GameId$/i.test(key) || (/^(Site|Link|URL)$/i.test(key) && /\blichess\.org\//i.test(value))) &&
      (linked(tags.White) || linked(tags.Black)))return 'Hidden';
    return text(value);
  }
  function title(value,game){
    if(failed && game)return 'White player – Black player';
    return text(value);
  }
  function error(value,fallback){return enabled?fallback:raw(value);}
  function html(value){
    if(!enabled)return value;
    // Scrub detached presentation nodes before insertion, never live DOM after paint.
    // Opaque IDs and data-* actions remain exact; editing originals is an explicit reveal.
    const template=document.createElement('template');template.innerHTML=value;
    const walk=document.createTreeWalker(template.content,NodeFilter.SHOW_TEXT);
    let node;while((node=walk.nextNode()))if(!node.parentElement?.closest('[data-privacy-revealed],textarea,input'))node.nodeValue=text(node.nodeValue);
    template.content.querySelectorAll('[title],[aria-label]').forEach(el=>{for(const key of ['title','aria-label'])if(el.hasAttribute(key))el.setAttribute(key,text(el.getAttribute(key)));});
    return template.innerHTML;
  }
  window.InstinctaZeroPrivacy={refresh,text,title,subtitle:text,linked,field,error,html,get enabled(){return enabled;}};
  refresh(); // Before the saved study can be rendered, not after a connection callback.
}());
