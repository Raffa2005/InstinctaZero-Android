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
    const scroll=()=>host.querySelector('main')?.scrollTop || 0;
    function close(){
      ++generation;
      host.hidden=true;
      host.replaceChildren();
      api.cover(false);
    }
    function back(){
      if(!host.hidden){
        if(stack.length)show(stack.pop(),false);
        else {close();page=null;if(home)bridge().leaveAnalysis();}
        return true;
      }
      if(page){show(page,false);return true;}
      return false;
    }
    function controls(...items){
      const el=element('div','','shelf-actions');el.append(...items);return el;
    }
    async function open(query){
      const epoch=++generation;
      if(!api.save())return;
      if(page)page.scroll=scroll();
      const state=await call({action:'open',...query});
      if(epoch!==generation)return;
      if(!state.v)throw Error('Board not found.');
      if(query.n)state.course={file:query.file,rep:query.rep,n:query.n,count:query.count,name:query.name};
      if(query.target){
        const index=new Map(state.nodes.map(node=>[node.id,node]));
        let node=index.get(query.node) || state.nodes.find(n=>n.fen?.split(" ").slice(0,4).join(" ")===query.target);
        if(!node && state.initialFen.split(' ').slice(0,4).join(' ')!==query.target)throw Error('This position is no longer in the chapter.');
        const path=[];
        while(node){path.push(node.u);node=index.get(node.p);}
        state.cursor=path.reverse();state.tab='moves';
      }
      if(api.open(state))close();else throw Error('Could not load this chapter.');
    }
    async function exportFile(q){
      if(privacy.enabled && !q.confirmed){
        return show({type:'confirm',name:'Export original details?',q});
      }
      const result=await call({...q,action:'export'});
      if(result.exported)message('PGN saved.');
    }
    function list(box,items,make){
      let next=0;
      const more=action('Show more',()=>{
        more.remove();
        draw();
      });
      function draw(){
        const end=Math.min(items.length,next+60);
        for(;next<end;next++)box.append(make(items[next],next));
        if(next<items.length)box.append(more);
      }
      draw();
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
        if(page.type==='confirm'){
          status.textContent='Export includes original player names and comments, even in privacy mode.';
          body.append(action('Export PGN',()=>exportFile({...page.q,confirmed:true})),action('Cancel',back));
        } else if(page.type==='save'){
          const name=element('input','');name.placeholder='Analysis name';name.maxLength=100;
          body.append(name,action('Save a copy',async()=>{
            if(!api.save())return;
            await call({action:'save',slot:api.slot(),name:name.value || 'Analysis'});
            show({type:'library'},false);
          },'accent'));
          name.focus();
        } else if(page.type==='search'){
          const toggle=near=>action(near?'Similar':'Exact',()=>show({...page,near,scroll:0},false),!!page.near===near?'accent':'');
          body.append(controls(toggle(false),toggle(true)));
          status.textContent='Searching…';
          const data=await call({action:'search',fen:api.fen(),near:page.near,rep:page.rep});
          if(seq!==generation)return;
          status.textContent=data.hits.length?'':'No matching lines.';
          list(body,data.hits,(hit,i)=>row(hit.rep?'\uf02d':'\uf022',
            privacy.enabled && !hit.rep?'Analysis '+(i+1):hit.name,
            [hit.san,hit.distance?'Similar · '+hit.distance+' square differences':'Exact'].filter(Boolean).join(' · '),
            async()=>{
              if(hit.rep || hit.file){
                const {rows}=await call({action:'list',rep:hit.rep,file:hit.file});
                if(seq!==generation)return;
                stack.push(page);page={type:'list',name:hit.courseName || hit.name,rep:hit.rep,file:hit.file};
                await open({...hit,count:rows.length});
              }else await open(hit);
            }));
        } else if(page.type==='list'){
          const {file,rep}=page, data=await call({action:'list',file,rep});
          if(seq!==generation)return;
          const items=data.rows;
          const q={file,rep,name:page.name,count:items.length};
          body.append(controls(action('Export PGN',()=>exportFile(q)),
            rep?action('Find position',()=>show({type:'search',rep,name:'Find position'})):
              action('Use as repertoire',()=>show({type:'link',file,name:page.name}))));
          if(rep)body.append(action('Open repertoire board',()=>{clear();api.repertoire(rep);}));
          list(body,items,item=>row('\uf15b',item.n+'. '+(privacy.enabled?'Chapter '+item.n:item.name),'',()=>open({...q,n:item.n})));
        } else if(page.type==='link'){
          status.textContent='All chapters with a common start become one book. Pick your side.';
          const side=value=>action(value==='white'?'White':'Black',async()=>{
            const linked=await call({action:'link',file:page.file,side:value});
            if(seq!==generation)return;
            api.catalog();
            stack.length=0;show({type:'list',rep:linked.rep,file:page.file,name:page.name},false);
          });
          body.append(controls(side('white'),side('black')));
        } else if(page.type==='incoming')status.textContent='Opening PGN…';
        else {
          const data=await call({action:'library'});
          if(seq!==generation)return;
          body.append(controls(action('Open PGN',async()=>{
            message('Opening PGN…');
            const file=await call({action:'import'});
            message('');
            if(file.file)show({type:'list',...file});
          },'accent'),action('Find position',()=>show({type:'search',name:'Find position'}))));
          if(page.type==='books'){
            body.append(row('\uf067','New repertoire','',()=>{clear();bridge().newBook();}));
            for(const rep of data.books)body.append(row('\uf02d',rep.name,(rep.side==='black'?'Black':'White')+' · '+(rep.file || 'On this phone'),
              ()=>show({type:'list',rep:rep.id,name:rep.name})));
            body.append(row('\uf013','Manage books & backups','',()=>{clear();bridge().openRepertoireLibrary();}));
            body.prepend(row('\uf279','Repertoire board','',()=>{clear();api.repertoire(null);}));
          }else{
            for(const file of data.files)body.append(row('\uf15c',file.name,file.count+' chapters'+(file.rep?' · Repertoire':''),()=>show({type:'list',...file})));
            if(data.books.length)body.append(row('\uf02d','Repertoire PGNs',String(data.books.length),()=>show({type:'books',name:'Repertoires'})));
            body.append(controls(action('Save analysis',()=>show({type:'save',name:'Save analysis'})),action('Export board',()=>exportFile({slot:api.slot()}))));
            for(const pinned of [true,false]){
              const group=data.boards.filter(item=>item.pinned===pinned);
              if(group.length)body.append(element('h3',pinned?'Saved':'Recent'));
              list(body,group,(item,i)=>row(pinned?'\uf08d':'\uf017',privacy.enabled && !pinned?'Analysis '+(i+1):item.name,
                item.ply+(item.ply===1?' ply':' plies'),()=>open({slot:item.slot})));
            }
          }
        }
        body.scrollTop=page.scroll || 0;
      }catch(e){if(seq===generation)message(e.message);}
    }
    function clear(){page=null;stack.length=0;home=false;close();}
    return {received,call,back,clear,open,
      visible:()=>!host.hidden,
      enter:(type,fromHome=false)=>{
        if(!api.save())return;
        home=fromHome;stack.length=0;
        show({type,name:({books:'Repertoires',save:'Save analysis',search:'Find position'})[type]},false);
      }};
  };
}());
