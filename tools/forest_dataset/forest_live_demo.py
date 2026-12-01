"""Builds and opens an interactive page that shows SEENior's Isolation Forest working on a
senior's real data from the cloud database.

    python forest_live_demo.py        # senior 45
    python forest_live_demo.py 81

The page is a local file (data/forest_live_<id>.html, git-ignored) because it holds the senior's
data; it is never published. Nothing in the database is changed.

In the page:
  - every dot is one part of the senior's day, placed by two of the six signals you choose;
  - "Cut" isolates the chosen dot with random cuts, the way one tree does;
  - "Score with 100 trees" runs the full six-signal forest (same rules as the phone) on that
    day's 14-day window and shows the score against 0.64;
  - "Test day" sliders make up a part of a day and score it live.
"""
import json
import sys
import warnings
import webbrowser
from pathlib import Path

import pandas as pd
import psycopg2

from run_forest_from_db import FEATURES, database_url

warnings.filterwarnings("ignore")
OUT = Path(__file__).parent / "data"


def main():
    senior = int(sys.argv[1]) if len(sys.argv) > 1 else 45
    with psycopg2.connect(database_url()) as con:
        con.set_session(readonly=True)
        rows = pd.read_sql(
            "select f.day, f.time_block, " + ", ".join("f." + x for x in FEATURES) +
            ", f.score, f.flagged, d.step_count, d.inactivity_duration, d.screen_unlock_count "
            "from isolation_forest_scores f left join daily_aggregates d "
            "on d.senior_id = f.senior_id and d.day = f.day and d.time_block = f.time_block "
            "where f.senior_id = %s order by f.day", con, params=(senior,))
    if rows.empty:
        raise SystemExit(f"Senior {senior} has no Isolation Forest rows (phone needs v1.89+).")
    data = [{
        "day": str(r.day), "block": r.time_block,
        "z": [float(r[f]) if pd.notna(r[f]) else 0.0 for f in FEATURES[:5]] + [1.0 if r.is_charging is True else 0.0],
        "score": round(float(r.score), 4), "flagged": bool(r.flagged),
        "steps": None if pd.isna(r.step_count) else int(r.step_count),
        "still": None if pd.isna(r.inactivity_duration) else round(r.inactivity_duration / 60),
        "unlocks": None if pd.isna(r.screen_unlock_count) else int(r.screen_unlock_count),
    } for _, r in rows.iterrows()]

    html = PAGE.replace("__DATA__", json.dumps(data)).replace("__SENIOR__", str(senior))
    OUT.mkdir(exist_ok=True)
    path = OUT / f"forest_live_{senior}.html"
    path.write_text(html, encoding="utf-8")
    print(f"{len(data)} parts of days -> {path}")
    webbrowser.open(path.resolve().as_uri())


