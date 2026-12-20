(function(){
  'use strict';
  // Navigation never waits on an effect. Only animate incoming live views;
  // an interrupted transition cannot leave a tap shield or a stale board image.
  const transitions=new WeakMap();
  window.enterView=function(el,x=0,y=0,duration=210){
    if(!el?.animate)return;
    transitions.get(el)?.cancel();
    if(window.matchMedia?.('(prefers-reduced-motion: reduce)').matches)return;
    const animation=el.animate([
      {opacity:.24,transform:'translate('+x+'px,'+y+'px)'},
      {opacity:1,transform:'translate(0,0)'}
    ],{duration,easing:'cubic-bezier(.2,0,0,1)'});
    transitions.set(el,animation);
  };
  window.enterBoard=function(direction){
    // Leave the playing surface in place so gestures always see its real bounds.
    window.enterView(document.getElementById('board-wrap'),0,0,170);
    window.enterView(document.getElementById('panel'),direction*18,0,direction>0?215:175);
  };
  // Common [%cal]/[%csl] tags and ChessTempo [Gc8-b7] shorthand.
  const colours={G:'#198640',R:'#c82d2b',B:'#1266c5',Y:'#e8ab00',O:'#dd6b1a'};
  // Evaluation metadata is not prose. Never change the stored PGN.
  function withoutEval(value,tags){
    return String(value || '').replace(/\[\s*%(?:eval|evp)\b[^\[\]]*\]/gi,tag=>{
      tags?.push(tag);
      return '';
    });
  }
  function parseHints(value,collect,tags){
    return withoutEval(value,tags)
      .replace(/\[(?:(?:%cal|%csl)\s+)?([GRBYO][a-h][1-8](?:-?[a-h][1-8])?(?:\s*,\s*[GRBYO][a-h][1-8](?:-?[a-h][1-8])?)*)\]/g,(tag,items)=>{
      tags?.push(tag);
      if(collect)for(const item of items.split(/\s*,\s*/))collect.add(item.replace('-',''));
      return '';
    }).trim();
  }
  window.pgnHints={withoutEval,text:parseHints,draw(svg,notes,point){
    const shapes=new Set();
    for(const text of notes)parseHints(text,shapes);
    let html='';
    for(const item of shapes){
      const color=colours[item[0]], [x,y]=point(item.slice(1,3));
      if(item.length===3)html+='<circle cx="'+x+'" cy="'+y+'" r="27" stroke="'+color+'" stroke-width="5" fill="none"/>';
      else {
        const [u,v]=point(item.slice(3)),a=Math.atan2(v-y,u-x)*180/Math.PI,d=Math.hypot(u-x,v-y);
        html+='<path transform="translate('+x+' '+y+') rotate('+a+')" fill="'+color+'" d="M0 -4 H'+(d-24)+' v-8 L'+(d-3)+' 0 L'+(d-24)+' 12 v-8 H0 Z"/>';
      }
    }
    if(svg.innerHTML!==html)svg.innerHTML=html;
  }};
  window.paintRange=function(input,label){
    const steps=Number(input.max)-Number(input.min);
    input.style.setProperty('--played',(steps?100*(Number(input.value)-Number(input.min))/steps:0)+'%');
    input.style.setProperty('--step',steps>0 && steps<=24?100/steps+'%':'100%');
    input.setAttribute('aria-valuetext',label);
  };
  window.previewGestures=function(api){
    const {board,panel}=api;
    let drag=null, preview=null, timer=0, suppress=false;
    const bar=document.createElement('div');
    bar.id='preview-pv';bar.hidden=true;
    bar.innerHTML='<button data-stop aria-label="Close preview">×</button><input type="range" min="0" aria-label="Preview ply"><output></output><button data-keep>Play to here</button>';
    document.querySelector('.analysis').insertBefore(bar,panel);
    const slider=bar.querySelector('input'),label=bar.querySelector('output');
    const endRepeat=()=>{clearInterval(timer);timer=0;};
    function cancel(redraw=true){
      drag=null;endRepeat();
      if(!preview)return false;
      preview=null;bar.hidden=true;
      board.classList.remove('previewing');
      if(redraw)api.restore();
      return true;
    }
    function seek(index){
      const p=preview;
      if(!p)return;
      index=Math.max(0,Math.min(index,p.line.length));
      while(p.frames.length<=index){
        const u=p.line[p.frames.length-1];
        try{
          const number=p.chess.moveNumber();
          const m=p.chess.move({from:u.slice(0,2),to:u.slice(2,4),promotion:u[4]});
          p.frames.push({fen:p.chess.fen(),last:[m.from,m.to],san:m.san,from:m.from,to:m.to,promotion:m.promotion,color:m.color,number});
        }catch(_){p.line.length=index=p.frames.length-1;break;}
      }
      slider.max=p.line.length;slider.value=index;
      bar.querySelector('[data-keep]').disabled=!index;
      const frame=p.frames[index];
      label.textContent=index+'/'+p.line.length+' '+(frame.san || '');
      window.paintRange(slider,label.textContent);
      if(p.index!==index){p.index=index;api.preview(frame);}
    }
    bar.querySelector('[data-stop]').onclick=()=>cancel();
    bar.querySelector('[data-keep]').onclick=()=>{
      if(!preview)return;
      if(!preview.index || preview.frames[0].fen!==api.fen())return cancel();
      const frames=preview.frames.slice(1,preview.index+1);
      cancel(false);
      api.commit(frames);
    };
    // WebView can deliver the touch stream without a compatibility click after
    // switching apps or scrubbing a PV. Activate only a stationary single tap on
    // the same button. Leave scrolling, long presses and range inputs native.
    const analysis=panel.closest('.analysis');
    let tap=null;
    analysis.addEventListener('touchstart',e=>{
      const button=e.target.closest('button');
      tap=null;
      if(e.touches.length!==1 || !button || button.disabled)return;
      const t=e.touches[0];
      tap={button,id:t.identifier,x:t.clientX,y:t.clientY,start:e.timeStamp};
    },{passive:true,capture:true});
    function moved(t){
      return !t || tap.id!==t.identifier || Math.hypot(t.clientX-tap.x,t.clientY-tap.y)>8;
    }
    analysis.addEventListener('touchmove',e=>{
      if(tap && (e.touches.length!==1 || moved(e.touches[0])))tap=null;
    },{passive:true,capture:true});
    analysis.addEventListener('touchcancel',()=>{tap=null;},true);
    analysis.addEventListener('touchend',e=>{
      const t=e.changedTouches[0];
      const hit=tap && !moved(t) && e.timeStamp-tap.start<470 && tap.button;
      tap=null;
      if(!hit || !e.cancelable || e.touches.length || !hit.contains(document.elementFromPoint(t.clientX,t.clientY)))return;
      e.preventDefault();
      hit.click();
    },{passive:false,capture:true});
    slider.oninput=()=>seek(+slider.value);
    function start(event){
      const row=event.target.closest('.pv');
      if(!row || !event.isPrimary || event.button!==0 || !row.pvLine?.length)return;
      suppress=false;
      drag={x:event.clientX,y:event.clientY,id:event.pointerId,row,start:preview?.row===row?preview.index:0};
    }
    function move(event){
      const d=drag;
      if(!d || event.pointerId!==d.id)return;
      const dx=event.clientX-d.x,dy=event.clientY-d.y;
      if(!d.scrubbing){
        if(Math.abs(dy)>8 && Math.abs(dy)>Math.abs(dx)){drag=null;return;}
        if(Math.abs(dx)<9)return;
        suppress=d.scrubbing=true;
        d.row.setPointerCapture(event.pointerId);
        if(!preview || preview.row!==d.row){
          const fen=api.fen();
          preview={row:d.row,line:d.row.pvLine.slice(),frames:[{fen}],chess:new window.InstinctaZeroChessRules.Chess(fen)};
          board.classList.add('previewing');bar.hidden=false;
        }
        d.sign=d.start===0 && dx<0?-1:1;
      }
      const x=event.clientX;
      const direction=x<26?-d.sign:x>innerWidth-26?d.sign:0;
      if(timer && direction===d.edge)return;
      endRepeat();
      seek(d.start+Math.round(dx*d.sign/18));
      d.edge=direction;
      if(direction)timer=setInterval(()=>{
        if(!preview)return endRepeat();
        seek(preview.index+direction);
        d.start=preview.index;d.x=x;
      },95);
    }
    function release(){
      endRepeat();
      const held=drag;drag=null;
      if(!held)return;
      if(held.scrubbing)setTimeout(()=>{suppress=false;},350);
      else if(preview){suppress=true;cancel();}
    }
    panel.addEventListener('pointerdown',start);
    panel.addEventListener('pointermove',move);
    window.addEventListener('pointerup',release,true);
    window.addEventListener('pointercancel',release,true);
    panel.addEventListener('click',e=>{
      if(suppress && e.target.closest('.pv')){e.preventDefault();e.stopImmediatePropagation();suppress=false;}
    },true);
    function interrupt(){
      const held=drag;
      tap=flip=null;suppress=false;
      if(held?.row.hasPointerCapture(held.id))held.row.releasePointerCapture(held.id);
      cancel();
    }
    document.addEventListener('pointerdown',e=>{
      if(preview && !bar.contains(e.target) && !e.target.closest('.pv'))cancel();
    },true);
    function update(){
      // Keep the captured row stable, even if MultiPV order changes. Only
      // adopt additional plies after the entire displayed prefix agrees.
      if(preview){
        const p=preview;
        const longer=api.lines(p.row).find(l=>l.pv?.length>p.line.length && p.line.every((u,i)=>l.pv[i]===u));
        if(longer){p.line=longer.pv.slice();seek(p.index);}
      }
      return !!(drag || preview);
    }
    // Observe on the parent, before destination input consumes a legal-square touch.
    const wrap=board.parentElement;
    let flip=null;
    wrap.addEventListener('touchstart',event=>{
      flip=null;
      if(event.touches.length!==1 || !board.contains(event.target))return;
      const t=event.touches[0],r=board.getBoundingClientRect();
      flip={id:t.identifier,x:t.clientX,y:t.clientY,bounds:r,black:api.black(),fen:api.fen()};
    },{capture:true,passive:true});
    wrap.addEventListener('touchcancel',()=>{flip=null;},true);
    wrap.addEventListener('touchend',event=>{
      const s=flip,t=event.changedTouches[0];flip=null;
      if(!s || !t || s.id!==t.identifier || event.touches.length || s.black!==api.black() || s.fen!==api.fen())return;
      const dy=t.clientY-s.y,r=s.bounds;
      const square=(x,y)=>{
        const f=Math.floor((x-r.left)*8/r.width),rank=Math.floor((y-r.top)*8/r.height);
        return f<0 || f>7 || rank<0 || rank>7?null:'abcdefgh'[s.black?7-f:f]+(s.black?rank+1:8-rank);
      };
      const dest=square(t.clientX,t.clientY);
      api.release?.(dest);
      if(dy<Math.max(58,r.height*.21) || Math.abs(t.clientX-s.x)>dy*.53)return;
      if(!api.flippable(square(s.x,s.y),dest))return;
      event.preventDefault();event.stopPropagation();
      api.flip();
    },{capture:true,passive:false});
    return {cancel,update,interrupt,active:()=>!!preview};
  };
}());
