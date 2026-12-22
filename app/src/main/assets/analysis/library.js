(function(){
  'use strict';
  window.installLibrary=function(api){
    const bridge=()=>window.InstinctaZeroNative;
    const privacy=window.InstinctaZeroPrivacy;
    const host=document.createElement('section');
    host.id='library';host.hidden=true;
    document.body.appendChild(host);
    const pending=new Map(), stack=[];
    let page=null, generation=0, home=false;
    const call=q=>new Promise((resolve,reject)=>{
      const key=bridge().libraryRequest(JSON.stringify(q));
      pending.set(key,{resolve,reject});
    });
    function received(id,raw){
      const data=JSON.parse(raw);
      if(!id){if(data.file)show({type:'list',...data});else message(data.message);return;}
      const job=pending.get(id);if(!job)return;
      pending.delete(id);
      if(data.event==='error')job.reject(new Error(data.message));
      else job.resolve(data);
    }
    function message(value){
      if(host.hidden){api.notice(value);return;}
      const el=host.querySelector('[role=status]');
      if(el)el.textContent=value;
    }
    function element(tag,label,cls=''){
      const el=document.createElement(tag);el.className=cls;el.textContent=label;return el;
    }
    function action(text,fn,cls=''){
      const el=element('button',text,cls);
      el.onclick=async()=>{
        if(el.disabled)return;
        el.disabled=true;
        try{await fn();}catch(e){message(e.message || 'Could not open item.');}
        finally{el.disabled=false;}
      };
      return el;
    }
    const icon=value=>element('span',value,'fa');
    const itemKey=item=>item.slot || [item.rep || item.file,item.n || ''].join(':');
    function mark(el,item){
      if(page?.last===itemKey(item))el.setAttribute('aria-current','true');
      return el;
    }
    function boardName(item){return item.fromGames || item.slot?.startsWith('game:')?privacy.text(item.name):item.name;}
    function row(symbol,title,meta,select){
      const button=action('',select,'shelf-row'),label=element('span',title);
      if(meta)label.append(element('small',meta));
      button.append(icon(symbol),label,icon('\uf105'));
      return button;
    }
    function thumbnail(fen,black=false,last=''){
      const board=element('span','','mini-board');
      const files='abcdefgh';
      const pieces=(fen || '').split(' ')[0].replace(/[1-8]/g,n=>'.'.repeat(+n)).replaceAll('/','');
      if(pieces.length!==64)return board;
      for(let i=0;i<64;i++){
        const sq=files[i%8]+(8-Math.floor(i/8)),n=black?63-i:i,p=pieces[i];
        if(p==='.' && !last.includes(sq))continue;
        const cell=element('span','','mini-square');
        cell.style.left=(n%8*12.5)+'%';cell.style.top=(Math.floor(n/8)*12.5)+'%';
        if(last.includes(sq))cell.classList.add('last');
        if(/[pbnrqk]/i.test(p))cell.style.backgroundImage='url("pieces/'+(p===p.toUpperCase()?'w':'b')+p.toUpperCase()+'.svg")';
        board.append(cell);
      }
      return board;
    }
    function check(label,value,change){
      const el=element('label','','library-check');
      const input=document.createElement('input');input.type='checkbox';input.checked=!!value;
      input.onchange=()=>change(input.checked);
      el.append(input,document.createTextNode(label));return el;
    }
    function input(placeholder,value,change){
      const el=document.createElement('input');el.type='search';el.placeholder=placeholder;
      el.autocomplete='off';el.spellcheck=false;el.value=value || '';el.setAttribute('aria-label',placeholder);
      el.oninput=()=>change(el.value);return el;
    }
    const scroll=()=>host.querySelector('main')?.scrollTop || 0;
    let origin=null, sequence=null, index=-1, leaving=false;
    const parents=[];
    let nativeBoard=false;
    function close(){
      ++generation;
      host.hidden=true;
      host.replaceChildren();
      api.cover(false);
    }
    function back(){
      if(dismiss())return true;
      if(leaving)return true;
      if(host.hidden){
        if(nativeBoard)return false;
        if(!page)return false;
        show(page,false,-1);
      }else if(stack.length)show(stack.pop(),false,-1);
      else leave();
      return true;
    }
    async function leave(){
      if(leaving)return;
      leaving=true;
      try{
        const previous=origin, exit=home;
        if(!exit && previous && previous.slot!==api.slot()){
          const state=await call({action:'open',slot:previous.slot});
          if(!api.open(state))throw Error('Could not restore board.');
        }
        const parent=parents.pop();
        page=parent?.page || null;
        stack.splice(0,stack.length,...(parent?.stack || []));
        sequence=parent?.sequence || null;index=parent?.index ?? -1;
        home=parent?.home || false;origin=parent?.origin || null;
        close();
        if(exit)bridge().leaveAnalysis();
        else {api.resume(previous);window.enterBoard(-1);}
      }catch(e){message(e.message);}
      finally{leaving=false;}
    }
    function controls(...items){
      const el=element('div','','shelf-actions');el.append(...items);return el;
    }
    function begin(){
      if(page)page.scroll=scroll();
    }
    async function open(query,items=null,at=-1,current=null,visit=null){
      const epoch=++generation;
      if(!api.save())return;
      const fromList=!host.hidden;
      if(fromList)begin();
      const state=await call({action:'open',slot:query.slot,file:query.file,rep:query.rep,n:query.n});
      if(epoch!==generation || (current && !current()))return;
      if(query.notation)state.tab='moves';
      if(!state.v)throw Error('Board not found.');
      if(query.n){
        state.course={file:query.file,rep:query.rep,n:query.n,count:query.count,name:query.courseName};
        if(query.name)state.title=query.name;
      }
      if(query.target){
        const nodes=new Map(state.nodes.map(node=>[node.id,node]));
        const matches=n=>n?.fen?.split(' ').slice(0,4).join(' ')===query.target;
        let node=nodes.get(query.node);
        const root=state.initialFen.split(' ').slice(0,4).join(' ')===query.target;
        if(!matches(node))node=root?null:state.nodes.find(matches);
        if(!node && !root)throw Error('This position is no longer in the chapter.');
        const path=[];
        while(node){path.push(node.u);node=nodes.get(node.p);}
        state.cursor=path.reverse();state.tab='moves';
      }
      if(visit)return visit(state);
      const old=sequence, prior=index;
      sequence=items;index=at;
      if(!api.open(state)){sequence=old;index=prior;throw Error('Could not load this chapter.');}
      if(page)page.last=itemKey(query);
      close();
      if(fromList || query.notation)window.enterBoard(1);
    }
    const dialog=element('dialog','','pgn-dialog');
    dialog.setAttribute('aria-label','Share PGN');
    document.body.append(dialog);
    dialog.onclick=e=>{if(e.target===dialog)dialog.close();};
    function dismiss(){
      if(dialog.open){dialog.close();return true;}
      if(!setup.hidden){picker.back();return true;}
      return false;
    }
    function present(title,...items){
      const box=element('div','');
      dialog.setAttribute('aria-label',title);
      box.append(element('strong',title),...items,action('Cancel',()=>dialog.close()));
      dialog.replaceChildren(box);
      if(!dialog.open)dialog.showModal();
    }
    function option(label,fn){
      return action(label,()=>{dialog.close();return fn();});
    }
    async function paste(kind,current){
      const epoch=generation;
      const data=await call({action:'paste',kind});
      if(!current() || epoch!==generation)return;
      if(data.fen){
        if(!api.pasteFen(data.fen))throw Error();
      }else if(data.count===1){
        await open({file:data.file,rep:data.rep,n:1,count:1,courseName:data.name,notation:true},null,-1,current);
      }else{
        home=true;
        show({type:'list',...data},false);
      }
    }
    function sharing(q){
      const status=element('p','');
      async function send(what){
        if(!dialog.open)return;
        try{
          const result=await call({...q,action:what});
          dialog.close();
          if(what==='copy')message('PGN copied.');
          if(result.exported)message('PGN saved.');
        }catch(e){status.textContent=e.message;}
      }
      const warning=privacy.enabled?[element('p','Original names and comments are included.')]:[];
      present('Share PGN',...warning,status,action('Copy PGN',()=>send('copy')),
        action('Share PGN…',()=>send('share')),action('Save file…',()=>send('export')));
    }
    function list(box,items,make){
      const at=page?.last?items.findIndex(i=>itemKey(i)===page.last):-1;
      let first=Math.max(0,at-25),next=first;
      if(first){
        const earlier=action('Earlier chapters',()=>{
          const end=first;first=Math.max(0,end-60);
          for(let i=end-1;i>=first;i--)earlier.after(make(items[i],i));
          if(!first)earlier.remove();
        });
        box.append(earlier);
      }
      const more=action('Show more',()=>{
        more.remove();
        draw();
      });
      function draw(){
        const end=Math.min(items.length,next+60);
        for(;next<end;next++)box.append(make(items[next],next));
        if(page)page.shown=next;
        if(next<items.length)box.append(more);
      }
      draw();
    }
    // A scratch board keeps search moves out of the active game's tree and History.
    const setup=element('section','','move-setup');
    setup.hidden=true;
    let picker;
    function enterMoves(fen,black,done){
      if(!picker){
        const Chess=window.InstinctaZeroChessRules.Chess;
        const chess=new Chess(),board=element('div','','board'),frame=element('div','','cburnett');
        let moves=[],line=[],finish,choices=null;
        const heading=element('header',''), notation=element('p','');
        const cancel=action('‹',()=>dismiss());
        cancel.setAttribute('aria-label','Back');
        heading.append(cancel,element('strong','Enter moves'));
        frame.append(board);
        const undo=action('Undo',()=>{
          if(line.length){chess.undo();line.pop();sync();}
        });
        const flip=action('Flip',()=>{ground.toggleOrientation();sync();});
        const start=action('Start position',()=>{chess.reset();line=[];sync();});
        const accept=action('Use position',()=>{
          const position=chess.fen(),orientation=ground.state.orientation==='black';
          dismiss();
          finish(position,orientation);
        },'accent');
        const bar=controls(undo,flip);
        setup.append(heading,frame,notation,bar,start,accept);
        const ground=window.LegacyChessground(board,{fen:chess.fen(),orientation:'white',turnColor:'white',
          coordinates:true,animation:{enabled:true,duration:100},movable:{color:'both',free:false,dests:{},showDests:true},
          selectable:{enabled:true},draggable:{enabled:true,magnified:false},events:{move:play}});
        function play(from,to){
          if(setup.hidden || choices)return;
          const options=moves.filter(m=>m.from===from && m.to===to);
          if(!options.length)return sync();
          function commit(move){
            line.push(chess.move({from,to,promotion:move.promotion}));
            sync();
          }
          if(!options[0].promotion)return commit(options[0]);
          choices=controls(...options.map(m=>action(m.promotion.toUpperCase(),()=>commit(m))),action('×',sync));
          bar.before(choices);bar.hidden=start.hidden=accept.hidden=true;
        }
        const clicks=window.InstinctaClickChess?.bindDestinationInput({element:board,ground,
          enabled:()=>!setup.hidden && !choices,
          canTap:to=>api.smart() && moves.some(m=>m.to===to),
          tap:to=>{
            const best=window.InstinctaClickChess.ranker.rank(chess.fen(),moves,to,line.slice(-2))[0];
            if(best)play(best.from,to);
          },correction:()=>line.at(-1),undo:()=>{undo.click();return true;},clear:()=>{}});
        function sync(){
          choices?.remove();choices=null;bar.hidden=start.hidden=accept.hidden=false;
          undo.disabled=!line.length;
          clicks?.cancel();ground.cancelMove();
          moves=chess.moves({verbose:true});
          const dests={};
          for(const m of moves)(dests[m.from] ||= []).push(m.to);
          const last=line.at(-1),turnColor=chess.turn()==='w'?'white':'black';
          ground.set({fen:chess.fen(),turnColor,dests,lastMove:last?[last.from,last.to]:null});
          notation.textContent=line.map(m=>m.san).join(' ') || (turnColor==='white'?'White':'Black')+' to move';
          notation.scrollLeft=notation.scrollWidth;
        }
        picker={
          open(fen,black,done){
            finish=done;
            chess.load(fen.split(' ').length===4?fen+' 0 1':fen);
            line=[];
            if(black!==(ground.state.orientation==='black'))ground.toggleOrientation();
            sync();ground.setBounds(board.getBoundingClientRect());ground.redrawSync();
          },
          back(){
            if(choices)sync();
            else{clicks?.cancel();ground.cancelMove();setup.hidden=true;}
          }
        };
      }
      host.append(setup);setup.hidden=false;
      picker.open(fen,black,done);
      window.enterView(setup.querySelector('header'),18,0);
    }
    function positionFilter(container,q,refresh,optional=false){
      const update=change=>{
        Object.assign(q,change,{scroll:0});
        if(q.byPosition && !q.fen){q.fen=q.baseFen;q.black=q.baseBlack;}
        refresh();
      };
      q.baseFen ||= api.fen();q.baseBlack ??= api.black();
      const fen=q.fen || q.baseFen, black=q.black ?? q.baseBlack;
      const done=(position,orientation)=>{
        host.hidden=false;
        if(position)update({fen:position.split(' ').slice(0,4).join(' '),black:orientation,byPosition:true});
      };
      const play=()=>enterMoves(fen,black,done);
      const use=action('',play,'position-pick');
      use.setAttribute('aria-label','Enter moves');
      use.append(thumbnail(fen,black));
      const flags=element('div','','position-tools');
      flags.append(action('Enter moves',play),action('Board editor',()=>{
        host.hidden=true;
        api.pick(fen,black,done);
      }));
      if(fen!==q.baseFen)flags.append(action('Use current board',()=>update({fen:q.baseFen,black:q.baseBlack,byPosition:true})));
      const block=element('div','','position-filter');block.append(use,flags);container.append(block);
      const near=check('Include similar positions',q.near,on=>update({near:on,byPosition:true}));
      if(optional){
        container.append(check('Match this position',q.byPosition,on=>update({byPosition:on})),near);
      }else{
        const more=element('details','','search-options');
        more.open=!!q.options;
        more.ontoggle=()=>{q.options=more.open;};
        more.append(element('summary',q.analyses?'Analyses':q.near?'Similar positions':'Search options'),
          near,check('Search analyses instead',q.analyses,analyses=>update({analyses})));
        container.append(more);
      }
    }
    function searchArgs(q){
      return {action:'search',fen:q.fen || api.fen(),near:!!q.near,rep:q.rep,file:q.file,analyses:!!q.analyses};
    }
    function gameName(item){
      const player=side=>[item[side],item[side+'Elo']?'('+item[side+'Elo']+')':''].join(' ').trim();
      const names=['White','Black'].map(player).filter(Boolean).join(' – ');
      const generic=['White','Black'].every(k=>/^(player|opponent|white|black|unknown|\?)?$/i.test(item[k] || ''));
      const title=generic || !names || !item.name.includes(item.White || names)?item.name:names;
      return title || 'Chapter '+item.n;
    }
    function entry(item,click){
      const el=action('',click,'database-entry');
      const main=element('span',item.n+'. '+gameName(item));
      if(item.Result)main.append(element('b','  '+item.Result));
      const extra=[item.Event,item.Round && '('+item.Round+')',item.Date,item.Opening,item.Variation]
        .filter(x=>x && !main.textContent.includes(x));
      if(item.target)extra.unshift(item.distance?'Similar · '+item.distance:'Exact');
      el.append(main);
      if(extra.length)el.append(element('small',extra.join(' · ')));
      return mark(el,item);
    }
    const clean=value=>String(value || '').normalize('NFD').replace(/[\u0300-\u036f]/g,'').toLowerCase().trim();
    async function database(q,body,status,seq){
      const {rep,file}=q;
      const title=element('div','','database-top');
      const inputBox=input('Search games, players or lines',q.text,value=>{q.text=value;q.scroll=0;filter();});
      const toggle=action('•••',()=>{q.advanced=!q.advanced;extra.hidden=!q.advanced;toggle.setAttribute('aria-expanded',q.advanced);});
      toggle.setAttribute('aria-label','More filters');toggle.setAttribute('aria-expanded',!!q.advanced);
      title.append(inputBox,toggle);body.prepend(title);
      const extra=element('div','','database-extra');extra.hidden=!q.advanced;
      const update=()=>show(q,false);
      extra.append(controls(...['White','Black'].map(k=>input(k+' player',q[k],value=>{q[k]=value;q.scroll=0;filter();}))));
      positionFilter(extra,q,update,true);
      title.after(extra);
      const actions=controls(action('Share PGN',()=>sharing({rep,file,name:q.name})));
      if(rep)actions.append(action('Repertoire board',()=>{begin();close();api.repertoire(rep);}));
      const counter=element('p','','database-count'),results=element('div','');
      body.append(actions,counter,results);
      let rows=null,source=null;
      function filter(){
        if(!rows || seq!==generation)return;
        const words=clean(q.text).split(/\s+/).filter(Boolean);
        const items=rows.filter(item=>words.every(w=>item.search.includes(w)) &&
          ['White','Black'].every(k=>!q[k] || clean(item[k]).includes(clean(q[k]))));
        counter.textContent=items.length+' / '+source.length+' games';
        results.replaceChildren();
        list(results,items,(item,i)=>entry(item,()=>open(item,items,i)));
      }
      status.textContent='Loading…';
      const [data,matches]=await Promise.all([call({action:'list',file,rep}),q.byPosition?call(searchArgs(q)):null]);
      if(seq!==generation)return;
      status.textContent='';
      source=data.rows;
      const byNumber=new Map(matches?.hits.map(hit=>[hit.n,hit]));
      rows=source.filter(item=>!matches || byNumber.has(item.n)).map(item=>({
        ...byNumber.get(item.n),...item,file,rep,count:source.length,courseName:q.name,
        search:clean(Object.values(item).join(' '))
      }));
      filter();
    }
    async function search(q,body,status,seq){
      q.fen ||= api.fen();q.black ??= api.black();
      positionFilter(body,q,()=>show(q,false));
      status.textContent='Searching…';
      const data=await call(searchArgs(q));
      if(seq!==generation)return;
      status.textContent=data.hits.length?'':'No matching lines.';
      const hits=data.hits;
      list(body,hits,hit=>mark(row(hit.rep?'\uf02d':'\uf022',
        boardName(hit),[hit.courseName,hit.san,hit.distance?'Similar · '+hit.distance:'Exact'].filter(Boolean).join(' · '),
        async()=>{
          if(!hit.rep)return open(hit);
          const items=hits.filter(m=>m.rep===hit.rep);
          const at=items.indexOf(hit);
          await open(items[at],items,at);
        }),hit));
    }
    function previews(body,data){
      for(const pinned of [true,false]){
        const group=data.boards.filter(item=>item.pinned===pinned);
        if(!group.length)continue;
        body.append(element('h3',pinned?'Saved':'Recent'));
        const grid=element('div','','boards-grid');
        body.append(grid);
        for(const item of group){
          const card=element('div','','saved-card');
          const board=action('',()=>open({slot:item.slot}),'saved-tile');
          const name=boardName(item) || 'Analysis';
          board.append(thumbnail(item.fen,item.black,item.last),element('span',name));
          const dismiss=action('×',async()=>{
            if(pinned)return show({type:'delete',name:'Delete saved analysis?',item});
            await call({action:'close',slot:item.slot});
            card.remove();
            if(!grid.children.length){grid.previousElementSibling.remove();grid.remove();}
          },'dismiss-board');
          dismiss.setAttribute('aria-label',(pinned?'Delete ':'Close ')+name);
          card.append(mark(board,item),dismiss);grid.append(card);
        }
      }
    }
    function fileList(q,files,body){
      const closed=element('details','','closed-files');
      const count=files.filter(file=>file.closed).length;
      closed.append(element('summary','Closed PGNs · '+count));
      for(const file of files){
        const line=element('div','','file-row');
        const title=file.name;
        const info=file.count+(file.count===1?' chapter':' chapters')+(file.rep?' · Repertoire':'');
        const toggle=async()=>{
          await call({action:'file_visibility',file:file.file,closed:!file.closed});
          if(page!==q || host.hidden)return;
          begin();
          if(file.closed)q.last=itemKey(file);
          else if(q.last===itemKey(file))q.last=null;
          await show(q,false);
        };
        if(file.closed){
          const restore=row('\uf0e2',file.name,info,toggle);
          restore.setAttribute('aria-label','Reopen '+title);
          closed.append(restore);
        }else{
          const closeFile=action('×',toggle,'close-file');
          closeFile.setAttribute('aria-label','Close '+title);
          line.append(row('\uf15c',file.name,info,()=>show({type:'list',...file})),closeFile);
          body.append(mark(line,file));
        }
      }
      if(count)body.append(closed);
    }
    function manageBooks(q,books,body,status){
      const manager=api.manager();
      const board=id=>{begin();close();api.repertoire(id);};
      const searchBox=input('Search repertoires',q.text,value=>{q.text=value;draw();});
      const filters=element('div','','book-filters'),items=element('div','');
      const more=action('•••',()=>present('Repertoires',
        option('Update from PC',download),
        option('Backups & restore',()=>bridge().openRepertoireBackups()),
        option('Archived repertoires',()=>{q.text=searchBox.value='';q.filter='archived';draw();})));
      more.setAttribute('aria-label','Library options');
      const toolbar=element('div','','database-top');toolbar.append(searchBox,more);
      const openBoard=action('Repertoire board',()=>board(null));
      const create=action('+ New repertoire',()=>show({type:'newBook',name:'New repertoire'}));
      const defaults=element('div','','book-defaults');
      body.append(controls(openBoard,create),toolbar,filters,defaults,items);
      async function download(){
        if(q.busy)return;
        status.textContent='Updating from PC…';q.busy=true;
        try{
          await manager.download();
          if(page===q && !host.hidden){begin();await show(q,false);}
        }finally{q.busy=false;}
      }
      function rename(book){
        const name=input('Repertoire name',book.name,()=>{});
        name.type='text';name.maxLength=80;
        const feedback=element('p','');
        present('Rename repertoire',name,feedback,action('Save',async()=>{
          if(!name.value.trim()){feedback.textContent='Enter a name.';return;}
          try{
            await call({action:'rename',rep:book.id,name:name.value.trim()});
            api.catalog();dialog.close();begin();show(q,false);
          }catch(_){feedback.textContent='Could not rename this repertoire.';}
        }));
        name.focus();name.select();
      }
      function actions(book,query,hidden){
        present(book.name,
          ...(!hidden?[option('Open board with this book',()=>board(book.id))]:[]),
          option('Browse chapters',()=>show(query)),
          option('Share PGN…',()=>sharing(query)),
          ...(book.local?[action('Rename…',()=>rename(book))]:[]),
          option(hidden?'Restore repertoire':'Archive repertoire',()=>{
            manager.archive(book.id);
            if(hidden && !manager.archived().length)q.filter='';
            draw();
          }));
      }
      function draw(){
        const hidden=q.filter==='archived',archived=new Set(manager.archived());
        const ids=new Set(manager.defaults());
        const live=books.filter(book=>!archived.has(book.id));
        const count=live.filter(book=>ids.has(book.id)).length;
        filters.replaceChildren();items.replaceChildren();defaults.replaceChildren();
        for(const [key,name] of [['','All'],['white','White'],['black','Black'],['archived','Archived']]){
          if(key==='archived' && !archived.size && !hidden)continue;
          const filter=action(name,()=>{q.filter=key;draw();});
          filter.setAttribute('aria-pressed',String((q.filter || '')===key));filters.append(filter);
        }
        const query=(q.text || '').trim().toLocaleLowerCase();
        const matches=books.filter(book=>archived.has(book.id)===hidden &&
          (!q.filter || hidden || q.filter===book.side) && book.name.toLocaleLowerCase().includes(query));
        const toggle=group=>{
          const all=group.every(book=>ids.has(book.id));
          for(const book of group)if(all)ids.delete(book.id);else ids.add(book.id);
          manager.setDefaults([...ids]);draw();
        };
        if(!hidden && live.length){
          defaults.append(element('span',count+' on by default'));
          if(matches.length)defaults.append(action(matches.every(book=>ids.has(book.id))?'Clear shown':'Select shown',()=>toggle(matches)));
        }
        for(const book of matches){
          const name=book.name;
          const query={type:'list',rep:book.id,name:book.name};
          const line=element('div','','manager-row');
          if(!hidden){
            const tick=action(ids.has(book.id)?'✓':'',()=>toggle([book]),'book-check');
            tick.setAttribute('role','checkbox');tick.setAttribute('aria-label',name+' on by default');
            tick.setAttribute('aria-checked',String(ids.has(book.id)));line.append(tick);
          }
          const label=action(name,()=>show(query),'book-name');
          const origin=book.local?'Phone':'PC';
          label.append(element('small',(book.side==='black'?'Black':'White')+' · '+book.count+
            (book.count===1?' chapter':' chapters')+' · '+origin));
          const options=action('•••',()=>actions(book,query,hidden),'book-options');
          options.setAttribute('aria-label','Manage '+name);
          line.append(label,options);items.append(mark(line,query));
        }
        if(!books.length)items.append(action('Download from PC',download));
        else if(!matches.length)items.append(element('p',hidden?'No archived repertoires.':'No matching repertoires.'));
      }
      draw();
    }
    async function show(next,push=true,direction=1){
      const navigate=host.hidden || page!==next;
      if(push && page){
        page.scroll=scroll();
        if(next.type==='list')page.last=itemKey(next);
        stack.push(page);
      }
      page=next;
      const seq=++generation;
      host.hidden=false;
      api.cover(true);
      const header=element('header','');
      const exit=action('‹',back);exit.setAttribute('aria-label','Back');
      const homeButton=action('',api.goHome);homeButton.setAttribute('aria-label','Home');
      homeButton.append(icon('\uf015'));
      header.append(exit,element('strong',page.name || 'PGN files'),homeButton);
      const body=element('main',''),status=element('p','');
      status.setAttribute('role','status');
      body.append(status);host.replaceChildren(header,body);
      if(navigate){
        window.enterView(header.querySelector('strong'),direction*12,0,185);
        window.enterView(body,direction*22,0,direction>0?235:180);
      }
      try {
        const q=next;
        if(q.type==='delete'){
          status.textContent='Only the saved copy “'+boardName(q.item)+'” will be deleted.';
          body.append(action('Delete saved copy',async()=>{
            if(q.item.slot===api.slot()){
              if(!api.detach())throw Error('Could not close the active board.');
              await call({action:'close',slot:api.slot()});
            }
            await call({action:'delete',slot:q.item.slot});
            if(origin?.slot===q.item.slot)origin.slot=api.slot();
            back();
          },'danger'),action('Cancel',back));
        }else if(q.type==='save'){
          const name=element('input','');name.placeholder='Analysis name';name.maxLength=100;
          body.append(name,action('Save a copy',async()=>{
            if(!api.save())return;
            await call({action:'save',slot:api.slot(),name:name.value || 'Analysis'});
            if(stack.length)back();else show({type:'history',name:'History'},false);
          },'accent'));
          name.focus();
        }else if(q.type==='search')await search(q,body,status,seq);
        else if(q.type==='list')await database(q,body,status,seq);
        else if(q.type==='newBook'){
          body.append(row('\uf15c','From PGN','',()=>show({type:'link',name:'Repertoire from PGN'})),
            row('\uf067','Blank repertoire','',()=>bridge().newBook()));
        }else if(q.type==='link'){
          let side='white';
          const sides=controls(...['White','Black'].map(label=>action(label,()=>select(label.toLowerCase()))));
          function select(value){
            side=value;
            for(const b of sides.children)b.setAttribute('aria-pressed',String(b.textContent.toLowerCase()===side));
          }
          select(side);
          let busy=false;
          async function link(source){
            if(busy)return;
            busy=true;
            try{
              const file=source || await call({action:'import'});
              if(seq!==generation || !file.file)return;
              status.textContent='Creating repertoire…';
              const linked=file.rep?file:await call({action:'link',file:file.file,side});
              api.catalog();
              if(seq!==generation)return;
              if(stack.at(-1)?.type==='newBook')stack.pop();
              if(stack.length)stack.at(-1).last=itemKey(linked);
              show({type:'list',rep:linked.rep,name:file.name},false);
            }finally{busy=false;}
          }
          body.append(sides,action('Choose PGN file…',()=>link(),'accent'));
          const data=await call({action:'library',section:'link'});
          if(seq!==generation)return;
          for(const file of data.files)if(!file.rep)body.append(row('\uf15c',file.name,file.count+' chapters',()=>link(file)));
        }else if(q.type==='incoming')status.textContent='Opening PGN…';
        else {
          const data=await call({action:'library',section:q.type});
          if(seq!==generation)return;
          const load=action('Open PGN',async()=>{
            message('Opening PGN…');
            const file=await call({action:'import'});
            message('');
            if(seq===generation && file.file)show({type:'list',...file});
          },'accent');
          if(q.type==='books'){
            manageBooks(q,data.books,body,status);
          }else if(q.type==='history'){
            previews(body,data);
            if(!data.boards.length)status.textContent='No saved analyses or recent sidelines.';
          }else{
            body.append(load);
            fileList(q,data.files,body);
            if(data.books.length)body.append(row('\uf02d','Repertoire PGNs',String(data.books.length),()=>show({type:'books',name:'Repertoires'})));
          }
        }
        if(seq===generation){
          body.scrollTop=q.scroll || 0;
          body.querySelector('[aria-current]')?.scrollIntoView({block:q.center?'center':'nearest'});
        }
      }catch(e){if(seq===generation)message(e.message);}
    }
    function clear(){
      ++generation;dismiss();
      nativeBoard=false;
      parents.length=stack.length=0;page=sequence=origin=null;home=false;
      if(!host.hidden)close();
    }
    // A training excursion is a board, not a new library or a new quiz.
    // Keep the original chapter/list stack intact until Back.
    function detach(){
      const saved={page,sequence,index,home,origin,nativeBoard,stack:stack.splice(0),parents:parents.splice(0)};
      page=sequence=origin=null;index=-1;home=nativeBoard=false;
      return ()=>{
        ++generation;
        ({page,sequence,index,home,origin,nativeBoard}=saved);
        stack.splice(0,stack.length,...saved.stack);
        parents.splice(0,parents.length,...saved.parents);
      };
    }
    function trainingMenu(course,ids,analyse,visit,current){
      const epoch=generation,fen=api.fen();
      const valid=()=>epoch===generation && current();
      async function source(){
        const selected=course.rep?[course.rep]:ids;
        if(!selected.length)return api.notice('Select a repertoire first');
        try{
          const matches=[];
          for(const rep of selected){
            const {hits}=await call({action:'search',rep,fen});
            if(!valid())return;
            matches.push(...hits);
          }
          if(!matches.length)return api.notice('No course game at this position');
          const hit=matches.find(h=>h.n===course.game && h.rep===course.rep) || matches[0];
          await open(hit,null,-1,current,visit);
        }catch(_){if(current())api.notice('Could not open the course game');}
      }
      present('Training',option('Analyse position',analyse),option('Open in course PGN',source));
    }
    return {received,call,back,clear,open,dismiss,paste,trainingMenu,detach,
      title:(name,course)=>present(name,...(course?[option('Show in course',course)]:[])),
      visible:()=>!host.hidden,
      fromManager:()=>{if(!host.hidden){begin();nativeBoard=true;close();}},
      reload:()=>{
        if(nativeBoard){nativeBoard=false;show(page,false);}
        else if(page && !host.hidden){begin();show(page,false);}
      },
      position:()=>sequence && index>=0 ? {n:index+1,count:sequence.length}:null,
      step:async by=>{
        const item=sequence?.[index+by];
        if(item)await open(item,sequence,index+by);
      },
      enter:(type,fromHome=false,course=null)=>{
        if(!api.save())return;
        if(type==='share')return sharing({slot:api.slot()});
        if(fromHome)clear();
        else parents.push({page,stack:[...stack],sequence,index,origin,home});
        origin=api.origin();
        sequence=null;index=-1;home=fromHome;stack.length=0;
        if(course)return show({type:'list',file:course.file,rep:course.rep,name:course.name || 'Course',
          last:itemKey(course),center:true},false);
        show({type,name:({books:'Repertoires',history:'History',save:'Save analysis',search:'Find position',share:'Share PGN'})[type]},false);
      }};
  };
}());