PAGE = r"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Isolation Forest, live</title>
<style>
:root{--bg:#f5f6f4;--surface:#fff;--fg:#1a2220;--muted:#5d6966;--line:#dce1de;--accent:#0f6e63;--accent-soft:#e1f0ed;
--flag:#c0492b;--flag-soft:#f8e3dc;--dot:#7d8a86;--cut:#b4532a;--font:"Segoe UI",system-ui,sans-serif;--mono:ui-monospace,Consolas,monospace}
@media (prefers-color-scheme:dark){:root{--bg:#121716;--surface:#1a201f;--fg:#e3eae7;--muted:#9aa7a3;--line:#2d3634;--accent:#4fc2b1;
--accent-soft:#17302c;--flag:#ee7a5c;--flag-soft:#3a201a;--dot:#83918d;--cut:#e8875c;color-scheme:dark}}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.5 var(--font);padding:20px max(16px,3vw) 40px}
h1{font-size:1.5rem;margin:0}h2{font-size:1rem;margin:0 0 8px}p{margin:0}.muted{color:var(--muted)}
.wrap{max-width:1180px;margin:0 auto;display:flex;flex-direction:column;gap:16px}
.grid{display:grid;grid-template-columns:minmax(0,1.5fr) minmax(0,1fr);gap:16px}
@media(max-width:860px){.grid{grid-template-columns:1fr}}
.card{background:var(--surface);border:1px solid var(--line);border-radius:10px;padding:16px;display:flex;flex-direction:column;gap:12px;min-width:0}
.row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
select,button{font:inherit;padding:6px 10px;border-radius:6px;border:1px solid var(--line);background:var(--surface);color:var(--fg)}
button{cursor:pointer}button.primary{background:var(--accent);color:var(--surface);border-color:var(--accent)}
button:focus-visible,select:focus-visible,input:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
canvas{width:100%;height:auto;border-radius:8px;background:var(--bg);cursor:crosshair}
.big{font-size:2.6rem;font-weight:700;font-variant-numeric:tabular-nums;line-height:1}
.verdict{padding:4px 10px;border-radius:99px;font-weight:600;font-size:.85rem}
.verdict.flag{background:var(--flag-soft);color:var(--flag)}.verdict.ok{background:var(--accent-soft);color:var(--accent)}
.gauge{position:relative;height:14px;background:var(--bg);border-radius:7px;overflow:hidden}
.gauge .fill{position:absolute;inset:0 auto 0 0;background:var(--accent);border-radius:7px;transition:width .4s}
.gauge .fill.flag{background:var(--flag)}.gauge .line{position:absolute;top:-2px;bottom:-2px;width:2px;background:var(--fg);left:64%}
.log{font:13px/1.6 var(--mono);background:var(--bg);border-radius:8px;padding:10px;max-height:190px;overflow:auto;white-space:pre-wrap}
.sliders{display:grid;grid-template-columns:110px minmax(0,1fr) 48px;gap:6px 10px;align-items:center;font-size:.9rem}
.sliders input{width:100%;accent-color:var(--accent)}.sliders .v{font-family:var(--mono);text-align:right}
table{border-collapse:collapse;font-size:.85rem;font-variant-numeric:tabular-nums;width:100%}
td,th{padding:3px 6px;border-bottom:1px solid var(--line);text-align:right}th{color:var(--muted);font-weight:500}td:first-child,th:first-child{text-align:left}
.legend{display:flex;gap:14px;font-size:.82rem;color:var(--muted);flex-wrap:wrap}.sw{display:inline-block;width:10px;height:10px;border-radius:50%;margin-right:4px;vertical-align:middle}
</style></head><body><div class="wrap">
<header><h1>Isolation Forest, live · Senior __SENIOR__</h1>
<p class="muted">Real parts of days from the cloud database. Few cuts to stand alone = unusual. Click any dot.</p></header>

<div class="grid">
<section class="card">
  <div class="row"><label for="fx">Across</label><select id="fx"></select><label for="fy">Up</label><select id="fy"></select>
    <span class="legend"><span><span class="sw" style="background:var(--dot)"></span>part of a day</span>
    <span><span class="sw" style="background:var(--flag)"></span>flagged by her phone</span>
    <span><span class="sw" style="background:var(--accent)"></span>selected</span></span></div>
  <canvas id="cv" width="760" height="470" aria-label="Scatter of the senior's parts of days"></canvas>
  <div class="row"><button class="primary" id="cut">Cut once</button><button id="iso">Cut until alone</button><button id="reset">Reset cuts</button>
    <span class="muted" id="cutinfo">Pick a dot, then cut.</span></div>
  <p class="muted" style="font-size:.85rem">This picture cuts on the two signals shown. The real forest cuts on all six, which is what the score on the right uses.</p>
</section>

<section class="card">
  <h2 id="seltitle">Selected</h2>
  <table id="seltable"></table>
  <button class="primary" id="run">Score with 100 trees</button>
  <div class="row" style="justify-content:space-between"><span class="big" id="score">–</span><span class="verdict" id="verdict"></span></div>
  <div class="gauge"><div class="fill" id="gfill" style="width:0"></div><div class="line" title="0.64"></div></div>
  <p class="muted" style="font-size:.85rem">Line = 0.64. At or above it, the phone asks "Are you safe and well?"</p>
  <div class="log" id="log">Press "Score with 100 trees".</div>
</section>
</div>

<section class="card">
  <h2>Test day: make up a part of a day and score it</h2>
  <p class="muted">How far from her normal each signal is, in spreads. 0 = normal. Trained on her newest 56 parts of days.</p>
  <div class="sliders" id="sliders"></div>
  <div class="row"><button id="tnormal">Normal day</button><button id="tquiet">Quiet day (like her flags)</button><button id="tbad">Very abnormal</button><button id="tone">Only stillness</button>
    <span class="big" id="tscore" style="font-size:1.8rem;margin-left:auto">–</span><span class="verdict" id="tverdict"></span></div>
</section>
</div>
<script>
const DATA = __DATA__;
const NAMES = ["moved","still","screen off","unlocks","steps","charging"];
const SIGN = [-1,1,1,-1,-1,1];
const ORDER = {morning:0,afternoon:1,evening:2,night:3};
const THRESHOLD = 0.64, TREES = 100, PSI = 32, WINDOW = 56, MIN_ROWS = 20, EULER = 0.5772156649015329;
const css = n => getComputedStyle(document.documentElement).getPropertyValue(n).trim();

function rng(seed){return function(){seed|=0;seed=seed+0x6D2B79F5|0;let t=Math.imul(seed^seed>>>15,1|seed);t=t+Math.imul(t^t>>>7,61|t)^t;return((t^t>>>14)>>>0)/4294967296}}
function c(n){return n<=1?0:n===2?1:2*(Math.log(n-1)+EULER)-2*(n-1)/n}
function grow(rows,depth,limit,r){
  if(depth>=limit||rows.length<=1||rows.every(x=>x.every((v,i)=>v===rows[0][i])))return{leaf:rows.length};
  for(let a=0;a<10;a++){const f=Math.floor(r()*rows[0].length);let lo=Infinity,hi=-Infinity;for(const x of rows){lo=Math.min(lo,x[f]);hi=Math.max(hi,x[f])}
    if(hi>lo){const cut=lo+r()*(hi-lo);const L=rows.filter(x=>x[f]<cut),R=rows.filter(x=>x[f]>=cut);
      if(L.length&&R.length)return{f,cut,left:grow(L,depth+1,limit,r),right:grow(R,depth+1,limit,r)}}}
  return{leaf:rows.length}}
function pathLen(p,n,d=0){return n.leaf!==undefined?d+c(n.leaf):pathLen(p,p[n.f]<n.cut?n.left:n.right,d+1)}
function sample(arr,k,r){const a=arr.slice();for(let i=a.length-1;i>0;i--){const j=Math.floor(r()*(i+1));[a[i],a[j]]=[a[j],a[i]]}return a.slice(0,k)}
function forest(rows,seed=1){const r=rng(seed),n=Math.min(PSI,rows.length),lim=Math.max(1,Math.ceil(Math.log2(n)));
  return{trees:Array.from({length:TREES},()=>grow(sample(rows,n,r),0,lim,r)),n}}
function score(p,F){const lens=F.trees.map(t=>pathLen(p,t));const avg=lens.reduce((a,b)=>a+b,0)/lens.length;return{s:Math.pow(2,-avg/c(F.n)),avg,lens}}
function windowUpTo(day){return DATA.filter(d=>d.day<=day).sort((a,b)=>a.day<b.day?1:a.day>b.day?-1:ORDER[a.block]-ORDER[b.block]).slice(0,WINDOW)}

// ---- scatter + cuts ----
const fx=document.getElementById('fx'),fy=document.getElementById('fy'),cv=document.getElementById('cv'),ctx=cv.getContext('2d');
NAMES.slice(0,5).forEach((n,i)=>{fx.add(new Option(n,i));fy.add(new Option(n,i))});fx.value=4;fy.value=1;
let sel=DATA.findIndex(d=>d.flagged&&d.block==='morning');if(sel<0)sel=DATA.length-1;
let cuts=[],box=null,inside=null;const PAD=40;
function extent(i){const v=DATA.map(d=>d.z[i]);let lo=Math.min(...v),hi=Math.max(...v);if(hi-lo<1){lo-=.5;hi+=.5}return[lo-(hi-lo)*.08,hi+(hi-lo)*.08]}
function sx(v){const[a,b]=extent(+fx.value);return PAD+(v-a)/(b-a)*(cv.width-PAD*1.5)}
function sy(v){const[a,b]=extent(+fy.value);return cv.height-PAD-(v-a)/(b-a)*(cv.height-PAD*1.5)}
function resetCuts(){cuts=[];inside=DATA.map((_,i)=>i);const X=+fx.value,Y=+fy.value;box={x:extent(X),y:extent(Y)};
  document.getElementById('cutinfo').textContent='Pick a dot, then cut.';draw()}
function draw(){const X=+fx.value,Y=+fy.value;ctx.clearRect(0,0,cv.width,cv.height);ctx.font='13px Segoe UI';ctx.fillStyle=css('--muted');ctx.strokeStyle=css('--line');
  ctx.strokeRect(PAD,PAD*.5,cv.width-PAD*1.5,cv.height-PAD*1.5);
  ctx.fillText(NAMES[X]+' (spreads from her normal) →',PAD,cv.height-12);ctx.save();ctx.translate(14,cv.height-PAD);ctx.rotate(-Math.PI/2);ctx.fillText(NAMES[Y]+' →',0,0);ctx.restore();
  if(sx(0)>PAD&&sx(0)<cv.width-PAD*.5){ctx.setLineDash([3,4]);ctx.beginPath();ctx.moveTo(sx(0),PAD*.5);ctx.lineTo(sx(0),cv.height-PAD);ctx.stroke();ctx.setLineDash([])}
  if(sy(0)>PAD*.5&&sy(0)<cv.height-PAD){ctx.setLineDash([3,4]);ctx.beginPath();ctx.moveTo(PAD,sy(0));ctx.lineTo(cv.width-PAD*.5,sy(0));ctx.stroke();ctx.setLineDash([])}
  ctx.fillText('0 = her normal',sx(0)+4,PAD*.5+14);
  ctx.strokeStyle=css('--cut');ctx.lineWidth=2;cuts.forEach((k,i)=>{ctx.beginPath();if(k.f===X){ctx.moveTo(sx(k.cut),sy(k.y0));ctx.lineTo(sx(k.cut),sy(k.y1))}else{ctx.moveTo(sx(k.x0),sy(k.cut));ctx.lineTo(sx(k.x1),sy(k.cut))}ctx.stroke();
    const lx=k.f===X?sx(k.cut)+3:sx(k.x0)+3,ly=k.f===X?sy(k.y1)+12:sy(k.cut)-3;ctx.fillStyle=css('--cut');ctx.fillText(String(i+1),lx,ly)});ctx.lineWidth=1;
  const jit=i=>((i*9301+49297)%233280/233280-.5)*6;
  DATA.forEach((d,i)=>{const isIn=inside.includes(i);ctx.globalAlpha=isIn?1:.15;ctx.beginPath();ctx.arc(sx(d.z[X])+jit(i),sy(d.z[Y])+jit(i+7),i===sel?8:5,0,7);
    ctx.fillStyle=i===sel?css('--accent'):d.flagged?css('--flag'):css('--dot');ctx.fill();if(i===sel){ctx.strokeStyle=css('--fg');ctx.stroke()}});ctx.globalAlpha=1}
function cutOnce(){const X=+fx.value,Y=+fy.value,p=DATA[sel].z;if(inside.length<=1)return false;
  const r=Math.random;for(let a=0;a<20;a++){const f=r()<.5?X:Y;const vals=inside.map(i=>DATA[i].z[f]);const lo=Math.min(...vals),hi=Math.max(...vals);if(hi<=lo)continue;
    const cut=lo+r()*(hi-lo);const keepLeft=p[f]<cut;const next=inside.filter(i=>(DATA[i].z[f]<cut)===keepLeft);if(next.length===inside.length||!next.length)continue;
    cuts.push({f,cut,x0:box.x[0],x1:box.x[1],y0:box.y[0],y1:box.y[1]});if(f===X){if(keepLeft)box.x[1]=cut;else box.x[0]=cut}else{if(keepLeft)box.y[1]=cut;else box.y[0]=cut}
    inside=next;document.getElementById('cutinfo').textContent=`${cuts.length} cut${cuts.length>1?'s':''} · ${inside.length} part${inside.length>1?'s':''} of days left with it`+(inside.length===1?' · alone!':'');draw();return true}
  document.getElementById('cutinfo').textContent=`${cuts.length} cuts · the rest sit on the same spot in these two signals (other signals would separate them)`;return false}
document.getElementById('cut').onclick=cutOnce;
document.getElementById('iso').onclick=()=>{resetCuts();const t=setInterval(()=>{if(!cutOnce()||inside.length<=1)clearInterval(t)},350)};
document.getElementById('reset').onclick=resetCuts;fx.onchange=fy.onchange=resetCuts;
cv.onclick=e=>{const b=cv.getBoundingClientRect(),mx=(e.clientX-b.left)*cv.width/b.width,my=(e.clientY-b.top)*cv.height/b.height;let best=-1,bd=1e9;
  DATA.forEach((d,i)=>{const dd=(sx(d.z[+fx.value])-mx)**2+(sy(d.z[+fy.value])-my)**2;if(dd<bd){bd=dd;best=i}});if(bd<500){sel=best;resetCuts();showSel()}};

// ---- selected + 100 trees ----
function showSel(){const d=DATA[sel];document.getElementById('seltitle').textContent=`${d.day} ${d.block}`+(d.flagged?' · flagged by her phone':'');
  document.getElementById('seltable').innerHTML='<tr><th>signal</th><th>spreads from normal</th></tr>'+d.z.map((v,i)=>`<tr><td>${NAMES[i]}</td><td>${i===5?(v?'yes':'no'):(v>0?'+':'')+v.toFixed(2)}</td></tr>`).join('')+
   `<tr><td>what she did</td><td>${d.steps??'–'} steps · still ${d.still??'–'} min · ${d.unlocks??'–'} unlocks</td></tr><tr><td>phone's score</td><td>${d.score.toFixed(3)}</td></tr>`;
  document.getElementById('score').textContent='–';document.getElementById('verdict').textContent='';document.getElementById('gfill').style.width='0';document.getElementById('log').textContent='Press "Score with 100 trees".'}
function setGauge(el,fill,ver,s){el.textContent=s.toFixed(3);if(fill){fill.style.width=Math.min(100,s*100)+'%';fill.classList.toggle('flag',s>=THRESHOLD)}
  ver.textContent=s>=THRESHOLD?'FLAGGED · asks the senior':'not flagged';ver.className='verdict '+(s>=THRESHOLD?'flag':'ok')}
document.getElementById('run').onclick=()=>{const d=DATA[sel];const win=windowUpTo(d.day);const log=document.getElementById('log');
  if(win.length<MIN_ROWS){log.textContent=`Only ${win.length} parts of days up to ${d.day} in the table; the forest needs ${MIN_ROWS}.`;return}
  const F=forest(win.map(x=>x.z),Date.now()%1e6);const nr=score([0,0,0,0,0,0],F);const res=score(d.z,F);
  let i=0;const lines=[`Learning from her newest ${win.length} parts of days up to ${d.day}.`,`Growing ${TREES} trees, each from ${F.n} random rows...`];log.textContent=lines.join('\n');
  const t=setInterval(()=>{const k=Math.min(TREES,i+10);for(;i<k;i++){}lines.push(`trees ${k-9}-${k}: cuts to isolate = ${res.lens.slice(k-10,k).map(v=>v.toFixed(1)).join(' ')}`);
    log.textContent=lines.join('\n');log.scrollTop=log.scrollHeight;
    if(k>=TREES){clearInterval(t);lines.push('',`Average cuts: ${res.avg.toFixed(2)}   (a normal part of a day: ${nr.avg.toFixed(2)})`,`Score = 2^(-${res.avg.toFixed(2)} / c(${F.n})=${c(F.n).toFixed(2)}) = ${res.s.toFixed(3)}`,`Her phone stored ${d.score.toFixed(3)}. Close, not equal: the trees are random.`);
      log.textContent=lines.join('\n');log.scrollTop=log.scrollHeight;setGauge(document.getElementById('score'),document.getElementById('gfill'),document.getElementById('verdict'),res.s)}},120)};

// ---- test day ----
const latest=DATA.map(d=>d.day).sort().pop();const TF=forest(windowUpTo(latest).map(x=>x.z),7);const test=[0,0,0,0,0,0];
const sl=document.getElementById('sliders');
NAMES.forEach((n,i)=>{const lab=i===5?'charging (0/1)':(SIGN[i]<0?n+' (less)':n+' (more)');sl.insertAdjacentHTML('beforeend',`<label for="s${i}">${lab}</label><input type="range" id="s${i}" min="0" max="${i===5?1:6}" step="${i===5?1:.1}" value="0"><span class="v" id="v${i}">0</span>`)});
function tscore(){NAMES.forEach((_,i)=>{const v=+document.getElementById('s'+i).value;test[i]=i===5?v:SIGN[i]*v;document.getElementById('v'+i).textContent=i===5?v:(SIGN[i]*v).toFixed(1)});
  setGauge(document.getElementById('tscore'),null,document.getElementById('tverdict'),score(test,TF).s)}
NAMES.forEach((_,i)=>document.getElementById('s'+i).oninput=tscore);
function preset(v){v.forEach((x,i)=>document.getElementById('s'+i).value=x);tscore()}
document.getElementById('tnormal').onclick=()=>preset([0,0,0,0,0,0]);document.getElementById('tquiet').onclick=()=>preset([2.4,2.5,3,2,2.5,0]);
document.getElementById('tbad').onclick=()=>preset([4,6,6,3,4,0]);document.getElementById('tone').onclick=()=>preset([0,4,0,0,0,0]);
resetCuts();showSel();tscore();
</script></body></html>"""

if __name__ == "__main__":
    main()
