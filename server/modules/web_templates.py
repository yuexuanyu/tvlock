# Web 模板层（真相源；内联回 remote_server.py，运行时字节等价）
# @inline-payload:begin
def render_phone_card(phone, cmds_cls):
    """手机端卡片。和电视卡片并列，家长在一个页面就能管两台设备。"""
    if not phone:
        return ""
    online = (int(time.time()) - (phone.get("_updated") or 0)) < 120
    paused = phone.get("paused")
    return """
        <div class=card>
          <h2><span class="%s">%s</span> <small>手机</small></h2>
          <p>今天用了 <b>%s</b> 分钟 · 答题 <b>%s</b> 轮 · 待补 <b>%s</b> 道</p>
          <p>本轮还剩 <b>%s</b> 分钟 · 年级 %s · 题库 %s 题%s</p>
          <div class="%s">
            <button onclick="cmd('phone','pause',{'minutes':60})">免打扰 1 小时</button>
            <button onclick="cmd('phone','release',{})">放行一轮</button>
            <button onclick="cmd('phone','force_rest',{'minutes':15})">强制休息</button>
          </div>
          <div class="%s">
            <button onclick="cfg('phone',5,3)">看5分钟答3道</button>
            <button onclick="cfg('phone',15,5)">看15分钟答5道</button>
            <button onclick="cfg('phone',30,8)">看30分钟答8道</button>
          </div>
        </div>""" % (
        "on" if online else "off", "在线" if online else "离线",
        phone.get("today_minutes", 0), phone.get("rounds_today", 0),
        phone.get("game_debt", 0), phone.get("left_minutes", 0),
        esc(phone.get("grade", "-")), phone.get("quiz_bank", 0),
        "（免打扰中）" if paused else "",
        cmds_cls, cmds_cls,
    )


def render_home(rows, sub=None, phone=None):
    banner = sub_banner(sub)
    cmds_cls0 = "btns" if remote_allowed(sub) else "btns locked"
    phone_card = render_phone_card(phone, cmds_cls0)
    if not rows:
        return (PAGE_HOME_EMPTY.replace("{{SUB_BANNER}}", banner)
                .replace("{{PHONE_CARD}}", phone_card))
    # 2.1.12：未开通/已过期/停用时，命令按钮置灰（服务端 /p/cmd 也会明确 403）
    cmds_cls = "btns" if remote_allowed(sub) else "btns locked"
    cards = []
    for r in rows:
        try:
            st = json.loads(r["status"] or "{}")
        except Exception:
            st = {}
        online = (int(time.time()) - (r["last_seen"] or 0)) < 90
        gate = st.get("gate") or {}
        today = st.get("today") or {}
        hist = st.get("history") or []
        bars = "".join(
            "<div style='flex:1;background:#2e7dd1;margin-right:2px;height:%dpx'></div>"
            % max(2, min(100, int(h.get("watch", 0))))
            for h in hist[-30:])
        paused = gate.get("paused")
        cards.append("""
        <div class=card>
          <h2><span class="%s">%s</span> <small>%s</small></h2>
          <p>今天看了 <b>%d</b> 分钟 · 做题 <b>%d</b> 道 · 答对 <b>%d</b> 道</p>
          <p>规则：看满 <b>%s</b> 分钟答 <b>%s</b> 道 · %s · 星星 %s%s</p>
          <div class=bars>%s</div>
          <p class=rep>%s</p>
          <div class="%s">
            <button class=warn onclick="cmd('%s','force_rest',{'minutes':15})">立即停止观看</button>
            <button onclick="cmd('%s','pause',{'minutes':60})">免打扰 1 小时</button>
            <button onclick="cmd('%s','release',{})">放行</button>
          </div>
          <div class="%s">
            <button onclick="cfg('%s',5,3)">看5分钟答3道</button>
            <button onclick="cfg('%s',15,5)">看15分钟答5道</button>
            <button onclick="cfg('%s',30,8)">看30分钟答8道</button>
          </div>
        </div>""" % (
            "on" if online else "off", "在线" if online else "离线",
            esc(r["id"][:8]),
            today.get("watched_minutes", 0), today.get("answered", 0), today.get("correct", 0),
            esc(gate.get("watch_minutes", "-")), esc(gate.get("questions_per_round", "-")),
            esc(gate.get("grade", "")), gate.get("stars", 0),
            "（免打扰中）" if paused else "",
            bars, esc(st.get("week_report", "")),
            cmds_cls, cmds_cls,
            esc(r["id"]), esc(r["id"]), esc(r["id"]),
            esc(r["id"]), esc(r["id"]), esc(r["id"]),
        ))
    return (PAGE_HOME.replace("{{CARDS}}", "".join(cards))
            .replace("{{SUB_BANNER}}", banner)
            .replace("{{PHONE_CARD}}", phone_card))


