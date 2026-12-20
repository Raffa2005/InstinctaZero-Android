/* Training uses the analysis board with a disposable tree. A question belongs
 * to one node, not to every position visited while studying its answer. */
window.createOpeningTrainer=function(api){
  const {safe,request}=api;
  const app=document.getElementById('app');
  const picker=document.createElement('section'),title=document.createElement('button'),tools=document.createElement('div');
  picker.id='training';picker.hidden=true;document.body.appendChild(picker);
  title.className='practice-name';title.setAttribute('aria-label','Select training repertoires');
  document.querySelector('.game-title').appendChild(title);
  tools.className='practice-tools';
  app.querySelector('.actions').before(tools);
  let books=[],options={},origin=null,card=null,serial=0,drill=false,branch=null,point=null;
  let solved=false,saving=false,failed=false,seen=0,lastRating=false;
  let busy='',message='',summary='',draft=null,loaded=false;
  const icon=code=>'<span class="fa" aria-hidden="true">&#x'+code+';</span>';
  const btn=(key,text,extra='')=>'<button data-train="'+key+'" '+extra+'>'+text+'</button>';
  const name=b=>safe(api.privateText(b.name));
  const toggle=(key,label,on)=>btn(key,label+'<i></i>','class="touch-switch '+(on?'on':'')+'" role="switch" aria-checked="'+on+'"');
  function send(action,body,done){
    const stamp=serial;
    request({action:'training_'+action,...body},data=>{
      if(!origin || serial!==stamp)return;
      if(data.event==='error'){
        if(action==='options' || action==='stats'){
          if(!busy && !card){message=action==='options'?'Settings not saved':'Stats unavailable';paint();}
          return;
        }
        busy='';
        if(action==='grade'){saving=false;failed=true;}
        if(action==='initialize'){importing=false;summary='Check the paired PC and selected account. Reviews unchanged.';refreshStats();}
        else message=action==='grade'?'Review not saved':'Could not load training';
        paint();return;
      }
      done(data);
    });
  }
  function catalogue(){
    send('catalog',{},data=>{
      books=data.repertoires.filter(b=>!api.archived().includes(b.id));
      options=data.options || {};
      delete options.refutations;
      const valid=ids=>(ids || []).filter(id=>books.some(b=>b.id===id));
      options.groups=(options.groups || []).map(valid).filter(g=>g.length>1);
      const active=valid(origin.selected);
      options.ids=valid(options.ids);
      if(!origin.home && active.length)options.ids=active;
      if(!options.ids.length)options.ids=active.length?active:books.map(b=>b.id);
      loaded=true;message='';refreshStats();paint();api.refresh();
    });
  }
  const matches=g=>g.length===draft.ids.length && g.every(id=>draft.ids.includes(id));
  function selection(){
    const topY=picker.querySelector('.training-scroll')?.scrollTop || 0;
    const all=draft.ids.length===books.length;
    const saved=draft.groups.some(matches);
    const groups=draft.groups.map((g,i)=>btn('combo-'+i,g.map(id=>name(books.find(b=>b.id===id))).join(' + '),
      'aria-pressed="'+matches(g)+'"')).join('');
    const rows=books.map((b,i)=>{
      const checked=draft.ids.includes(b.id);
      return btn('book-'+i,'<i class="'+b.side+'"></i><span>'+name(b)+'</span><b>'+(checked?'✓':'')+'</b>',
        'role="checkbox" aria-checked="'+checked+'"');
    }).join('');
    picker.innerHTML='<header>'+btn('back','‹','aria-label="Cancel"')+'<strong>Repertoires · '+draft.ids.length+'</strong>'+
      btn('all',all?'Clear':'Select all')+'</header><div class="training-scroll">'+
      (groups?'<div class="train-groups">'+groups+'</div>':'')+'<div class="training-books">'+rows+'</div>'+
      (draft.ids.length>=2?btn('save',saved?'Forget this group':'+ Save this group','class="save-group"'):'')+
      '<div class="training-options">'+toggle('alternatives','Include alternatives',!!draft.alternatives)+'</div></div>'+
      (!card?btn('initialize','Initialize from games','class="initialize" '+(draft.ids.length?'':'disabled')):'')+
      '<footer><p>Only Again and Good change review dates. Drills are ungraded.</p>'+
      btn('apply',card && changed()?'End session & apply':'Done',draft.ids.length?'':'disabled')+'</footer>';
    picker.hidden=false;app.inert=true;
    picker.querySelector('.training-scroll').scrollTop=topY;
  }
  const changed=()=>!matches(options.ids) || !!draft.alternatives!==!!options.alternatives;
  function choose(){
    if(!loaded || !books.length || busy || saving || failed)return;
    draft={...options,ids:[...options.ids],groups:[...options.groups]};
    selection();
  }
  function dismiss(){
    picker.hidden=true;picker.replaceChildren();app.inert=false;draft=null;
  }
  let stats=null,stamp=0,timer,scoped=false,importing=false;
  function refreshStats(){
    clearTimeout(timer);
    const id=++stamp;
    if(!origin || !loaded || !books.length || busy || card)return;
    const fen=api.atStart()?'':api.fen();
    stats=null;scoped=!!fen;
    timer=setTimeout(()=>send('stats',{options,branch:fen},data=>{
      if(id!==stamp || card)return;
      stats=data;paint();
    }),85);
  }
  function dashboard(){
    const n=stats?.positions || 0;
    const number=x=>x.toLocaleString();
    const label=card?(scoped?'Branch':'All positions'):scoped?'This branch':'All positions';
    const mode=card?'':'<div class="practice-mode">'+btn('spaced','Review','aria-pressed="'+!drill+'"')+btn('drill','Drill','aria-pressed="'+drill+'"')+'</div>';
    const output=stats?'<section class="progress-stats"><header><b>'+label+' · '+number(n)+'</b>'+mode+'</header>'+
      '<svg class="progress-track" aria-hidden="true"><rect width="100%" height="100%"/><rect class="learning" width="'+100*(stats.known+stats.learning)/(n||1)+'%" height="100%"/><rect class="known" width="'+100*stats.known/(n||1)+'%" height="100%"/></svg>'+
      '<div class="progress-grid">'+['known','learning','new','due'].map(k=>'<div class="'+k+'"><b>'+number(stats[k])+'</b><span>'+k+'</span></div>').join('')+'</div></section>':mode;
    const note=summary || (importing?busy:'');
    const html='<div class="training-dashboard">'+output+(note?'<p role="status">'+safe(note)+'</p>':'')+'</div>';
    if(api.panel.dataset.progress!==html || !api.panel.querySelector('.training-dashboard')){
      api.panel.innerHTML=html;api.panel.dataset.progress=html;
    }
  }
  function start(onlyBranch){
    clearTimeout(timer);stamp++;scoped=onlyBranch;seen=0;message=summary='';
    branch=api.snapshot();stats=null;
    busy='Preparing…';paint();
    send('start',{options,drill,branch:scoped?api.fen():''},next);
  }
  function next(data){
    busy='';saving=false;
    if(!data.token){
      const text=seen?(drill?'Drilled ':'Reviewed ')+seen+' moves':data.available?'Nothing due':'No matching moves';
      stop();summary=text;paint();return;
    }
    stats=data.stats;card=data;solved=failed=false;message='';
    point=api.position(card);
    api.arrows();paint();
  }
  function stop(){
    ++serial;card=point=null;busy=message='';failed=saving=false;
    request({action:'training_stop'},()=>{});
    if(branch)api.resume(branch);
    branch=null;paint();
  }
  let lastTitle,lastTools;
  function paint(){
    if(!origin)return;
    const ids=options.ids || [],single=books.find(b=>b.id===ids[0]);
    const label=card?safe(api.privateText(card.name)):ids.length===1 && single?name(single):ids.length?ids.length+' repertoires':'Training';
    title.disabled=!books.length || !!busy || saving || failed;
    const caption='<span>'+label+'</span>'+(!books.length?'':icon('f107'));
    if(caption!==lastTitle)title.innerHTML=lastTitle=caption;
    const at=api.current()===point;
    const status=busy || message || (summary.startsWith('Check')?'Check paired PC':
      summary.startsWith('No matching games')?'No matches':summary.includes('initialized')?'Reviews initialized':summary);
    let controls;
    const stopButton=btn('stop',icon('f04d'),'aria-label="Stop training" '+(saving?'disabled':''));
    if(busy)controls=(branch?stopButton:'')+'<span role="status">'+busy+'</span>';
    else if(!loaded)controls=message?btn('reload','Retry'):'';
    else if(!books.length)controls=btn('library','Add a repertoire');
    else if(!card){
      const label=drill?'Drill':'Train';
      controls=btn('all-start',label+' all')+(api.atStart()?'':btn('branch',label+' branch'));
    }else{
      const feedback=failed?'Not saved':message || (card.new?'New move':card.role==='alternative'?'Alternative':card.fen.split(' ')[1]==='w'?'White to move':'Black to move');
      controls=stopButton+'<span role="status">'+safe(feedback)+'</span>'+(failed?btn('retry','Retry save'):
        solved?(drill?btn('next',card.index+1===card.total?'Finish':'Next'):btn('again','Again')+btn('good','Good')):
        (at?'':btn('return','Retry'))+btn('reveal','Show move'));
    }
    if(controls!==lastTools)tools.innerHTML=lastTools=controls;
    const count=card?(drill?'Drill':'Review')+' · '+(card.total-card.index-Number(solved))+' left':status || 'Training';
    api.caption(count);
    if(api.showStats())dashboard();
  }
  function advance(){
    seen++;busy='Loading…';paint();
    send('next',{token:card.token},next);
  }
  function grade(ok){
    // No implicit grade: exploring, revealing and playing are not ratings.
    lastRating=ok;saving=true;failed=false;busy='Saving…';paint();
    send('grade',{token:card.token,correct:ok},()=>{saving=false;advance();});
  }
  function attempt(uci){
    if(!card || solved || api.current()!==point || failed || busy || draft)return;
    if(uci===card.answer){solved=true;message='✓ '+card.san;return true;}
    message=card.others.includes(uci)?'Also in book':'Not in line';
  }
  function retry(){
    if(!api.returnTo(point))point=api.position(card);
    message='';api.arrows();paint();
  }
  function initialize(){
    options=draft;dismiss();message=summary='';stamp++;clearTimeout(timer);
    importing=true;busy='Checking games…';api.stats();paint();
    send('options',{options},()=>{});
    send('initialize',{options},data=>{
      importing=false;busy='';
      summary=data.matched?data.matched+' moves initialized from '+data.games.toLocaleString()+' games':'No matching games. Reviews unchanged.';
      refreshStats();paint();
    });
  }
  function close(home=false,library=false){
    const wasHome=origin.home;
    clearTimeout(timer);serial++;origin=null;card=branch=point=null;dismiss();
    request({action:'training_close'},()=>{});
    app.classList.remove('practising');
    api.restore(home || wasHome,library);
  }
  function back(){
    if(!origin)return false;
    if(draft)dismiss();
    else if(api.tab()!=='progress')api.stats();
    else if(importing)close();
    else if(failed || saving)paint();
    else if(card || busy)stop();
    else close();
    return true;
  }
  function action(e){
    const button=e.target.closest('[data-train]');if(!button || button.disabled || !origin)return;
    const key=button.dataset.train;
    if(key==='reload')return catalogue();
    if(key==='library')return close(false,true);
    if(key==='drill' || key==='spaced'){drill=key==='drill';paint();return;}
    if(key==='all-start' || key==='branch')return start(key==='branch');
    if(key==='stop')return stop();
    if(key==='retry')return grade(lastRating);
    if(key==='return')return retry();
    if(key==='reveal'){retry();api.play(card.answer);paint();return;}
    if(key==='next')return advance();
    if(key==='again' || key==='good')return grade(key==='good');
    if(key==='initialize'){
      picker.innerHTML='<div class="seed-confirm"><strong>Initialize from games?</strong><p>Replace reviews in '+draft.ids.length+' selected repertoire'+(draft.ids.length===1?'':'s')+' using your current account’s completed games on the PC. Unplayed moves will be new.</p>'+btn('cancel','Cancel')+btn('confirm','Initialize')+'</div>';
      return;
    }
    if(key==='cancel')return selection();
    if(key==='confirm')return initialize();
    if(key==='back')return dismiss();
    if(key==='apply'){
      const change=changed();
      options=draft;dismiss();
      if(change && card)stop();
      summary='';refreshStats();paint();api.refresh();
      send('options',{options},()=>{});return;
    }
    if(key==='all')draft.ids=draft.ids.length===books.length?[]:books.map(b=>b.id);
    if(key.startsWith('book-')){
      const id=books[Number(key.slice(5))].id;
      draft.ids=draft.ids.includes(id)?draft.ids.filter(i=>i!==id):[...draft.ids,id];
    }
    if(key.startsWith('combo-'))draft.ids=[...draft.groups[Number(key.slice(6))]];
    if(key==='save')draft.groups=draft.groups.some(matches)?draft.groups.filter(g=>!matches(g)):[...draft.groups,[...draft.ids]];
    if(key==='alternatives')draft.alternatives=!draft.alternatives;
    selection();
  }
  api.panel.addEventListener('click',action);
  picker.onclick=tools.onclick=action;title.onclick=choose;
  return {open(info){
    serial++;origin=info;books=[];options={};stats=null;loaded=failed=saving=drill=importing=false;
    message=summary=busy='';app.classList.add('practising');
    paint();catalogue();
  },back,close,attempt,paint,choose,dashboard,
    moved(){summary='';refreshStats();paint();},
    get arrow(){return card?.new && !solved && api.current()===point?card.answer:null;},
    get showEngine(){return !draft && api.tab()==='engine';},
    get ids(){return card?[card.rep]:options.ids || [];},
    get question(){return !!card && !solved;}};
};
