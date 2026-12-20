/* Training has a temporary board cursor. Only grades, never practice moves,
 * are persisted. The normal analysis workspace stays attached underneath. */
window.createOpeningTrainer=function(api){
  const {safe,request}=api;
  const setup=document.createElement('section');
  setup.id='training';setup.hidden=true;document.body.appendChild(setup);
  const title=document.createElement('span'),tools=document.createElement('nav'),status=document.createElement('div');
  title.className='practice-name';tools.className='practice-tools';status.className='practice-status';
  document.querySelector('.game-title').appendChild(title);
  document.querySelector('.analysis').prepend(status);
  document.getElementById('app').appendChild(tools);
  let books=[],options={},origin=null,card=null,serial=0,drill=false,assist=false,scope=false;
  let firstCorrect=false,graded=false,solved=false,saving=false,failed=false,feedback='',correct=0,seen=0;
  const icon=code=>'<span class="fa" aria-hidden="true">&#x'+code+';</span>';
  const btn=(key,text,extra='')=>'<button data-train="'+key+'" '+extra+'>'+text+'</button>';
  const name=b=>safe(api.privateText(b.name));
  const top=()=>'<header>'+btn('back','‹','aria-label="Back"')+'<strong>Training</strong>'+btn('home',icon('f015'),'aria-label="Home"')+'</header>';
  const toggle=(key,label,on)=>btn(key,label+'<i></i>','class="touch-switch '+(on?'on':'')+'" role="switch" aria-checked="'+on+'"');
  function send(action,body,done){
    const stamp=serial;
    request({action:'training_'+action,...body},data=>{
      if(!origin || serial!==stamp)return;
      if(data.event==='error'){
        if(action==='grade'){
          saving=false;failed=true;assist=false;api.engine(false);
          feedback='Review not saved. Retry before continuing.';paint();return;
        }
        show('<div class="practice-message">Could not load training.'+btn('setup','Try again')+'</div>');return;
      }
      done(data);
    });
  }
  function show(body){
    setup.innerHTML=top()+body;setup.hidden=false;
    document.getElementById('app').inert=true;
  }
  function catalogue(){
    show('<div class="practice-message">Loading repertoires…</div>');
    send('catalog',{},data=>{
      books=data.repertoires.filter(b=>!api.archived().includes(b.id));
      options=data.options || {};
      const valid=ids=>(ids || []).filter(id=>books.some(b=>b.id===id));
      options.groups=(options.groups || []).map(valid).filter(g=>g.length>1);
      const active=valid(api.selected());
      options.ids=valid(options.ids);
      if(!origin.home && active.length)options.ids=active;
      if(!options.ids.length)options.ids=active.length?active:books.map(b=>b.id);
      selection();
    });
  }
  const matches=g=>g.length===options.ids.length && g.every(id=>options.ids.includes(id));
  function selection(){
    if(!books.length){show('<div class="practice-message">Add or download a repertoire to start.'+btn('library','Repertoires')+'</div>');return;}
    const topY=setup.querySelector('.training-scroll')?.scrollTop || 0;
    const all=options.ids.length===books.length;
    const saved=options.groups.some(matches);
    const groups=options.groups.map((g,i)=>btn('combo-'+i,g.map(id=>name(books.find(b=>b.id===id))).join(' + '),
      'aria-pressed="'+matches(g)+'"')).join('');
    const rows=books.map((b,i)=>{
      const checked=options.ids.includes(b.id);
      return btn('book-'+i,'<i class="'+b.side+'"></i><span>'+name(b)+'</span><b>'+(checked?'✓':'')+'</b>',
        'role="checkbox" aria-checked="'+checked+'"');
    }).join('');
    show('<div class="training-scroll">'+
      (!origin.home?'<div class="train-scope">'+toggle('scope','From this position',scope)+
        (scope && origin.line?'<div dir="rtl"><bdi>'+safe(origin.line)+'</bdi></div>':'')+'</div>':'')+
      '<div class="training-count"><strong>Repertoires · '+options.ids.length+'</strong>'+btn('all',all?'Clear':'Select all')+'</div>'+
      (groups?'<div class="train-groups">'+groups+'</div>':'')+
      '<div class="training-books">'+rows+'</div>'+
      (options.ids.length>=2?btn('save',saved?'Forget this group':'+ Save this group','class="save-group"'):'')+
      '<div class="training-options">'+toggle('alternatives','Include alternatives',options.alternatives===true)+
      toggle('refutations','Refutations only',options.refutations===true)+'</div></div>'+
      '<footer><p>'+(options.refutations?'Find the reply to an opponent’s mistake.':'Due moves + up to 20 new. Hints count as a miss.')+' Drills leave review dates unchanged.</p>'+
      '<div>'+btn('drill','Drill all',options.ids.length?'':'disabled')+btn('review','Spaced review',options.ids.length?'':'disabled')+'</div></footer>');
    setup.querySelector('.training-scroll').scrollTop=topY;
  }
  function start(mode){
    drill=mode;correct=seen=0;
    show('<div class="practice-message">Preparing lines…</div>');
    send('start',{options,drill,branch:scope?origin.fen:''},next);
  }
  function next(data){
    if(!data.token){
      api.engine(false);card=null;assist=false;
      const title=seen?(drill?'Drill complete':'Review complete'):data.available?'Nothing due':'No matching moves';
      const detail=seen?correct+' of '+seen+' on the first try':data.next?'Next review: '+new Date(data.next).toLocaleString():
        scope?'Try the whole repertoire or include alternatives.':'Check your selection or try including alternatives.';
      show('<div class="practice-message"><strong>'+title+'</strong><p>'+safe(detail)+'</p>'+
        (!drill && (seen || data.available)?btn('drill','Drill all'):'')+btn('select','Training settings')+'</div>');
      return;
    }
    card=data;assist=graded=solved=saving=failed=false;feedback='';
    document.getElementById('app').inert=false;setup.hidden=true;
    title.textContent=api.privateText(card.name);
    document.getElementById('app').classList.add('practising');
    api.position(card);paint();
  }

  function paint(){
    if(!card)return;
    const side=card.fen.split(' ')[1]==='w'?'White':'Black';
    const prompt=card.role==='refutation'?'Find the refutation':card.role==='alternative'?'Find the alternative':side+' to move';
    status.innerHTML='<span>'+(drill?'Drill':'Review')+' · '+(card.index+1)+' / '+card.total+'</span><b>'+safe(solved?'✓ '+card.san:side+' to move')+'</b>';
    if(assist)api.lines();else {
      const note=solved?(card.comments||[]).map(t=>safe(api.privateText(window.pgnHints.text(t)))).join('<br>'):'';
      const line=solved?[...card.moves,card.san]:card.moves;
      const blackStart=(card.moves.length%2===1)!==(side==='Black');
      const notation=line.map((m,i)=>{
        const ply=i+Number(blackStart);
        return (ply%2===0?(ply/2+1)+'. ':i===0?'1… ':'')+m;
      }).join(' ');
      const ask=card.role==='main'?'Play your repertoire move':prompt;
      api.panel.innerHTML='<div class="practice-copy">'+(notation?'<div dir="rtl"><bdi>'+safe(notation)+'</bdi></div>':'')+
        '<strong role="status">'+safe(feedback || ask)+'</strong><p>'+note+'</p></div>';
    }
    const blocked=saving?'disabled':'';
    tools.innerHTML=btn('flip',icon('f079'),'aria-label="Flip board"')+
      btn('engine',icon('f085'),'aria-label="Engine hints" aria-pressed="'+assist+'"')+
      (failed?btn('retry','Retry save'):solved?btn('next',saving?'Saving…':card.index+1===card.total?'Finish':'Next',blocked):
        btn('reveal','Show move',blocked));
  }
  function grade(ok){
    if(graded && !failed)return;
    if(!graded){firstCorrect=ok;graded=true;seen++;if(ok)correct++;}
    if(drill)return;
    saving=true;failed=false;
    send('grade',{token:card.token,correct:ok},result=>{
      saving=false;
      if(solved && ok)feedback='Correct · next '+new Date(result.due).toLocaleDateString();
      paint();
    });
  }
  function answer(uci,reveal=false){
    if(!card || solved || !setup.hidden)return;
    if(failed){api.reset();return;}
    if(uci!==card.answer){
      if(card.others.includes(uci))feedback='Also in the book. Try another move.';
      else {grade(false);feedback='Not the course move. Try again.';}
      api.reset();paint();return;
    }
    const unaided=!graded && !reveal && !assist;
    solved=true;
    grade(unaided);assist=false;
    feedback=(unaided?'Correct':reveal?'Course move':'That’s it')+' · '+card.san;
    api.play(uci);paint();
  }
  function close(home=false,library=false){
    const wasHome=origin.home;
    serial++;origin=null;setup.hidden=true;card=null;assist=false;
    request({action:'training_stop'},()=>{});
    document.getElementById('app').classList.remove('practising');
    document.getElementById('app').inert=false;
    api.restore(home || wasHome,library);
  }
  function back(){
    if(!origin)return false;
    if(assist){assist=false;api.engine(false);paint();}
    else if(setup.hidden || !setup.querySelector('.training-scroll') && books.length){
      serial++;assist=false;card=null;api.engine(false);selection();
    } else close();
    return true;
  }
  function action(e){
    const button=e.target.closest('[data-train]');if(!button || button.disabled || !origin)return;
    const key=button.dataset.train;
    if(key==='home')return close(true);
    if(key==='back')return back();
    if(key==='setup')return catalogue();
    if(key==='library')return close(false,true);
    if(key==='review' || key==='drill')return start(key==='drill');
    if(key==='flip')return api.flip();
    if(key==='engine'){
      if(!assist && !api.hasEngine()){feedback='Enable an engine in Analysis settings first.';paint();return;}
      assist=!assist;
      if(assist && !solved)grade(false);
      api.engine(assist);paint();return;
    }
    if(key==='retry'){feedback=solved?'✓ '+card.san:'Try again.';grade(firstCorrect);paint();return;}
    if(key==='reveal')return answer(card.answer,true);
    if(key==='next'){
      button.disabled=true;assist=false;api.engine(false);
      return send('next',{token:card.token},next);
    }
    if(key==='scope')scope=!scope;
    if(key==='all')options.ids=options.ids.length===books.length?[]:books.map(b=>b.id);
    if(key.startsWith('book-')){
      const id=books[Number(key.slice(5))].id;
      options.ids=options.ids.includes(id)?options.ids.filter(i=>i!==id):[...options.ids,id];
    }
    if(key.startsWith('combo-'))options.ids=[...options.groups[Number(key.slice(6))]];
    if(key==='save'){
      options.groups=options.groups.some(matches)?options.groups.filter(g=>!matches(g)):[...options.groups,[...options.ids]];
      send('options',{options},()=>{});
    }
    if(key==='alternatives' || key==='refutations')options[key]=!options[key];
    selection();
  }
  setup.onclick=tools.onclick=action;
  return {open(info){
    serial++;origin=info;scope=!origin.home;books=[];catalogue();
  },back,close,answer,paint,
    get active(){return !!origin;},
    get hints(){return !!card && assist;},
    get ready(){return !!card && !solved && !failed;},
    get visible(){return !!card && setup.hidden;}};
};
