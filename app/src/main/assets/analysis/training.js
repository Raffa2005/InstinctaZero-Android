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
  let solved=false,saving=false,failed=false,seen=0;
  let busy='',message='',summary='',draft=null,loaded=false;
  const icon=code=>'<span class="fa" aria-hidden="true">&#x'+code+';</span>';
  const btn=(key,text,extra='')=>'<button data-train="'+key+'" '+extra+'>'+text+'</button>';
  const name=b=>safe(api.privateText(b.name));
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
      setToday(data.today);
      delete options.refutations;delete options.alternatives;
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
  const modes={
    off:['Off','Wait for Next after every move.'],
    familiar:['Familiar','Pause on new moves and at the end of a line.'],
    always:['Always','Continue after every correct move.']
  };
  function continuationPicker(){
    const mode=Object.hasOwn(modes,draft.continueMode)?draft.continueMode:'familiar';
    const choices=Object.entries(modes).map(([key,[label]])=>
      btn('mode-'+key,label,'aria-pressed="'+(mode===key)+'"')).join('');
    return '<div class="continue-mode"><span>Auto-continue</span><div role="group" aria-label="Auto-continue">'+
      choices+'</div></div><p>'+modes[mode][1]+'</p>';
  }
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
      '</div>'+
      (!card?btn('initialize','Initialize from games','class="initialize" '+(draft.ids.length?'':'disabled')):'')+
      '<footer>'+continuationPicker()+
      btn('games','Update reviews from new games<span></span>','role="switch" aria-checked="'+(draft.gameReviews!==false)+'"')+
      btn('replay','Replay from start when backtracking<span></span>','role="switch" aria-checked="'+!!draft.replayBranches+'"')+
      btn('apply',card && changed()?'End session & apply':'Done',draft.ids.length?'':'disabled')+'</footer>';
    picker.hidden=false;app.inert=true;
    picker.querySelector('.training-scroll').scrollTop=topY;
  }
  const changed=()=>!matches(options.ids);
  function choose(){
    if(!loaded || !books.length || busy || saving || failed)return;
    pause();
    draft={...options,ids:[...options.ids],groups:[...options.groups]};
    selection();
  }
  function dismiss(){
    activityRequest++;picker.classList.remove('activity');
    picker.hidden=true;picker.replaceChildren();app.inert=false;draft=null;
  }
  let today,midnight,activityRequest=0,week=0;
  const number=x=>x.toLocaleString();
  const total=d=>d.new+d.correct+d.missed+d.drill;
  function setToday(day){
    today=day;
    clearTimeout(midnight);
    if(!day)return;
    const tomorrow=new Date();
    tomorrow.setHours(24,0,0,100);
    midnight=setTimeout(()=>activity(0,true),Math.max(1000,tomorrow-Date.now()));
  }
  function activity(offset,background=false){
    if(!background){
      if(busy || saving || failed)return;
      pause();picker.classList.add('activity');picker.hidden=false;app.inert=true;
    }
    const id=++activityRequest;
    request({action:'training_activity',week:offset},data=>{
      if(!origin || id!==activityRequest)return;
      if(!data.days){
        if(!background){dismiss();message='Daily activity unavailable';paint();}
        return;
      }
      if(!offset){setToday(data.days[0]);paint();}
      if(background && (!picker.classList.contains('activity') || week))return;
      week=offset;
      const days=data.days;
      const date=d=>new Date(d.date+'T12:00:00').toLocaleDateString('en-GB',{day:'numeric',month:'short'});
      const sums={new:0,correct:0,missed:0,drill:0};
      const row=(d,label)=>'<tr><th scope="row">'+label+'</th><td>'+number(total(d))+'</td>'+
        Object.keys(sums).map(k=>'<td>'+(d[k]?number(d[k]):'–')+'</td>').join('')+'</tr>';
      const rows=days.map((d,i)=>{
        for(const k in sums)sums[k]+=d[k];
        return row(d,!i && !week?'Today':date(d));
      }).join('');
      const recalls=sums.correct+sums.missed;
      picker.innerHTML='<section role="dialog" aria-modal="true" aria-label="Daily activity">'+
        '<header><strong>Daily activity</strong>'+btn('back',icon('f00d'),'aria-label="Close"')+'</header>'+
        '<div class="activity-range">'+btn('earlier',icon('f104'),'aria-label="Previous week"')+
        '<b>'+date(days.at(-1))+' – '+date(days[0])+' '+days[0].date.slice(0,4)+'</b>'+
        btn('later',icon('f105'),'aria-label="Next week" '+(!week?'disabled':''))+'</div>'+
        '<table><thead><tr><th>Day</th><th>Moves</th><th>New</th><th>Right</th><th>Missed</th><th>Drill</th></tr></thead>'+
        '<tbody>'+rows+'</tbody><tfoot>'+row(sums,'Total')+'</tfoot></table>'+
        '<p>All repertoires'+(recalls?' · '+Math.round(100*sums.correct/recalls)+'% recall':'')+'</p></section>';
    });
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
  function exploring(){
    return !!(card && point && !busy && (lesson || solved || revealed) &&
      api.current()!==point && api.current()!==answerNode);
  }
  let lastDashboard,shownNode;
  // A missed answer is already on the board as an arrow. Hide the following
  // notation, not the explanation, and remember taps through grade callbacks.
  const exposed=new Set();
  const notation=/(?:\b\d+\s*\.{1,3}\s*|…\s*|\b)(?:[O0]-[O0](?:-[O0])?|[KQRBN][a-h]?[1-8]?[-x×]?[a-h][1-8]|[a-h](?:[1-8]?[-x×][a-h])?[1-8](?:=?[QRBN])?)\b[+#?!]*/g;
  function explanation(text,note){
    let html='',start=0;
    for(const match of text.matchAll(notation)){
      const key=api.current().id+':'+note+':'+match.index;
      html+=safe(text.slice(start,match.index));
      const move=safe(match[0]);
      html+=exposed.has(key)?move:'<button data-train="reveal" data-token="'+key+'" aria-label="Reveal move">'+move+'</button>';
      start=match.index+match[0].length;
    }
    return html+safe(text.slice(start));
  }
  function dashboard(){
    const n=stats?.positions || 0;
    const label=card?(scoped?'Branch':'All positions'):scoped?'This branch':'All positions';
    const mode=card?'':'<div class="practice-mode">'+btn('spaced','Review','aria-pressed="'+!drill+'"')+btn('drill','Drill','aria-pressed="'+drill+'"')+'</div>';
    const daily=today?btn('activity','Today<span>'+number(total(today))+'<span class="unit">'+(total(today)===1?' move':' moves')+
      '</span> · '+number(today.new)+' new</span>'+icon('f105'),'aria-haspopup="dialog"'):'';
    const output=stats?'<section class="progress-stats"><header><b>'+label+' · '+number(n)+'</b>'+mode+'</header>'+
      '<svg class="progress-track" aria-hidden="true"><rect width="100%" height="100%"/><rect class="learning" width="'+100*(stats.known+stats.learning)/(n||1)+'%" height="100%"/><rect class="known" width="'+100*stats.known/(n||1)+'%" height="100%"/></svg>'+
      '<div class="progress-grid">'+['known','learning','new','due'].map(k=>'<div class="'+k+'"><b>'+number(stats[k])+'</b><span>'+k+'</span></div>').join('')+'</div>'+daily+'</section>':mode;
    const note=summary || (importing?busy:'');
    const missed=revealed && (api.current()===point || api.current()===answerNode);
    const comments=studyNote() || missed?api.lessonNotes(missed && api.current()===point?revealed:null).notes.map((n,i)=>{
      const text=api.privateText(n.text);
      return '<p class="lesson-note">'+(missed?explanation(text,i):safe(text))+'</p>';
    }).join(''):'';
    const actions=exploring()?api.studyActions():'';
    const html='<div class="training-dashboard">'+comments+actions+output+
      (note?'<p role="status">'+safe(note)+'</p>':'')+'</div>';
    const entering=!api.panel.querySelector('.training-dashboard');
    if(lastDashboard!==html || entering){
      api.panel.innerHTML=lastDashboard=html;
      if(actions)api.bindActions();
      if(entering || shownNode!==api.current())api.panel.scrollTop=0;
      shownNode=api.current();
    }
  }
  let branchFen="";
  const answered=new Set();
  function start(onlyBranch){
    clearTimeout(timer);stamp++;scoped=onlyBranch;seen=0;message=summary='';
    branch=true;stats=null;
    busy='Preparing…';paint();
    branchFen=scoped?api.fen():'';
    send('start',{options,drill,branch:branchFen},next);
  }
  let remaining=[],lesson=null,revealed=null,pendingSave=null;
  let transition,walking=false,autoPending=false,answerNode=null,pauseMove=null;
  let tail=null,playingReply=false;
  function pause(){
    if(tail && api.current()===answerNode){autoPending=false;return;}
    if(!autoPending && !tail)return;
    tail=null;
    clearTimeout(transition);autoPending=false;paint();
  }
  function cancelTransition(){
    clearTimeout(transition);tail=null;walking=autoPending=false;
    app.classList.remove('training-playing');
  }
  function next(data){
    busy='';saving=false;
    if(!data.token){
      const text=seen?(drill?'Drilled ':'Reviewed ')+seen+' positions':data.available?'Nothing due':'No matching moves';
      stop();summary=text;paint();return;
    }
    const replay=!!card && !!options.replayBranches;
    answered.clear();stats=data.stats;card=data;solved=failed=false;message='';
    remaining=[...card.answers];lesson=remaining.find(a=>a.new);revealed=point=answerNode=pauseMove=null;autoPending=false;
    const steps=api.position(card,false,replay);
    function follow(){
      if(!steps.length){
        cancelTransition();point=api.current();busy='';if(lesson)api.refresh();api.arrows();paint();return;
      }
      const step=steps.shift();
      busy='Playing line…';walking=true;app.classList.add('training-playing');paint();
      transition=setTimeout(()=>{api.follow(step.node);follow();},step.delay);
    }
    follow();
  }
  function stop(){
    ++serial;cancelTransition();
    card=point=answerNode=pauseMove=null;remaining=[];pendingSave=null;busy=message='';failed=saving=solved=false;revealed=null;
    request({action:'training_stop'},()=>{});
    branch=false;api.arrows();api.refresh();refreshStats();paint();
  }
  let lastTitle,lastTools;
  function paint(){
    if(!origin || !app.classList.contains('practising'))return;
    const ids=options.ids || [],single=books.find(b=>b.id===ids[0]);
    const label=card?safe(api.privateText(card.name)):ids.length===1 && single?name(single):ids.length?ids.length+' repertoires':'Training';
    title.disabled=!books.length || !!busy || saving || failed;
    const caption='<span>'+label+'</span>'+(!books.length?'':icon('f107'));
    if(caption!==lastTitle)title.innerHTML=lastTitle=caption;
    const status=busy || message || (summary.startsWith('Check')?'Check paired PC':
      summary.startsWith('No matching games')?'No matches':summary.includes('initialized')?'Reviews initialized':summary);
    let controls;
    const stopButton=btn('stop',icon('f04d'),'aria-label="Stop training" '+(saving?'disabled':''));
    if(busy)controls=(branch?stopButton:'')+'<span role="status">'+busy+'</span>';
    else if(!loaded)controls=message?btn('reload','Reload'):'';
    else if(!books.length)controls=btn('library','Add a repertoire');
    else if(!card){
      const label=drill?'Drill':'Train';
      controls=btn('all-start',label+' all')+(api.atStart()?'':btn('branch',label+' branch'));
    }else{
      const count=card.answers.length>1 ? remaining.length+' to play' : '';
      const feedback=failed?'Not saved':message || (lesson?'Learn '+lesson.san:count || (card.fen.split(' ')[1]==='w'?'White to move':'Black to move'));
      const resume=answerNode || point;
      const away=resume && api.current()!==resume;
      const end=solved && !failed && !autoPending && api.current()===answerNode && api.atBookEnd();
      const prompt=away && !failed ? btn('resume',icon('f0e2')+' Back to training') :
        '<span role="status">'+safe(feedback)+(end?' · End of line':'')+'</span>';
      const manual=revealed || (solved && !autoPending);
      const study=!away && studyNote() && api.tab()!=='repertoire' && !autoPending ? btn('study',icon('f075')+' Study') : '';
      controls=stopButton+prompt+(failed?btn('save-review','Save review'):study+(
        manual?btn('next','Next',saving || tail?'disabled':''):''));
    }
    // Feedback belongs to this attempt, never to a position visited while studying it.
    const result=!card || busy || failed ? '' :
      revealed && (api.current()===point || api.current()===answerNode) ? 'miss' :
      solved && !lesson && api.current()===answerNode ? 'correct' : '';
    if(tools.dataset.result!==result)tools.dataset.result=result;
    if(controls!==lastTools)tools.innerHTML=lastTools=controls;
    const count=card?(drill?'Drill':'Review')+' · '+(card.total-card.index-Number(solved && !remaining.length))+' left':status || 'Training';
    api.caption(count);
    if(api.showStats())dashboard();
  }
  function edited(kind){
    if(!card){refreshStats();return;}
    if(kind==='comment' || kind==='reset_comment')return;
    clearTimeout(transition);tail=null;pause();
    const previous=card;
    busy='Updating…';paint();
    send('refresh',{token:card.token,options,drill,branch:branchFen},data=>{
      if(card!==previous)return;
      busy='';
      if(!data.retained){next(data);return;}
      card=data;stats=data.stats;
      remaining=card.answers.filter(a=>!answered.has(a.uci));
      if(!solved && !revealed){
        if(!remaining.length){advance();return;}
        lesson=remaining.find(a=>a.new);message='';
      }
      if(previous.reps.join()!==data.reps.join())api.refresh();
      api.arrows();paint();
    });
  }
  function advance(){
    seen++;busy='Loading…';paint();
    send('next',{token:card.token},next);
  }
  function saveAnswer(uci,correct,done){
    pendingSave=()=>saveAnswer(uci,correct,done);
    saving=true;failed=false;
    send('grade',{token:card.token,uci,correct},data=>{
      saving=false;pendingSave=null;
      if(data.today)setToday(data.today);
      stats=data.stats;done();paint();
    });
  }
  function studyNote(){
    return !!(card && point && lesson && !revealed && !busy);
  }
  function miss(){
    // Only unaided recall reaches this path, never a guided introduction.
    const answer=remaining.shift();
    answered.add(answer.uci);revealed=answer.uci;
    pauseMove=answer.lineEnd?answer.uci:null;
    message='Missed · '+answer.san;
    exposed.clear();
    api.stats();api.refresh();api.arrows();
    saveAnswer(answer.uci,false,()=>{});
    paint();
  }
  function finishAnswer(){
    if(saving || failed || tail?.waiting)return;
    if(!tail?.reply){
      tail=null;
      if(autoPending)transition=setTimeout(continueQuestion,300);
      paint();return;
    }
    const {reply}=tail;
    transition=setTimeout(()=>{
      if(!tail || api.current()!==answerNode)return;
      tail=null;playingReply=true;
      try{api.play(reply.uci);}finally{playingReply=false;}
      if(autoPending)transition=setTimeout(continueQuestion,600);
      paint();
    },300);
  }
  function replies(reply){
    if(!tail?.waiting || api.current()!==answerNode)return;
    tail={reply};finishAnswer();
  }
  function attempt(uci){
    if(playingReply)return true;
    if(!card || solved || api.current()!==point || failed || saving || busy || draft)return;
    const answer=remaining.find(a=>a.uci===uci);
    if(!answer && uci!==revealed && answered.has(uci)){
      if(!revealed)message='Already played · Try another';
      paint();
      return false;
    }
    // Exploring an idea is not an attempt while an answer is on the board.
    // Back to training restores the same arrow and outstanding answers.
    if(revealed===uci){
      // Following the correction arrow is study, not a second grade.
      solved=true;
      tail=pauseMove?{waiting:true}:null;
      return true;
    }
    if(revealed || (lesson && uci!==lesson.uci))return;
    if(!answer){
      const bookMove=card.bookReplies?.[uci];
      if(!bookMove){miss();return false;}
      // Study this valid continuation without grading a different move. Next
      // returns to the outstanding answers, just like between alternatives.
      answered.add(uci);solved=true;autoPending=false;tail=null;pauseMove=null;
      message='✓ '+bookMove+' · Book move';
      return true;
    }
    answered.add(uci);remaining=remaining.filter(a=>a!==answer);
    solved=true;
    pauseMove=answer.lineEnd?uci:null;
    const mode=options.continueMode;
    autoPending=mode==='always' || (mode!=='off' && !answer.new && !answer.lineEnd);
    // lineEnd schedules a pause before a different question, not necessarily a book leaf.
    message='✓ '+answer.san;
    tail=answer.lineEnd?{waiting:true}:null;
    saveAnswer(uci,true,finishAnswer);
    return true;
  }
  function continueQuestion(){
    autoPending=false;tail=null;answerNode=pauseMove=null;
    if(!remaining.length){advance();return;}
    solved=false;lesson=remaining.find(a=>a.new);revealed=null;message='';
    returnToQuestion();
  }
  function returnToQuestion(){
    if(api.current()!==point && !api.returnTo(point)){
      api.position(card,true);point=api.current();
    }
    api.arrows();paint();
  }
  function resume(){
    if(answerNode && api.returnTo(answerNode))return;
    answerNode=null;
    returnToQuestion();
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
    setToday(null);
    clearTimeout(timer);cancelTransition();serial++;origin=null;card=branch=point=answerNode=pauseMove=pendingSave=null;dismiss();
    request({action:'training_close'},()=>{});
    app.classList.remove('practising');
    api.restore(home || wasHome,library);
  }
  function back(){
    if(!origin)return false;
    if(!picker.hidden)dismiss();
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
    if(key==='reveal'){exposed.add(button.dataset.token);dashboard();return;}
    if(key==='activity')return activity(0);
    if(key==='earlier')return activity(week+1);
    if(key==='later')return activity(week-1);
    if(key==='reload')return catalogue();
    if(key==='library')return close(false,true);
    if(key==='drill' || key==='spaced'){drill=key==='drill';paint();return;}
    if(key==='all-start' || key==='branch')return start(key==='branch');
    if(key==='stop')return stop();
    if(key==='save-review')return pendingSave?.();
    if(key==='study' && studyNote())return api.study();
    if(key==='resume')return resume();
    if(key==='next' && (revealed || solved && !autoPending) && !saving && !failed)return continueQuestion();
    if(key==='games'){draft.gameReviews=draft.gameReviews===false;selection();return;}
    if(key==='replay'){draft.replayBranches=!draft.replayBranches;selection();return;}
    if(key.startsWith('mode-')){draft.continueMode=key.slice(5);selection();return;}
    if(key==='initialize'){
      picker.innerHTML='<div class="seed-confirm"><strong>Initialize from games?</strong><p>Replace reviews in '+draft.ids.length+' selected repertoire'+(draft.ids.length===1?'':'s')+' using your current account’s completed games on the PC. Unplayed moves will be new.</p>'+btn('cancel','Cancel')+btn('confirm','Initialize')+'</div>';
      return;
    }
    if(key==='cancel')return selection();
    if(key==='confirm')return initialize();
    if(key==='back')return dismiss();
    if(key==='apply'){
      const change=changed();
      if(options.gameReviews===false && draft.gameReviews)draft.gamesFrom=Date.now();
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
    selection();
  }
  window.InstinctaZero.onOpeningGames=()=>{if(origin && !card && !busy)refreshStats();};
  api.panel.addEventListener('click',action);
  picker.onclick=tools.onclick=action;title.onclick=choose;
  return {open(info){
    serial++;origin=info;books=[];options={};stats=null;loaded=failed=saving=drill=importing=solved=false;
    message=summary=busy='';app.classList.add('practising');
    paint();catalogue();
  },back,close,attempt,paint,choose,dashboard,replies,
    pause,studyNote,exploring,
    played(node){
      answerNode=node;
      if(playingReply)message+=' · '+node.san;
    },
    moved(){
      if(answerNode && api.current()!==answerNode)pause();
      summary='';refreshStats();paint();
    },
    edited,
    get locked(){return !!(walking || card && (saving || failed || busy));},
    get arrow(){return card && !solved && api.current()===point?revealed || lesson?.uci:null;},
    get feedback(){return !!revealed;},
    get canVisit(){return loaded && !busy && !saving && !failed && !tail;},
    get course(){return {rep:card?.rep,game:card?.game};},
    get atPause(){
      const node=api.current();
      return !!pauseMove && (node===answerNode || node.parent===point && api.uci(node)===pauseMove);
    },
    get showEngine(){return !draft && api.tab()==='engine';},
    get ids(){return card?card.reps:options.ids || [];},
    get question(){return !!card && !solved && !revealed && api.current()===point;}};
};