# ────────────────────────── 页面 ──────────────────────────

CSS = """body{font:15px/1.65 -apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;
margin:0;padding:16px;background:#0b1220;color:#ecf0f8}
.wrap{max-width:520px;margin:0 auto}
.card{background:#1c2740;border-radius:14px;padding:16px;margin-bottom:14px}
h2{font-size:17px;margin:0 0 8px}h3{font-size:20px;margin:0 0 12px}
small{color:#96aac8;font-weight:400}
.on{color:#26a65b}.off{color:#788caa}
.bars{display:flex;align-items:flex-end;height:90px;margin:10px 0;background:#111a2c;padding:6px;border-radius:8px}
.rep{color:#96aac8;white-space:pre-line;font-size:13px;margin:8px 0}
.btns{display:flex;gap:8px;margin-top:8px;flex-wrap:wrap}
button{flex:1;min-width:92px;padding:10px;font-size:14px;background:#2e7dd1;color:#fff;
border:0;border-radius:9px}
button.warn{background:#c63c3c}
input{width:100%;padding:12px;font-size:16px;margin:7px 0;box-sizing:border-box;
border-radius:9px;border:1px solid #2e3a52;background:#111a2c;color:#ecf0f8}
label{color:#96aac8;font-size:13px}
.err{color:#ff8a80;min-height:20px}
a{color:#2e7dd1}
.top{display:flex;justify-content:space-between;align-items:center;margin-bottom:10px}
.sub{background:#1c2740;border-left:4px solid #2e7dd1;border-radius:12px;padding:14px;margin-bottom:14px}
.sub.warnsub{border-left-color:#ffb74d;background:#2a2233}
.sub.urgentsub{border-left-color:#ff8a80;background:#2e2029}
.sub .big{font-size:16px;color:#ecf0f8;margin:0 0 6px}
.sub .note{color:#96aac8;font-size:13px;line-height:1.6;margin:6px 0}
.sub form{display:flex;gap:8px;margin-top:10px;flex-wrap:wrap}
.sub form input{flex:2;min-width:180px;margin:0}
.sub form button{flex:1;min-width:100px}
.sub .plans{color:#788caa;font-size:12px;margin-top:10px}
.locked{opacity:.45;pointer-events:none}
.hint{color:#96aac8;font-size:13px;line-height:1.65;margin:6px 0}"""


def _page(title, body):
    return ("<!doctype html><html><head><meta charset=utf-8>"
            "<meta name=viewport content='width=device-width,initial-scale=1'>"
            "<title>%s</title><style>%s</style></head><body><div class=wrap>%s</div></body></html>"
            % (title, CSS, body))


