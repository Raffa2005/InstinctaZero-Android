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
    function row(symbol,title,meta,select){
      const button=action('',select,'shelf-row'),label=element('span',privacy.text(title));
      if(meta)label.append(element('small',privacy.text(meta)));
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
      if(leaving)return true;
      if(host.hidden){
        if(nativeBoard)return false;
        if(!page)return false;
        show(page,false);
      }else if(stack.length)show(stack.pop(),false);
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
        else api.resume(previous);
      }catch(e){message(e.message);}
      finally{leaving=false;}
    }
    function controls(...items){
      const el=element('div','','shelf-actions');el.append(...items);return el;
    }
    function begin(){
      if(page)page.scroll=scroll();
    }
    async function open(query,items=null,at=-1){
      const epoch=++generation;
      if(!api.save())return;
      if(!host.hidden)begin();
      const state=await call({action:'open',slot:query.slot,file:query.file,rep:query.rep,n:query.n});
      if(epoch!==generation)return;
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
      const old=sequence, prior=index;
      sequence=items;index=at;
      if(!api.open(state)){sequence=old;index=prior;throw Error('Could not load this chapter.');}
      close();
    }
    async function send(what,q,confirmed=false){
      if(privacy.enabled && !confirmed)return show({type:'confirm',name:'Include original details?',q,what});
      const result=await call({...q,action:what});
      if(confirmed)back();
      if(what==='copy')message('PGN copied.');
      if(result.exported)message('PGN saved.');
    }
    function sharing(q){
      return controls(action('Copy PGN',()=>send('copy',q)),action('Share PGN',()=>send('share',q)),
        action('Export',()=>send('export',q)));
    }
    function list(box,items,make){
      let next=0;
      const more=action('Show more',()=>{
        more.remove();
        draw();
      });
      function draw(){
        const end=Math.min(items.length,next+(next===0?Math.max(60,page?.shown || 0):60));
        for(;next<end;next++)box.append(make(items[next],next));
        if(page)page.shown=next;
        if(next<items.length)box.append(more);
      }
      draw();
    }
    function positionFilter(container,q,refresh,optional=false){
      const update=change=>{
        Object.assign(q,change,{scroll:0});
        if(q.byPosition && !q.fen){q.fen=api.fen();q.black=api.black();}
        refresh();
      };
      const use=action('',()=>{
        host.hidden=true;
        api.pick(q.fen || api.fen(),q.black ?? api.black(),(fen,black)=>{
          host.hidden=false;
          if(fen)update({fen,black,byPosition:true});
        });
      },'position-pick');
      use.append(thumbnail(q.fen || api.fen(),q.black ?? api.black()),element('span','Set up position'));
      const flags=element('div','');
      if(optional)flags.append(check(q.fen?'Match this position':'Match current position',q.byPosition,on=>update({byPosition:on})));
      flags.append(check('Include similar positions',q.near,on=>update({near:on,byPosition:true})));
      if(q.fen)flags.append(action('Use current board',()=>update({fen:null,black:null,byPosition:true})));
      const block=element('div','','position-filter');block.append(use,flags);container.append(block);
    }
    function searchArgs(q){
      return {action:'search',fen:q.fen || api.fen(),near:!!q.near,rep:q.rep,file:q.file,analyses:!!q.analyses};
    }
    function gameName(item){
      const player=side=>[item[side],item[side+'Elo']?'('+item[side+'Elo']+')':''].join(' ').trim();
      const names=['White','Black'].map(player).filter(Boolean).join(' – ');
      const generic=['White','Black'].every(k=>/^(player|opponent|white|black|unknown|\?)?$/i.test(item[k] || ''));
      const title=generic || !names || !item.name.includes(item.White || names)?item.name:names;
      return privacy.text(title || 'Chapter '+item.n);
    }
    function entry(item,click){
      const el=action('',click,'database-entry');
      const main=element('span',item.n+'. '+gameName(item));
      if(item.Result)main.append(element('b','  '+item.Result));
      const extra=[item.Event,item.Round && '('+item.Round+')',item.Date,item.Opening,item.Variation]
        .filter(x=>x && !main.textContent.includes(privacy.text(x)));
      if(item.target)extra.unshift(item.distance?'Similar · '+item.distance:'Exact');
      el.append(main);
      if(extra.length)el.append(element('small',privacy.text(extra.join(' · '))));
      return el;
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
      const actions=controls(action('Share / export',()=>show({type:'share',rep,file,name:q.name})),
        rep?action('Repertoire board',()=>{begin();close();api.repertoire(rep);}):
          action('Use as repertoire',()=>show({type:'link',file,name:q.name})));
      const counter=element('p','','database-count'),results=element('div','');
      body.append(actions,counter,results);
      let rows=null,source=null;
      function filter(){
        if(!rows || seq!==generation)return;
        const words=clean(q.text).split(/\s+/).filter(Boolean);
        const items=rows.filter(item=>words.every(w=>item.search.includes(w)) &&
          ['White','Black'].every(k=>!q[k] || clean(privacy.text(item[k])).includes(clean(q[k]))));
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
        search:clean(privacy.text(Object.values(item).join(' ')))
      }));
      filter();
    }
    async function search(q,body,status,seq){
      q.fen ||= api.fen();q.black ??= api.black();
      positionFilter(body,q,()=>show(q,false));
      body.append(check('Search analyses instead of repertoires',q.analyses,analyses=>show({...q,analyses,scroll:0},false)));
      status.textContent='Searching…';
      const data=await call(searchArgs(q));
      if(seq!==generation)return;
      status.textContent=data.hits.length?'':'No matching lines.';
      const hits=data.hits;
      list(body,hits,(hit,i)=>row(hit.rep?'\uf02d':'\uf022',
        hit.name,[hit.courseName,hit.san,hit.distance?'Similar · '+hit.distance:'Exact'].filter(Boolean).join(' · '),
        async()=>{
          if(!hit.rep)return open(hit);
          const items=hits.filter(m=>m.rep===hit.rep);
          const at=items.indexOf(hit);
          await open(items[at],items,at);
        }));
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
          const name=privacy.text(item.name) || 'Analysis';
          board.append(thumbnail(item.fen,item.black,item.last),element('span',name));
          const dismiss=action('×',async()=>{
            if(pinned)return show({type:'delete',name:'Delete saved analysis?',item});
            await call({action:'close',slot:item.slot});
            card.remove();
            if(!grid.children.length){grid.previousElementSibling.remove();grid.remove();}
          },'dismiss-board');
          dismiss.setAttribute('aria-label',(pinned?'Delete ':'Close ')+name);
          card.append(board,dismiss);grid.append(card);
        }
      }
    }
    async function show(next,push=true){
      if(push && page){page.scroll=scroll();stack.push(page);}
      page=next;
      const seq=++generation;
      host.hidden=false;
      api.cover(true);
      const header=element('header','');
      const exit=action('‹',back);exit.setAttribute('aria-label','Back');
      header.append(exit,element('strong',privacy.text(page.name || 'PGNs & analyses')));
      const body=element('main',''),status=element('p','');
      status.setAttribute('role','status');
      body.append(status);host.replaceChildren(header,body);
      try {
        const q=next;
        if(q.type==='confirm'){
          status.textContent='PGN includes original names and comments, even in privacy mode.';
          body.append(action('Continue',()=>send(q.what,q.q,true)),action('Cancel',back));
        }else if(q.type==='share'){
          body.append(sharing(q.file || q.rep ? {file:q.file,rep:q.rep,name:q.name} : {slot:api.slot()}));
        }else if(q.type==='delete'){
          status.textContent='Only the saved copy “'+privacy.text(q.item.name)+'” will be deleted.';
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
            if(stack.length)back();else show({type:'library'},false);
          },'accent'));
          name.focus();
        }else if(q.type==='search')await search(q,body,status,seq);
        else if(q.type==='list')await database(q,body,status,seq);
        else if(q.type==='link'){
          status.textContent='All chapters with a common start become one book. Pick your side.';
          const side=value=>action(value==='white'?'White':'Black',async()=>{
            const linked=await call({action:'link',file:q.file,side:value});
            if(seq!==generation)return;
            api.catalog();
            const parent=stack.pop();
            show({...parent,type:'list',rep:linked.rep,file:q.file,name:q.name},false);
          });
          body.append(controls(side('white'),side('black')));
        }else if(q.type==='incoming')status.textContent='Opening PGN…';
        else {
          const data=await call({action:'library'});
          if(seq!==generation)return;
          const load=action('Open PGN',async()=>{
            message('Opening PGN…');
            const file=await call({action:'import'});
            message('');
            if(seq===generation && file.file)show({type:'list',...file});
          },'accent');
          if(q.type==='books'){
            body.append(row('\uf279','Repertoire board','',()=>{begin();close();api.repertoire(null);}));
            body.append(controls(load,action('New repertoire',()=>bridge().newBook())));
            for(const rep of data.books)body.append(row('\uf02d',rep.name,(rep.side==='black'?'Black':'White')+' · '+(rep.file || 'On this phone'),
              ()=>show({type:'list',rep:rep.id,name:rep.name})));
            body.append(row('\uf013','Manage books & backups','',()=>bridge().openRepertoireLibrary()));
          }else{
            body.append(controls(load,action('Save analysis',()=>show({type:'save',name:'Save analysis'}))));
            for(const file of data.files)body.append(row('\uf15c',file.name,file.count+' chapters'+(file.rep?' · Repertoire':''),()=>show({type:'list',...file})));
            if(data.books.length)body.append(row('\uf02d','Repertoire PGNs',String(data.books.length),()=>show({type:'books',name:'Repertoires'})));
            previews(body,data);
          }
        }
        if(seq===generation)body.scrollTop=q.scroll || 0;
      }catch(e){if(seq===generation)message(e.message);}
    }
    function clear(){
      nativeBoard=false;
      parents.length=stack.length=0;page=sequence=origin=null;home=false;
      if(!host.hidden)close();
    }
    return {received,call,back,clear,open,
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
      enter:(type,fromHome=false)=>{
        if(!api.save())return;
        if(fromHome)clear();
        else parents.push({page,stack:[...stack],sequence,index,origin,home});
        origin=api.origin();
        sequence=null;index=-1;home=fromHome;stack.length=0;
        show({type,name:({books:'Repertoires',save:'Save analysis',search:'Find position',share:'Share PGN'})[type]},false);
      }};
  };
}());
