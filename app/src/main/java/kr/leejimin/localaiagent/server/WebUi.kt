package kr.leejimin.localaiagent.server

/** The HTML page served at "/" on the bridge port (phone browser on the same Wi-Fi). */
object WebUi {
    fun page(): String = HTML

    private val HTML = """<!doctype html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>탭 에이전트</title>
<style>
:root{--bg:#0a0f16;--panel:#121a24;--panel2:#18222e;--line:#243040;--ink:#e9eef6;--dim:#93a2b5;--accent:#4cc2ff;--accent2:#2a8fd0;--warn:#ffb020;--ok:#3ddc84}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{height:100%;margin:0}
body{background:radial-gradient(1200px 600px at 10% -10%,#16263a 0%,var(--bg) 55%);color:var(--ink);font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'Noto Sans KR',sans-serif;display:flex;flex-direction:column}
header{display:flex;align-items:center;gap:10px;padding:14px 16px;border-bottom:1px solid var(--line);background:rgba(10,15,22,.85);backdrop-filter:blur(8px);position:sticky;top:0;z-index:5}
.logo{width:30px;height:30px;border-radius:9px;background:linear-gradient(145deg,#1d3a55,#0e1b28);display:grid;place-items:center;font-size:16px}
h1{font-size:16px;margin:0;font-weight:700;letter-spacing:.2px}
.sub{font-size:11px;color:var(--dim);margin-top:2px}
.dot{width:8px;height:8px;border-radius:50%;background:var(--ok);box-shadow:0 0 10px var(--ok)}
.spacer{flex:1}
.badge{font-size:10px;color:var(--warn);border:1px solid rgba(255,176,32,.35);background:rgba(255,176,32,.08);padding:4px 8px;border-radius:20px;white-space:nowrap}
main{flex:1;overflow-y:auto;padding:18px 14px 20px;display:flex;flex-direction:column;gap:14px;-webkit-overflow-scrolling:touch}
.row{display:flex;gap:8px;max-width:900px;width:100%;margin:0 auto}
.row.user{justify-content:flex-end}
.bubble{max-width:86%;padding:11px 14px;border-radius:16px;line-height:1.55;font-size:14.5px;white-space:pre-wrap;word-break:break-word}
.user .bubble{background:linear-gradient(180deg,#2a6f9e,#215a80);border-bottom-right-radius:5px;color:#f2f8ff}
.ai .bubble{background:var(--panel);border:1px solid var(--line);border-bottom-left-radius:5px}
.meta{font-size:10.5px;color:var(--dim);margin-top:6px;display:flex;flex-wrap:wrap;gap:6px;align-items:center}
.chip{font-size:10px;border:1px solid var(--line);background:var(--panel2);border-radius:20px;padding:2px 8px;color:#b9c8da}
.chip.tool{border-color:rgba(76,194,255,.35);color:#9fdcff}
.chip.fail{border-color:rgba(255,90,90,.4);color:#ff9c9c}
.composer{position:sticky;bottom:0;background:linear-gradient(0deg,var(--bg) 70%,rgba(10,15,22,0));padding:10px 12px 16px}
.inputbar{max-width:900px;margin:0 auto;display:flex;gap:8px;background:var(--panel);border:1px solid var(--line);border-radius:16px;padding:8px 8px 8px 14px;align-items:flex-end}
textarea{flex:1;background:transparent;border:0;outline:0;color:var(--ink);font-size:15px;resize:none;max-height:140px;line-height:1.4;font-family:inherit;padding:6px 0}
button{border:0;border-radius:12px;background:linear-gradient(180deg,#42b6f5,#2a8fd0);color:#04121c;font-weight:700;font-size:14px;padding:10px 16px;min-width:64px}
button:disabled{opacity:.45}
.hint{max-width:900px;margin:8px auto 0;font-size:10.5px;color:var(--dim);text-align:center}
.toolbox{max-width:900px;margin:0 auto;width:100%;background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:10px 12px;font-size:12px;color:#cfe0f2}
.toolbox .t{color:var(--dim);font-size:10.5px;margin-bottom:4px}
pre{margin:6px 0 0;white-space:pre-wrap;word-break:break-word;font-size:11px;color:#a9bccf;max-height:180px;overflow:auto}
.typing{display:inline-block;width:6px;height:14px;background:var(--accent);vertical-align:-2px;animation:blink 1s steps(1) infinite}
@keyframes blink{50%{opacity:0}}
</style>
</head>
<body>
<header>
  <div class="logo">✦</div>
  <div>
    <h1>탭 에이전트</h1>
    <div class="sub" id="status">연결 확인 중…</div>
  </div>
  <div class="spacer"></div>
  <div class="dot"></div>
  <div class="badge">로컬망 전용</div>
</header>
<main id="chat">
  <div class="row ai"><div class="bubble">안녕하세요. 태블릿의 에이전트입니다.<br>같은 Wi-Fi의 이 브라우저에서 대화하면 태블릿 앱과 같은 기억·도구를 씁니다.</div></div>
</main>
<div class="composer">
  <div class="inputbar">
    <textarea id="input" rows="1" placeholder="메시지 입력 (예: 오늘 일정 정리해줘, 웹에서 검색해봐)"></textarea>
    <button id="send">전송</button>
  </div>
  <div class="hint">같은 Wi-Fi 안에서만 접속됩니다. 인증이 없으니 공용 네트워크에서는 끄세요.</div>
</div>
<script>
var history = [];
var chat = document.getElementById('chat');
var input = document.getElementById('input');
var send = document.getElementById('send');
var statusEl = document.getElementById('status');

fetch('/api/status').then(function(r){return r.json();}).then(function(s){
  var names = (s.chain||[]).map(function(c){return c.provider + '/' + c.model;});
  statusEl.textContent = names.length ? (names[0] + ' · 폴백 ' + (names.length-1) + '개') : '모델 미설정';
}).catch(function(){ statusEl.textContent = '상태 확인 실패'; });

function esc(t){ return t.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;'); }
function addRow(role){
  var row = document.createElement('div');
  row.className = 'row ' + role;
  var bubble = document.createElement('div');
  bubble.className = 'bubble';
  row.appendChild(bubble); chat.appendChild(row);
  chat.scrollTop = chat.scrollHeight;
  return bubble;
}
function addMeta(bubble, data){
  var meta = document.createElement('div'); meta.className='meta';
  if(data.model){ var m=document.createElement('span'); m.className='chip'; m.textContent=data.model; meta.appendChild(m); }
  if(data.provider){ var p=document.createElement('span'); p.className='chip'; p.textContent=data.provider; meta.appendChild(p); }
  if(data.elapsed){ var e=document.createElement('span'); e.className='chip'; e.textContent=(data.elapsed/1000).toFixed(1)+'초'; meta.appendChild(e); }
  (data.tools||[]).forEach(function(t){
    var c=document.createElement('span'); c.className='chip tool'+(t.ok===false?' fail':'');
    c.textContent='🛠 '+t.name; meta.appendChild(c);
  });
  bubble.appendChild(meta);
}
function autoSize(){ input.style.height='auto'; input.style.height=Math.min(140,input.scrollHeight)+'px'; }
input.addEventListener('input', autoSize);
input.addEventListener('keydown', function(e){ if(e.key==='Enter'&&!e.shiftKey){ e.preventDefault(); go(); }});
send.addEventListener('click', go);
function go(){
  var text = input.value.trim(); if(!text) return;
  input.value=''; autoSize(); send.disabled=true;
  var ub = addRow('user'); ub.textContent = text;
  history.push({role:'user', content:text});
  var bubble = addRow('ai');
  bubble.innerHTML = '<span class="typing"></span>';
  var body = {messages: history, stream: true};
  fetch('/api/chat', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)})
  .then(function(res){
    if(!res.ok){ return res.text().then(function(t){ throw new Error(t); }); }
    var reader = res.body.getReader(); var dec = new TextDecoder(); var buf=''; var answer=''; var first=true;
    function pump(){
      return reader.read().then(function(r){
        if(r.done) return;
        buf += dec.decode(r.value, {stream:true});
        var parts = buf.split('\n\n'); buf = parts.pop();
        parts.forEach(function(part){
          var line = part.trim(); if(line.indexOf('data:')!==0) return;
          var payload = line.slice(5).trim(); if(!payload || payload==='[DONE]') return;
          var obj; try{ obj = JSON.parse(payload); }catch(e){ return; }
          if(obj.local){
            var ev = obj.local;
            if(ev.type==='tool_start'){ /* 표시는 완료 시 */ }
            if(ev.type==='final'){ addMeta(bubble, ev); }
            if(ev.type==='tool_end'){ /* final에 모임 */ }
            return;
          }
          var choice = obj.choices && obj.choices[0];
          if(choice && choice.delta && typeof choice.delta.content === 'string'){
            if(first){ bubble.textContent=''; first=false; }
            answer += choice.delta.content; bubble.textContent = answer; chat.scrollTop = chat.scrollHeight;
          }
        });
        return pump();
      });
    }
    return pump().then(function(){ if(first){ bubble.textContent='(빈 응답)'; } history.push({role:'assistant', content:answer}); });
  })
  .catch(function(err){
    bubble.textContent = '오류: ' + err.message;
  })
  .finally(function(){ send.disabled=false; input.focus(); });
}
</script>
</body>
</html>"""
}