WEB_CHALLENGE = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>闯关 · 知守</title>
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:#EAF3FF;font:16px/1.6 -apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;color:#3A4A66}
.wrap{max-width:640px;margin:0 auto;padding:16px 16px 96px}
.card{background:#fff;border-radius:18px;padding:18px;margin:12px 0;box-shadow:0 2px 12px #1a2b440f}
.top{display:flex;justify-content:space-between;align-items:center;margin-bottom:8px}
.brand{font-size:13px;font-weight:700;color:#2563BE}
h1{font-size:20px;margin:6px 0 12px}
.sub{color:#667795;font-size:14px}
.btn{display:block;width:100%;border:0;border-radius:14px;padding:15px;font-size:17px;font-weight:600;cursor:pointer;margin:8px 0;background:#2563BE;color:#fff}
.btn:active{background:#1E4F9C}
.btn.ghost{background:#E8F1FF;color:#1E4F9C}
.btn:disabled{opacity:.5}
.opts{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin:14px 0}
.opt{background:#fff;border:2px solid #D9E6FB;border-radius:14px;padding:18px 10px;font-size:19px;font-weight:600;text-align:center;cursor:pointer;min-height:64px;display:flex;align-items:center;justify-content:center}
.opt:active{border-color:#2563BE}
.opt.ok{border-color:#4FD1A0;background:#EAFBF4;color:#1F7A5C}
.opt.bad{border-color:#FF8F9C;background:#FFF0F1;color:#B3323F}
.opt.one{grid-column:span 2}
.stem{font-size:21px;font-weight:600;line-height:1.6;margin:8px 0 4px}
.prog{display:flex;gap:6px;align-items:center;margin:6px 0 14px}
.dot{width:9px;height:9px;border-radius:50%;background:#D9E6FB}
.dot.on{background:#2563BE}
.teach{background:#FFF9EA;border-radius:14px;padding:16px;margin:12px 0;border:1px solid #FFE9B8}
.teach .lab{font-size:13px;color:#8a6d2f;font-weight:700;margin-bottom:4px}
.teach .txt{font-size:16px;line-height:1.75;white-space:pre-line}
.teach svg{display:block;max-width:100%;height:auto;margin:4px auto 10px;border-radius:10px}
.sel{display:flex;gap:8px;flex-wrap:wrap;margin:10px 0}
.chip{padding:10px 16px;border-radius:12px;background:#E8F1FF;color:#1E4F9C;font-weight:600;cursor:pointer;border:2px solid transparent}
.chip.on{border-color:#2563BE;background:#fff}
.small{font-size:13px;color:#667795}
.center{text-align:center}
.hide{display:none}
input[type=text]{width:100%;padding:14px;font-size:18px;border:2px solid #D9E6FB;border-radius:12px}
.big{font-size:44px;font-weight:700;color:#2563BE;text-align:center;margin:8px 0}
</style></head><body><div class="wrap">

<div id="s0">
  <div class="top"><div class="brand">知守 · 网页版</div></div>
  <div class="card">
    <h1>🏃 出发闯关</h1>
    <div class="sub">用电脑或平板也能练，进度和手机上打通。</div>
    <div id="kidBox"></div>
    <div class="small" style="margin-top:14px">选择科目</div>
    <div class="sel" id="subjBox"></div>
    <button class="btn" onclick="start()">🚀 开始闯关</button>
  </div>
</div>

<div id="s1" class="hide">
  <div class="top"><div class="brand">知守 · 网页版</div><div class="small" id="counter"></div></div>
  <div class="prog" id="dots"></div>
  <div class="card">
    <div class="stem" id="stem"></div>
    <div id="answerBox"></div>
  </div>
  <div id="teachBox" class="hide"></div>
  <button class="btn ghost hide" id="nextBtn" onclick="nextQ()">下一题 →</button>
  <button class="btn hide" id="knowBtn" onclick="knowRetry()">知道了，再练一道 →</button>
</div>

<div id="s2" class="hide">
  <div class="card center">
    <div class="big" id="score"></div>
    <div class="sub" id="scoreNote"></div>
    <button class="btn" onclick="location.reload()">再来一轮</button>
    <button class="btn ghost" onclick="location.href='/home'">回家长端</button>
  </div>
</div>

</div>
<script>
var KIDS = __KIDS__;
var SUBJECTS = ["数学","语文","英语"];
var pick = {kid: KIDS.length ? KIDS[0].id : 0, subject: "数学"};
var S = null;      // start 响应
var idx = 0;       // 当前题号
var answered = false;
var submitList = [];  // {qid, choice} 或 {qid, answer}
var rightCount = 0;

function el(id){ return document.getElementById(id); }

function renderPick(){
  var kb = el('kidBox');
  kb.innerHTML = '';
  if(!KIDS.length){
    kb.innerHTML = '<div class="small">还没有孩子档案，先到 <a href="/home">家长端</a> 建一个。</div>';
    return;
  }
  var d = document.createElement('div'); d.className='sel';
  KIDS.forEach(function(k){
    var c = document.createElement('div');
    c.className = 'chip' + (k.id===pick.kid ? ' on':'');
    c.textContent = (k.nickname||'小朋友') + ' · ' + (k.grade||'');
    c.onclick = function(){ pick.kid = k.id; renderPick(); };
    d.appendChild(c);
  });
  el('kidBox').innerHTML = '<div class="small">选孩子</div>';
  el('kidBox').appendChild(d);

  var sb = el('subjBox');
  sb.innerHTML = '';
  SUBJECTS.forEach(function(s){
    var c = document.createElement('div');
    c.className = 'chip' + (s===pick.subject ? ' on':'');
    c.textContent = s;
    c.onclick = function(){ pick.subject = s; renderPick(); };
    sb.appendChild(c);
  });
}

function post(url, body){
  return fetch(url, {method:'POST', credentials:'same-origin',
    headers:{'Content-Type':'application/json'}, body: JSON.stringify(body)})
    .then(function(r){ return r.json().then(function(j){ j.__status=r.status; return j; }); });
}

function start(){
  if(!pick.kid){ alert('先建一个孩子档案'); return; }
  el('s0').classList.add('hide');
  el('s1').classList.remove('hide');
  el('stem').textContent = '加载中…';
  post('/api/v1/challenge/start', {child_id: pick.kid, subject: pick.subject})
  .then(function(j){
    if(j.error){ alert(j.error); el('s0').classList.remove('hide'); el('s1').classList.add('hide'); return; }
    S = j; idx = 0; submitList = []; rightCount = 0;
    renderQ();
  }).catch(function(e){ alert('网络错误：'+e); });
}

function renderQ(){
  answered = false;
  var q = S.questions[idx];
  el('teachBox').classList.add('hide');
  el('knowBtn').classList.add('hide');
  el('nextBtn').classList.add('hide');
  el('counter').textContent = '第 ' + (idx+1) + ' / ' + S.questions.length + ' 题';
  var d = el('dots'); d.innerHTML = '';
  for(var i=0;i<S.questions.length;i++){
    var x = document.createElement('div');
    x.className = 'dot' + (i<=idx?' on':'');
    d.appendChild(x);
  }
  el('stem').textContent = q.stem;
  var box = el('answerBox'); box.innerHTML = '';
  if(q.qtype === 'write_cn' || q.qtype === 'write_en'){
    var inp = document.createElement('input');
    inp.type='text'; inp.id='writeIn'; inp.placeholder = q.qtype==='write_en'?'把英文拼写打出来':'把字写出来（用键盘打字）';
    inp.autocomplete='off';
    box.appendChild(inp);
    var b = document.createElement('button');
    b.className='btn'; b.textContent='提交';
    b.onclick=function(){ judgeWrite(); };
    box.appendChild(b);
    inp.addEventListener('keydown', function(e){ if(e.key==='Enter') judgeWrite(); });
  } else {
    var g = document.createElement('div');
    g.className = 'opts' + (q.options.length===2 ? ' two':'');
    q.options.forEach(function(o, i){
      var c = document.createElement('div');
      c.className = 'opt' + (q.options.length===2 && i===q.options.length-1 ? ' one':'');
      if(q.options.length===2){ c.className='opt'; }
      c.textContent = o;
      c.onclick = (function(ii){ return function(){ judge(ii); }; })(i);
      g.appendChild(c);
    });
    box.appendChild(g);
  }
}

function judge(i){
  if(answered) return;
  answered = true;
  var q = S.questions[idx];
  post('/api/v1/challenge/answer', {token:S.token, qid:q.qid, choice:i})
  .then(function(j){
    if(j.error){ alert(j.error); answered=false; return; }
    var opts = el('answerBox').querySelectorAll('.opt');
    submitList.push({qid:q.qid, choice:i});
    if(j.correct){
      rightCount++;
      opts[i].classList.add('ok');
      setTimeout(nextQ, 700);
    } else {
      opts[i].classList.add('bad');
      if(j.right >= 0 && opts[j.right]) opts[j.right].classList.add('ok');
      showTeach(q, j.right >= 0 ? q.options[j.right] : '', q.options[i]);
    }
  });
}

function judgeWrite(){
  if(answered) return;
  var q = S.questions[idx];
  var t = (el('writeIn').value || '').trim();
  if(!t){ alert('先写点什么'); return; }
  answered = true;
  post('/api/v1/challenge/answer', {token:S.token, qid:q.qid, answer:t})
  .then(function(j){
    if(j.error){ alert(j.error); answered=false; return; }
    submitList.push({qid:q.qid, answer:t});
    if(j.correct){
      rightCount++;
      el('writeIn').disabled = true;
      setTimeout(nextQ, 700);
    } else {
      el('writeIn').disabled = true;
      showTeach(q, j.right_text || '', t);
    }
  });
}

function showTeach(q, rightText, chosen){
  var tb = el('teachBox');
  tb.classList.remove('hide');
  var h = '<div class="card teach">';
  h += '<div class="lab">你选了</div><div class="txt">' + esc(chosen) + '</div>';
  h += '<div class="lab" style="margin-top:12px">正确答案是</div><div class="txt">' + esc(rightText || '（见讲解）') + '</div>';
  // 富媒体分步讲解：diagram 是服务端纯代码生成的 SVG，可信，直接注入显示。
  if(q.diagram){
    h += '<div class="lab" style="margin-top:12px">图示</div>' + q.diagram;
  }
  if(q.explanation){
    h += '<div class="lab" style="margin-top:12px">讲解</div><div class="txt">' + esc(q.explanation) + '</div>';
  }
  h += '</div>';
  tb.innerHTML = h;
  el('knowBtn').classList.remove('hide');
}

function knowRetry(){
  var q = S.questions[idx];
  el('knowBtn').disabled = true;
  post('/api/v1/challenge/next_same_kp', {token:S.token, qid:q.qid})
  .then(function(j){
    el('knowBtn').disabled = false;
    if(j.ok && j.question){
      S.questions[idx] = j.question;   // 同一位置换成同知识点的新题
      renderQ();
    } else {
      nextQ();
    }
  }).catch(function(){ el('knowBtn').disabled=false; nextQ(); });
}

function nextQ(){
  if(idx >= S.questions.length - 1){ finish(); return; }
  idx++; renderQ();
}

function finish(){
  el('s1').classList.add('hide');
  el('s2').classList.remove('hide');
  post('/api/v1/challenge/submit', {token:S.token, answers:submitList})
  .then(function(j){
    if(j.error){ el('score').textContent='—'; el('scoreNote').textContent=j.error; return; }
    el('score').textContent = (j.correct||0) + ' / ' + (j.total||0);
    el('scoreNote').textContent = j.passed ? '🎉 过关了！' : '再做一轮会更好 💪';
  }).catch(function(){ el('score').textContent='—'; el('scoreNote').textContent='交卷失败，检查网络'; });
}

function esc(s){
  return String(s==null?'':s).replace(/[&<>"']/g, function(c){
    return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];
  });
}

renderPick();
</script></body></html>"""


PAGE_INSTALL_GUIDE = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>安装教程 · 知守</title>
<style>
body{margin:0;background:#EAF3FF;font:16px/1.7 -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;color:#3A4A66}
.wrap{max-width:640px;margin:0 auto;padding:16px 16px 60px}
.card{background:#fff;border-radius:18px;padding:18px;margin:12px 0;box-shadow:0 2px 12px #1a2b440f}
h1{font-size:22px;margin:0 0 6px}h2{font-size:17px;margin:18px 0 6px;color:#2563BE}
.sub{color:#667795;font-size:14px}
.step{display:flex;gap:10px;margin:10px 0}
.num{flex:0 0 26px;height:26px;border-radius:50%;background:#2563BE;color:#fff;font-weight:700;text-align:center;line-height:26px;font-size:14px}
.btn{display:block;width:100%;border:0;border-radius:14px;padding:15px;font-size:17px;font-weight:600;text-align:center;text-decoration:none;background:#2563BE;color:#fff;margin:10px 0}
.btn.ghost{background:#E8F1FF;color:#1E4F9C}
.warn{background:#FFF9EA;border-radius:12px;padding:12px;font-size:14px;color:#8a6d2f;border:1px solid #FFE9B8}
code{background:#F1F5FC;padding:2px 6px;border-radius:6px;font-size:14px}
</style></head><body><div class="wrap">
<div class="card">
<h1>📲 知守 · 安卓安装教程</h1>
<div class="sub">应用商店还在审核，这里可以直接下载安装。整个过程 2 分钟。</div>
</div>

<div class="card">
<h2>下载安装包</h2>
{{GUARD_BTN}}
{{TV_BTN}}
<div class="sub">下载的是最新正式版，装上后会自动检查更新。</div>
</div>

<div class="card">
<h2>手机安装步骤</h2>
<div class="step"><div class="num">1</div><div>下载完成后，通知栏会提示「已下载」。点它打开。</div></div>
<div class="step"><div class="num">2</div><div>手机会提示「禁止安装未知来源应用」→ 点<b>设置</b> → 打开<b>允许来自此来源</b> → 返回继续安装。</div></div>
<div class="step"><div class="num">3</div><div>点<b>安装</b> → 等待完成 → 点<b>打开</b>。</div></div>
<div class="step"><div class="num">4</div><div>首次打开会逐项要求权限，<b>每一项都要点允许</b>：无障碍、悬浮窗、使用情况访问、通知。少一项功能就会失效。</div></div>
<div class="warn">如果装完提示「应用未安装」，通常是旧版签名不同 —— 先在设置里卸载旧的知守，再装这个。</div>
</div>

<div class="card">
<h2>电视安装步骤</h2>
<div class="step"><div class="num">1</div><div>电视上打开<b>设置 → 关于</b>，连点「版本号」7 次开启开发者模式。</div></div>
<div class="step"><div class="num">2</div><div>回到设置 → 开发者选项 → 打开<b>USB 调试</b>（或「网络调试」）。</div></div>
<div class="step"><div class="num">3</div><div>用 U 盘把下载的 APK 拷到电视，用电视上的文件管理器打开安装。</div></div>
<div class="step"><div class="num">4</div><div>装好后打开知守电视端，屏幕上会出现<b>绑定二维码</b>，用手机扫一下就连上了。</div></div>
</div>

<div class="card">
<h2>装不上 / 用不了？</h2>
<div class="sub">
• <b>点安装没反应</b>：检查是否开了「未知来源」权限。<br>
• <b>答题锁不弹</b>：无障碍权限被系统回收了，去 设置 → 无障碍 → 知守，重新打开。<br>
• <b>电视连不上</b>：确认电视和手机在同一个 Wi-Fi。<br>
• <b>其他问题</b>：回 <a href="/home">家长端</a> 看「设备」栏的状态提示。
</div>
</div>

<div class="card center">
<a class="btn ghost" href="/home">← 回家长端</a>
</div>
</div></body></html>"""

PAGE_PARENT_REPORT = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>孩子学情 · 知守</title>
<style>
*{box-sizing:border-box}
body{margin:0;background:#EAF3FF;font:16px/1.7 -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;color:#3A4A66}
.wrap{max-width:680px;margin:0 auto;padding:16px 16px 60px}
.card{background:#fff;border-radius:18px;padding:18px;margin:12px 0;box-shadow:0 2px 12px #1a2b440f}
h1{font-size:21px;margin:0 0 4px}h2{font-size:16px;margin:16px 0 8px;color:#2563BE}
.sub{color:#667795;font-size:14px}
.kpi{display:flex;gap:10px;flex-wrap:wrap;margin:10px 0}
.kpi div{flex:1;min-width:100px;background:#F4F8FF;border-radius:12px;padding:12px;text-align:center}
.kpi .n{font-size:22px;font-weight:700;color:#2563BE}
.tag{display:inline-block;padding:3px 9px;border-radius:8px;font-size:13px;font-weight:600}
.t-master{background:#EAFBF4;color:#1F7A5C}
.t-unstable{background:#FFF9EA;color:#8a6d2f}
.t-weak{background:#FFF0F1;color:#B3323F}
.row{display:flex;justify-content:space-between;gap:10px;padding:9px 0;border-bottom:1px solid #EEF3FB;font-size:15px}
.row:last-child{border-bottom:0}
.q{font-size:14px;color:#44546f;line-height:1.6}
.btn{display:block;width:100%;border:0;border-radius:14px;padding:14px;font-size:16px;font-weight:600;text-align:center;text-decoration:none;background:#E8F1FF;color:#1E4F9C;margin:8px 0}
.empty{color:#667795;font-size:14px;text-align:center;padding:20px 0}
</style></head><body><div class="wrap">
<div class="card">
<h1>📊 __NICK__ 的学情</h1>
<div class="sub">三分法：答错一次算「还不稳」，同知识点再错算「薄弱」，连对两次才算「已经会了」。</div>
<div class="kpi" id="kpi"></div>
</div>
<div class="card"><h2>掌握情况</h2><div id="kp"></div></div>
<div class="card"><h2>最近做错的题</h2><div id="mis"></div></div>
<div class="card"><h2>排行榜</h2><div id="board"></div></div>
<a class="btn" href="/home">← 回家长端</a>
<a class="btn" href="/quiz">🏃 打开闯关网页版</a>
</div>
<script>
function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,function(c){return{'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];});}
function get(u){return fetch(u,{credentials:'same-origin'}).then(function(r){return r.json();});}

get('/api/v1/learning-status').then(function(j){
  if(!j.ok){ document.getElementById('kp').innerHTML='<div class="empty">'+(j.error||'读取失败')+'</div>'; return; }
  var t=j.total||{}, labels=j.labels||{};
  document.getElementById('kpi').innerHTML =
    '<div><div class="n">'+(t.mastered||0)+'</div><div class="sub">已经会了</div></div>'+
    '<div><div class="n">'+(t.unsteady||0)+'</div><div class="sub">还不稳</div></div>'+
    '<div><div class="n">'+(t.weak||0)+'</div><div class="sub">薄弱</div></div>';
  var gs=j.groups||[];
  if(!gs.length){ document.getElementById('kp').innerHTML='<div class="empty">还没有练习记录</div>'; return; }
  var h='';
  gs.forEach(function(g){
    h+='<div style="margin:12px 0 4px;font-weight:600;color:#3A4A66">'+esc(g.subject)+'</div>';
    [['weak','薄弱','t-weak'],['unsteady','还不稳','t-unstable'],['mastered','已经会了','t-master']].forEach(function(t){
      (g[t[0]]||[]).forEach(function(kp){
        h+='<div class="row"><span>'+esc(kp)+'</span><span class="tag '+t[2]+'">'+t[1]+'</span></div>';
      });
    });
  });
  document.getElementById('kp').innerHTML=h;
}).catch(function(){ document.getElementById('kp').innerHTML='<div class="empty">网络错误</div>'; });

get('/api/v1/mistakes').then(function(j){
  var it=(j.items||[]).slice(0,12);
  if(!it.length){ document.getElementById('mis').innerHTML='<div class="empty">最近没有错题，很好！</div>'; return; }
  var h='';
  it.forEach(function(m){
    h+='<div style="padding:9px 0;border-bottom:1px solid #EEF3FB"><div class="q">'+esc(m.stem)+'</div>'+
       '<div class="sub" style="font-size:13px">孩子选了「'+esc(m.chosen||'')+'」，正确是「'+esc(m.correct||'')+'」</div></div>';
  });
  document.getElementById('mis').innerHTML=h;
}).catch(function(){ document.getElementById('mis').innerHTML='<div class="empty">网络错误</div>'; });

// 榜单接口必须带 grade + subject（服务端强校验），这里按第一个孩子的年级查三个科目
var SUBJ = ['数学','语文','英语'];
var KID_GRADE = __GRADE__;
function loadBoard(){
  var g = KID_GRADE;
  var all = [], done = 0;
  document.getElementById('board').innerHTML = '<div class="empty">读取中…</div>';
  SUBJ.forEach(function(su){
    fetch('/api/v1/leaderboard?board=levels&grade=' + encodeURIComponent(g) +
          '&subject=' + encodeURIComponent(su), {credentials:'same-origin'})
    .then(function(r){ return r.json(); })
    .then(function(j){
      (j.items||[]).forEach(function(it){ it.__subject = su; all.push(it); });
    })
    .catch(function(){})
    .then(function(){
      if(++done < SUBJ.length) return;
      if(!all.length){
        document.getElementById('board').innerHTML =
          '<div class="empty">' + esc(g) + '还没有人上榜（需家长授权后才会公开）</div>';
        return;
      }
      all.sort(function(a,b){ return (b.value||0)-(a.value||0); });
      var h = '<div class="sub" style="font-size:13px">' + esc(g) +
              ' · 按闯关数排名 · 只显示家长授权上榜的孩子</div>';
      all.slice(0,10).forEach(function(r,i){
        h += '<div class="row"><span>' + (i+1) + '. ' + esc(r.nickname||'') +
             ' <span class="sub" style="font-size:12px">' + esc(r.__subject||'') + '</span></span>' +
             '<span>' + esc(String(r.value||0)) + ' 关</span></div>';
      });
      document.getElementById('board').innerHTML = h;
    });
  });
}
loadBoard();
</script></body></html>"""

PAGE_LOGIN = _page("登录 · 电视看护", """
<div class=top><h3>电视看护</h3></div>
<div class=card>
  <p class=err><!--ERR--></p>
  <form method=post action=/login>
    <label>用户名</label><input name=username autocomplete=username autofocus>
    <label>密码</label><input name=password type=password autocomplete=current-password>
    <button style="margin-top:12px">登录</button>
  </form>
</div>
""")

PAGE_REGISTER = _page("创建账号 · 电视看护", """
<div class=top><h3>第一次使用：创建账号</h3></div>
<div class=card>
  <p style="color:#96aac8;font-size:13px">账号只存在你自己这台服务器上，不走短信、不联网验证。</p>
  <p class=err><!--ERR--></p>
  <form method=post action=/register>
    <label>用户名</label><input name=username autocomplete=username autofocus>
    <label>密码（至少 6 位）</label><input name=password type=password autocomplete=new-password>
    <label>再输一次密码</label><input name=password2 type=password autocomplete=new-password>
    <label>电视绑定码（可选，6 位，电视「家长设置」页顶部）</label>
    <input name=code maxlength=6 inputmode=numeric>
    <button style="margin-top:12px">创建并登录</button>
  </form>
</div>
""")

PAGE_BIND = _page("绑定电视", """
<div class=top><h3>绑定一台电视</h3><a href=/home>返回</a></div>
<div class=card>
  <p style="color:#96aac8;font-size:13px">在电视「家长设置」页顶部找到 6 位绑定码。10 分钟内有效，用过一次就作废。</p>
  <p class=err><!--ERR--></p>
  <form method=post action=/bind>
    <input name=code maxlength=6 inputmode=numeric placeholder="6 位绑定码" autofocus>
    <button style="margin-top:12px">绑定</button>
  </form>
</div>
""")

PAGE_Q_BIND = _page("扫码开通 · 电视看护", """
<div class=top><h3>扫码开通</h3></div>
<div class=card>
  <p>扫码成功。这台电视还没有绑定家长账号，设个账号就完成了。</p>
  <p class=hint>不用再输 6 位绑定码 —— 提交后电视会自动绑到你这个账号上。</p>
  <form method=post action=/q/bind>
    <input type=hidden name=token value="{{TOKEN}}">
    <label>用户名</label><input name=username maxlength=32 autocomplete=username>
    <label>密码（至少 6 位）</label><input name=password type=password autocomplete=new-password>
    <label>再输一次密码</label><input name=password2 type=password autocomplete=new-password>
    <p class=err><!--ERR--></p>
    <button type=submit>创建账号并绑定这台电视</button>
  </form>
</div>
<div class=card>
  <p class=hint>首年含在装机价里，开通后远程看护立即生效。<br>
  到期只停「不在家看/改」，电视本地答题管控一直免费。</p>
</div>
""")


def sub_banner(sub):
    """三触点之一：网页 /home 顶部横幅。也是唯一放兑换码输入框的地方。"""
    if not sub:
        return ""
    st, dl, exp = sub["state"], sub["days_left"], sub["expires_at"]
    if st == "active":
        head = "远程看护 · 有效至 %s（还有 %d 天）" % (_fmt_date(exp), dl)
        lvl = sub.get("notice_level", "info")
        cls = "sub" if lvl == "info" else ("sub warnsub" if lvl == "warn" else "sub urgentsub")
    elif st == "grace":
        head = "远程看护 · 已到期，还有 %d 天宽限期" % sub["grace_left"]
        cls = "sub warnsub"
    elif st == "free":
        head = "远程看护 · 尚未开通"
        cls = "sub"
    elif st == "expired":
        head = "远程看护 · 已到期"
        cls = "sub warnsub"
    else:
        head = "远程看护 · 账号已停用"
        cls = "sub warnsub"
    note = sub["notice"] or ("本地管控、桌面、局域网手机页一直免费，不受订阅影响。")
    plans = " · ".join(v["label"] for v in PLANS.values())
    return """<div class="%s">
      <p class=big>%s</p>
      <p class=note>%s</p>
      <form method=post action=/p/redeem>
        <input name=code placeholder="输入兑换码（TL-XXXX-XXXX-XXXX）" autocomplete=off>
        <button type=submit>兑换 / 续期</button>
      </form>
      <p class=plans>档位：%s　·　首年含在装机价里。到期只停远程看护，电视本地管控照常。</p>
      <p class=plans>付款后向售后索取兑换码；续费后下一次轮询即恢复，不用上门、不用重装。</p>
    </div>""" % (cls, esc(head), esc(note), esc(plans))


PAGE_HOME = _page("我的设备 · 电视看护", """
<div class=top><h3>我的设备</h3>
<span><a href=/bind>＋绑定新电视</a> · <a href=/logout>退出</a></span></div>
{{SUB_BANNER}}
{{PHONE_CARD}}
<div class=card>
  <h2>网页版（不用装 App）</h2>
  <p style="color:#96aac8;font-size:13px;margin:4px 0 10px">孩子用电脑/平板也能闯关，进度和手机打通；家长在这里也能看学情。</p>
  <div class=btns>
    <a href="/quiz" style="flex:1"><button style="width:100%">🏃 闯关网页版</button></a>
    <a href="/report" style="flex:1"><button style="width:100%;background:#3aab7d">📊 孩子学情</button></a>
    <a href="/install" style="flex:1"><button style="width:100%;background:#2e7dd1">📲 安装教程</button></a>
  </div>
</div>
{{CARDS}}
<script>
async function cmd(dev,op,args){
  const r=await fetch('/p/cmd',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({device:dev,op:op,args:args})});
  if(!r.ok){alert('下发失败：'+(await r.text()));return;}
  alert('已下发，设备最多 30 秒内执行');
}
function cfg(dev,mins,qs){ cmd(dev,'set_config',{watch_minutes:mins,questions_per_round:qs}); }
</script>
""")

PAGE_HOME_EMPTY = _page("我的设备 · 电视看护", """
<div class=top><h3>我的设备</h3><span><a href=/logout>退出</a></span></div>
{{SUB_BANNER}}
{{PHONE_CARD}}
<div class=card>
  <h2>网页版（不用装 App）</h2>
  <p style="color:#96aac8;font-size:13px;margin:4px 0 10px">孩子用电脑/平板也能闯关，进度和手机打通；家长在这里也能看学情。</p>
  <div class=btns>
    <a href="/quiz" style="flex:1"><button style="width:100%">🏃 闯关网页版</button></a>
    <a href="/report" style="flex:1"><button style="width:100%;background:#3aab7d">📊 孩子学情</button></a>
    <a href="/install" style="flex:1"><button style="width:100%;background:#2e7dd1">📲 安装教程</button></a>
  </div>
</div>
<div class=card>
  <p>还没有绑定电视。</p>
  <p style="color:#96aac8;font-size:13px">在电视「家长设置」页顶部找到 6 位绑定码，然后点下面的按钮。</p>
  <a href=/bind><button style="margin-top:10px">绑定一台电视</button></a>
</div>
""")
# @inline-payload:end
