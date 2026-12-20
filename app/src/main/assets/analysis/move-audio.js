// Two short wooden taps generated once, offline. Only actual board steps call
// play: loading a tree, previewing a PV and rejecting an answer stay silent.
window.createMoveAudio=function(enabled){
  let context,move,capture,idle,bed,noise,bluetooth=false;
  // Nonzero, one 16-bit step either side of silence. Loop a balanced
  // buffer in the audio graph, with no timer or work per sample in JS.
  function keepWarm(){
    if(!noise){
      noise=context.createBuffer(1,context.sampleRate,context.sampleRate);
      const samples=noise.getChannelData(0);
      for(let i=0;i<samples.length;i+=2){
        samples[i]=(Math.random()<.5?-1:1)/32768;
        samples[i+1]=-samples[i];
      }
    }
    bed=context.createBufferSource();
    bed.buffer=noise;bed.loop=true;
    bed.connect(context.destination);bed.start();
  }
  function stop(){
    clearTimeout(idle);
    if(bed){bed.stop();bed.disconnect();bed=null;}
    context?.suspend().catch(()=>{});
  }
  function sample(take){
    const rate=context.sampleRate;
    const buffer=context.createBuffer(1,Math.ceil(rate*(take ? .112 : .074)),rate);
    const out=buffer.getChannelData(0);
    function tap(offset,pitch,gain){
      for(let i=offset;i<out.length;i++){
        const t=(i-offset)/rate,w=2*Math.PI*pitch*t;
        const attack=(Math.random()-.5)*Math.exp(-t*650);
        const wood=(Math.sin(w)+.53*Math.sin(1.63*w)+.24*Math.sin(3.21*w))*Math.exp(-t*88);
        out[i]+=gain*(attack+wood)*Math.min(1,t*2600);
      }
    }
    if(take)tap(0,875,.19);
    tap(take?Math.round(rate*.036):0,take?376:510,.31);
    return buffer;
  }
  function wake(){
    if(!enabled() || !window.AudioContext)return;
    try{
      if(!context){
        context=new AudioContext({latencyHint:'interactive'});
        move=sample(false);capture=sample(true);
      }
      if(context.state==='suspended')context.resume().catch(()=>{});
      clearTimeout(idle);
      if(bluetooth){if(!bed)keepWarm();}
      else idle=setTimeout(stop,2500);
      return context;
    }catch(_){return null;}
  }
  // Unlock WebView audio on a real touch, before automatic training lead-ins.
  document.addEventListener('pointerup',e=>{
    if(bluetooth || e.target.closest('#board,[data-train=branch],[data-train=all-start],[data-train=next]'))wake();
  },{capture:true,passive:true});
  function sync(){
    if(!enabled())stop();
    else if(bluetooth && context)wake();
    else if(bed)stop();
  }
  document.addEventListener('visibilitychange',sync);
  window.addEventListener('pagehide',stop);
  function play(san){
    if(!san || !wake())return;
    const source=context.createBufferSource();
    source.buffer=san.includes('x')?capture:move;
    source.connect(context.destination);
    source.start();
  }
  play.sync=sync;
  play.bluetooth=available=>{bluetooth=available;sync();};
  return play;
};
