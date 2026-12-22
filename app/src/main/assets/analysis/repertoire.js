/* A small view over the native, indexed repertoire store. No corpus or credentials in JS. */
(function () {
  'use strict';
  const escape = value => String(value == null ? '' : value).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  const labels = { alternative:'Alternative', analysis:'Informational', information:'Informational', refutation:'Informational', punishment:'Informational', model_game:'Model game' };
  const icon = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5v15M3 4c4-1 6 0 9 2 3-2 5-3 9-2v14c-4-1-6 0-9 2-3-2-5-3-9-2Z"/></svg>';
  window.createRepertoirePanel = function (api) {
    const pending = new Map();
    let muted=new Set(),studyNote=null;
    let catalog = [], catalogReady = false, installed = false, settings = {}, results = [], error = '', busy = false;
    let help = false, adjusting = null, expanded = '', generation = 0, lookupId = null, commentEditor = null, addedTo = '';
    const cache = new Map();
    const markerCache = new Map(), arrivals=new Map();
    const incoming=context=>context?.history?.length ? context.history.at(-1)+'|'+(context.entries?.at(-2)?.fen || context.root || '').split(' ').slice(0,4).join(' ') : '';
    let cacheBytes = 0, editing = false, addedMessage = '', lastChange = null;
    let suspended = api.isActive ? !api.isActive() : false;
    const native = () => window.InstinctaZeroNative;
    try { settings = JSON.parse(native()?.getRepertoireSettings?.() || '{}') || {}; } catch (_) {}
    const contextKey = () => api.key() || 'analysis';
    // Keep explicit per-game choices (including none); new games inherit the last selection.
    const archived = () => settings._archived || [];
    const available = () => catalog.filter(rep=>!archived().includes(rep.id));
    const defaults = () => settings.analysis ?? settings._selected ?? [];
    function manage(change){
      const next={...settings,...change};
      if(native()?.saveRepertoireSettings?.(JSON.stringify(next))===false)
        throw Error('Could not save your repertoire settings.');
      settings=next;
      refresh();
    }
    const selected = () => {
      const ids = api.trainingIds?.() ?? settings[contextKey()] ?? api.course?.() ?? settings._selected ?? settings.analysis ?? [];
      const books=available();
      return Array.isArray(ids) ? ids.filter(id => books.some(rep => rep.id === id)) : [];
    };
    const focus = () => !api.trainingIds?.() && selected().includes(settings._focus) ? settings._focus : '';
    const visible = () => results.filter(rep => !focus() || rep.id === focus());
    const markerEnabled = () => settings._bookMarker !== false;
    function save() { native()?.saveRepertoireSettings?.(JSON.stringify(settings)); }
    // Position membership, not the move order, determines whether the book changes.
    // Keep source edge classifications intact, including informational coverage.
    function arrival(rep,contextual=true){
      const kind=rep.arrival;
      const side=rep.side || catalog.find(b=>b.id===rep.id)?.side;
      const after=rep.fen?.split(' ')[1];
      const opponent=side && after===side[0];
      if(kind==='informational-line' || (contextual && rep.illustrated))return 'information';
      if(!opponent && rep.badChoice)return kind==='info-transposition' && !rep.from_theory?'info-transposition':'information';
      if(kind==='info-transposition')return rep.from_theory?'theory':'transposition';
      if(kind==='punishment' || kind==='information' || kind==='refutation')return 'theory';
      // A regular recorded edge can start at an illustrative position.
      // Only a real convergence or a move between books merits the fork symbol.
      if(rep.from_theory && kind==='transposition')return 'theory';
      return kind;
    }
    // A book can end while another continues. Until the full move lists arrive,
    // only signal a finish if all selected books already confirm a leaf.
    function atBookEnd(ids=selected(),fen=api.context().fen) {
      if(!ids.length)return false;
      if(results.length===ids.length && results.every(rep=>!rep.pending && rep.fen===fen && ids.includes(rep.id)))
        return results.some(rep=>rep.end_of_line) && !results.some(rep=>rep.moves?.length);
      return ids.every(id=>markerCache.get(id+'\n'+fen)?.end_of_line);
    }
    function updateMarker() {
      const fen=api.context().fen,ids=selected();
      const edge=incoming(api.context());
      // A refutation can have the same last edge as another route. Only
      // the history-keyed result, never the shared edge cache, knows that.
      const kinds=ids.map(id=>results.some(rep=>rep.id===id && rep.fen===fen && rep.illustrated)
        ?'information':arrivals.get(id+'|'+edge) ?? (markerCache.get(id+'\n'+fen)?.theory?'theory':''));
      const kind=['theory','transposition','info-transposition','information'].find(k=>kinds.includes(k)) || '';
      if(suspended){api.marker?.('',false);return;}
      api.marker?.(markerEnabled() && api.hasMoves() ? kind : '',atBookEnd(ids,fen));
    }
    function rememberMarkers(data,edge=incoming(api.context())) {
      for(const rep of data)if(rep.arrival!=null && edge)arrivals.set(rep.id+'|'+edge,arrival(rep,false));
      while(arrivals.size>2048)arrivals.delete(arrivals.keys().next().value);
      for(const rep of data)if(rep.fen && typeof rep.theory==='boolean'){
        const key=rep.id+'\n'+rep.fen;markerCache.delete(key);markerCache.set(key,{theory:rep.theory,end_of_line:!!rep.end_of_line});
      }
      while(markerCache.size>1024)markerCache.delete(markerCache.keys().next().value);
    }
    const cacheKey = (context, ids) => JSON.stringify([context.root.split(' ').slice(0,4).join(' '), [...ids].sort(), context.history]);
    function remember(key, data, complete) {
      if (cache.get(key)?.complete && !complete) return;
      const bytes = JSON.stringify(data).length * 2;
      if (cache.has(key)) { cacheBytes -= cache.get(key).bytes; cache.delete(key); }
      if (bytes > 2 * 1024 * 1024) return;
      cache.set(key, {data, complete, bytes}); cacheBytes += bytes;
      while (cache.size > 96 || cacheBytes > 2 * 1024 * 1024) {
        const oldest = cache.keys().next().value;
        cacheBytes -= cache.get(oldest).bytes; cache.delete(oldest);
      }
    }
    let routes=[],routeTimer,routeRequest;
    function laterRoutes(){
      if(!api.repertoireVisible?.() || !native()?.libraryRequest || suspended || !visible().length)return;
      const serial=generation;
      routeTimer=setTimeout(()=>{
        if(serial!==generation || !api.repertoireVisible?.() || editing)return;
        routeRequest=request({action:'routes',fen:api.context().fen,last:api.context().history.at(-1),previous:api.context().history.at(-2),selected:visible().map(rep=>rep.id)},data=>{
          if(serial!==generation || !data.routes?.length || suspended)return;
          routes=[...new Map(data.routes.map(m=>[m.uci,m])).values()];
          api.render();
        });
      },320);
    }
    function stopLookup() {
      routes=[];
      if(routeTimer)clearTimeout(routeTimer);
      routeTimer=null;
      if(routeRequest)pending.delete(routeRequest);
      ++generation;
      if (lookupId) pending.delete(lookupId);
      lookupId = null;
      native()?.cancelRepertoireLookup?.();
    }
    function invalidate() {
      cache.clear(); markerCache.clear(); arrivals.clear(); cacheBytes = 0; stopLookup();
    }
    function cacheResult(context, ids, data) {
      rememberMarkers(data);
      // Child-position coverage/comments already merge every source move order. Project
      // those facts immediately for board moves and navigation without rewriting the tree.
      const moves = new Set(data.flatMap(rep => (rep.moves || []).map(move => move.uci)));
      for (const uci of moves) {
        const next = {...context, history:[...context.history,uci]};
        const projected = data.map(rep => {
          const child = (rep.moves || []).find(move => move.uci === uci);
          if (child?.position) { rememberMarkers([{...child.position,id:rep.id,from_theory:rep.theory,arrival:child.arrival,badChoice:child.badChoice}],uci+'|'+context.fen);return {...child.position,id:rep.id,from_theory:rep.theory,arrival:child.arrival,badChoice:child.badChoice,name:rep.name,side:rep.side,moves:[],pending:true}; }
          return {id:rep.id, name:rep.name, side:rep.side, theory:!!child?.theory,
            alternative:!!child?.alternative, kind:child?.kind || 'unknown',
            deviation:child?.deviation ?? (rep.deviation || next.history.length),
            end_of_line:!!child?.end_of_line,
            starting_comments:child?.starting_comments || [],
            comments:child?.comments || (child?.comment ? [child.comment] : []), moves:[], pending:true};
        });
        remember(cacheKey(next,ids), projected, false);
      }
      remember(cacheKey(context,ids), data, true);
    }
    function request(payload, done, download) {
      if (!native()?.requestRepertoire) { error = 'Repertoire storage is unavailable in this preview.'; busy = false; editing = false; api.render(); return; }
      try { const id = download ? native().downloadRepertoires() : native().requestRepertoire(JSON.stringify(payload)); pending.set(id, done); return id; }
      catch (_) { error = 'Repertoire request could not start.'; busy = false; editing = false; api.render(); }
    }
    window.InstinctaZero = window.InstinctaZero || {};
    window.InstinctaZero.onNativeRepertoireRestored=()=>{
      try { settings=JSON.parse(native()?.getRepertoireSettings?.() || '{}') || {}; } catch (_) { settings={}; }
      invalidate();results=[];adjusting=null;expanded='';addedMessage='Repertoire backup restored.';loadCatalog();
    };
    window.InstinctaZero.onNativeRepertoireMarker=(id,raw)=>{
      if(id!==lookupId || suspended)return;
      try{const data=typeof raw==='string'?JSON.parse(raw):raw;rememberMarkers(data.results || []);updateMarker();}catch(_){}
    };
    window.InstinctaZero.onNativeRepertoire = (id, raw) => {
      const done = pending.get(id); if (!done) return; pending.delete(id);
      try { done(typeof raw === 'string' ? JSON.parse(raw) : raw); }
      catch (_) { error = 'The saved repertoire could not be read.'; busy = false; editing = false; api.render(); }
    };
    function loadCatalog(download = false, openedId = null, complete = null) {
      busy = download; error = ''; api.render();
      const requestId=request({action:'catalog'}, data => {
        busy = false;
        if (data.event === 'error') { error = data.message; api.render(); complete?.(error); return; }
        if(data.muted)muted=new Set(data.muted);
        catalog = data.repertoires || []; catalogReady = true; installed = data.installed;
        lastChange = data.undo || null;
        invalidate();
        if (openedId && catalog.some(rep => rep.id === openedId)) {
          if(contextKey()!==openedId){ settings[contextKey()] = [openedId];save(); }
        }
        refresh();complete?.();
      }, download);
      if(!requestId)complete?.(error);
    }
    function trainingReplies(){
      if(!api.trainingIds?.())return;
      const moves=results.flatMap(rep=>(rep.moves || []).filter(m=>m.theory && !m.own &&
        !muted.has(rep.id+'|'+rep.fen+'|'+m.uci)));
      // Prefer a main reply; never cut off a continuation in another book.
      const endings=moves.filter(m=>m.end_of_line && !moves.some(other=>other.uci===m.uci && !other.end_of_line));
      api.trainingReplies?.(endings.find(m=>!m.alternative) || endings[0]);
    }
    function refresh() {
      stopLookup();
      const current = generation;
      const context = api.context(), ids = selected(), key = cacheKey(context,ids), cached = cache.get(key);
      studyNote=api.studyNote?.();
      results = cached?.data || []; adjusting = null; expanded = ''; addedMessage = ''; updateMarker();
      api.render(); // Clear old play/edit targets; known markers appear before the native call.
      const needIntersection=api.repertoireVisible?.() && !results.every(rep=>Number.isInteger(rep.intersection));
      if (suspended || !ids.length || (cached?.complete && !needIntersection)) {
        if(!suspended)trainingReplies();
        if (cached) { cache.delete(key); cache.set(key,cached);laterRoutes(); }
        return;
      }
      lookupId = request({...context, selected:ids, action:'lookup',edgeHints:true,move:context.history.at(-1),before:incoming(context).split('|')[1],intersections:!!api.repertoireVisible?.()}, data => {
        if (current !== generation) return;
        if (data.event === 'error') error = data.message;
        else { error = ''; results = data.results || []; cacheResult(context,ids,results); }
        updateMarker(); api.render();laterRoutes();trainingReplies();
      });
    }
    const button = (action, text, extra = '') => '<button class="rep-button" data-rep-action="' + action + '" ' + extra + '>' + text + '</button>';
    function badge(move,entries) {
      if(entries.every(({rep})=>muted.has(rep.id+'|'+rep.fen+'|'+move.uci)))return '<span class="rep-badge">Training off</span>'+classification(move);
      const continues=entries.some(e=>e.rep.theory && e.move.position?.theory);
      const crosses=visible().some(rep=>rep.theory) && entries.some(e=>!e.rep.theory && e.move.position?.theory);
      return (!continues && (move.transposition || crosses)?'<span class="rep-route" aria-label="Transposition"></span>':'')+classification(move);
    }
    function classification(move) {
      if(!move.own)return '';
      if(move.personalLabel==='main')return '<span class="rep-badge active">Main</span>';
      if(move.badChoice)return '<span class="rep-badge info">Informational</span>';
      if(!move.theory && move.kind==='model_game' && api.trainingIds?.())return '<span class="rep-badge">Model game</span>';
      if(!move.theory)return '';
      if(move.recommendation==='main' || move.recommendation==='unassigned' || move.recommendation==='reply')return '';
      if(move.recommendation==='alternative')return '<span class="rep-badge optional">Alternative</span>';
      const text = move.theory ? move.kind === 'alternative' ? 'Alternative' : move.alternative ? 'Optional line' : '' : labels[move.kind] || 'Informational';
      return text ? '<span class="rep-badge ' + (move.theory ? 'optional' : 'info') + '">' + escape(text) + '</span>' : '';
    }
    function status(rep) {
      if(arrival(rep)==='info-transposition')return 'Informational · transposes';
      if(arrival(rep)==='transposition')return 'Transposition';
      if(arrival(rep)==='information')return 'Informational';
      if(arrival(rep)==='theory')return rep.alternative && rep.theory?'In repertoire · optional line':'In repertoire';
      if (rep.theory) return rep.alternative ? 'In repertoire · optional line' : 'In repertoire';
      if (rep.deviation) {
        const root = api.root().split(' '), firstWhite = root[1] === 'w', white = rep.deviation % 2 ? firstWhite : !firstWhite;
        const number = Number(root[5] || 1) + Math.floor((rep.deviation - 1 + (firstWhite ? 0 : 1)) / 2);
        return (white === (rep.side === 'white') ? 'Your' : 'Opponent’s') + ' deviation · ' + number + (white ? '.' : '…');
      }
      return 'Outside this repertoire';
    }
    function selection() {
      return available().map(rep => {
        const on = selected().includes(rep.id);
        return '<button class="rep-card ' + (on ? 'checked' : '') + '" data-rep-select="' + escape(rep.id) + '" role="checkbox" aria-checked="' + on + '"><span class="rep-check" aria-hidden="true">' + (on ? '✓' : '+') + '</span><span><b>' + escape(rep.name) + '</b><small>' + (rep.side === 'white' ? 'White' : 'Black') + '</small></span></button>';
      }).join('');
    }
    function helpHtml() {
      return '<div class="rep-guide"><h3>Comments as you go</h3><p>The position’s note appears above the continuations. Tap it to read the full comment, or tap a comment bubble beside a move to read ahead without playing it. Distinct source comments are kept, including notes reached through other move orders.</p><h3>Theory and alternatives</h3><p>The book follows the board position, not your move order. Transpositions automatically show all recorded continuations and position comments; your played game stays unchanged. Main repertoire moves have no extra label. Alternatives are valid choices by your repertoire colour. Opponent replies keep regular labels. The grey book follows an informational sideline until it returns to regular theory. It does not mean each move is a mistake. Training includes your clear reply to an opponent’s informational move, never asks you to play your own inaccuracy, and skips model-game tails. Exclude blocks extending that route until restored. A move covered elsewhere at the same position is still a book move.</p><h3>Book markers</h3><p>A book marks a covered position in a selected repertoire, including transpositions. A small finish flag means none of the selected repertoires lists a continuation, including informational moves. Known positions show their marker immediately; visited positions are cached. Turn markers off here if you prefer a plain board.</p><h3>Separate or combined</h3><p>Choose one or several repertoires. Combined shows each move once; comments and adjustments retain their source. The focused view only filters the move list; board markers check all selected repertoires.</p><h3>Adjust safely</h3><p>Use the sliders beside a move to choose the main recommendation, make another choice optional, delete it, or restore its original label. If imported choices are all alternatives, they are left unranked until you choose a main recommendation. Deleted moves disappear from this repertoire at every transposition. Their dependent data stays recoverable: Undo or Deleted moves in settings restores the route; independent routes stay available. New adjustments apply to that position and move in the chosen repertoire, regardless of move order. A later transposition can rejoin an independently covered position. To extend a line, play a new move or sequence on the board, then tap <b>Add move</b> or <b>Add line</b> below the continuations. The closest covered repertoire is chosen automatically; a tie still asks. The destination is shown before adding. Uncovered moves become ordinary local repertoire moves, including when the source route is informational. Deliberately deleted or excluded moves must be restored first. Create and rename your own repertoires in Home → Repertoire library. Use Write / edit comment beside an adjusted move or in position settings. Comments follow the position through transpositions; Restore source text brings back the unchanged PGN notes. Edits save on this phone immediately and back up privately to your paired PC when reachable. Home → Repertoire library → Backups and restore lists up to 100 versions. A restore first backs up current edits. On a replacement phone, pair the same PC, download its library, then restore a version. Tap <b>Undo</b> after a change, or <b>Undo last repertoire change</b> in settings later—even after restarting. It reverses the whole last edit without moving the analysis board. One step, no redo; changes made before v0.7.3 have no undo record. Source PGNs and archived Lichess games are never rewritten. In the Repertoire tab, the return button also jumps to your nearest earlier repertoire choice or departure position, including transpositions. Other tabs retain notation-only Return to mainline.</p></div>';
    }
    function commentList(entries) {
      const unique = new Map();
      for (const {rep, move} of entries) {
        const comments = Array.isArray(move.comments) ? move.comments : [move.comment];
        for (const [role, notes] of [['Before move', move.starting_comments || []], ['', comments], ['Source note', move.source_comments || []]]) for (const text of notes) if (typeof text === 'string' && text.trim()) {
          const shown=window.pgnHints?.text(text) ?? text;
          if(!shown)continue;
          const key = JSON.stringify([role,shown]);
          if (!unique.has(key)) unique.set(key, {text:shown, role, sources:new Set()});
          unique.get(key).sources.add(rep.name);
        }
      }
      return [...unique.values()].map(note => ({...note,sources:[...note.sources]}));
    }
    function commentsHtml(comments) {
      return comments.map(note => '<div class="rep-note"><small>' + escape([note.role,...note.sources].filter(Boolean).join(' · ')) + '</small><p>' + escape(note.text) + '</p></div>').join('');
    }
    // The blue teaching arrow points ahead; commentary follows the board.
    // A cached child becomes eligible only once its position is on screen.
    let lessonCache;
    function lessonNotes(answer){
      if(answer){
        const entries=visible().filter(rep=>rep.fen===api.context().fen).flatMap(rep=>
          (rep.moves || []).filter(m=>m.uci===answer).map(move=>({rep,move})));
        const notes=[...lessonNotes().notes,...commentList(entries)];
        return {notes:[...new Map(notes.map(n=>[n.text,n])).values()]};
      }
      const fen=api.context().fen;
      if(lessonCache?.data===results && lessonCache.fen===fen)return lessonCache;
      const current=visible().filter(rep=>rep.fen===fen).map(rep=>({rep,move:rep}));
      const hints=current.flatMap(({move})=>[
        ...(move.comments || []),...(move.starting_comments || []),...(move.source_comments || [])]);
      return lessonCache={data:results,fen,hints,notes:commentList(current)};
    }
    function commentActions(entries) {
      return '<div class="rep-comment-actions">' + entries.map(({rep,move}) => '<button class="rep-button" data-rep-note-edit="' + escape(rep.id + ':' + (move.uci || 'current')) + '"><span class="fa" aria-hidden="true">&#xf040;</span> Edit comment' + (entries.length > 1 ? ' · ' + escape(rep.name) : '') + '</button>').join('') + '</div>';
    }
    function rows() {
      const grouped = new Map();
      for (const rep of visible()) for (const move of rep.moves || []) {
        if (!grouped.has(move.uci)) grouped.set(move.uci, []);
        grouped.get(move.uci).push({rep,move});
      }
      return [...grouped].map(([uci, entries]) => {
        const best = entries.find(e=>e.move.recommendation==='main') || entries.find(e => e.move.theory && !e.move.alternative) || entries.find(e => e.move.theory) || entries[0];
        return {uci, entries, best, comments:commentList(entries)};
      }).sort((a,b) => Number(b.best.move.theory) - Number(a.best.move.theory) || Number(b.best.move.recommendation==='main')-Number(a.best.move.recommendation==='main') || Number(a.best.move.alternative) - Number(b.best.move.alternative));
    }
    function extensionTarget(candidates = visible().filter(rep => rep.can_add)) {
      if (candidates.length === 1) return candidates[0];
      // Closest extension point, equally for information and theory. Keep deviation
      // separately: it describes training context, not the user's editing intent. A tie
      // is genuinely ambiguous (e.g. two Sicilian repertoires) and keeps the chooser.
      const point = rep => Number(rep.add_from ?? rep.deviation) || 0;
      const nearest = Math.max(0,...candidates.map(point));
      const best = candidates.filter(rep => point(rep) === nearest);
      return best.length === 1 ? best[0] : null;
    }
    function editComment(rep, position = rep) {
      api.settings(); adjusting = null;
      const source=(position.comments || []).join('\n\n'), tags=[];
      const text=(window.pgnHints?.text?.(source,null,tags) ?? source).trim();
      commentEditor = {tags,id:rep.id,name:rep.name,fen:position.fen || api.context().fen,text,original:text,edited:!!position.comment_edited};
      api.render();
    }
    function commentForm() {
      const e = commentEditor;
      const privacy=api.fromGames?.() && window.InstinctaZeroPrivacy;
      if(privacy?.enabled && privacy.text(e.text)!==e.text && !e.revealed) return '<div class="rep-comment-editor"><h3>Private comment</h3><p>Editing shows original text containing hidden names or links. Your saved comment is unchanged.</p>'+button('reveal-comment','Show original text (reveals identity)')+button('cancel-comment','Cancel')+'</div>';
      return '<div class="rep-comment-editor"><div class="rep-adjust-header"><h3>Comment<small>' + escape(e.name) + '</small></h3><div class="rep-comment-toolbar">' + button('cancel-comment','Cancel') + button('save-comment','Save','aria-label="Save comment"' + (editing ? ' disabled' : '')) + '</div></div>' +
        '<textarea data-rep-comment-input aria-label="Repertoire comment" placeholder="Write a comment…" maxlength="65536" spellcheck="true">' + escape(e.text) + '</textarea>' +
        (e.edited ? '<div class="rep-comment-actions">' + button('restore-comment','Restore source text',editing ? 'disabled' : '') + '</div>' : '') +
        '</div>';
    }
    function notices(showUndo = true) {
      const message=window.InstinctaZeroPrivacy?.error(error,'Repertoire operation failed. Your saved copy is unchanged.') ?? error;
      return (error ? '<p class="rep-error" role="alert">' + escape(message) + '</p>' : '') + (busy ? '<p class="rep-hint" role="status">Downloading repertoires…</p>' : '') + (editing ? '<p class="rep-hint" role="status">Saving repertoire change…</p>' : addedMessage ? '<div class="rep-change-notice" role="status"><span>' + escape(addedMessage) + '</span>' + (addedTo ? button('added-comment','Comment','aria-label="Comment on added line"' + (results.some(rep => rep.id === addedTo) ? '' : ' disabled')) : '') + (showUndo && lastChange ? button('undo','Undo','aria-label="Undo last repertoire change" data-rep-undo-token="' + escape(lastChange.token) + '"') : '') + '</div>' : '');
    }
    function trainingSwitch(rep,move,before=rep.fen){
      const on=!muted.has(rep.id+'|'+before+'|'+move.uci);
      return '<button class="touch-switch '+(on?'on':'')+'" role="switch" aria-checked="'+on+
        '" data-rep-train="'+escape(rep.id+':'+move.uci)+'" data-before="'+escape(before)+'"><span>Train branch · '+escape(move.san)+'</span><i></i></button>';
    }
    function positionTools(rep){
      const ctx=api.context(),last=ctx.history.at(-1),entry=ctx.entries?.at(-1);
      const before=(ctx.entries?.at(-2)?.fen || ctx.root).split(' ').slice(0,4).join(' ');
      const toggle=last && entry && rep.arrival && rep.arrival!=='unknown' ?
        trainingSwitch(rep,{uci:last,san:entry.san},before):'';
      return '<div class="rep-training-tools">'+toggle+button('position-comment','<span class="fa">&#xf040;</span> Comment','data-rep-id="'+escape(rep.id)+'"')+'</div>';
    }
    function recommendationButtons(rep,move){
      if(!move.own || move.personalLabel==='analysis')return '';
      const others=rep.moves.filter(m=>m.uci!==move.uci && m.theory && !m.badChoice);
      const alt=others.some(m=>m.recommendation==='main') ||
        (move.recommendation==='unassigned' && others.length===1 && !others[0].alternative);
      return (move.personalLabel!=='main' && (move.recommendation!=='main' || rep.moves.length>1) ?
        button('main','★ &nbsp; Make main recommendation'):'')+
        (alt && (move.recommendation!=='alternative' || move.badChoice)?button('alternative','☆ &nbsp; Make optional alternative'):'');
    }
    function copyTargets(move){
      const side=api.context().fen.split(' ')[1]==='b'?'black':'white';
      const possible=visible().filter(rep=>rep.side===side && (rep.theory || rep.can_add) &&
        ![...(rep.moves || []),...(rep.deleted_moves || [])].some(m=>m.uci===move.uci));
      const here=possible.filter(rep=>rep.theory);
      if(here.length)return here;
      const best=extensionTarget(possible);
      return best?[best]:possible;
    }
    function adjustment() {
      const {rep, move} = adjusting;
      if(adjusting.confirmDelete)return '<h3>Delete '+escape(move.san)+'?</h3><p>Removes this repertoire’s move at this position, including transpositions. Dependent lines lose this route, but their data and other routes stay intact. Original PGNs are unchanged.</p><p>Use Undo or Deleted moves in settings to restore it.</p>'+button('confirm-delete','Delete move')+button('cancel','Cancel');
      return '<div class="rep-adjust-header"><h3>' + escape(move.san) + '<small>' + escape(rep.name) + '</small></h3>' + button('cancel','Done') + '</div><div class="rep-button-stack">' +
        trainingSwitch(rep,move)+button('move-comment','<span class="fa" aria-hidden="true">&#xf040;</span> &nbsp; Write / edit comment') +
        recommendationButtons(rep,move)+
        (move.own && !move.badChoice && rep.moves.some(other=>other.theory && other.uci!==move.uci)?button('information','ⓘ &nbsp; Informational'):'') +
        (move.personalLabel!=='analysis'?button('analysis','⊖ &nbsp; Exclude from book'):'') +
        copyTargets(move).map(target=>button('adopt-main','★ Add '+escape(move.san)+' as main in '+escape(target.name),'data-rep-id="'+escape(target.id)+'"')+
          (target.moves.some(m=>m.recommendation==='main')?button('adopt-alt','☆ Add as alternative in '+escape(target.name),'data-rep-id="'+escape(target.id)+'"'):'')).join('')+
        (['information','refutation','analysis','main','alternative'].includes(move.personalLabel)?button('clear_label','↶ &nbsp; Clear personal label'):'') +
        button('delete-move','<span class="fa" aria-hidden="true">&#xf1f8;</span> &nbsp; Delete repertoire move') +
        (move.edited && !['information','refutation','analysis','main','alternative'].includes(move.personalLabel) ? button('reset','↶ &nbsp; Restore original / remove local addition') : '') + '</div><p class="rep-hint">' + escape(['information','refutation'].includes(move.personalLabel)?(move.own?'Example only. You won’t be asked to play this move.':'Training includes a clear reply to this move.'):move.reason) + '</p>';
    }
    function settingsHtml() {
      let content = (adjusting || commentEditor) && !error && !editing ? '' : notices(false);
      if (commentEditor) return '<div class="repertoire-panel rep-editing-comment">' + content + commentForm() + '</div>';
      if (adjusting) return '<div class="repertoire-panel">' + content + adjustment() + '</div>';
      content += '<button class="touch-switch' + (markerEnabled() ? ' on' : '') + '" data-rep-action="marker" role="switch" aria-checked="' + markerEnabled() + '"><span>Book marker on board</span><i aria-hidden="true"></i></button>';
      if (lastChange) content += '<button class="rep-undo-setting" data-rep-action="undo" data-rep-undo-token="' + escape(lastChange.token) + '" aria-label="Undo last repertoire change"' + (editing ? ' disabled' : '') + '><span class="fa" aria-hidden="true">&#xf0e2;</span><span>Undo last repertoire change<small>' + escape(lastChange.label + ' · ' + lastChange.name) + '</small></span></button>';
      if (installed) {
        const count=selected().length;
        content += '<div class="rep-bulk"><span>'+count+' / '+available().length+'</span>'+
          button('all','Select all',count===available().length?'disabled':'')+
          button('none','Clear all',count?'':'disabled')+'</div>'+selection();
        const deleted=visible().flatMap(rep=>(rep.deleted_moves || []).map(move=>({rep,move})));
        if(deleted.length)content+='<div class="rep-section-label">Deleted moves here</div>'+deleted.map(({rep,move})=>button('restore-move','↶ Restore '+escape(move.san)+' · '+escape(rep.name),'data-rep-id="'+escape(rep.id)+'" data-rep-uci="'+escape(move.uci)+'"')).join('');
        const commentable = visible().filter(rep => rep.known || rep.theory);
        if (commentable.length) content += '<div class="rep-section-label">Position comments</div><div class="rep-button-stack">' + commentable.map(rep => button('position-comment','<span class="fa" aria-hidden="true">&#xf040;</span> &nbsp; ' + escape(rep.name),'data-rep-id="' + escape(rep.id) + '"')).join('') + '</div>';
        if (selected().length > 1) content += '<div class="rep-filters"><button data-rep-focus="" class="' + (!focus() ? 'selected' : '') + '">Combined</button>' + catalog.filter(rep => selected().includes(rep.id)).map(rep => '<button data-rep-focus="' + escape(rep.id) + '" class="' + (focus() === rep.id ? 'selected' : '') + '">' + escape(rep.name) + '</button>').join('') + '</div>';
        const extendable = results.filter(rep => rep.can_add);
        if (extendable.length) content += '<div class="rep-button-stack">' + extendable.map(rep => button('add','+ Add current line · ' + escape(rep.name),'data-rep-id="' + escape(rep.id) + '"' + (editing ? ' disabled' : ''))).join('') + '</div>';
      }
      if(native()?.openRepertoireLibrary) content += '<div class="rep-footer">' + button('manage-library','<span class="fa" aria-hidden="true">&#xf02d;</span> &nbsp; Repertoire library') + '</div>';
      if(native()?.openRepertoireBackups)content+='<div class="rep-footer">'+button('backups','<span class="fa" aria-hidden="true">&#xf0ee;</span> &nbsp; Backups and restore')+'</div>';
      content += '<div class="rep-footer">' + button('download',busy ? 'Downloading…' : installed ? '↻ Update from PC' : 'Download from PC',busy ? 'disabled' : '') + button('help',help ? 'Hide guide' : 'How to use') + '</div>';
      if (help) content += helpHtml();
      return '<div class="repertoire-panel rep-settings">' + content + '</div>';
    }
    function html() {
      if (!catalogReady && !error) return '<div class="repertoire-panel"></div>';
      let content = notices();
      if (!installed || !selected().length) return '<div class="repertoire-panel">' + content + '<p class="rep-hint">' + (installed ? 'No repertoire selected.' : 'Download your repertoires once to use them offline.') + '</p>' + button('choose',installed ? 'Choose repertoires' : 'Set up repertoires') + '</div>';
      const ended = atBookEnd();
      if (ended) content += '<div class="rep-end" role="status"><span class="fa" aria-hidden="true">&#xf11e;</span><span>End of line</span></div>';
      const currentComments = commentList(visible().map(rep => ({rep,move:rep})));
      const moves = rows();
      if(studyNote)expanded=currentComments.length?'current':'';
      if (currentComments.length) content += '<button class="rep-current-note" data-rep-comment="current" aria-expanded="' + (expanded === 'current') + '" aria-label="' + (api.hasMoves() ? 'Comment on played move' : 'Comment on position') + '"><span class="fa" aria-hidden="true">&#xf075;</span><span>' + escape(currentComments[0].text) + '</span><span aria-hidden="true">' + (expanded === 'current' ? '−' : '+') + '</span></button>' + (expanded === 'current' ? '<div class="rep-comments">' + commentsHtml(currentComments) + commentActions(visible().filter(rep => rep.known || rep.theory).map(rep => ({rep,move:rep}))) + '</div>' : '');
      if(visible().some(rep=>(rep.moves || []).some(move=>move.recommendation==='unassigned')))content+='<p class="rep-hint">No main recommendation selected.</p>';
      for (const row of moves) {
        content += '<div class="rep-move"><button data-rep-play="' + escape(row.uci) + '"><b>' + escape(row.best.move.san) + '</b>' + badge(row.best.move,row.entries) + '</button>' +
          (row.comments.length ? '<button class="rep-comment-toggle fa" data-rep-comment="' + escape(row.uci) + '" aria-label="Comments on ' + escape(row.best.move.san) + '" aria-expanded="' + (expanded === row.uci) + '">&#xf075;</button>' : '') +
          '<button class="rep-adjust fa" data-rep-edit="' + escape(row.uci) + '" aria-label="Adjust ' + escape(row.best.move.san) + '">&#xf1de;</button></div>';
        if (expanded === row.uci) content += '<div class="rep-comments">' + commentsHtml(row.comments) + commentActions(row.entries) + '</div>';

        if (expanded === 'edit:' + row.uci) content += '<div class="rep-edit-sources">' + row.entries.map(({rep,move}) => '<button class="rep-button" data-rep-source="' + escape(rep.id + ':' + move.uci) + '">' + escape(rep.name) + ' ' + badge(move,[{rep,move}]) + '</button>').join('') + '</div>';
      }
      if(api.trainingIds?.()){
        const books=visible().filter(rep=>rep.known || rep.theory);
        for(const rep of books)content+=(books.length>1?'<small>'+escape(rep.name)+'</small>':'')+positionTools(rep);
      }
      if(routes.length)content+='<div class="rep-routes">'+routes.map(m=>'<button data-rep-play="'+escape(m.uci)+'" aria-label="Possible transposition after '+escape(m.san)+' '+escape(m.reply)+'"><span class="rep-route"></span> '+escape(m.san)+' · '+escape(m.reply)+'</button>').join('')+'</div>';
      const add=extensionHtml();
      if(add)content+=add;
      else if(!moves.length)content+='<p class="rep-hint">' + (ended ? 'Play on the board to extend this line.' : !results.length || visible().some(rep => rep.pending) ? 'Checking the position…' : 'No recorded continuation.') + '</p>';
      return '<div class="repertoire-panel rep-lines">' + content + '</div>';
    }
    function extensionHtml(){
      const extendable=visible().filter(rep=>rep.can_add && rep.fen===api.context().fen);
      if(!extendable.length)return '';
      const automatic=extensionTarget(extendable);
      return '<div class="rep-extend">' + button('quick-add',(automatic ? automatic.add_count === 1 : extendable.every(rep => rep.add_count === 1)) ? '+ Add move to repertoire' : '+ Add line to repertoire',editing ? 'disabled' : '') + (automatic ? '<small class="rep-add-target">' + escape(automatic.name) + '</small>' : '') + (expanded === 'add' ? '<div class="rep-edit-sources">' + extendable.map(rep => button('add',escape(rep.name),'data-rep-id="' + escape(rep.id) + '"' + (editing ? ' disabled' : ''))).join('') + '</div>' : '') + '</div>';
    }
    function saveEdit(id, kind, history, extra = {}) {
      if (editing) return;
      const context = api.context(), name = catalog.find(rep => rep.id === id)?.name || 'repertoire';
      const isCurrent = () => cacheKey(context,[]) === cacheKey(api.context(),[]);
      editing = true; error = ''; addedMessage = ''; addedTo = ''; invalidate(); api.render();
      request({...context, id, history, action:'edit', kind, ...extra}, data => {
        editing = false; invalidate();
        if ('undo' in data) lastChange = data.undo;
        if (data.event === 'error') { error = data.message; api.render(); }
        else { error = ''; const close=!!(adjusting || commentEditor); commentEditor = adjusting = null;
          if(close)api.closeSettings();
          api.trainingEdited?.(kind); refresh(); if (isCurrent()) { addedMessage = kind === 'add' ? 'Added to ' + name : (lastChange?.label || 'Updated repertoire') + ' · ' + name; addedTo = kind === 'add' ? id : ''; api.render(); } }
      });
    }
    function undoLastChange(token) {
      if (editing || !lastChange || token !== lastChange.token) return;
      const name = lastChange.name;
      editing = true; error = ''; addedMessage = ''; addedTo = ''; invalidate(); api.render();
      request({action:'undo',token}, data => {
        editing = false; invalidate();
        if ('undo' in data) lastChange = data.undo;
        if (data.event === 'error') { error = data.message; api.render(); }
        else { lastChange = null; error = ''; api.trainingEdited?.(); refresh(); addedMessage = 'Change undone · ' + name; api.render(); }
      });
    }
    function editMove(rep, move) { api.settings(); adjusting = {rep,move}; api.render(); }
    function moveKey(token){
      const separator=token.lastIndexOf(':');
      return [token.slice(0,separator),token.slice(separator+1)];
    }
    function bind(panel) {
      if(adjusting || commentEditor)panel.scrollTop=0;
      if(studyNote && results.length && !results.some(rep=>rep.pending) && !adjusting && !commentEditor){
        const target=panel.querySelector('[data-rep-comment][aria-expanded="true"]')?.closest('.rep-move,.rep-current-note');
        panel.scrollTop=target?panel.scrollTop+target.getBoundingClientRect().top-panel.getBoundingClientRect().top:0;
        studyNote=null;
      }
      const input = panel.querySelector?.('[data-rep-comment-input]');
      if (input) input.oninput = () => { if(commentEditor) commentEditor.text=input.value; };
      panel.querySelectorAll('[data-rep-select]').forEach(el => el.onclick = () => {
        const ids = selected(), id = el.dataset.repSelect;
        if (!ids.includes(id) && ids.length >= 128) { error = 'Compare up to 128 repertoires at a time.'; api.render(); return; }
        settings[contextKey()] = ids.includes(id) ? ids.filter(x => x !== id) : [...ids,id];
        settings._selected = [...settings[contextKey()]]; settings._focus = ''; save(); refresh();
      });
      panel.querySelectorAll('[data-rep-focus]').forEach(el => el.onclick = () => { settings._focus = el.dataset.repFocus; save(); api.render(); });
      panel.querySelectorAll('[data-rep-play]').forEach(el => el.onclick = () => api.play(el.dataset.repPlay));
      panel.querySelectorAll('[data-rep-comment]').forEach(el => el.onclick = () => { expanded = expanded === el.dataset.repComment ? '' : el.dataset.repComment; api.render(); });
      panel.querySelectorAll('[data-rep-note-edit]').forEach(el => el.onclick = () => {
        const [id,uci] = moveKey(el.dataset.repNoteEdit), rep = results.find(rep => rep.id === id);
        if(!rep) return; const move = uci === 'current' ? rep : rep.moves.find(move => move.uci === uci);
        if(move) editComment(rep,move.position || move);
      });
      panel.querySelectorAll('[data-rep-train]').forEach(el=>el.onclick=()=>{
        const [id,uci]=moveKey(el.dataset.repTrain);
        const rep=results.find(r=>r.id===id);if(!rep)return;
        const fen=el.dataset.before;
        el.disabled=true;
        request({action:'training_mute',rep:id,fen,uci,off:!muted.has(id+'|'+fen+'|'+uci)},data=>{
          el.disabled=false;
          if(data.event==='error')error='Could not change training preference.';
          else{
            error='';muted=new Set(data.muted);
            if(adjusting){adjusting=null;api.closeSettings();}
            api.trainingEdited?.('branch');
          }
          api.render();
        });
      });
      panel.querySelectorAll('[data-rep-edit]').forEach(el => el.onclick = () => {
        const row = rows().find(row => row.uci === el.dataset.repEdit); if (!row) return;
        if (row.entries.length === 1) editMove(row.entries[0].rep,row.entries[0].move);
        else { expanded = expanded === 'edit:' + row.uci ? '' : 'edit:' + row.uci; api.render(); }
      });
      panel.querySelectorAll('[data-rep-source]').forEach(el => el.onclick = () => { const [id,uci] = moveKey(el.dataset.repSource); const rep = results.find(r => r.id === id); if (rep) editMove(rep,rep.moves.find(move => move.uci === uci)); });
      panel.querySelectorAll('[data-rep-action]').forEach(el => el.onclick = () => {
        const action = el.dataset.repAction;
        if(action==='all'||action==='none'){
          settings[contextKey()]=action==='all'?available().map(book=>book.id).slice(0,128):[];
          settings._selected=[...settings[contextKey()]];settings._focus='';save();refresh();return;
        }
        if(action==='adopt-main' || action==='adopt-alt'){
          const uci=adjusting.move.uci;
          saveEdit(el.dataset.repId,action==='adopt-main'?'main':'alternative',[...api.context().history,uci],{adopt:true});return;
        }
        if(action==='delete-move'){adjusting.confirmDelete=true;api.render();return;}
        if(action==='confirm-delete'){saveEdit(adjusting.rep.id,'delete',[...api.context().history,adjusting.move.uci]);return;}
        if(action==='restore-move'){saveEdit(el.dataset.repId,'restore_move',[...api.context().history,el.dataset.repUci]);return;}
        if(action === 'manage-library') { if(api.openLibrary)api.openLibrary();else native()?.openRepertoireLibrary?.(); return; }
        if (action === 'position-comment' || action === 'added-comment') {
          const rep = results.find(rep => rep.id === (action === 'added-comment' ? addedTo : el.dataset.repId));
          if(rep) editComment(rep); return;
        }
        if (action === 'move-comment') { editComment(adjusting.rep,adjusting.move.position || adjusting.move); return; }
        if (action === 'cancel-comment') { commentEditor = null; api.closeSettings(); return; }
        if (action === 'reveal-comment') { if(commentEditor)commentEditor.revealed=true;api.render();return; }
        if (action === 'save-comment' || action === 'restore-comment') {
          const e = commentEditor; if(!e || editing) return;
          input?.blur();
          if(action === 'save-comment' && e.text === e.original) { commentEditor = null; api.closeSettings(); return; }
          saveEdit(e.id,action === 'save-comment' ? 'comment' : 'reset_comment',[],{fen:e.fen,comment:[e.text,...e.tags].filter(Boolean).join(' '),entries:[]}); return;
        }
        if (action === 'choose') { api.settings(); return; }
        if (action === 'backups') { native()?.openRepertoireBackups?.();return; }
        if (action === 'undo') { undoLastChange(el.dataset.repUndoToken); return; }
        if (action === 'marker') { settings._bookMarker = !markerEnabled(); save(); updateMarker(); }
        else if (action === 'help') help = !help;
        else if (action === 'cancel') { adjusting = null; api.closeSettings(); return; }
        else if (action === 'download') { loadCatalog(true); return; }
        else if (action === 'quick-add') {
          const target = extensionTarget();
          if (target) saveEdit(target.id,'add',api.context().history);
          else { expanded = expanded === 'add' ? '' : 'add'; api.render(); }
          return;
        }
        else {
          const context = api.context(), id = action === 'add' ? el.dataset.repId : adjusting.rep.id;
          const history = action === 'add' ? context.history : [...context.history, adjusting.move.uci];
          saveEdit(id,action,history);
          return;
        }
        api.render();
      });
    }
    function summary() { if (!results.length) return ''; if (results.length === 1) return status(results[0]); const count = results.filter(r => r.theory).length; return count ? count + '/' + results.length + ' repertoires' : 'Outside repertoires'; }
    setTimeout(() => loadCatalog(), 0);
    return {html, settingsHtml, bind, refresh, summary, updateMarker, atBookEnd, reload:()=>loadCatalog(),
      lessonNotes,studyActions:()=>notices()+extensionHtml(),
      hints:()=>visible().flatMap(rep=>[...(rep.comments || []),...(rep.source_comments || []),...(rep.moves || []).flatMap(m=>m.starting_comments || []),
        ...((rep.moves || []).filter(m=>expanded===m.uci).flatMap(m=>m.comments || []))]),
      intersection:() => Math.max(-1,...visible().map(rep=>Number.isInteger(rep.intersection)?rep.intersection:-1)),
      privacyChanged:() => { if(commentEditor){commentEditor.revealed=false;document.activeElement?.blur?.();} },
      setActive:(active,refreshNow = true) => { suspended = !active; if(suspended) stopLookup(); else if(refreshNow) refresh(); },
      beginGame:() => { suspended = true; stopLookup(); results = []; error = ''; expanded = ''; adjusting = commentEditor = null; addedMessage = ''; addedTo = ''; updateMarker(); },
      hasEditorFocus:() => !!commentEditor && !!document.activeElement?.matches?.('[data-rep-comment-input]'),
      beginSettings:() => { adjusting = null; commentEditor = null; help = false; },
      defaults,archived,selected,request,
      setDefaults:ids=>manage({analysis:ids,_selected:ids,_focus:''}),
      archive:id=>manage({_archived:archived().includes(id)?archived().filter(n=>n!==id):[...archived(),id]}),
      download:()=>new Promise((resolve,reject)=>loadCatalog(true,null,problem=>problem?reject(Error(problem)):resolve())),
      side:id=>catalog.find(r=>r.id===id)?.side,
      openLibrary:id => { api.tab(); if(id) loadCatalog(false,id); }, isLibrary:() => false, back:() => {
        if(commentEditor)commentEditor=null;
        else if(adjusting?.confirmDelete)adjusting.confirmDelete=false;
        else if(adjusting)adjusting=null;
        else if(help)help=false;
        else if(expanded)expanded='';
        else return false;
        api.render();return true;
      }};
  };
  window.repertoireBookIcon = icon;
}());
