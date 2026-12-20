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
  let graded=false,solved=false,saving=false,failed=false,correct=0,seen=0,firstCorrect=false;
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
        busy='';
        if(action==='grade'){saving=false;failed=true;}
        message=action==='grade'?'Review not saved':action==='options'?'Settings not saved':'Could not load training';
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
      loaded=true;message='';paint();api.refresh();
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
      '<footer><p>Drills leave review dates unchanged. Using hints before answering counts as a miss.</p>'+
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
  function start(mode){
    drill=mode;correct=seen=0;message=summary='';
    branch=api.snapshot();
    busy='Preparing…';paint();
    send('start',{options,drill,branch:api.atStart()?'':api.fen()},next);
  }
  function next(data){
    busy='';
    if(!data.token){
      summary=seen?correct+' / '+seen+' first try':data.available?'Nothing due':'No matching moves';
      stop();return;
    }
    card=data;graded=solved=saving=failed=false;message='';
    point=api.position(card);
    paint();
  }
  function stop(){
    ++serial;card=point=null;busy=message='';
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
    const status=busy || message || summary;
    let controls;
    if(busy)controls='<span role="status">'+busy+'</span>';
    else if(!loaded)controls=message?btn('reload','Retry'):'';
    else if(!books.length)controls=btn('library','Add a repertoire');
    else if(!card)controls=btn('drill',api.atStart()?'Drill all':'Drill branch')+btn('review',api.atStart()?'Spaced review':'Train branch');
    else {
      const feedback=failed?'Review not saved':message || (card.role==='alternative'?'Find the alternative':card.fen.split(' ')[1]==='b'?'Black to move':'White to move');
      controls='<span role="status">'+safe(feedback)+'</span>'+(failed?btn('retry','Retry save'):
        solved?btn('next',saving?'Saving…':card.index+1===card.total?'Finish':'Next',saving?'disabled':''):
        (at?'':btn('return',graded?'Try again':'Return'))+btn('reveal','Show move'));
    }
    if(controls!==lastTools)tools.innerHTML=lastTools=controls;
    const count=card?(drill?'Drill':'Review')+' · '+(card.total-card.index-Number(solved))+' left':status || 'Training';
    api.caption(count);
  }
  function grade(ok){
    if(graded && !failed)return;
    if(!graded){firstCorrect=ok;graded=true;seen++;if(ok)correct++;}
    if(drill)return;
    saving=true;failed=false;
    send('grade',{token:card.token,correct:ok},()=>{saving=false;paint();});
  }
  // Score only a direct attempt at the prompt. After an error keep the
  // actual move on the board so the player can analyse why it fails.
  function attempt(uci){
    if(!card || solved || api.current()!==point || failed || busy || draft)return;
    if(uci===card.answer){
      solved=true;grade(!graded);
      message='✓ '+card.san;return true;
    }else if(card.others.includes(uci))message='Also in book';
    else {grade(false);message='Not in line';}
  }
  function hint(){
    if(card && !graded && !solved){grade(false);message='Hint used';paint();}
  }
  function retry(){
    if(!api.returnTo(point))point=api.position(card);
    message='';paint();
  }
  function close(home=false,library=false){
    const wasHome=origin.home;
    serial++;origin=null;card=branch=point=null;dismiss();
    request({action:'training_stop'},()=>{});
    app.classList.remove('practising');
    api.restore(home || wasHome,library);
  }
  function back(){
    if(!origin)return false;
    if(draft)dismiss();
    else if(api.tab()!=='moves')api.notation();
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
    if(key==='review' || key==='drill')return start(key==='drill');
    if(key==='retry'){message='';grade(firstCorrect);paint();return;}
    if(key==='return')return retry();
    if(key==='reveal'){
      grade(false);retry();api.play(card.answer);paint();return;
    }
    if(key==='next'){
      busy='Loading…';paint();
      return send('next',{token:card.token},next);
    }
    if(key==='back')return dismiss();
    if(key==='apply'){
      const change=changed();
      options=draft;dismiss();
      if(change && card)stop();
      summary='';paint();api.refresh();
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
  picker.onclick=tools.onclick=action;title.onclick=choose;
  return {open(info){
    serial++;origin=info;books=[];options={};loaded=failed=saving=false;
    message=summary=busy='';app.classList.add('practising');
    paint();catalogue();
  },back,close,attempt,paint,hint,choose,
    moved(){summary='';paint();},
    get hints(){return !draft && api.tab()==='engine';},
    get ids(){return card?[card.rep]:options.ids || [];},
    get question(){return !!card && !solved;}};
};
