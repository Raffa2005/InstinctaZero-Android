/* Local study tree + native authenticated analysis bridge. Credentials never enter this page. */
(function () {
  'use strict';
  const Chess = window.InstinctaZeroChessRules && window.InstinctaZeroChessRules.Chess;
  if (!Chess || !window.LegacyChessground) throw new Error('Offline chess assets did not load');
  const boardEl = document.getElementById('board');
  const panel = document.getElementById('panel');
  const title = document.getElementById('leela-eval');
  const sfScore = document.getElementById('sf-eval');
  const wrap = document.getElementById('board-wrap');
  const arrows = document.getElementById('arrows');
  wrap.classList.add('orientation-white');
  const chess = new Chess();
  let practice=null, trainingOrigin=null, trainingVisit=null;
  const START_FEN = chess.fen();
  const safe = value => String(value == null ? '' : value).replace(/[&<>'"]/g, c => ({ '&':'&amp;','<':'&lt;','>':'&gt;',"'":'&#39;','"':'&quot;' })[c]);
  const native = () => window.InstinctaZeroNative || null;
  const privacy = window.InstinctaZeroPrivacy;
  const NODE_OPTIONS = [100, 200, 400, 700, 1000, 2000, 4000, 7000, 10000, 20000, 40000, 70000, 100000];
  const BOOK_SPEEDS = ['bullet','blitz','rapid','classical','correspondence'];
  const BOOK_RATINGS = [1600,1800,2000,2200,2500];
  let settingsSection='Board';
  const settings = { leelaLines:0, sfLines:2, sfDepth:16, smartInput: true, moveSounds:true, nodes: 1000, arrowCount: 8, arrowMode:'best', enabled: true, showArrows: true, backend:'cpu', bookSource:'lichess', bookSpeeds:[], bookRatings:[] };
  let tab = 'moves', panelView = null, promotionPicker = null, nodeId = 0, restoring = false, activeNavigationStop = null, analysisActive = false, bookSettingsDirty = false, persistTimer = null, variationTarget = null;
  let boardCovered=false;
  const playSound=window.createMoveAudio(()=>settings.moveSounds && analysisActive && !document.hidden && !boardCovered && !editingPosition());
  let studyContext = { gameId:null, initialFen:START_FEN, title:'Local analysis', subtitle:'Starting position' };
  let root = { id: 0, fen: START_FEN, san: null, move: null, number: 1, color: 'w', parent: null, children: [], selectedChild: null };
  let cursor = root;
  let legalCache = null, clickChoice = null, clickInput = null;
  const inputEvidence = new window.InstinctaMoveInput.EngineCache(24);
  let treeRevision = 0, renderedTreeRevision = -1, savedRevision = 0, replaceSavedTree = true, loadFailed = false;
  let dirtyBranches = new Map(), nodeIndex = new Map([[0,root]]);
  function changedBranch(parent) {
    const previous=treeRevision++;
    dirtyBranches.set(parent.id,parent); for(const child of parent.children)nodeIndex.set(child.id,child);
    // The common edit extends a leaf. Append one control, preserving every existing
    // variation element and its scroll position rather than rebuilding the whole tree.
    if(renderedTreeRevision===previous && !panelView && tab==='moves' && parent.children.length===1) {
      const button=panel.querySelector('[data-node="'+parent.id+'"]'), child=parent.children[0];
      if(button && !panel.querySelector('[data-node="'+child.id+'"]')) {
        // A main move may be followed by a group of alternatives. Resume
        // after that group just as the full PGN renderer would.
        const group=button.nextElementSibling?.matches('.variations') ? button.nextElementSibling : null;
        (group || button).insertAdjacentHTML('afterend',moveMarkup(child,!!group));
        renderedTreeRevision=treeRevision;
      }
    }
  }
  function saveNotice(message) {
    let notice = document.getElementById('study-save-error');
    if(!message){notice?.remove();return;}
    if(!notice){notice=document.createElement('button');notice.id='study-save-error';notice.className='study-save-error';notice.setAttribute('role','alert');panel.before(notice);}
    notice.textContent=message;notice.onclick=()=>{if(loadFailed)location.reload();else saveStudyNow();};
  }
  let repertoirePanel = null;
  let positionEditor = null;
  const editingPosition = () => !!positionEditor && positionEditor.isOpen();
  let gameLoadId = 0, gameLoading = null;
  const engine = { requestId: null, timer: null, watchdog:null, attempts:0, received:false, status: 'idle', lastGood: null, lines: [], stats: null, progress: null, error: '' };
  const book = { requestId: null, loading: false, data: null, error: '' };
  const fish = {local:'off', server:false, phoneLines:[], pcLines:[], pcError:'', error:'', download:'', lite:false, full:false};
  const localFish = new LocalStockfish((fen, lines, error) => {
    if (fen && fen !== chess.fen()) return;
    fish.phoneLines = lines;
    fish.error = error;
    queueAnalysisRender(true);
  });
  let displayedRoots = [];
  let displayedFen = '';
  function fishOptions() {
    try { Object.assign(fish, JSON.parse(native()?.stockfishOptions?.() || '{}')); } catch (_) {}
  }
  function stopFishPosition() {
    localFish.cancel();
    fish.phoneLines = [];
    fish.pcLines = [];
    fish.pcError = '';
    fish.error = '';
    displayedRoots = [];
  }
  function startPhoneFish(immediate=false) {
    if(trainingOrigin && !practice.showEngine)return;
    if (fish.local !== 'off' && analysisActive && !document.hidden && !gameLoading && !editingPosition())
      localFish.search(fish.local,chess.fen(),studyContext.initialFen,history(),settings.sfLines,settings.sfDepth,immediate);
  }
  function visibleRank(moves,to) {
    if (displayedFen !== chess.fen()) return null;
    const origins = displayedRoots.filter(u => u.slice(2,4)===to).map(u => u.slice(0,2));
    if (!origins.length) return null;
    const candidates = moves.filter(move => move.to === to).map(move => move.from);
    return [...new Set([...origins.filter(from=>candidates.includes(from)), ...candidates])].map(from=>({from}));
  }
  const boardAssets = ['brown.svg','pieces/wK.svg','pieces/wQ.svg','pieces/wR.svg','pieces/wB.svg','pieces/wN.svg','pieces/wP.svg','pieces/bK.svg','pieces/bQ.svg','pieces/bR.svg','pieces/bB.svg','pieces/bN.svg','pieces/bP.svg'];
  Promise.all(boardAssets.map(source => new Promise(resolve => { const image = new Image(); image.onload = image.onerror = resolve; image.src = source; }))).then(() => { document.documentElement.classList.remove('board-assets-loading'); refreshBoardBounds(); });

  function color() { return chess.turn() === 'w' ? 'white' : 'black'; }
  function history() { const result = []; for (let n = cursor; n && n.move; n = n.parent) result.push(n.move.from + n.move.to + (n.move.promotion || '')); return result.reverse(); }
  function legalMoves() { const fen=chess.fen(); if(!legalCache || legalCache.fen!==fen)legalCache={fen,moves:chess.moves({verbose:true})};return legalCache.moves; }
  function legalDests() { const result = {}; legalMoves().forEach(move => (result[move.from] || (result[move.from] = [])).push(move.to)); return result; }
  function sync(lastMove) { ground.set({ fen: chess.fen(), turnColor: color(), dests: legalDests(), lastMove: lastMove || null }); }
  function mainlineChild(node) { return node && node.children ? node.children[0] || null : null; }
  function remember(move, number, mover, defer=false, fen=chess.fen()) {
    let child = cursor.children.find(item => item.san === move.san && item.fen === fen);
    if (!child) { child = { id: ++nodeId, note:cursor.children.length?'{"personal":true}':'', fen, san: move.san, move: { from: move.from, to: move.to, promotion: move.promotion || null }, number, color: mover, parent: cursor, children: [], selectedChild: null }; cursor.children.push(child); changedBranch(cursor); }
    cursor.selectedChild = mainlineChild(cursor);
    cursor = child; if(!defer)saveStudyNow(); return child;
  }
  function cancelBookRequest() { if (book.requestId && native() && native().cancelAnalysis) native().cancelAnalysis(book.requestId); book.requestId = null; book.loading = false; }
  function stopEngineTransport() { if(engine.watchdog)clearTimeout(engine.watchdog);engine.watchdog=null;if(engine.timer)clearTimeout(engine.timer);engine.timer=null;if(engine.requestId && native())native().cancelAnalysis(engine.requestId);engine.requestId=null; }
  function resetTransport() { stopFishPosition(); if (!analysisActive || document.hidden || gameLoading || editingPosition()) localFish.close(); stopEngineTransport(); cancelBookRequest(); if (engine.renderFrame != null) cancelAnimationFrame(engine.renderFrame); engine.renderFrame = null; engine.arrowsPending = false; }
  function clearEngine(nextStatus) { if(engine.watchdog)clearTimeout(engine.watchdog);engine.watchdog=null; if (engine.timer) clearTimeout(engine.timer); engine.timer = null; if (engine.requestId && native()) native().cancelAnalysis(engine.requestId); engine.requestId = null; engine.status = nextStatus || 'idle'; engine.lastGood = null; engine.lines = []; engine.stats = null; engine.progress = null; engine.error = ''; renderArrows([]); }
  function commitMove(from, to, promotion, keepClickChoice = false) { if(trainingOrigin && practice.locked){sync(null);return;} if (loadFailed || gameLoading || editingPosition()) return;
    if(!keepClickChoice)clearClickChoice();
    const number = chess.moveNumber(), mover = chess.turn(), uci = from + to + (promotion || '');
    const projected = projectAnalysisToChild(engine.stats, uci, settings.nodes); let move;
    try { move = chess.move({ from, to, promotion }); } catch (_) { move = null; }
    if (!move) { sync(null); return; }
    const answered=trainingOrigin ? practice.attempt(uci) : undefined;
    if(answered===false){
      // A missed or duplicate answer must not become a notation branch.
      chess.load(cursor.fen);
      sync(cursor.move?[cursor.move.from,cursor.move.to]:null);
      return;
    }
    const child = remember(move, number, mover);
    if(answered){
      practice.played(child);
      if(child!==mainlineChild(child.parent))promoteVariation(child);
    }
    if (projected && (!child.analysisCache || child.analysisCache.inherited)) child.analysisCache = projected;
    sync([from, to]); onPositionChanged(false,child);
  }
  function choosePromotion(from, to, options, apply = promotion => commitMove(from, to, promotion)) {
    if (promotionPicker) return;
    const names = { q:'Queen', r:'Rook', b:'Bishop', n:'Knight' }, choices = new Set(options.map(move => move.promotion));
    const picker = document.createElement('div'); picker.className = 'promotion-picker'; picker.setAttribute('role','dialog'); picker.setAttribute('aria-modal','true'); picker.setAttribute('aria-label','Choose promotion piece');
    picker.innerHTML = ['q','r','b','n'].filter(piece => choices.has(piece)).map(piece => '<button type="button" data-promotion="' + piece + '" aria-label="Promote to ' + names[piece] + '">' + piece.toUpperCase() + '</button>').join('') + '<button type="button" data-cancel aria-label="Cancel promotion">×</button>';
    const close = revert => { picker.remove(); promotionPicker = null; if (revert) { clearClickChoice(); ground.cancelMove(); sync(null); } };
    picker.querySelectorAll('[data-promotion]').forEach(button => button.onclick = () => { const promotion = button.dataset.promotion; close(false); apply(promotion); });
    picker.querySelector('[data-cancel]').onclick = () => close(true); boardEl.appendChild(picker); promotionPicker = picker; picker.querySelector('[data-promotion]').focus();
  }
  function onMove(from, to) { clearClickChoice(); if (restoring || promotionPicker) { sync(null); return; } const options = legalMoves().filter(move => move.from === from && move.to === to); if (!options.length) { sync(null); return; } if (options.some(move => move.promotion)) choosePromotion(from, to, options); else commitMove(from, to); }
  const ground = window.LegacyChessground(boardEl, { fen: chess.fen(), orientation:'white', turnColor:color(), coordinates:true, animation:{ enabled:true, duration:120 }, movable:{ color:'both', free:false, dests:legalDests(), showDests:true }, selectable:{ enabled:true }, draggable:{ enabled:true, magnified:false }, events:{ move:onMove } });

  function clearClickChoice() { const previous=clickChoice;clickChoice=null;if(clickInput)clickInput.cancel();if(previous)heading(); }
  function recentClickHistory() { const moves=[];for(let n=cursor;n && n.move && moves.length<2;n=n.parent)moves.push(n.move);return moves.reverse(); }
  function shownTrainingMove(to) {
    if(!trainingOrigin || practice.locked || (practice.showEngine && !practice.feedback))return;
    const move=practice.arrow;
    if(move?.slice(2,4)===to)return move;
  }
  function destinationTap(to) {
    const shown=shownTrainingMove(to);
    if(shown)return playUci(shown);
    // A candidate advances only when its piece has been dragged back. A tap in
    // the resulting position is a fresh legal move (including a recapture).
    const resumed=clickChoice && !clickChoice.current && clickChoice.parent===cursor && clickChoice.to===to;
    if(!resumed) {
      if(!legalMoves().some(move=>move.to===to))return;
      clearClickChoice();
      const moves=legalMoves(), ranking=visibleRank(moves,to) || (settings.enabled && inputEvidence.rank(chess.fen(),settings.backend,moves,to)) || window.InstinctaClickChess.ranker.rank(chess.fen(),moves,to,recentClickHistory());
      if(!ranking.length)return;
      clickChoice={parent:cursor,current:null,to,ranking,moves,index:0};
    }
    const choice=clickChoice, from=choice.ranking[choice.index].from;
    const options=choice.moves.filter(move=>move.from===from && move.to===to);
    // Origins are ranked, promotion pieces remain an explicit human choice.
    const apply=promotion=>{
      if(clickChoice!==choice || cursor!==choice.parent)return;
      ground.cancelMove();commitMove(from,to,promotion,true);
      if(cursor.parent!==choice.parent){clearClickChoice();return;}
      choice.current=cursor;heading();
    };
    if(options.some(move=>move.promotion))choosePromotion(from,to,options,apply);else apply();
  }
  function dragBack(from,to) {
    const previous=cursor, parent=previous.parent;
    if(!parent || previous.move?.to!==from || previous.move.from!==to)return false;
    const guess=clickChoice?.current===previous ? clickChoice : null;
    // Dragging back is a takeback, unlike Previous. Remove only the final
    // node, never a continuation. The archive and repertoire are separate.
    if(!previous.children.length){
      parent.children=parent.children.filter(child=>child!==previous);
      forgetBranch(previous);
      changedBranch(parent);
    }
    parent.selectedChild=mainlineChild(parent);
    if(guess){
      guess.current=null;
      guess.index=(guess.index+1)%guess.ranking.length;
    } else clearClickChoice();
    // Load the actual parent, including captured pieces, rook and EP rights.
    ground.cancelMove();
    cursor=parent;
    chess.load(parent.fen);
    sync(null);
    saveStudyNow();
    onPositionChanged(false,previous);
    return true;
  }
  if(window.InstinctaClickChess)clickInput=window.InstinctaClickChess.bindDestinationInput({element:boardEl,ground,
    enabled:()=>!loadFailed && !restoring && !gameLoading && !editingPosition() && !promotionPicker && ground.state.movable.dests!==null,
    canTap:to=>!!shownTrainingMove(to) || (!(trainingOrigin && (practice.question || practice.locked)) &&
      settings.smartInput && legalMoves().some(move=>move.to===to)),
    tap:destinationTap,correction:()=>cursor.move || null,undo:dragBack,clear:clearClickChoice});

  function refreshBoardBounds(runtime, element, redraw) {
    runtime = runtime || ground;
    element = element || boardEl;
    requestAnimationFrame(() => {
      runtime.setBounds(element.getBoundingClientRect());
      runtime.redrawSync();
      if (redraw) redraw(); else renderArrows(engine.lines);
    });
  }
  function clampInteger(value, minimum, maximum, fallback) { const parsed = Number.parseInt(String(value == null ? '' : value), 10); return Number.isFinite(parsed) ? Math.max(minimum, Math.min(maximum, parsed)) : fallback; }
  function orderedSelection(values, allowed) { const selected = new Set(Array.isArray(values) ? values.map(String) : []); return allowed.filter(value => selected.has(String(value))); }
  function loadUiSettings() { fishOptions(); if (!native() || !native().getUiSettings) return; try { const saved = JSON.parse(native().getUiSettings() || '{}'); settings.leelaLines=clampInteger(saved.leelaLines,0,8,0);settings.sfLines=clampInteger(saved.sfLines,1,8,2);settings.sfDepth=clampInteger(saved.sfDepth,8,24,16); if(typeof saved.moveSounds==='boolean')settings.moveSounds=saved.moveSounds; if(typeof saved.smartInput === 'boolean')settings.smartInput=saved.smartInput; settings.nodes = NODE_OPTIONS.includes(Number(saved.nodes)) ? Number(saved.nodes) : settings.nodes; settings.arrowCount = clampInteger(saved.arrowCount, 1, 8, settings.arrowCount); if (saved.arrowMode === 'best' || saved.arrowMode === 'maneuver') settings.arrowMode = saved.arrowMode; if (typeof saved.leelaEnabled === 'boolean') settings.enabled = saved.leelaEnabled; if (typeof saved.arrowsEnabled === 'boolean') settings.showArrows = saved.arrowsEnabled; if (saved.engineBackend === 'cpu' || saved.engineBackend === 'sycl') settings.backend = saved.engineBackend; if (saved.bookSource === 'masters' || saved.bookSource === 'lichess') settings.bookSource = saved.bookSource; settings.bookSpeeds = orderedSelection(saved.bookSpeeds, BOOK_SPEEDS); settings.bookRatings = orderedSelection(saved.bookRatings, BOOK_RATINGS); } catch (_) {} }
  function saveUiSettings() { if (!native() || !native().saveUiSettings) return; native().saveUiSettings(JSON.stringify({ leelaLines:settings.leelaLines,sfLines:settings.sfLines,sfDepth:settings.sfDepth,smartInput:settings.smartInput, moveSounds:settings.moveSounds, nodes: settings.nodes, arrowCount: settings.arrowCount, arrowMode:settings.arrowMode, leelaEnabled: settings.enabled, arrowsEnabled: settings.showArrows, engineBackend:settings.backend, appearance: 'brown', bookSource:settings.bookSource, bookSpeeds:settings.bookSpeeds, bookRatings:settings.bookRatings })); }
  function studyRequest() { const request = { history: history(), nodes: settings.nodes, backend:settings.backend }; if(settings.leelaLines)request.leela_lines=settings.leelaLines; if (fish.server) Object.assign(request,{engines:settings.enabled?'both':'stockfish',sf_lines:settings.sfLines}); if (studyContext.gameId) request.game_id = studyContext.gameId; else if(studyContext.editedPosition || studyContext.initialFen && studyContext.initialFen!==START_FEN)request.initial_fen = studyContext.initialFen; return request; }
  function explorerRequest() { const request = { history: history(), source:settings.bookSource }; if (studyContext.gameId) request.game_id = studyContext.gameId; else if(studyContext.editedPosition || studyContext.initialFen && studyContext.initialFen!==START_FEN)request.initial_fen = studyContext.initialFen; if (settings.bookSource === 'lichess') { if (settings.bookSpeeds.length) request.speeds = settings.bookSpeeds.slice(); if (settings.bookRatings.length) request.ratings = settings.bookRatings.slice(); } return request; }
  function moveUci(node) { return node && node.move ? node.move.from + node.move.to + (node.move.promotion || '') : ''; }
  function wireNode(node) { const result={u:moveUci(node),x:0,c:[]}, pending=[[node,result]];while(pending.length){const [parent,wire]=pending.pop();for(const child of parent.children){const next={u:moveUci(child),x:0,c:[]};wire.c.push(next);pending.push([child,next]);}}return result; }
  function fromGames(){return !!(studyContext.gameId || studyContext.fromGames || studyContext.workspace?.startsWith("game:"));}
  const boardText=value=>fromGames()?privacy.text(value):value;
  const boardHtml=value=>fromGames()?privacy.html(value):value;
  function studyState() { return { v:1, fromGames:fromGames(), gameId:studyContext.gameId, editedPosition:!!studyContext.editedPosition, initialFen:studyContext.initialFen, title:studyContext.title, subtitle:studyContext.subtitle, cursor:history(), tree:root.children.map(wireNode), selected:0, tab, black:wrap.classList.contains('orientation-black'), expanded:false }; }
  function saveStudyNow() {
    if(trainingOrigin)return true;
    if (persistTimer) clearTimeout(persistTimer); persistTimer = null;
    if(loadFailed || restoring)return false;
    if(!native())return true;
    try {
      if(native().saveStudyDelta) {
        const attached=n=>{for(let child=n;child.parent;child=child.parent)if(!child.parent.children.includes(child))return false;return true;};
        let parents=[...dirtyBranches.values()].filter(attached);
        if(replaceSavedTree){parents=[];const pending=[root];while(pending.length){const n=pending.pop();parents.push(n);pending.push(...n.children.slice().reverse());}}
        const meta={v:2,...studyContext,previewFen:chess.fen(),gameId:studyContext.gameId,editedPosition:!!studyContext.editedPosition,initialFen:studyContext.initialFen,title:studyContext.title,subtitle:studyContext.subtitle,cursor:history(),tab,black:wrap.classList.contains('orientation-black'),expanded:false};
        const result=JSON.parse(native().saveStudyDelta(JSON.stringify({revision:savedRevision,meta,replace:replaceSavedTree,branches:parents.map(n=>({parent:n.id,children:n.children.map(child=>({id:child.id,u:moveUci(child),fen:child.fen,san:child.san,note:child.note || ''}))}))})));
        if(!result.saved)throw Error('save');
        savedRevision=result.revision;replaceSavedTree=false;dirtyBranches.clear();
      } else if(native().saveStudyState && native().saveStudyState(JSON.stringify(studyState()))===false)throw Error('save');
      saveNotice('');return true;
    } catch (_) {saveNotice('Board not saved · keep it open and tap to retry');return false;}
  }
  function scheduleStudySave() { if (trainingOrigin || restoring) return; if (persistTimer) clearTimeout(persistTimer); persistTimer = setTimeout(saveStudyNow, 120); }
  function resetRoot(fen, context) { pasteOffer=null;clearClickChoice(); root.fen = fen; root.children = []; root.selectedChild = null; delete root.analysisCache; nodeId = 0; cursor = root; studyContext = context; chess.load(fen); treeRevision++;nodeIndex.clear();nodeIndex.set(0,root);dirtyBranches.clear();replaceSavedTree=true;savedRevision=context.workspace ? native()?.workspaceRevision?.(context.workspace) || 0 : native()?.getStudyRevision?.(!!context.editedPosition) || 0; }
  function rebuildTree(rawChildren, parent) {
    if(!Array.isArray(rawChildren))throw Error('Invalid saved tree');
    const stack=rawChildren.slice().reverse().map(raw=>({raw,parent}));
    while(stack.length) {
      const {raw,parent}=stack.pop();
      if(!raw || !/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(String(raw.u || '')))throw Error('Invalid saved move');
      chess.load(parent.fen);const move=chess.move({from:raw.u.slice(0,2),to:raw.u.slice(2,4),promotion:raw.u[4]});
      if(!move)throw Error('Invalid saved move');
      const id=raw.id || ++nodeId;nodeId=Math.max(nodeId,id);
      if(nodeIndex.has(id))throw Error('Duplicate saved move');
      const child={id,note:raw.note,fen:chess.fen(),san:move.san,move:{from:move.from,to:move.to,promotion:move.promotion || null},number:chess.moveNumber()-(chess.turn()==='w'?1:0),color:move.color,parent,children:[],selectedChild:null};
      parent.children.push(child);parent.selectedChild=mainlineChild(parent);nodeIndex.set(id,child);
      if(!Array.isArray(raw.c))throw Error('Invalid saved children');
      for(let i=raw.c.length-1;i>=0;i--)stack.push({raw:raw.c[i],parent:child});
    }
  }
  function decodedTree(raw) {
    if(raw.v===1)return raw.tree;
    if(raw.v!==2 || !Array.isArray(raw.nodes))throw Error('Unsupported saved board');
    const nodes=new Map([[0,{c:[]}]]);
    for(const n of raw.nodes){if(!Number.isSafeInteger(n.id)||n.id<=0||nodes.has(n.id))throw Error('Invalid saved move');nodes.set(n.id,{id:n.id,u:n.u,note:n.note,c:[]});}
    for(const n of raw.nodes.slice().sort((a,b)=>a.o-b.o)){if(!nodes.has(n.p))throw Error('Missing saved parent');nodes.get(n.p).c.push(nodes.get(n.id));}
    // A cycle or orphan is an error, never a reason to save a shortened board.
    const seen=new Set(),stack=[nodes.get(0)];while(stack.length){const n=stack.pop();if(seen.has(n))throw Error('Cyclic saved board');seen.add(n);stack.push(...n.c);}
    if(seen.size!==nodes.size)throw Error('Disconnected saved board');
    return nodes.get(0).c;
  }
  function cursorForHistory(moves) { let node = root; for (const uci of Array.isArray(moves) ? moves : []) { const child = node.children.find(item => moveUci(item) === uci); if (!child) break; node = child; } return node; }
  function applyStudyState(raw) { if (!raw || ![1,2].includes(raw.v) || typeof raw.initialFen !== 'string') return false; try { const tree=decodedTree(raw),probe = new Chess(raw.initialFen); const gameId = !raw.editedPosition && typeof raw.gameId === 'string' && /^[A-Za-z0-9]{8,16}$/.test(raw.gameId) ? raw.gameId : null; const migrate=gameId && !raw.workspace && native()?.workspaceRevision?.('game:'+gameId)===0; restoring = true; resetRoot(probe.fen({forceEnpassantSquare:true}), { gameId, fromGames:raw.fromGames===true, workspace:migrate?'game:'+gameId:raw.workspace,headers:raw.headers,repertoireId:raw.repertoireId,course:raw.course,rootNote:raw.rootNote,returnSlot:raw.returnSlot, editedPosition:raw.editedPosition === true, initialFen:probe.fen({forceEnpassantSquare:true}), title:String(raw.title || (gameId ? 'Completed game' : 'Local analysis')).slice(0,160), subtitle:String(raw.subtitle || 'Starting position').slice(0,120) }); rebuildTree(tree, root); root.selectedChild = mainlineChild(root); cursor = cursorForHistory(raw.cursor); if(history().length!==(raw.cursor || []).length)throw Error('Saved cursor missing');chess.load(cursor.fen); tab = ['info','moves','engine','book','repertoire'].includes(raw.tab) ? raw.tab : 'engine'; wrap.classList.toggle('orientation-black', raw.black === true); wrap.classList.toggle('orientation-white', raw.black !== true); if ((raw.black === true) !== (ground.state.orientation === 'black')) ground.toggleOrientation(); wrap.classList.remove('expanded'); sync(null); restoring = false; savedRevision=migrate?0:raw.revision || 0;replaceSavedTree=!!migrate || raw.v!==2 || !!raw.fresh || raw.nodes?.some(n=>!n.fen);dirtyBranches.clear();return true; } catch (_) { restoring = false; return false; } }
  function loadStudyState() { if (!native() || !native().getStudyState) return false; try { const raw=JSON.parse(native().getStudyState() || '{}');if(!Object.keys(raw).length)return false;if(!applyStudyState(raw))throw Error('restore');return true; } catch (_) { loadFailed=true;saveNotice('Saved board could not be opened · untouched · tap to retry');return false; } }
  function archivedTitle(game) { const white = game.white && (game.white.name || game.white.user || game.white.username) || 'White', black = game.black && (game.black.name || game.black.user || game.black.username) || 'Black'; return String(white + ' – ' + black).slice(0,80); }
  function stopGameLoad() { ++gameLoadId; gameLoading = null; wrap.classList.remove('game-loading'); }
  async function installArchivedGame(payload) {
    privacy.refresh();
    if(payload?.savedBoard){
      sampleOrigin=null;
      return openStudy(payload.savedBoard);
    }
    const game = payload && payload.game ? payload.game : payload;
    if (!game || !/^[A-Za-z0-9]{8,16}$/.test(String(game.id || '')) || !Array.isArray(game.moves)) return false;
    if(loadFailed || !saveStudyNow())return false;
    if(studyContext.gameId===game.id)return true;
    const id = ++gameLoadId;
    stopActiveNavigation(); resetTransport(); panelView = null;
    gameLoading = {title:archivedTitle(game)}; wrap.classList.add('game-loading');
    if (repertoirePanel) repertoirePanel.beginGame(); renderPanel();
    try {
      // Build off-screen without changing the saved board. Yield long games in small
      // slices; a newer game or Back invalidates this import before it can commit.
      const probe = new Chess(game.initial_fen || START_FEN), initialFen = probe.fen();
      const temporary = {children:[]}; let parent = temporary, count = 0, slice = performance.now();
      for (const item of game.moves) {
        if (id !== gameLoadId) return false;
        const uci = String(item && item.uci || '');
        const san = item && item.san;
        if (!/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(uci) && !(uci==='' && typeof san==='string' && san.length<=12)) throw new Error('Invalid archived move');
        const number = probe.moveNumber(), mover = probe.turn();
        const move = probe.move(uci ? {from:uci.slice(0,2),to:uci.slice(2,4),promotion:uci[4]} : san);
        const child = {id:++count,fen:probe.fen(),san:move.san,move:{from:move.from,to:move.to,promotion:move.promotion || null},number,color:mover,parent,children:[],selectedChild:null};
        parent.children.push(child); parent.selectedChild = child; parent = child;
        if (performance.now() - slice >= 6) { await new Promise(resolve => setTimeout(resolve,0)); slice = performance.now(); }
      }
      if (id !== gameLoadId) return false;
      restoring = true;
      resetRoot(initialFen,{gameId:String(game.id),workspace:"game:"+game.id,initialFen,headers:{White:game.white?.name || game.white?.username || 'White',Black:game.black?.name || game.black?.username || 'Black',Result:game.result || '*'},title:archivedTitle(game),subtitle:String(game.result || 'Completed game')});
      root.children = temporary.children; root.children.forEach(child => child.parent = root);
      root.selectedChild = mainlineChild(root); nodeId = count; cursor = parent === temporary ? root : parent; chess.load(cursor.fen);
      const black = game.mobile_orientation === 'black';
      wrap.classList.toggle('orientation-black',black); wrap.classList.toggle('orientation-white',!black);
      if (black !== (ground.state.orientation === 'black')) ground.toggleOrientation();
      const openedRepertoire = gameLoading.repertoireId;
      tab = gameLoading.tab || 'moves'; document.querySelectorAll('.tabs [data-tab]').forEach(item => item.classList.toggle('selected',item.dataset.tab === tab));
      stopGameLoad(); sync(null); restoring = false; saveStudyNow();
      if (repertoirePanel) repertoirePanel.setActive(analysisActive,false);
      onPositionChanged(); if(openedRepertoire && repertoirePanel)repertoirePanel.openLibrary(openedRepertoire); return true;
    } catch (_) {
      if (id === gameLoadId) { stopGameLoad(); restoring = false; if(repertoirePanel)repertoirePanel.setActive(analysisActive,false); onPositionChanged(); }
      return false;
    }
  }
  function renderActivePanel() { if (panelView || tab === 'repertoire') heading(); else renderPanel(); }
  // Process every stream message immediately, but paint only the latest state per
  // frame. Engine progress must not rebuild the unrelated notation/book panels.
  function queueAnalysisRender(arrowsChanged = false) {
    engine.arrowsPending = engine.arrowsPending || arrowsChanged;
    if (engine.renderFrame != null) return;
    engine.renderFrame = requestAnimationFrame(() => {
      engine.renderFrame = null;
      const redrawArrows = engine.arrowsPending; engine.arrowsPending = false;
      if (!analysisActive || document.hidden || gameLoading || editingPosition()) return;
      if (redrawArrows) renderArrows(engine.lines);
      if (!panelView && tab==='engine')renderPanel();
      else {
        heading();
        const status=tab==='info' && !panelView && panel.querySelector('[data-engine-status]');
        if(status)status.textContent='Leela · '+engine.status;
      }
    });
  }
  function watchAnalysis() {
    if(engine.watchdog)clearTimeout(engine.watchdog);
    const id=engine.requestId;
    engine.watchdog=setTimeout(()=>{if(id && engine.requestId===id)recoverAnalysis();},45000);
  }
  function recoverAnalysis() {
    stopEngineTransport();
    if(!analysisActive || (!settings.enabled && !fish.server) || gameLoading || editingPosition() || document.hidden)return;
    if(engine.attempts>=3){engine.status='error';engine.error='Analysis interrupted. Open Engine and tap Retry.';renderActivePanel();return;}
    engine.attempts++;scheduleAnalysis(true);
  }
  function scheduleAnalysis(retry=false,immediate=false) {
    if(trainingOrigin && !practice.showEngine)return;
    if(gameLoading || editingPosition() || (repertoirePanel && repertoirePanel.isLibrary()) || document.getElementById?.("app")?.inert)return;
    if(!analysisActive){resetTransport();return;}
    if (!retry) startPhoneFish(immediate);
    if(!settings.enabled && !fish.server){clearEngine('off');renderActivePanel();return;}
    if(!native()){engine.status='disconnected';renderActivePanel();return;}
    stopEngineTransport();if(!retry)engine.attempts=0;engine.received=false;
    engine.status=retry?'retrying':'starting';engine.error=retry?'Connection interrupted. Retrying this position…':'';renderActivePanel();
    const start=()=>{
      engine.timer=null;if(!analysisActive || (!settings.enabled && !fish.server) || document.hidden)return;
      try{engine.requestId=native().startAnalysis(JSON.stringify(studyRequest()));watchAnalysis();}catch(_){recoverAnalysis();}
    };
    if(immediate && !retry)start();
    else engine.timer=setTimeout(start,retry?Math.min(5000,1000*2**(engine.attempts-1)):120);
  }
  function requestBook() { if (document.getElementById?.("app")?.inert || gameLoading || editingPosition()) return;  if (!analysisActive || tab !== 'book' || !native()) { cancelBookRequest(); renderActivePanel(); return; } cancelBookRequest(); bookSettingsDirty = false; book.loading = true; book.error = ''; renderActivePanel(); try { book.requestId = native().requestExplorer(JSON.stringify({...explorerRequest(),fen:chess.fen()})); } catch (_) { book.loading = false; book.error = 'Connection unavailable'; renderActivePanel(); } }
  function projectAnalysisToChild(data, move, targetNodes) {
    const selectedMove = String(move || '');
    if (!data || !/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(selectedMove)) return null;
    const sourceLine = (data.lines || []).find(line => line && line.pv && line.pv[0] === selectedMove);
    const sourceStat = (data.move_stats || []).find(stat => stat && stat.uci === selectedMove);
    if (!sourceLine && !sourceStat) return null;
    const visits = finiteMetric(sourceStat && sourceStat.visits);
    const continuation = sourceLine && Array.isArray(sourceLine.pv) ? sourceLine.pv.slice(1) : [];
    const continuationSan = sourceLine && Array.isArray(sourceLine.san) ? sourceLine.san.slice(1) : [];
    const inheritedEval = sourceLine ? {
      white_score: sourceLine.white_score,
      white_cp: sourceLine.white_cp,
      white_mate: sourceLine.white_mate,
    } : null;
    return Object.assign({}, data, {
      inherited:true,
      inherited_eval:inheritedEval,
      root_move_stats:[],
      move_stats:[],
      actual_nodes:visits,
      total_nodes:visits === null ? data.total_nodes : visits,
      target_nodes:targetNodes == null ? data.target_nodes : targetNodes,
      progress:null,
      lines:continuation.length ? [Object.assign({}, sourceLine, { multipv:1, pv:continuation, san:continuationSan })] : [],
    });
  }
  function inheritAnalysisToChild(parent, child) {
    if (!parent || !child || child.parent !== parent) return;
    const projected = projectAnalysisToChild(parent.analysisCache || engine.stats, moveUci(child), settings.nodes);
    if (projected && (!child.analysisCache || child.analysisCache.inherited)) child.analysisCache = projected;
  }
  function joinedPositiveLines(data) { const stats = Array.isArray(data && data.move_stats) ? data.move_stats.filter(stat => finiteMetric(stat && stat.visits) > 0) : []; const byMove = new Map(stats.map(stat => [stat.uci, stat])); return { lines:(Array.isArray(data && data.lines) ? data.lines : []).filter(line => line && Array.isArray(line.pv) && byMove.has(line.pv[0])), stats }; }
  function coherentAnalysisSnapshot(data, targetNodes) { if (!data || !Array.isArray(data.lines) || data.search_phase === 'provisional') return null; const joined = joinedPositiveLines(data), authoritative = data.search_phase === 'ready' || data.search_phase === 'final'; if (!joined.lines.length && !authoritative) return null; return Object.assign({}, data, { inherited:false, mobile_backend:settings.backend, target_nodes:targetNodes == null ? data.target_nodes : targetNodes, lines:joined.lines, move_stats:joined.stats }); }
  function applyAnalysisSnapshot(snapshot, status, redraw = true) { engine.lastGood = snapshot; engine.lines = snapshot && Array.isArray(snapshot.lines) ? snapshot.lines : []; engine.stats = snapshot || null; engine.progress = snapshot && snapshot.progress || null; engine.status = status || 'cached'; engine.error = ''; if (redraw) renderArrows(engine.lines); }
  function restoreCachedAnalysis() { const cached = cursor.analysisCache, target = finiteMetric(cached && cached.target_nodes); if (cached && target === settings.nodes && cached.mobile_backend === settings.backend) applyAnalysisSnapshot(cached, cached.inherited ? 'inherited' : 'cached'); else { engine.status = 'idle'; engine.lastGood = null; engine.lines = []; engine.stats = null; engine.progress = null; engine.error = ''; renderArrows([]); } }
  function onPositionChanged(immediate=false,step=null) {
    if(step)playSound(step.san);
    if(trainingOrigin)practice.moved(); if(root.children.length)pasteOffer=null;gestures.cancel(false); if (gameLoading || editingPosition()) return; refreshBoardNotes(); resetTransport(); restoreCachedAnalysis(); scheduleAnalysis(false,immediate); if (tab === 'book') requestBook(); renderActivePanel(); }
  function finiteMetric(value) { if (value === null || value === undefined || value === '') return null; const number = Number(value); return Number.isFinite(number) ? number : null; }
  function compactCount(value) { const number = Math.max(0, finiteMetric(value) || 0); if (number >= 1000000) return (number / 1000000).toFixed(number >= 10000000 ? 0 : 1).replace(/\.0$/, '') + 'M'; if (number >= 1000) return (number / 1000).toFixed(number >= 100000 ? 0 : 1).replace(/\.0$/, '') + 'K'; return String(Math.round(number)); }
  function whiteEvalText(line) { if (line && line.white_score != null && line.white_score !== 'n/a') return String(line.white_score); const mate = finiteMetric(line && line.white_mate); if (mate !== null) return '#' + mate; const cp = finiteMetric(line && line.white_cp); return cp === null ? '—' : (cp / 100 >= 0 ? '+' : '') + (cp / 100).toFixed(2); }
  function engineMoveStats() { const stats = engine.stats || {}; const source = Array.isArray(stats.move_stats) && stats.move_stats.length ? stats.move_stats : (Array.isArray(stats.root_move_stats) ? stats.root_move_stats : []); return new Map(source.map(item => [item.uci, item])); }
  function leelaStatBar(rootStat, totalVisits) { const prior = finiteMetric(rootStat && rootStat.prior), visits = finiteMetric(rootStat && rootStat.visits); const priorPercent = prior === null ? 0 : Math.max(0, Math.min(100, prior * 100)); const visitPercent = visits === null || totalVisits <= 0 ? 0 : Math.max(0, Math.min(100, visits / totalVisits * 100)); const label = 'Prior ' + (prior === null ? 'unknown' : priorPercent.toFixed(1) + '%') + '; ' + (visits === null ? 'unknown visits' : compactCount(visits) + ' visits, ' + visitPercent.toFixed(1) + '% of root visits'); return '<svg class="leela-stat-bar" viewBox="0 0 100 8" role="img" aria-label="' + safe(label) + '"><rect class="stat-track" width="100" height="8" rx="4"/><rect class="stat-prior" width="' + priorPercent + '" height="4"/><rect class="stat-visits" y="4" width="' + visitPercent + '" height="4"/></svg>'; }
  function leelaPanel() {
    const stats=engine.stats || {}, progress=engine.progress || {}, rootStats=engineMoveStats();
    const nodes=finiteMetric(stats.total_nodes != null ? stats.total_nodes : stats.nodes);
    const total=nodes>0 ? nodes : [...rootStats.values()].reduce((sum,s)=>sum+Math.max(0,finiteMetric(s.visits)||0),0);
    const visits=progress.visits ?? total, nps=stats.nps ?? progress.nps;
    const label='Leela<small>' + safe(visits) + '/' + safe(progress.target || settings.nodes) +
      (nodes && nodes!==visits?' · '+compactCount(nodes)+' nodes':'') +
      (nps?' · '+compactCount(nps)+' n/s':'') +
      (stats.elapsed_ms!=null?' · '+safe(Math.round(stats.elapsed_ms/1000))+'s':'')+'</small>';
    const rows=engine.lines.map((line,index)=>{
      const moves=line.san?.length ? line.san : line.pv || [];
      const rootMove=line.pv?.[0] || '', rootStat=rootStats.get(rootMove) || {};
      const count=finiteMetric(rootStat.visits), prior=finiteMetric(rootStat.prior);
      const detail=[count===null?'':compactCount(count)+' visits',prior===null?'':(100*prior).toFixed(1)+'% prior'].filter(Boolean).join(' · ');
      return '<button class="pv" data-pv="'+index+'" data-pv-uci="'+safe(rootMove)+'">'+
        '<strong>'+safe(whiteEvalText(line))+leelaStatBar(rootStat,total)+'</strong>'+
        '<span class="pv-copy"><small>'+safe(detail)+'</small><b>'+safe(moves[0] || '')+'</b>'+
        '<span>'+safe(moves.slice(1).join(' '))+'</span></span></button>';
    }).join('');
    const notice=engine.error?'<div class="empty" role="status">'+safe(privacy.error(engine.error,'Leela unavailable. Retry analysis.'))+'</div>':'';
    const retry=engine.status==='error' || engine.status==='disconnected' ? '<button class="rep-button" data-engine-retry>Retry Leela</button>' : '';
    return {id:'leela',label,body:notice+(rows || (notice?'':'<div class="empty">Waiting for Leela…</div>'))+retry};
  }
  function stockfishPanel(id,label,lines,message) {
    const rows=lines.map(line=>{
      const uci=line.pv[0], pv=line.san || (line.san=fishSan(line.pv));
      return '<button class="pv" data-uci="'+safe(uci)+'"><strong>'+safe(whiteEvalText(line))+'</strong>'+
        '<span class="pv-copy"><b>'+safe(pv[0] || uci)+'</b> '+safe(pv.slice(1).join(' '))+'</span>'+
        (line.depth!=null?'<small>Depth '+safe(line.depth)+'</small>':'')+'</button>';
    }).join('');
    return {id,label,body:rows || '<div class="empty">'+safe(message || 'Waiting for analysis…')+'</div>'};
  }
  function fishSan(pv) {
    const board=new Chess(chess.fen()), moves=[];
    for(const u of pv){try{moves.push(board.move({from:u.slice(0,2),to:u.slice(2,4),promotion:u[4]}).san);}catch(_){break;}}
    return moves;
  }
  function paintEngines() {
    const parts=[];
    if(fish.server)parts.push(stockfishPanel('pc','Stockfish · PC',fish.pcLines,fish.pcError || (engine.error?'PC analysis unavailable.':'')));
    if(fish.local!=='off')parts.push(stockfishPanel('phone','Stockfish · phone',fish.phoneLines,fish.error));
    if(settings.enabled)parts.push(leelaPanel());
    if(!parts.length){
      panel.innerHTML='<div class="empty">Engines off · use the settings gear to enable analysis.</div>';return;
    }
    const retry=!settings.enabled && (engine.error || fish.error || fish.pcError);
    const layout=parts.map(p=>p.id).join('-')+(retry?'-retry':'');
    // Keep WebView's scroll layers alive across every update to the same engines.
    if(panel.firstElementChild?.dataset.engines!==layout){
      panel.innerHTML='<div class="engine-split" data-engines="'+layout+'">'+parts.map(({id})=>
        '<section class="engine-pane '+id+'"><header></header><div class="engine-lines" data-scroll="'+id+'"></div></section>'
      ).join('')+(retry?'<button data-engine-retry>Retry analysis</button>':'')+'</div>';
    }
    for(const {id,label,body} of parts){
      const el=panel.querySelector('[data-scroll="'+id+'"]');
      if(el.previousElementSibling.innerHTML!==label)el.previousElementSibling.innerHTML=label;
      if(el.contentHtml!==body){el.innerHTML=body;el.contentHtml=body;}
    }
  }
  function commentMarkup(raw) {
    const text=raw && window.pgnHints.text(raw);
    return text?' <span class="pgn-note">'+safe(fromGames()?privacy.text(text):text)+'</span> ':'';
  }
  function moveMarkup(child, variationRoot) {
    const note=child.note?JSON.parse(child.note):{};
    const number=child.color==='w'?child.number+'.':variationRoot?child.number+'...':'';
    return commentMarkup(note.before)+'<button class="move '+(child===cursor?'current':'')+'" data-node="'+child.id+'">'+
      (number?'<span class="no">'+number+'</span>':'')+safe(child.san)+'</button>'+commentMarkup(note.after);
  }
  // PGN places each alternative immediately after the move it replaces. Resume
  // the principal line outside the parentheses and repeat black's number if needed.
  // An explicit stack keeps imported games with long forced lines safe.
  function renderMoves(node) {
    const parts=[], stack=[{node,number:true}];
    while(stack.length) {
      const current=stack.pop();
      if(typeof current==='string'){parts.push(current);continue;}
      const children=current.node.children;
      if(!children.length)continue;
      const main=children[0], branched=children.length>1;
      parts.push(moveMarkup(main,current.number));
      stack.push({node:main,number:branched});
      if(!branched)continue;
      parts.push('<div class="variations">');
      stack.push('</div>');
      for(let i=children.length-1;i>0;i--){
        const child=children[i];
        stack.push(')</div>',{node:child,number:false},'<div class="variation">('+moveMarkup(child,true));
      }
    }
    return parts.join('');
  }
  let pasteOffer=null;
  function offerClipboard(){
    const kind=native()?.clipboardChess?.();
    if(kind!=='pgn' && kind!=='fen')return;
    pasteOffer={kind};
    renderedTreeRevision=-1;
    renderPanel();
  }
  async function pasteFromNotation(button){
    const offer=pasteOffer;
    if(!offer || offer.pending)return;
    const current=()=>pasteOffer===offer && !root.children.length && !panelView && tab==='moves' &&
      !gameLoading && !editingPosition() && !library.visible() && analysisActive;
    offer.pending=true;
    button.disabled=true;
    try{await library.paste(offer.kind,current);}
    catch(_){if(current())saveNotice('Could not read the copied '+offer.kind.toUpperCase()+'.');}
    finally{offer.pending=false;button.disabled=false;}
  }
  function movesPanel() {
    if(trainingOrigin && !root.children.length)return '<div class="moves"></div>';
    if(pasteOffer && !root.children.length){
      return '<div class="moves paste-area"><button data-paste-chess><span class="fa" aria-hidden="true">&#xf0ea;</span>Paste '+pasteOffer.kind.toUpperCase()+'</button></div>';
    }
    return root.children.length || studyContext.rootNote ? '<div class="moves">'+commentMarkup(studyContext.rootNote)+renderMoves(root)+'</div>':'<div class="empty">Tap or drag a piece to start.</div>';
  }
  function chapterNotes(){
    const note=n=>n.note ? JSON.parse(n.note) : {};
    return [cursor===root ? studyContext.rootNote : note(cursor).after,...cursor.children.map(n=>note(n).before)].filter(Boolean);
  }
  function showBoardNotes(){
    return !trainingOrigin || tab==='repertoire' || practice.atPause || (tab==='progress' && !!practice.studyNote());
  }
  function needsRepertoire(){
    return !trainingOrigin || tab==='repertoire' || practice.atPause || practice.feedback || !!practice.studyNote() || practice.exploring();
  }
  function refreshBoardNotes(){
    if(needsRepertoire())repertoirePanel?.refresh();
    else {
      repertoireMarker.hidden=true;
      if(hintLayer.firstChild)hintLayer.replaceChildren();
    }
  }
  function drawAnnotations(){
    if(!showBoardNotes()){if(hintLayer.firstChild)hintLayer.replaceChildren();return;}
    const notes=chapterNotes();
    const lesson=trainingOrigin && tab==='progress' && practice.studyNote();
    const hints=lesson?repertoirePanel.lessonNotes().hints:repertoirePanel?.hints?.();
    window.pgnHints.draw(hintLayer,notes.concat(hints || []),squarePoint);
  }
  function resultPercentages(result) { const games = finiteMetric(result.games) || (finiteMetric(result.white) || 0) + (finiteMetric(result.draws) || 0) + (finiteMetric(result.black) || 0); const requested = [finiteMetric(result.white_pct), finiteMetric(result.draw_pct), finiteMetric(result.black_pct)]; const counts = [finiteMetric(result.white) || 0, finiteMetric(result.draws) || 0, finiteMetric(result.black) || 0]; const values = requested.every(value => value !== null) ? requested : counts.map(value => games > 0 ? 100 * value / games : 0); const total = values.reduce((sum, value) => sum + Math.max(0, value), 0); return total > 0 ? values.map(value => Math.max(0, value) * 100 / total) : [0, 0, 0]; }
  function resultBar(result, index) { const values = resultPercentages(result); const white = values[0], draw = values[1], black = values[2], whiteEnd = white, drawEnd = white + draw; const label = Math.round(white) + '% white, ' + Math.round(draw) + '% draws, ' + Math.round(black) + '% black'; const percent = value => Math.max(0, Math.min(100, value)) + '%'; const text = (value, x, className) => value < 13 ? '' : '<text' + (className ? ' class="' + className + '"' : '') + ' x="' + percent(x) + '" y="14">' + Math.round(value) + '%</text>'; return '<svg class="result-bar" role="img" aria-label="' + safe(label) + '"><defs><clipPath id="book-bar-' + index + '"><rect width="100%" height="20" rx="10"/></clipPath></defs><g clip-path="url(#book-bar-' + index + ')"><rect class="result-white" width="' + percent(white) + '" height="20"/><rect class="result-draw" x="' + percent(whiteEnd) + '" width="' + percent(draw) + '" height="20"/><rect class="result-black" x="' + percent(drawEnd) + '" width="' + percent(black) + '" height="20"/></g><rect class="result-outline" x="0.25%" y="0.5" width="99.5%" height="19" rx="9.5"/>' + text(white, white / 2, 'on-white') + text(draw, white + draw / 2, '') + text(black, drawEnd + black / 2, '') + '</svg>'; }
  function bookPanel() { if (book.loading) return '<div class="empty">Opening book…</div>'; if (book.error) return '<div class="empty">' + safe(privacy.error(book.error,'Opening book unavailable. Check the PC connection or retry.')) + '</div>'; if (!book.data) return '<div class="empty">Opening book is ready when connected.</div>'; const total = book.data.totals || {}; const totalGames = finiteMetric(total.games) || 0; const sourceMoves = Array.isArray(book.data.moves) ? book.data.moves : []; if (!totalGames || !sourceMoves.length) return explorerExamples() || '<div class="empty">No explorer moves for this position.</div>'; const summary = '<div class="book-move book-summary"><b>Σ</b><span class="book-share">100%</span><span class="book-games">' + safe(compactCount(totalGames)) + '</span>' + resultBar(total, 'total') + '</div>'; const moves = sourceMoves.map((move, index) => { const games = finiteMetric(move.games) || 0; const reportedShare = finiteMetric(move.share_pct); const share = reportedShare === null ? (totalGames > 0 ? Math.max(0, Math.min(100, games / totalGames * 100)) : 0) : Math.max(0, Math.min(100, reportedShare)); return '<button class="book-move" data-uci="' + safe(move.uci) + '"><b>' + safe(move.san || move.uci) + '</b><span class="book-share">' + Math.round(share) + '%</span><span class="book-games">' + safe(compactCount(games)) + '</span>' + resultBar(move, index) + '</button>'; }).join(''); return '<div class="book-moves">' + moves + summary + '</div>'+explorerExamples(); }
  function switchButton(name, label, enabled) { return '<button class="touch-switch' + (enabled ? ' on' : '') + '" data-switch="' + name + '" role="switch" aria-checked="' + enabled + '"><span>' + label + '</span><i aria-hidden="true"></i></button>'; }
  function filterSummary(values) { return values.length ? values.join(' · ') : 'All'; }
  function chip(value, label, selected) { return '<button class="filter-chip' + (selected ? ' selected' : '') + '" data-filter="' + safe(value) + '" aria-pressed="' + selected + '">' + safe(label) + '</button>'; }
  function panelViewHtml() {
    if (panelView === 'repertoireSettings') return repertoirePanel ? boardHtml(repertoirePanel.settingsHtml()) : '';
    if (panelView === 'settings') {
      const row=(label,key,min,max,value,readout)=>'<label class="range-row"><span>'+label+'</span><b data-'+key+'-readout>'+readout+'</b><input data-'+key+' type="range" min="'+min+'" max="'+max+'" value="'+value+'" aria-label="'+label+'"></label>';
      const selector='<div class="settings-segments">'+['Board','Leela','Stockfish'].map(s=>'<button data-section="'+s+'" aria-pressed="'+(s===settingsSection)+'">'+s+'</button>').join('')+'</div>';
      let controls;
      if(settingsSection==='Leela')controls=
        '<div class="backend-row"><span>Engine</span><button data-backend="cpu" class="'+(settings.backend==='cpu'?'selected':'')+'">CPU · safe</button><button data-backend="sycl" class="'+(settings.backend==='sycl'?'selected':'')+'">iGPU · exact</button></div>'+
        row('Nodes','nodes',0,NODE_OPTIONS.length-1,NODE_OPTIONS.indexOf(settings.nodes),compactCount(settings.nodes))+
        row('Lines','leela-lines',0,8,settings.leelaLines,settings.leelaLines||'All')+switchButton('leela','Leela',settings.enabled);
      else if(settingsSection==='Stockfish'){
        const opt=(key,label,active)=>'<button data-fish="'+key+'" aria-pressed="'+active+'">'+label+'</button>';
        controls='<div class="fish-source"><span>PC</span>'+opt('server',fish.server?'On':'Off',fish.server)+'</div>'+
          '<div class="fish-source"><span>Phone</span>'+opt('off','Off',fish.local==='off')+['lite','full'].map(key=>opt(key,(fish[key]?'':'↓ ')+(key==='lite'?'Lite':'Full'),fish.local===key)).join('')+'</div>'+
          row('Lines','sf-lines',1,8,settings.sfLines,settings.sfLines)+(fish.local==='off'?'':row('Phone depth','sf-depth',8,24,settings.sfDepth,settings.sfDepth))+
          '<small role="status">'+safe(fish.download || 'Lite 1.9 MB · Full 99 MB')+'</small>';
      }else controls=row('Arrows','arrow-count',1,8,settings.arrowCount,settings.arrowCount)+
        '<div class="arrow-mode-row" role="group" aria-label="Move arrows">'+['best','maneuver'].map(m=>'<button data-arrow-mode="'+m+'" aria-pressed="'+(settings.arrowMode===m)+'">'+(m==='best'?'Best moves':'Best + maneuver')+'</button>').join('')+'</div>'+
        '<div class="switch-row">'+switchButton('arrows','Arrows',settings.showArrows)+switchButton('smartInput','One tap',settings.smartInput)+switchButton('moveSounds','Sound',settings.moveSounds)+'</div>';
      return '<div class="panel-view compact-settings">'+selector+controls+'</div>';
    }
    if (panelView === 'bookSettings') return '<div class="panel-view book-settings">' +
      '<div class="source-row"><button data-source="masters" aria-pressed="' + (settings.bookSource === 'masters') + '" class="' + (settings.bookSource === 'masters' ? 'selected' : '') + '">Masters</button><button data-source="lichess" aria-pressed="' + (settings.bookSource === 'lichess') + '" class="' + (settings.bookSource === 'lichess' ? 'selected' : '') + '">Lichess</button></div>' +
      (settings.bookSource === 'lichess' ? '<div class="filter-title">Speed <small>' + safe(filterSummary(settings.bookSpeeds)) + '</small></div><div class="filter-grid filter-five">' + BOOK_SPEEDS.map(value => chip(value, value === 'correspondence' ? 'Corr.' : value[0].toUpperCase() + value.slice(1), settings.bookSpeeds.includes(value))).join('') + '</div><div class="filter-title">Rating <small>' + safe(filterSummary(settings.bookRatings)) + '</small></div><div class="filter-grid filter-five">' + BOOK_RATINGS.map(value => chip(value, value, settings.bookRatings.includes(value))).join('') + '</div>' : '') + '</div>';
    if (panelView === 'confirmDelete') return '<div class="panel-view"><p>Delete the current branch?</p><div class="panel-buttons"><button data-confirm-delete>Delete</button><button data-cancel-delete>Keep</button></div></div>';
    if(panelView==='confirmReset')return '<div class="panel-view"><p>Reset this board?</p><div class="panel-buttons"><button data-confirm-reset>Reset</button><button data-keep>Keep</button></div></div>';
    const tile=(attr,glyph,label,name=label,disabled=false)=>
      '<button '+attr+' aria-label="'+name+'"'+(disabled?' disabled':'')+'>'+
      '<span class="fa" aria-hidden="true">&#x'+glyph+';</span>'+label+'</button>';
    return '<div class="board-menu"><div class="board-tools">'+
      tile('data-shelf="save"','f0c7','Save','Save analysis')+
      tile('data-shelf="library"','f07c','PGN files')+
      tile('data-shelf="history"','f1da','History')+
      tile('data-editor','f044','Editor','Board editor')+
      tile('data-shelf="search"','f002','Find position','Find this position')+
      tile('data-reset','f067','New board','New / reset')+
      '</div><div class="board-shortcuts">'+
      tile('data-first','f048','','First move',!cursor.parent)+
      tile('data-last','f051','','Last move',!mainlineChild(cursor))+
      tile('data-shelf="training"','f19d','','Train from this position')+
      tile('data-shelf="share"','f1e0','','Share PGN')+
      (studyContext.editedPosition?tile('data-source-board','f0e2','','Return to saved board'):'')+
      tile('data-delete','f1f8','','Delete current branch',!cursor.parent)+
      '</div></div>';
  }
  function heading() {
    const chapter=studyContext.course && (library.position() || studyContext.course);
    document.getElementById('chapter-nav').hidden=!chapter || Number(studyContext.course.count)===1 || !!gameLoading;
    if(chapter) {
      document.querySelector('[data-chapter-count]').textContent=chapter.n+' / '+chapter.count;
      document.querySelector('[data-chapter="-1"]').disabled=chapter.n<=1;
      document.querySelector('[data-chapter="1"]').disabled=chapter.n>=chapter.count;
    }
    const both=fish.server && fish.local!=='off', scores=[];
    if(fish.server)scores.push(whiteEvalText(gameLoading ? null : fish.pcLines[0])+' · '+(both?'SF PC':'Stockfish'));
    if(fish.local!=='off')scores.push(whiteEvalText(gameLoading ? null : fish.phoneLines[0])+' · '+(both?'SF phone':'Stockfish'));
    sfScore.hidden=!scores.length; sfScore.textContent=scores.map(score=>score.replace(/ /g, '\u00a0')).join('  ');
    title.hidden=!settings.enabled && scores.length>0;
    const best=gameLoading ? null : (engine.lines[0] || engine.stats?.inherited_eval);
    title.textContent=settings.enabled?whiteEvalText(best)+' · Leela':({moves:'Moves',info:'Position',engine:'Engines off',book:'Opening book',repertoire:'Repertoires'})[tab];
    const button=document.querySelector('[data-study-title]');
    const named=studyContext.gameId || studyContext.workspace?.startsWith('saved:') ||
      ((studyContext.course || studyContext.headers) && !['Local analysis','Starting position','Edited position'].includes(studyContext.title));
    const label=gameLoading?privacy.title(gameLoading.title,true):named?(fromGames()?privacy.title(studyContext.title,true):studyContext.title):'';
    button.hidden=!label;
    if(button.textContent!==label)button.textContent=label;
    if(gameLoading)return;
    const settingsTab=document.querySelector('[data-panel-tab]');
    settingsTab.hidden=!panelView;settingsTab.classList.toggle('selected',!!panelView);
    const tools=['study','confirmDelete','confirmReset'].includes(panelView);
    if(panelView){
      const icon=tools?'\uf141':'\uf013';
      if(settingsTab.textContent!==icon)settingsTab.textContent=icon;
      settingsTab.setAttribute('aria-label',tools?'Close tools':'Close settings');
    }
    document.querySelector('[data-action="menu"]').classList.toggle('tools-open',tools);
    const marker=document.querySelector('[data-tab="repertoire"]');
    if(trainingOrigin)practice.paint();
    const summary=repertoirePanel && (!trainingOrigin || tab==='repertoire')?boardText(repertoirePanel.summary()):'';
    marker.title=summary || 'Repertoires';
    const outside=summary.startsWith('Outside') || summary.includes('deviation');
    marker.classList.toggle('rep-covered',!!summary && !outside);
    marker.classList.toggle('rep-deviated',outside);
  }
  function closePanelView() { const refreshBook = panelView === 'bookSettings' && bookSettingsDirty; panelView = null; variationTarget = null; if (refreshBook) { bookSettingsDirty = false; requestBook(); } renderPanel();window.enterView(panel,0,-8,155);scheduleStudySave(); }
  function clearAnalysisCaches(node) { delete node.analysisCache; node.children.forEach(clearAnalysisCaches); }
  function persistBookSettings() { saveUiSettings(); cancelBookRequest(); book.data = null; bookSettingsDirty = true; }
  function bindPanelView() {
    if(panelView==='settings'){
      panel.querySelectorAll('[data-fish]').forEach(button=>button.onclick=()=>{
        const key=button.dataset.fish;
        if(key==='leela'){ settings.enabled=!settings.enabled; saveUiSettings(); }
        else if(key==='server'){fish.server=!fish.server;native()?.setStockfishOptions?.(fish.local,fish.server);}
        else if(key==='off' || fish[key]){fish.wanted=null;fish.local=key;native()?.setStockfishOptions?.(key,fish.server);}
        else {if(fish.pendingPack)return;fish.pendingPack=fish.wanted=key;native()?.downloadStockfish?.(key);fish.download='Downloading '+key+'…';renderPanel();return;}
        localFish.close();resetTransport();clearEngine('idle');if(settings.enabled)restoreCachedAnalysis();
        scheduleAnalysis();renderPanel();
      });
    }
    if (panelView === 'repertoireSettings') { if (repertoirePanel) repertoirePanel.bind(panel); return; }
    if (panelView === 'settings') {
      panel.querySelectorAll('[data-section]').forEach(b=>b.onclick=()=>{settingsSection=b.dataset.section;renderPanel();});
      for(const [key,field] of [['sf-lines','sfLines'],['sf-depth','sfDepth'],['leela-lines','leelaLines']]){
        const slider=panel.querySelector('[data-'+key+']');if(!slider)continue;
        slider.oninput=()=>panel.querySelector('[data-'+key+'-readout]').textContent=Number(slider.value)||'All';
        slider.onchange=()=>{settings[field]=Number(slider.value);saveUiSettings();if(field==='leelaLines')clearAnalysisCaches(root);
          resetTransport();clearEngine('idle');if(settings.enabled)restoreCachedAnalysis();scheduleAnalysis();};
      }
      const nodes = panel.querySelector('[data-nodes]'), arrowsControl = panel.querySelector('[data-arrow-count]');
      panel.querySelectorAll('[data-backend]').forEach(button => button.onclick = () => { const next = button.dataset.backend; if ((next !== 'cpu' && next !== 'sycl') || next === settings.backend) return; settings.backend = next; clearAnalysisCaches(root); saveUiSettings(); clearEngine('idle'); renderPanel(); scheduleAnalysis(); });
      if(nodes)nodes.oninput = () => { panel.querySelector('[data-nodes-readout]').textContent = compactCount(NODE_OPTIONS[Number(nodes.value)]); };
      if(nodes)nodes.onchange = () => { const next = NODE_OPTIONS[Number(nodes.value)]; if (next === settings.nodes) return; settings.nodes = next; clearAnalysisCaches(root); saveUiSettings(); restoreCachedAnalysis(); scheduleAnalysis(); };
      if(arrowsControl)arrowsControl.oninput = () => { settings.arrowCount = clampInteger(arrowsControl.value, 1, 8, settings.arrowCount); panel.querySelector('[data-arrow-count-readout]').textContent = settings.arrowCount; renderArrows(engine.lines); };
      if(arrowsControl)arrowsControl.onchange = saveUiSettings;
      for(const range of panel.querySelectorAll('.range-row input')){
        const paint=()=>window.paintRange(range,range.previousElementSibling.textContent);
        range.addEventListener('input',paint);paint();
      }
      panel.querySelectorAll('[data-arrow-mode]').forEach(button => button.onclick = () => {
        settings.arrowMode = button.dataset.arrowMode;
        panel.querySelectorAll('[data-arrow-mode]').forEach(item => item.setAttribute('aria-pressed',item.dataset.arrowMode === settings.arrowMode));
        saveUiSettings(); renderArrows(engine.lines);
      });
      panel.querySelectorAll('[data-switch]').forEach(button => button.onclick = () => { const key = button.dataset.switch; if(key==='smartInput' || key==='moveSounds'){
        settings[key]=!settings[key];
        if(key==='smartInput')clearClickChoice();else playSound.sync();
        button.classList.toggle('on',settings[key]);button.setAttribute('aria-checked',settings[key]);saveUiSettings();return;
      } if (key === 'leela') settings.enabled = !settings.enabled; else settings.showArrows = !settings.showArrows; button.classList.toggle('on', key === 'leela' ? settings.enabled : settings.showArrows); button.setAttribute('aria-checked', key === 'leela' ? settings.enabled : settings.showArrows); saveUiSettings(); renderArrows(engine.lines); if (key === 'leela') { if (settings.enabled) { restoreCachedAnalysis(); scheduleAnalysis(); } else {clearEngine('off');scheduleAnalysis();} } });
    } else if (panelView === 'bookSettings') {
      panel.querySelectorAll('[data-source]').forEach(button => button.onclick = () => { const source = button.dataset.source; if (source === settings.bookSource) return; settings.bookSource = source; persistBookSettings(); renderPanel(); });
      panel.querySelectorAll('[data-filter]').forEach(button => button.onclick = () => { const raw = button.dataset.filter, rating = BOOK_RATINGS.includes(Number(raw)), values = rating ? settings.bookRatings : settings.bookSpeeds, value = rating ? Number(raw) : raw, index = values.indexOf(value); if (index >= 0) values.splice(index, 1); else values.push(value); const allowed = rating ? BOOK_RATINGS : BOOK_SPEEDS; values.splice(0, values.length, ...orderedSelection(values, allowed)); persistBookSettings(); renderPanel(); });
    } else if (panelView === 'study') {
      for(const b of panel.querySelectorAll('[data-shelf]'))b.onclick=()=>showLibrary(b.dataset.shelf);
      panel.querySelector('[data-editor]').onclick=()=>openBoardEditor(true);
      const sourceBoard=panel.querySelector('[data-source-board]');
      if(sourceBoard)sourceBoard.onclick=returnToSavedBoard;
      panel.querySelector('[data-reset]').onclick=()=>openPanelView('confirmReset');
      panel.querySelector('[data-delete]').onclick=()=>openPanelView('confirmDelete');
      panel.querySelector('[data-first]').onclick=()=>{panelView=null;restore(root);};
      panel.querySelector('[data-last]').onclick=()=>{
        let end=cursor;
        while(mainlineChild(end))end=mainlineChild(end);
        panelView=null;
        restore(end);
      };
    } else if(panelView==='confirmReset') {
      panel.querySelector('[data-confirm-reset]').onclick=()=>{panelView=null;if(resetStudy())offerClipboard();};
      panel.querySelector('[data-keep]').onclick=closePanelView;
    }
    else if (panelView === 'confirmDelete') { panel.querySelector('[data-confirm-delete]').onclick = () => { panelView = null; deleteCurrentBranch(); }; panel.querySelector('[data-cancel-delete]').onclick = closePanelView; }
  }
  // One listener set for the whole notation, including incrementally appended moves.
  let holdTimer, heldMove, menuSerial=0;
  function stopHold(){ clearTimeout(holdTimer); }
  function promotionRoot(node) {
    for(let n=node;n?.parent;n=n.parent)if(mainlineChild(n.parent)!==n)return n;
    return null;
  }
  panel.addEventListener('pointerdown',event=>{
    stopHold();
    heldMove=null;
    const move=event.target.closest('.move[data-node]');
    if(!move || event.button!==0 || !event.isPrimary)return;
    const node=findNode(Number(move.dataset.node));
    if(!node?.parent)return;
    holdTimer=setTimeout(()=>{
      if(!move.isConnected || tab!=='moves' || panelView || gameLoading || !native()?.variationMenu)return;
      heldMove=move;
      variationTarget={node,serial:++menuSerial,revision:treeRevision,at:cursor};
      native().variationMenu(menuSerial,node.san,!!promotionRoot(node));
    },480);
  });
  for(const name of ['pointerup','pointercancel','pointerleave','scroll'])panel.addEventListener(name,stopHold);
  panel.addEventListener('pointerout',event=>{
    const button=event.target.closest('.move');
    if(button && !button.contains(event.relatedTarget))stopHold();
  });
  panel.addEventListener('contextmenu',event=>{if(event.target.closest('.move'))event.preventDefault();});
  panel.addEventListener('click',event=>{
    const paste=event.target.closest('[data-paste-chess]');
    if(paste)return pasteFromNotation(paste);
    const move=event.target.closest('.move[data-node]');
    if(move && move!==heldMove)restore(findNode(Number(move.dataset.node)));
  });
  function variationAction(serial,action) {
    const target=variationTarget;
    if(!target || target.serial!==serial)return;
    variationTarget=null;
    heldMove=null;
    const {node,revision,at}=target;
    if(gameLoading || editingPosition() || tab!=='moves' || panelView || at!==cursor ||
       revision!==treeRevision || findNode(node.id)!==node)return;
    if(action==='delete')deleteVariation(node);
    if(action==='promote')promoteVariation(promotionRoot(node));
  }
  function navigationControls() {
    const button=name=>document.querySelector('[data-action="'+name+'"]');
    const next=button('next'), mainline=button('mainline');
    button('prev').disabled = !cursor.parent;
    next.disabled = !mainlineChild(cursor);
    mainline.disabled = !navigationIntersection();
    mainline.setAttribute('aria-label',tab==='repertoire'?'Return to intersection':'Return to mainline');
  }
  function showCursor(rebuilt) {
    const current=panel.querySelector('.move.current');
    // Background analysis must not scroll the user back to the same ply.
    if(!rebuilt && current && Number(current.dataset.node)===cursor.id)return;
    current?.classList.remove('current');
    const active=panel.querySelector('[data-node="'+cursor.id+'"]');
    if(!active){panel.scrollTop=0;return;}
    active.classList.add('current');
    // Keep rapid navigation to one layout read per frame.
    cancelAnimationFrame(revealFrame);
    revealFrame=requestAnimationFrame(()=>{
      if(active.isConnected && active.classList.contains('current')){
        const bounds=panel.getBoundingClientRect(),move=active.getBoundingClientRect();
        if(move.top<bounds.top+12 || move.bottom>bounds.bottom-52)
          panel.scrollTop+=move.top-bounds.top-bounds.height*.3;
      }
    });
  }
  let revealFrame=0;
  // Don't detach a pressed candidate or scrolling pane during a live update.
  let interaction=null, paintAfterScroll=false, idleTimer;
  function releasePanel(){
    clearTimeout(idleTimer);interaction=null;
    if(paintAfterScroll){paintAfterScroll=false;renderPanel();}
  }
  function waitForScroll(){
    clearTimeout(idleTimer);
    idleTimer=setTimeout(releasePanel,120);
  }
  panel.addEventListener('pointerdown',e=>{
    if(!e.isPrimary || panelView || !['engine','book','repertoire'].includes(tab))return;
    clearTimeout(idleTimer);
    interaction={cursor,tab,id:e.pointerId};
  },true);
  for(const name of ['pointerup','pointercancel'])window.addEventListener(name,e=>{
    if(interaction?.id===e.pointerId){interaction.ended=true;waitForScroll();}
  },true);
  panel.addEventListener('scroll',()=>{if(interaction?.ended)waitForScroll();},true);
  panel.addEventListener('click',()=>{if(interaction)queueMicrotask(releasePanel);});
  function interruptInput(){
    // Android can interrupt a gesture without pointerup or window blur. Drop
    // transient holds and pending captures, not the current board or scroll.
    stopHold();heldMove=null;stopActiveNavigation();clearClickChoice();
    gestures.interrupt();releasePanel();
  }
  function renderPanel() {
    heading();
    const previewing=!panelView && !gameLoading && tab==='engine' && gestures.update();
    if(interaction && interaction.cursor===cursor && interaction.tab===tab && !panelView && !gameLoading){
      paintAfterScroll=true;return;
    }
    interaction=null;paintAfterScroll=false;
    if(previewing)return;
    if(!gameLoading)drawAnnotations();
    if(gameLoading) {
      panel.innerHTML='<div class="empty" role="status">Loading game…</div>';
      for(const name of ['prev','next','mainline'])document.querySelector('[data-action="'+name+'"]').disabled=true;
      return;
    }
    navigationControls();
    if(panelView==='repertoireSettings' && repertoirePanel?.hasEditorFocus())return;
    if(panelView) {
      panel.innerHTML=panelViewHtml();
      if(panelView==='study')panel.scrollTop=0;
      bindPanelView();
      return;
    }
    switch(tab){
      case 'progress': practice.dashboard();break;
      case 'moves': {
        const rebuild=renderedTreeRevision!==treeRevision || !panel.querySelector('.moves');
        if(rebuild){
          panel.innerHTML=movesPanel();
          renderedTreeRevision=treeRevision;
        }
        if(rebuild)drawAnnotations();
        showCursor(rebuild);
        break;
      }
      case 'engine': {
        const focus=document.activeElement?.dataset.pv, top=panel.scrollTop;
        paintEngines();
        for(const pane of panel.querySelectorAll('[data-scroll]')){
          const lines=linesFor(pane);
          pane.querySelectorAll('.pv').forEach((item,i)=>{item.pvLine=lines[i]?.pv?.slice();});
        }
        const retry=panel.querySelector('[data-engine-retry]');
        if(retry)retry.onclick=()=>scheduleAnalysis();
        for(const item of panel.querySelectorAll('[data-pv]'))item.onclick=()=>playUci(item.dataset.pvUci);
        if(focus!=null)panel.querySelector('[data-pv="'+focus+'"]')?.focus({preventScroll:true});
        panel.scrollTop=top;
        break;
      }
      case 'book':
        panel.innerHTML=bookPanel();
        for(const game of panel.querySelectorAll('[data-sample]'))game.onclick=()=>sampleGame(game);
        if(book.restoreScroll!=null && !book.loading && book.data){panel.scrollTop=book.restoreScroll;delete book.restoreScroll;}
        break;
      case 'repertoire':
        panel.innerHTML=repertoirePanel?boardHtml(repertoirePanel.html()):'';
        repertoirePanel?.bind(panel);
        break;
      case 'info': {
        const fen=chess.fen({forceEnpassantSquare:true});
        const fields=Object.entries(studyContext.headers || {}).filter(([,v])=>v && !/^[?.]+$/.test(v));
        const tags=fields.map(([k,v])=>'<dt>'+safe(fromGames()?privacy.text(k):k)+'</dt><dd>'+
          safe(fromGames()?privacy.field(studyContext.headers,k):v)+'</dd>').join('');
        panel.innerHTML='<div class="position-info"><b>'+(chess.turn()==='w'?'White':'Black')+' to move</b>'+
          '<span data-engine-status>Leela · '+safe(engine.status)+'</span>'+
          '<button data-share>Share PGN</button>'+(tags?'<dl>'+tags+'</dl>':'')+'<code>'+safe(fen)+'</code>'+
          '<button data-copy-fen>Copy FEN</button><button data-edit-position>Board editor</button></div>';
        panel.querySelector('[data-share]').onclick=()=>showLibrary('share');
        panel.querySelector('[data-edit-position]').onclick=()=>openBoardEditor(true);
        panel.querySelector('[data-copy-fen]').onclick=e=>{
          e.currentTarget.textContent=native()?.copyPositionFen?.(fen)?'Copied':'Copy failed';
        };
        break;
      }
    }
    // Both Stockfish PVs and opening-explorer rows carry a UCI move.
    if(tab==='book' || tab==='engine') {
      for(const item of panel.querySelectorAll('[data-uci]'))item.onclick=()=>playExplorerMove(item.dataset.uci);
    }
  }
  function findNode(id) { if(nodeIndex.has(id))return nodeIndex.get(id);const pending=[root];while(pending.length){const n=pending.pop();nodeIndex.set(n.id,n);pending.push(...n.children);}return nodeIndex.get(id) || null; }
  function forgetBranch(node) { const pending=[node];while(pending.length){const n=pending.pop();nodeIndex.delete(n.id);dirtyBranches.delete(n.id);pending.push(...n.children);} }
  function mainlineIntersection(node) { for (let branch = node; branch && branch.parent; branch = branch.parent) if (mainlineChild(branch.parent) !== branch) return branch.parent; return null; }
  function navigationIntersection() {
    const notation=mainlineIntersection(cursor);if(tab!=='repertoire' || !repertoirePanel)return notation;
    const target=repertoirePanel.intersection(),count=history().length;let ply=count;
    for(let node=cursor;node;node=node.parent,ply--)if(node===notation || (ply===target && ply<count))return node;
    return notation;
  }
  function returnToMainline() { const intersection = navigationIntersection(); if (intersection) restore(intersection); }
  function restore(next) { clearClickChoice(); if (gameLoading || editingPosition()) return;  if (!next) return; const previous = cursor; if (next.parent === previous) inheritAnalysisToChild(previous, next); cursor = next; restoring = true; chess.load(cursor.fen); sync(null); restoring = false; saveStudyNow(); onPositionChanged(false,next.parent===previous?next:previous.parent===next?previous:null); }
  function playUci(uci) { if (!uci || uci.length < 4) return; commitMove(uci.slice(0,2), uci.slice(2,4), uci.length > 4 ? uci[4] : undefined); }
  function playExplorerMove(uci) { playUci(window.InstinctaMoveInput.normalizeUci(uci,legalMoves())); }
  function flipBoard() { ground.toggleOrientation(); wrap.classList.toggle('orientation-white'); wrap.classList.toggle('orientation-black'); renderArrows(engine.lines); if (repertoirePanel) repertoirePanel.updateMarker(); drawAnnotations(); scheduleStudySave(); }
  function squarePoint(square) { const f = square.charCodeAt(0) - 97, r = Number(square[1]) - 1, white = !wrap.classList.contains('orientation-black'); return [(white ? f : 7 - f) * 64 + 32, (white ? 7 - r : r) * 64 + 32]; }
  function lineWinningChance(line) { let cp = finiteMetric(line && line.white_cp); const mate = finiteMetric(line && line.white_mate); if (mate !== null) cp = mate > 0 ? 1000 : -1000; if (cp === null) return null; if (chess.turn() === 'b') cp = -cp; cp = Math.max(-1000, Math.min(1000, cp)); return 2 / (1 + Math.exp(-0.00368208 * cp)) - 1; }
  function credibleLeelaReferenceQ(moveStats, bestStat) { const bestVisits = Math.max(0, finiteMetric(bestStat && bestStat.visits) || 0); const minimumVisits = Math.max(1, Math.floor(bestVisits * 0.02)); const values = moveStats.filter(stat => (finiteMetric(stat && stat.visits) || 0) >= minimumVisits).map(stat => finiteMetric(stat && stat.q)).filter(q => q !== null); const bestQ = finiteMetric(bestStat && bestStat.q); if (bestQ !== null) values.push(bestQ); return values.length ? Math.max(...values) : null; }
  function leelaArrowWidthFromMetrics(metrics) { const bestVisits = Number(metrics.bestVisits), alternativeVisits = Number(metrics.alternativeVisits); const reference = metrics.referenceQ === null || metrics.referenceQ === undefined ? Number.NaN : Number(metrics.referenceQ); const alternative = metrics.alternativeQ === null || metrics.alternativeQ === undefined ? Number.NaN : Number(metrics.alternativeQ); let qualityStrength = 1; if (Number.isFinite(reference) && Number.isFinite(alternative)) { const winChanceDrop = Math.max(0, (reference - alternative) / 2); if (winChanceDrop >= 0.16) return null; qualityStrength = 1 - winChanceDrop / 0.16; } if (Number.isFinite(bestVisits) && bestVisits >= 0) { const visitStrength = Math.sqrt(Math.min(1, (Math.max(0, alternativeVisits || 0) + 1) / (bestVisits + 1))); return Math.max(2, Math.min(12, Math.round(2 + 10 * visitStrength * qualityStrength))); } return Math.max(2, 10 - Math.max(0, Number(metrics.fallbackIndex) || 0) * 2); }
  function rankedLeelaAlternativeLines(lines, statsByMove) { const metric = value => finiteMetric(value); return lines.map((line, index) => ({ line, index, stat: statsByMove.get(line && line.pv && line.pv[0]) })).sort((a, b) => { for (const key of ['visits','q','prior']) { const av = metric(a.stat && a.stat[key]), bv = metric(b.stat && b.stat[key]); if (av === null && bv !== null) return 1; if (av !== null && bv === null) return -1; if (av !== null && bv !== null && av !== bv) return bv - av; } const ar = metric(a.line && a.line.multipv) || a.index + 1, br = metric(b.line && b.line.multipv) || b.index + 1; return ar - br || a.index - b.index; }).map(item => item.line); }
  function alternativeArrowWidth(bestLine, line, index, moveStats, statsByMove) { const best = statsByMove.get(bestLine && bestLine.pv && bestLine.pv[0]), alternative = statsByMove.get(line && line.pv && line.pv[0]); let referenceQ = credibleLeelaReferenceQ(moveStats, best), alternativeQ = finiteMetric(alternative && alternative.q); if (referenceQ === null || alternativeQ === null) { referenceQ = lineWinningChance(bestLine); alternativeQ = lineWinningChance(line); } return leelaArrowWidthFromMetrics({ bestVisits: best && best.visits, alternativeVisits: alternative && alternative.visits, referenceQ, alternativeQ, fallbackIndex:index }); }
  // Kept identical to the current web maneuver helpers; see the parity regression.
  function moveArrowShape(uci, brush, modifiers) {
    if (!/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(uci || "")) return null;
    return {
      orig: uci.slice(0, 2),
      dest: uci.slice(2, 4),
      brush,
      ...(modifiers ? { modifiers } : {}),
    };
  }
  function maneuverArrowShapes(moves, brush) {
    const shapes = [];
    const occupied = new Set();
    const maxPlies = Math.min(moves.length, 6);
    for (let index = 0; index < maxPlies; index += 2) {
      const move = moves[index];
      if (!/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(move || "")) break;
      if (index > 0 && moves[index - 2]?.slice(2, 4) !== move.slice(0, 2)) break;
      if (arrowPathInterferes(move.slice(0, 2), move.slice(2, 4), occupied)) break;
      const shape = moveArrowShape(move, brush);
      if (shape) shapes.push(shape);
    }
    return shapes;
  }
  function arrowPathInterferes(from, to, occupied) {
    if (from === to) return true;
    const [fromFile, fromRank] = squareCoordinates(from);
    const [toFile, toRank] = squareCoordinates(to);
    const fileDelta = toFile - fromFile;
    const rankDelta = toRank - fromRank;
    occupied.add(from);
    if ([Math.abs(fileDelta), Math.abs(rankDelta)].sort().join("") === "12") {
      if (occupied.has(to)) return true;
      occupied.add(to);
      return false;
    }
    if (!(fileDelta === 0 || rankDelta === 0 || Math.abs(fileDelta) === Math.abs(rankDelta))) {
      return true;
    }
    const fileStep = Math.sign(fileDelta);
    const rankStep = Math.sign(rankDelta);
    let file = fromFile + fileStep;
    let rank = fromRank + rankStep;
    while (file !== toFile || rank !== toRank) {
      const square = `${String.fromCharCode(97 + file)}${rank + 1}`;
      if (occupied.has(square)) return true;
      occupied.add(square);
      file += fileStep;
      rank += rankStep;
    }
    if (occupied.has(to)) return true;
    occupied.add(to);
    return false;
  }
  function squareCoordinates(square) {
    return [square.charCodeAt(0) - 97, Number(square[1]) - 1];
  }
  function arrowLine(move, kind, width, shortening) { if (!/^[a-h][1-8][a-h][1-8]/.test(move || '')) return ''; const a = squarePoint(move.slice(0,2)), b = squarePoint(move.slice(2,4)), dx = b[0] - a[0], dy = b[1] - a[1], length = Math.hypot(dx, dy) || 1, amount = Math.min(shortening || 10, length / 2), x2 = b[0] - dx / length * amount, y2 = b[1] - dy / length * amount; return '<line class="analysis-arrow ' + kind + '" stroke-width="' + width + '" x1="' + a[0] + '" y1="' + a[1] + '" x2="' + x2 + '" y2="' + y2 + '" marker-end="url(#arrow-' + kind + ')"/>'; }
  function renderArrows(lines) {
    displayedRoots = [];
    displayedFen = chess.fen();
    const useFish = !(settings.enabled && lines.length);
    if(useFish) lines = (fish.server && fish.pcLines.length) ? fish.pcLines : fish.phoneLines;
    const defs = arrows.querySelector('defs').outerHTML;
    if(trainingOrigin && practice.arrow && (practice.feedback || !practice.showEngine)){
      arrows.innerHTML=defs+arrowLine(practice.arrow,'blue',16,15);return;
    }
    if ((trainingOrigin ? !practice.showEngine : !settings.showArrows) || !lines.length) { arrows.innerHTML = defs; return; }
    const best = lines[0], bestMove = best && best.pv && best.pv[0];
    if (!/^[a-h][1-8][a-h][1-8]/.test(bestMove || '')) { arrows.innerHTML = defs; return; }
    const moveStats = Array.isArray((engine.stats || {}).move_stats) ? engine.stats.move_stats : [];
    const statsByMove = new Map(moveStats.map(stat => [stat.uci, stat]));
    // Same priority and total cap as the web: the best piece's maneuver first,
    // then the existing visit/evaluation-weighted alternative root moves.
    const shapes = (settings.arrowMode === 'maneuver'
      ? maneuverArrowShapes(best.pv, 'paleBlue').map(shape => ({move:shape.orig + shape.dest, kind:'blue', width:15}))
      : [{move:bestMove, kind:'blue', width:15}]).slice(0, settings.arrowCount);
    const seen = new Set([bestMove.slice(0,4)]);
    displayedRoots.push(bestMove);
    const alternatives = useFish ? lines.slice(1) : rankedLeelaAlternativeLines(lines.slice(1), statsByMove);
    for (const [index, line] of alternatives.entries()) {
      if (shapes.length >= settings.arrowCount) break;
      const move = line && line.pv && line.pv[0];
      if (!move || seen.has(move.slice(0,4))) continue;
      const shift = useFish ? (lineWinningChance(best)-lineWinningChance(line))/2 : 0;
      const width = useFish ? (shift<0 || shift>=0.2 ? null : Math.round(12-shift*50)) : alternativeArrowWidth(best, line, index, moveStats, statsByMove);
      if (width === null) continue;
      if (/^[a-h][1-8][a-h][1-8]/.test(move)) { seen.add(move.slice(0,4)); displayedRoots.push(move); shapes.push({move, kind:'grey', width}); }
    }
    const destinationCounts = new Map();
    shapes.forEach(shape => destinationCounts.set(shape.move.slice(2,4), (destinationCounts.get(shape.move.slice(2,4)) || 0) + 1));
    arrows.innerHTML = defs + shapes.map(shape => arrowLine(shape.move, shape.kind, shape.width, destinationCounts.get(shape.move.slice(2,4)) > 1 ? 20 : 10)).join('');
  }
  function openPanelView(kind) { gestures.cancel(); if (wrap.classList.contains('expanded')) { wrap.classList.remove('expanded'); refreshBoardBounds(); scheduleStudySave(); } panelView = kind; if (kind === 'repertoireSettings' && repertoirePanel) repertoirePanel.beginSettings();
    renderPanel();window.enterView(panel,0,14,205);
  }
  function deleteCurrentBranch() { if (!cursor.parent) return; const parent = cursor.parent; parent.children = parent.children.filter(child => child !== cursor); forgetBranch(cursor);changedBranch(parent);parent.selectedChild = mainlineChild(parent); restore(parent); }
  function promoteVariation(target) {
    if(!target)return;
    const parent=target.parent, index=parent.children.indexOf(target);
    if(index<=0)return;
    parent.children.splice(index,1);
    parent.children.unshift(target);
    parent.selectedChild=target;
    changedBranch(parent);
    saveStudyNow();
    renderPanel();
  }
  function deleteVariation(target) {
    const parent=target.parent;
    parent.children=parent.children.filter(child=>child!==target);
    forgetBranch(target);
    changedBranch(parent);
    parent.selectedChild=mainlineChild(parent);
    clearClickChoice();
    for(let n=cursor;n;n=n.parent)if(n===target)return restore(parent);
    saveStudyNow();
    renderPanel();
  }
  function resetStudy() { if(!saveStudyNow())return; const editedPosition = !!studyContext.editedPosition; stopGameLoad(); if(repertoirePanel)repertoirePanel.setActive(analysisActive,false); restoring = true; resetTransport(); resetRoot(START_FEN, { gameId:null, workspace:boardId(),returnSlot:studyContext.returnSlot, editedPosition, initialFen:START_FEN, title:editedPosition?'Edited position':'Local analysis', subtitle:'Starting position' }); wrap.classList.remove('orientation-black'); wrap.classList.add('orientation-white'); if (ground.state.orientation === 'black') ground.toggleOrientation(); sync(null); restoring = false; selectNotation(); const saved=saveStudyNow(); onPositionChanged();return saved; }
  function selectNotation(){
    if(tab==='book')cancelBookRequest();
    tab='moves';
    document.querySelectorAll('.tabs [data-tab]').forEach(b=>b.classList.toggle('selected',b.dataset.tab===tab));
  }

  async function returnToSavedBoard() {
    if(studyContext.returnSlot){
      try{openStudy(await library.call({action:'open',slot:studyContext.returnSlot}));}catch(_){saveNotice('Cannot reopen saved board');}
      return;
    }
    if(!saveStudyNow())return;
    resetTransport(); panelView = null;
    let saved=null;try { saved=JSON.parse(native()?.getSourceStudyState?.() || '{}'); } catch(_) {}
    if(saved && Object.keys(saved).length && (saved.editedPosition || !applyStudyState(saved))) { loadFailed=true;saveNotice('Saved board could not be opened · untouched · tap to retry'); }
    else if(!saved || !Object.keys(saved).length) { studyContext.editedPosition=false;resetStudy(); }
    else { saveStudyNow();onPositionChanged(); }
  }
  let searchSetup=null,editorFromHome=false,editorPanel=null;
  function openBoardEditor(useCurrent = false,setup=null) {
    clearClickChoice();
    if(editingPosition())return;
    if(!saveStudyNow())return;
    searchSetup=setup;editorPanel=panelView;
    stopGameLoad();stopActiveNavigation();resetTransport();panelView=null;
    if(promotionPicker)promotionPicker.querySelector('[data-cancel]').click();
    if(repertoirePanel)repertoirePanel.setActive(false);
    if(!positionEditor)positionEditor=window.createPositionEditor({
      getDraft:()=>native()?.getEditorDraft?.(), saveDraft:raw=>{if(!searchSetup)native()?.saveEditorDraft?.(raw);},
      paste:()=>native()?.pastePositionFen?.(), copy:fen=>native()?.copyPositionFen?.(fen),
      close:(fen,black)=>{
        document.getElementById('app').hidden=false;
        const setup=searchSetup,home=editorFromHome;
        searchSetup=null;editorFromHome=false;
        if(setup){
          panelView=editorPanel;
          setup.done(fen,black);
          return;
        }
        if(!fen){
          panelView=editorPanel;
          if(home){native()?.leaveAnalysis?.();return;}
        }
        if(fen) {
          restoring=true;resetRoot(fen,{gameId:null,workspace:boardId(),returnSlot:studyContext.returnSlot || slot(),editedPosition:true,initialFen:fen,title:'Edited position',subtitle:'Custom setup'});
          wrap.classList.toggle('orientation-black',black);wrap.classList.toggle('orientation-white',!black);
          if(black !== (ground.state.orientation==='black'))ground.toggleOrientation();
          selectNotation();
          sync(null);restoring=false;saveStudyNow();
        }
        if(repertoirePanel)repertoirePanel.setActive(analysisActive,false);
        playSound.sync();refreshBoardBounds();onPositionChanged();window.enterBoard(-1);
      }
    });
    document.getElementById('app').hidden=true;
    positionEditor.open(setup?.fen || chess.fen({forceEnpassantSquare:true}),setup?.black ?? wrap.classList.contains('orientation-black'),useCurrent,!!setup);
    playSound.sync();
  }

  window.InstinctaZero = window.InstinctaZero || {};
  function linesFor(row){
    const source=row.closest('[data-scroll]')?.dataset.scroll;
    return source==='leela'?engine.lines:source==='pc'?fish.pcLines:fish.phoneLines;
  }
  const gestures=window.previewGestures({
    board:boardEl,panel,fen:()=>chess.fen(),lines:linesFor,
    black:()=>ground.state.orientation==='black',
    release:dest=>{
      // Chessground's hover follows animation frames. Score the actual
      // touchscreen release, not the last rendered square during a fast drag.
      const drag=ground.state.draggable.current;
      if(trainingOrigin && drag?.started)drag.over=dest;
    },
    flippable:(from,to)=>{
      if(!from || promotionPicker || gameLoading || editingPosition())return false;
      if(cursor.move?.to===from && cursor.move.from===to)return false;
      return !legalMoves().some(m=>m.from===from && m.to===to);
    },
    flip:()=>{
      // Legacy Chessground's animation loop keeps a reference to the old drag
      // for one more frame. Stop it from repainting the shadow after cancelMove.
      const drag=ground.state.draggable.current;
      if(drag)drag.started=false;
      ground.cancelMove();clearClickChoice();flipBoard();
    },
    restore:()=>{sync(null);renderArrows(engine.lines);renderPanel();},
    preview:frame=>{
      ground.cancelMove();
      ground.set({fen:frame.fen,turnColor:frame.fen.split(' ')[1]==='w'?'white':'black',lastMove:frame.last || null,dests:{}});
    },
    commit:frames=>{
      // The scrubber already validated every ply and captured its exact SAN/FEN.
      // Keep every tree edge (including promotions) but load the live board once.
      clearClickChoice();
      chess.load(frames.at(-1).fen);
      for(const frame of frames)remember(frame,frame.number,frame.color,true,frame.fen);
      saveStudyNow();sync(null);onPositionChanged(true);
    }
  });
  const slot=()=>studyContext.workspace || (studyContext.editedPosition?'position':'study');
  const boardId=()=>'board:'+Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-');
  let sampleOrigin=null, sampleSerial=0;
  function openStudy(state,fromTraining=false){
    if(!state?.v || loadFailed || (!fromTraining && !saveStudyNow()))return false;
    const before=slot();
    // Saving the current cursor may have just advanced this same board's revision.
    if((state.workspace || 'study')===before && !state.fresh)state.revision=savedRevision;
    gestures.cancel(false);interaction=null;paintAfterScroll=false;
    stopGameLoad();stopActiveNavigation();resetTransport();panelView=null;
    repertoirePanel?.beginGame();
    if(!applyStudyState(state)){
      let backup;
      try{backup=JSON.parse(native().getStudyState());}catch(_){}
      if(!backup || !applyStudyState(backup))loadFailed=true;
      saveNotice('Could not open board. Saved copy unchanged.');
      repertoirePanel?.setActive(analysisActive);
      return false;
    }
    document.querySelectorAll('.tabs [data-tab]').forEach(item=>item.classList.toggle('selected',item.dataset.tab===tab));
    repertoirePanel?.setActive(analysisActive,false);
    const ok=saveStudyNow();
    onPositionChanged();refreshBoardBounds();
    return ok;
  }
  function goHome(){
    if(!gameLoading && !saveStudyNow())return;
    if(trainingVisit){returnToTraining(false);practice.close(true);return;}
    ++sampleSerial;sampleOrigin=null;
    stopGameLoad();stopActiveNavigation();gestures.cancel(false);
    window.InstinctaZero.setAnalysisActive(false);
    panelView=null;library.clear();native()?.goHome();
  }
  function freshBoard(tab='moves',id=null,initialFen=START_FEN){
    ++sampleSerial;sampleOrigin=null;
    return openStudy({v:2,workspace:boardId(),initialFen,repertoireId:id,tab,cursor:[],nodes:[],
      title:'Local analysis',revision:0,fresh:true,black:!!id && repertoirePanel?.side(id)==='black'});
  }
  window.InstinctaZero.freshBoard=()=>{library.clear();if(freshBoard())offerClipboard();};
  document.querySelector('[data-home]').onclick=()=>trainingOrigin?practice.close(true):goHome();
  function showLibrary(type,home=false){
    if(type==='training')return enterTraining(home);
    library.enter(type,home);
    panelView=null;
    renderPanel();
  }
  function coverBoard(covered){
    boardCovered=covered;playSound.sync();
    document.getElementById('app').inert=covered;
    if(covered){repertoirePanel?.setActive(false);resetTransport();}
    else if(analysisActive){
      repertoirePanel?.setActive(true);
      refreshBoardBounds();renderPanel();scheduleAnalysis();
      if(tab==='book' && !book.loading)requestBook();
    }
  }
  const library=window.installLibrary({
    smart:()=>settings.smartInput,goHome,notice:saveNotice,open:state=>{sampleOrigin=null;return openStudy(state);},save:saveStudyNow,slot,fen:()=>repertoireContext().fen,cover:coverBoard,
    catalog:()=>repertoirePanel?.reload(), manager:()=>repertoirePanel,
    pasteFen:fen=>{new Chess(fen);return freshBoard('moves',null,fen);},
    black:()=>ground.state.orientation==='black',
    origin:()=>({slot:slot(),tab,panelView,scroll:panel.scrollTop,sampleOrigin}),
    resume:previous=>{
      if(!previous)return;
      sampleOrigin=previous.sampleOrigin;
      if(tab!==previous.tab)setTab(previous.tab);
      panelView=previous.panelView;
      renderPanel();panel.scrollTop=previous.scroll;
    },
    detach:()=>{
      const before=studyContext,revision=savedRevision;
      studyContext={...before,workspace:boardId(),title:'Local analysis'};
      savedRevision=0;replaceSavedTree=true;
      if(saveStudyNow())return true;
      studyContext=before;savedRevision=revision;return false;
    },
    pick:(fen,black,done)=>openBoardEditor(true,{fen:fen.split(' ').length===4?fen+' 0 1':fen,black,done}),
    repertoire:id=>window.InstinctaZero.openRepertoires(id)
  });
  async function chapterStep(step){
    if(library.position()){
      try{await library.step(step);}catch(e){saveNotice('Cannot open match');}
      return;
    }
    const c=studyContext.course;
    if(!c || c.n+step<1 || c.n+step>c.count)return;
    try{await library.open({...c,n:c.n+step});}catch(e){saveNotice('Cannot open chapter');}
  }
  function explorerExamples(){
    if(trainingOrigin)return '';
    const seen=new Set();
    function games(label,items){
      const rows=(items || []).map(game=>{
        if(!/^[A-Za-z0-9]{8}$/.test(game.id) || seen.has(game.id))return '';
        seen.add(game.id);
        const player=(p,fallback)=>{
          const name=(typeof p==='string'?p:p?.name || p?.username || p?.user?.name) || fallback;
          // A single redaction in a public player list would identify the linked account.
          return '<span><small>'+safe(p?.rating || '')+'</small>'+safe(name)+'</span>';
        };
        const white=game.winner==='white',black=game.winner==='black';
        return '<button class="sample-game'+(book.lastSample===game.id?' visited':'')+'" data-sample="'+game.id+'"><span class="players">'+
          player(game.white,'White')+player(game.black,'Black')+'</span><b class="'+(white?'white':black?'black':'draw')+'">'+
          (white?'1-0':black?'0-1':'½-½')+'</b><time>'+safe(game.month || game.year || game.speed || '')+'</time></button>';
      }).join('');
      return rows?'<div class="game-group"><h3>'+label+'</h3>'+rows+'</div>':'';
    }
    return games('Top games',book.data?.top_games)+games('Recent games',book.data?.recent_games);
  }
  async function sampleGame(button){
    if(!saveStudyNow())return;
    const serial=++sampleSerial, at=cursor, origin={slot:slot(),scroll:panel.scrollTop,previous:sampleOrigin,sample:button.dataset.sample};
    button.disabled=true;
    try{
      const data=await library.call({action:'explorer',source:settings.bookSource,id:button.dataset.sample});
      if(serial!==sampleSerial || at!==cursor || tab!=='book' || panelView || !analysisActive || !button.isConnected)return;
      if(data.workspace===slot())return;
      if(data.fresh){
        const target=repertoireContext().fen;
        const path=[],nodes=new Map(data.nodes.map(n=>[n.id,n]));
        let n=data.nodes.find(n=>n.fen?.split(" ").slice(0,4).join(" ")===target);
        while(n){path.push(n.u);n=nodes.get(n.p);}
        data.cursor=path.reverse();
      }
      data.black=ground.state.orientation==='black';
      if(openStudy(data))sampleOrigin=origin;
    }catch(_){if(button.isConnected)button.textContent='Game unavailable · retry';}
    finally{button.disabled=false;}
  }
  async function returnSample(){
    const destination=sampleOrigin;
    try{
      const data=await library.call({action:'open',slot:destination.slot});
      if(sampleOrigin!==destination)return;
      book.lastSample=destination.sample;
      if(!openStudy(data))return;
      sampleOrigin=destination.previous;
      book.restoreScroll=destination.scroll;
      if(!book.loading)panel.scrollTop=destination.scroll;
    }catch(_){saveNotice('Could not reopen the previous board.');}
  }
  function courseList(){
    if(!gameLoading && studyContext.course)library.enter('course',false,studyContext.course);
  }
  document.querySelector('[data-chapter-count]').onclick=courseList;
  document.querySelector('[data-study-title]').onclick=e=>{
    if(!gameLoading)library.title(e.currentTarget.textContent,studyContext.course?courseList:null);
  };
  for(const b of document.querySelectorAll('[data-chapter]'))b.onclick=()=>chapterStep(Number(b.dataset.chapter));
  window.InstinctaZero.onLibrary=library.received;
  window.InstinctaZero.openShelf=type=>showLibrary(type,true);
  window.InstinctaZero.variationAction=variationAction;
  window.InstinctaZero.resumePosition=()=>({fen:chess.fen(),orientation:ground.state.orientation});
  window.InstinctaZero.onStockfishDownload = (key,ok) => {
    fishOptions();
    fish.pendingPack=null;
    fish.download=ok?'Download ready.':'Download failed. Tap the network to retry.';
    if(ok && fish.wanted===key){fish.local=key;native()?.setStockfishOptions?.(key,fish.server);startPhoneFish();}
    renderPanel();
  };
  window.InstinctaZero.openBoardEditor = ()=>{editorFromHome=true;openBoardEditor();};
  window.InstinctaZero.resumeShelf = ()=>{repertoirePanel?.reload();library.reload();};
  function rememberEngineInput(data) { inputEvidence.remember(chess.fen(),settings.backend,legalMoves(),data); }
  window.InstinctaZero.onNativeAnalysis = function (id, payloadJson) {
    if(id!==engine.requestId)return;let payload;
    try{payload=typeof payloadJson==='string'?JSON.parse(payloadJson):payloadJson;}catch(_){return;}
    const data=payload.data || payload;
    if(payload.event==='heartbeat'){watchAnalysis();return;}
    if(payload.event==='stockfish') {
      watchAnalysis();
      fish.pcLines = data.lines || [];
      if (fish.pcLines.length) engine.received = true;
      queueAnalysisRender(true);
      return;
    }
    if(payload.event==='engine-error' && data.engine==='stockfish'){fish.pcLines=[];fish.pcError='PC Stockfish unavailable.';engine.received=true;queueAnalysisRender(true);return;}
    if(payload.event==='engine-error' && data.engine==='lc0' && fish.server){engine.lines=[];engine.error='Leela unavailable.';engine.status='error';queueAnalysisRender(true);return;}
    if(payload.event==='stream-ended'){recoverAnalysis();return;}
    if(payload.event==='engine-error' || payload.event==='error' || data.error){
      if(studyContext.gameId && Number(payload.code || data.code) === 404){recoverAnalysis();engine.error='Waiting for the PC archive to sync this game.';queueAnalysisRender();return;}
      if(payload.retryable===true || data.retryable===true){recoverAnalysis();return;}
      stopEngineTransport();engine.error=data.error || payload.message || 'Engine unavailable';engine.status='error';queueAnalysisRender();return;
    }
    if(payload.event==='done'){
      rememberEngineInput(data.final_snapshot);
      if(data.final_snapshot){const snapshot=coherentAnalysisSnapshot(data.final_snapshot,settings.nodes);if(snapshot && snapshot.lines.length){cursor.analysisCache=snapshot;applyAnalysisSnapshot(snapshot,'done',false);engine.received=true;queueAnalysisRender(true);}}
      if(data.cancelled || (!engine.received && chess.moves().length)){recoverAnalysis();return;}
      stopEngineTransport();engine.status='done';queueAnalysisRender();return;
    }
    watchAnalysis();
    rememberEngineInput(data);
    if(data.lines){const snapshot=coherentAnalysisSnapshot(data,settings.nodes);if(snapshot && snapshot.lines.length){cursor.analysisCache=snapshot;applyAnalysisSnapshot(snapshot,'running',false);engine.received=true;queueAnalysisRender(true);}else if(data.progress){engine.progress=data.progress;queueAnalysisRender();}}
    else if(data.progress){engine.progress=data.progress;queueAnalysisRender();}
  };
  window.InstinctaZero.onNativeExplorer = function (id, payloadJson) {
    if (id !== book.requestId) return;
    try {
      const payload = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson;
      if (payload && payload.event === 'error') {
        book.data = null;
        book.error = payload.message || 'Opening book unavailable';
      } else {
        book.data = payload;
        book.error = '';
      }
    } catch (_) {
      book.data = null;
      book.error = 'Opening book unavailable';
    }
    book.loading = false;
    renderActivePanel();
  };
  window.InstinctaZero.onNativeConnectionState = function () { window.InstinctaZero.refreshDisplayPrivacy(); if (!analysisActive) return; if (settings.enabled || fish.server || fish.local!=='off') scheduleAnalysis(); if (tab === 'book') requestBook(); };
  window.InstinctaZero.refreshDisplayPrivacy = function () { if(privacy.refresh()){repertoirePanel?.privacyChanged?.();renderPanel();} };
  window.InstinctaZero.onAccountChanged = function () { sampleOrigin=null;library.clear();if (studyContext.gameId || gameLoading) resetStudy(); };
  window.InstinctaZero.loadArchivedGame = function (payloadJson) { let payload; try { payload = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson; } catch (_) { return false; } return installArchivedGame(payload); };
  window.InstinctaZero.persistStudy = saveStudyNow;
  window.InstinctaZero.onBluetoothOutput=playSound.bluetooth;
  window.InstinctaZero.setAnalysisActive = function (active) { if(!active || !analysisActive)interruptInput(); if(!active && persistTimer)saveStudyNow(); const next = !!active; if (next === analysisActive) return; analysisActive = next; playSound.sync(); if(trainingOrigin){repertoirePanel.setActive(next,needsRepertoire());if(next){scheduleAnalysis();if(tab==='book')requestBook();}else resetTransport();return;} if(repertoirePanel)repertoirePanel.setActive(next && !gameLoading && !editingPosition()); if (!analysisActive) { resetTransport(); if (engine.status === 'starting' || engine.status === 'running') engine.status = 'idle'; renderActivePanel(); return; } if(gameLoading || editingPosition())return; restoreCachedAnalysis(); scheduleAnalysis(); if (tab === 'book') requestBook(); };
  window.InstinctaZero.handleAndroidBack = function () { if(trainingOrigin && !promotionPicker && !panelView){if(library.dismiss() || gestures.cancel() || (tab==='repertoire' && repertoirePanel.back()))return true;return practice.back();} if(library.dismiss() || gestures.cancel())return true; if(library.visible())return library.back(); if(editingPosition()) { positionEditor.close(); return true; } if(gameLoading) { stopGameLoad();if(repertoirePanel)repertoirePanel.setActive(analysisActive,false);onPositionChanged();return true; } if (promotionPicker) { promotionPicker.querySelector('[data-cancel]').click(); return true; } if (panelView) {
      if(panelView==='repertoireSettings' && repertoirePanel?.back())return true;
      if(panelView==='confirmReset' || panelView==='confirmDelete')openPanelView('study');
      else closePanelView();
      return true;
    } if (tab === 'repertoire' && repertoirePanel && repertoirePanel.back()) return true; if(sampleOrigin){returnSample();return true;} if(library.back())return true;return trainingVisit?returnToTraining():false; };

  function switchPanel(next){
    const order=['progress','info','moves','engine','book','repertoire'];
    const direction=Math.sign(order.indexOf(next)-order.indexOf(tab));
    if(panelView)window.enterView(panel,0,-8,155);
    else if(direction)window.enterView(panel,14*direction,0,175);
    if(direction && !panelView){
      const target=document.querySelector('[data-tab="'+next+'"]');
      const from=document.querySelector('[data-tab="'+tab+'"]');
      window.enterView(target.querySelector('i'),from.offsetLeft-target.offsetLeft,0,210);
    }
  }
  function setTab(next) {
    gestures.cancel();
    if(trainingOrigin){
      if(next!==tab)practice.pause();
      if(next==='info'){practice.choose();return;}
      if(tab==='engine' && next!==tab){resetTransport();clearEngine('idle');}
      if(next!=='repertoire' && !practice.atPause)repertoireMarker.hidden=true;
    }
    if (gameLoading) { if(['info','moves','engine','book','repertoire'].includes(next))gameLoading.tab = next;return; }  if (repertoirePanel && repertoirePanel.isLibrary() && next !== 'repertoire') repertoirePanel.back(); if (!(trainingOrigin && next==='progress') && !['info','moves','engine','book','repertoire'].includes(next)) return; if (tab === 'book' && next !== 'book') cancelBookRequest(); const refreshBook = panelView === 'bookSettings' && bookSettingsDirty; switchPanel(next); panelView = null; variationTarget = null; tab = next; if(trainingOrigin)renderArrows(engine.lines); if(trainingOrigin && tab==='engine')scheduleAnalysis(false,true); document.querySelectorAll('.tabs [data-tab]').forEach(item => item.classList.toggle('selected', item.dataset.tab === tab)); renderPanel(); scheduleStudySave(); if (tab === 'repertoire' && repertoirePanel) repertoirePanel.refresh(); if (tab === 'book' || refreshBook) { bookSettingsDirty = false; if (tab === 'book') requestBook(); } }
  function stopActiveNavigation() { if (activeNavigationStop) activeNavigationStop(); }
  function bindRepeatingNavigation(button, target) { let delay = null, repeat = null, active = false; const stop = () => { active = false; if (delay !== null) clearTimeout(delay); if (repeat !== null) clearInterval(repeat); delay = repeat = null; if (activeNavigationStop === stop) activeNavigationStop = null; button.blur(); }; const go = () => { const next = target(); if (!next) { stop(); return false; } restore(next); button.blur(); return true; }; button.onpointerdown = event => { if (button.disabled) return; event.preventDefault(); stopActiveNavigation(); activeNavigationStop = stop; active = true; if (button.setPointerCapture) { try { button.setPointerCapture(event.pointerId); } catch (_) {} } if (!go()) return; delay = setTimeout(() => { if (active) repeat = setInterval(go, 60); }, 150); }; button.onpointerup = button.onpointercancel = button.onlostpointercapture = stop; button.onclick = event => event.preventDefault(); }
  document.querySelectorAll('.tabs [data-tab]').forEach(button=>{
    button.append(document.createElement('i'));
    button.onclick=()=>setTab(button.dataset.tab);
  });
  document.querySelector('[data-panel-tab]').onclick = closePanelView;
  document.addEventListener('keydown', event => { if (event.key !== 'Escape') return; if (promotionPicker) promotionPicker.querySelector('[data-cancel]').click(); else if (panelView) closePanelView(); });
  function pageHidden(){interruptInput();saveStudyNow();resetTransport();}
  window.addEventListener('blur',interruptInput);
  window.addEventListener('pagehide',pageHidden);
  document.addEventListener('visibilitychange',()=>{
    if(document.hidden)return pageHidden();
    interruptInput();
    if(!analysisActive || gameLoading || editingPosition() || library.visible())return;
    if(settings.enabled || fish.server || fish.local!=='off')scheduleAnalysis();
    if(tab==='book' && !book.loading)requestBook();
  });
  document.querySelector('.back').onclick = () => { if (window.InstinctaZero.handleAndroidBack()) return; if (native() && native().leaveAnalysis) native().leaveAnalysis(); };
  document.querySelectorAll('.actions button').forEach(button => { const action = button.dataset.action; if (action === 'flip') button.onclick = flipBoard; else if (action === 'mainline') button.onclick = returnToMainline; else if (action === 'prev' || action === 'next') bindRepeatingNavigation(button, () => action === 'prev' ? cursor.parent : mainlineChild(cursor)); else button.onclick = () => { if(trainingOrigin && action==='menu')return trainingMenu(); if(trainingOrigin && tab==='repertoire')return practice.choose(); const target = action === 'settings' ? (tab === 'book' ? 'bookSettings' : tab === 'repertoire' ? 'repertoireSettings' : 'settings') : 'study'; if (panelView === target) closePanelView(); else openPanelView(target); }; });
  // An overlay only: never change Chessground's pieces, hit targets, or arrow geometry.
  const hintLayer=document.createElementNS('http://www.w3.org/2000/svg','svg');
  hintLayer.setAttribute('viewBox','0 0 512 512');hintLayer.setAttribute('class','hints');
  boardEl.appendChild(hintLayer);
  const repertoireMarker = document.createElement('div');
  repertoireMarker.className = 'repertoire-book-marker';
  repertoireMarker.hidden = true;
  repertoireMarker.setAttribute('role', 'img');
  repertoireMarker.innerHTML = window.repertoireBookIcon || '';
  boardEl.appendChild(repertoireMarker);
  function showRepertoireMarker(kind, endOfLine) {
    if(!showBoardNotes()){repertoireMarker.hidden=true;return;}
    const square = cursor.move && cursor.move.to;
    repertoireMarker.hidden = !kind || !square;
    if (repertoireMarker.hidden) return;
    const black = ground.state.orientation === 'black';
    const file = square.charCodeAt(0) - 97, rank = Number(square[1]) - 1;
    repertoireMarker.style.left = ((black ? 7 - file : file) + 1) * 12.5 + '%';
    repertoireMarker.style.top = (black ? rank : 7 - rank) * 12.5 + '%';
    repertoireMarker.classList.toggle('end-of-line', !!endOfLine);
    repertoireMarker.dataset.kind=kind;
    repertoireMarker.classList.toggle('transposition',kind.includes('transposition'));
    repertoireMarker.dataset.square = square;
    repertoireMarker.setAttribute('aria-label', (kind==='theory'?'Repertoire move':kind)+(endOfLine?' · end of line':''));
  }
  let repertoireContextCache=null;
  function repertoireContext() {
    const cached=repertoireContextCache;
    if(cached && cached.node===cursor && cached.root===studyContext.initialFen && cached.game===studyContext.gameId)return cached.value;
    const normalized = fen => { const parts = fen.split(' '); if (parts[3] !== '-' && !new Chess(fen).moves({verbose:true}).some(m => m.flags.includes('e'))) parts[3] = '-'; return parts; };
    const nodes = [];for(let n=cursor;n && n.move;n=n.parent)nodes.push(n);nodes.reverse();
    const entries=nodes.map(n=>({san:n.san,fen:n.repertoireFen || (n.repertoireFen=normalized(n.fen).join(' '))}));
    const value={gameId:studyContext.gameId,root:normalized(studyContext.initialFen).join(' '),fen:normalized(cursor.fen).slice(0,4).join(' '),history:nodes.map(moveUci),entries};
    repertoireContextCache={node:cursor,root:studyContext.initialFen,game:studyContext.gameId,value};return value;
  }
  repertoirePanel = window.createRepertoirePanel ? window.createRepertoirePanel({
    fromGames,
    isActive:() => analysisActive && !gameLoading && !editingPosition(),
    trainingIds:()=>trainingOrigin?practice.ids:null,
    trainingReplies:reply=>{if(trainingOrigin)practice.replies(reply);},
    studyNote:()=>trainingOrigin && tab==='repertoire'?practice.studyNote():null,
    trainingEdited:kind=>{if(trainingOrigin)practice.edited(kind);},
    key:() => studyContext.gameId || studyContext.course?.rep || (studyContext.repertoireId && 'board:'+studyContext.repertoireId),
    course:()=>{const id=studyContext.course?.rep || studyContext.repertoireId;return id?[id]:null;},
    status:heading,
    root:() => studyContext.initialFen,
    hasMoves:() => !!cursor.parent,
    context:repertoireContext,openLibrary:()=>showLibrary("books"),
    repertoireVisible:()=>tab==='repertoire',
    render:()=>{
      if(tab==='repertoire' || panelView==='repertoireSettings')renderPanel();
      else {heading();if(!gameLoading)drawAnnotations();}
    }, play:playUci, tab:() => setTab('repertoire'), marker:showRepertoireMarker,
    settings:()=>{if(trainingOrigin)practice.pause();openPanelView('repertoireSettings');}, closeSettings:closePanelView
  }) : null;
  window.InstinctaZero.openRepertoires = id => {
    library.fromManager();
    if(freshBoard('repertoire',id))repertoirePanel?.openLibrary(id);
    window.InstinctaZero.setAnalysisActive(true);
  };
  // Swap the whole tree and its indexes, not just the cursor. Scratch moves
  // (including engine lines) must never be serialized into the source study.
  function snapshot(){
    return {cursor,root,nodeIndex,nodeId,dirtyBranches,studyContext,tab,pasteOffer,savedRevision,replaceSavedTree,
      black:ground.state.orientation==='black',fen:chess.fen()};
  }
  function positionTree(initialFen,moves,black){
    const fen=initialFen.split(' ').length===4?initialFen+' 0 1':initialFen;
    const base={id:0,fen,san:null,move:null,number:1,color:'w',parent:null,children:[]};
    const tree={cursor:base,root:base,nodeIndex:new Map([[0,base]]),nodeId:0,dirtyBranches:new Map(),
      savedRevision:0,replaceSavedTree:true,studyContext:{initialFen:fen},tab:'progress',pasteOffer:null,black,fen};
    const board=new Chess(fen);
    for(const u of moves){
      const number=board.moveNumber();
      const m=board.move({from:u.slice(0,2),to:u.slice(2,4),promotion:u[4]});
      const node={id:++tree.nodeId,parent:tree.cursor,move:{from:m.from,to:m.to,promotion:m.promotion},
        number,san:m.san,color:m.color,fen:board.fen(),children:[]};
      tree.nodeIndex.set(node.id,node);
      tree.cursor.children.push(node);tree.cursor.selectedChild=node;
      tree.cursor=node;tree.fen=node.fen;
    }
    return tree;
  }
  function mountTree(tree){
    if(promotionPicker)promotionPicker.querySelector('[data-cancel]').click();
    interruptInput();gestures.cancel(false);resetTransport();ground.cancelMove();
    panelView=variationTarget=null;repertoireMarker.hidden=true;hintLayer.replaceChildren();
    ({cursor,root,nodeIndex,nodeId,dirtyBranches,studyContext,tab,pasteOffer,savedRevision,replaceSavedTree}=tree);
    treeRevision++;renderedTreeRevision=-1;
    chess.load(tree.fen);
    ground.set({orientation:tree.black?'black':'white'});
    wrap.classList.toggle('orientation-white',!tree.black);
    wrap.classList.toggle('orientation-black',tree.black);
    sync(cursor.move?[cursor.move.from,cursor.move.to]:null);
    document.querySelectorAll('.tabs [data-tab]').forEach(b=>b.classList.toggle('selected',b.dataset.tab===tab));
    refreshBoardBounds();
  }
  function trainingMenu(){
    if(!practice.canVisit)return;
    practice.pause();
    const at=cursor,origin=trainingOrigin,black=ground.state.orientation==='black';
    const current=()=>analysisActive && origin===trainingOrigin && cursor===at && practice.canVisit;
    const visit=state=>{
      if(!current())return;
      trainingVisit={board:snapshot(),origin,restoreShelf:library.detach(),sampleOrigin};
      sampleOrigin=null;
      // resetRoot mutates the live tree. Give analysis its own disposable root
      // before loading the writable board; never save the training tree.
      mountTree(positionTree(START_FEN,[],black));
      document.getElementById('app').classList.remove('practising');
      trainingOrigin=null;
      if(!openStudy({...state,black,tab:'moves'},true))returnToTraining(false);
      else window.enterBoard(1);
    };
    library.trainingMenu(practice.course,practice.ids,()=>{
      const moves=history();
      visit({v:2,workspace:boardId(),initialFen:root.fen,fresh:true,cursor:moves,
        nodes:moves.map((u,i)=>({id:i+1,p:i,u}))});
    },visit,current);
  }
  function returnToTraining(save=true){
    if(save && !saveStudyNow())return true;
    const visit=trainingVisit;
    trainingVisit=null;trainingOrigin=visit.origin;sampleOrigin=visit.sampleOrigin;
    visit.restoreShelf();
    document.getElementById('app').classList.add('practising');
    mountTree(visit.board);
    repertoirePanel.setActive(analysisActive,false);
    onPositionChanged();renderPanel();window.enterBoard(-1);
    return true;
  }
  function enterTraining(home){
    if(trainingVisit)return returnToTraining();
    if(trainingOrigin || editingPosition() || gameLoading || !saveStudyNow())return;
    const selected=repertoirePanel.selected();
    trainingOrigin=snapshot();
    const board=home?positionTree(START_FEN,[],false):positionTree(root.fen,history(),trainingOrigin.black);
    mountTree(board);
    localFish.close();clearEngine('idle');
    practice.open({home,selected});
    repertoirePanel.setActive(analysisActive,false);
    onPositionChanged();renderPanel();
  }
  function resumeTraining(tree){
    mountTree({...tree,tab:'progress'});onPositionChanged();renderPanel();
  }
  practice=window.createOpeningTrainer({
    safe,request:repertoirePanel.request,archived:repertoirePanel.archived,
    privateText:boardText,current:()=>cursor,uci:moveUci,tab:()=>tab,
    atStart:()=>cursor===root && root.fen===START_FEN,fen:()=>repertoireContext().fen,
    play:playUci,study:()=>setTab('repertoire'),
    lessonNotes:repertoirePanel.lessonNotes,atBookEnd:repertoirePanel.atBookEnd,
    studyActions:()=>boardHtml(repertoirePanel.studyActions()),
    bindActions:()=>repertoirePanel.bind(panel),
    stats:()=>setTab('progress'),panel,showStats:()=>tab==='progress' && !panelView,arrows:()=>renderArrows(engine.lines),refresh:refreshBoardNotes,
    caption(text){
      if(tab!=='engine'){sfScore.hidden=true;title.hidden=false;title.textContent=text;}
    },
    position(card,instant=false,replayBranches=false){
      const black=card.fen.split(' ')[1]==='b';
      let tree;
      try{tree=positionTree(card.root,card.moves,black);}catch(_){}
      if(!tree || tree.fen.split(' ').slice(0,4).join(' ')!==card.fen)tree=positionTree(card.fen,[],black);
      const prior=history();
      let common=0;
      if(root.fen.split(' ').slice(0,4).join(' ')===card.root)
        while(common<prior.length && prior[common]===card.moves[common])common++;
      // Replay only when rewinding a shared line, never for a normal
      // continuation, returning to an answer or starting a branch drill.
      const replay=replayBranches && common>0 && common<prior.length;
      const steps=[];
      if(!instant && !window.matchMedia('(prefers-reduced-motion: reduce)').matches){
        for(let i=card.moves.length-1;i>=(replay?0:common) && tree.cursor.parent;i--){
          steps.unshift({node:tree.cursor,delay:replay?Math.min(85,card.pace[i]):card.pace[i]});
          tree.cursor=tree.cursor.parent;
        }
        tree.fen=tree.cursor.fen;
      }
      resumeTraining(tree);return steps;
    },
    follow(node){
      cursor=node;chess.load(node.fen);
      sync([node.move.from,node.move.to]);playSound(node.san);navigationControls();
      if(tab!=='progress')renderActivePanel();
    },
    returnTo(node){
      if(nodeIndex.get(node.id)!==node)return false;
      setTab('progress');restore(node);return true;
    },
    restore(home,books){
      const saved=trainingOrigin;mountTree(saved);trainingOrigin=null;
      repertoirePanel.setActive(analysisActive,false);
      if(books){showLibrary('books',home);return;}
      if(home){goHome();return;}
      onPositionChanged();renderPanel();
    }
  });
  loadUiSettings(); loadStudyState(); document.querySelectorAll('.tabs [data-tab]').forEach(item => item.classList.toggle('selected', item.dataset.tab === tab)); renderPanel(); refreshBoardBounds();
}());
