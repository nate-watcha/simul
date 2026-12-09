package dev.nate.uiagent.cli

/** The pages' one stylesheet and their scripts, written into each page ([SiteKit.head], the page's last lines). */
internal object SiteAssets {

    /**
     * One player per `[data-scope]` — the page, or each section of a scenario that has them: the scope's step rows and
     * its player's bar seek its video, which plays only its own window of the mp4 (`data-from`/`data-to`, ms) and
     * shows its time from there (the metadata may be in before this runs — a local file's usually is — so the window
     * is applied either way). Starting one pauses the others. `button.chain` plays the scopes through: from the first, each
     * to the end of its window and on to the next one that is open, the page scrolling to it; anything the reader
     * does to a player or a step ends that. The strip marks the section that is playing. A step that only looked
     * (`look`) does not play: its click stops the video on the frame it read — the end of the step, where its layout was
     * taken — with its evidence boxed where it is on that screen and the rest of the screen dimmed ([boxesOf]; the boxes are in the device's pixels, which
     * are the recording's), until something plays again. While it plays, the row that is marked is the one whose
     * stretch it is in; the lines under a row have none. A part of the bar may be of a step that has no row on the
     * page: the bar and the caption follow it all the same.
     */
    val PLAYER_JS = """
        (function(){
          function byN(n){for(var i=0;i<STEPS.length;i++)if(STEPS[i].n==n)return STEPS[i];return null}
          function fmt(ms){ms=Math.max(0,ms|0);return Math.floor(ms/60000)+':'+('0'+Math.floor(ms/1000)%60).slice(-2)}
          var videos=[],clips=[],chain=false,chainBtn=document.querySelector('button.chain');
          function chained(on){chain=on;if(chainBtn)chainBtn.textContent=on?T.pause:T.through}
          function next(c){var i=clips.indexOf(c)+1;while(i<clips.length&&clips[i].sc.open===false)i++;if(i<clips.length)clips[i].start();else chained(false)}
          function strip(sc,on){var a=sc.id?document.querySelector('.flow a[href="#'+sc.id+'"]'):null;if(a)a.classList.toggle('on',on)}
          [].slice.call(document.querySelectorAll('[data-scope]')).forEach(function(sc){
            var pl=sc.querySelector('.player');if(!pl)return;
            var v=pl.querySelector('video'),frame=pl.querySelector('.frame'),cap=pl.querySelector('.caption'),heldCap=pl.querySelector('.caption.held'),still=pl.querySelector('img.still'),time=pl.querySelector('.time'),play=pl.querySelector('.play');
            var rows=[].slice.call(sc.querySelectorAll('.step[data-step],.sub[data-step]')),cards=[].slice.call(sc.querySelectorAll('.step')),segs=[].slice.call(pl.querySelectorAll('.segments i[data-step]'));
            // what it follows while it plays: the steps of its rows, and of the parts of its bar that have no row here
            // (the way in's steps on the page of its restore check, whose recording is played from the way in on)
            var has={};rows.concat(segs).forEach(function(r){has[+r.dataset.step]=1});
            var mine=STEPS.filter(function(s){return has[s.n]});
            var from=pl.dataset.from?+pl.dataset.from:0,to=pl.dataset.to?+pl.dataset.to:null,held=null,pick=null;
            function end(){return to!=null?to:((v&&v.duration*1000)||0)}
            function mark(n){var s=byN(n),el=null;rows.forEach(function(r){if(r.dataset.step==n)el=r});var card=el&&(el.classList.contains('step')?el:el.closest('.step'));
              cards.forEach(function(c){c.classList.toggle('on',c===card)});rows.forEach(function(r){if(r.classList.contains('sub'))r.classList.toggle('on',r===el)});
              segs.forEach(function(g){g.classList.toggle('on',!!s&&g.dataset.step==s.card)});if(s&&cap)cap.textContent=s.no+'/'+s.total+' · '+s.text;if(s&&still&&s.thumb)still.src=s.thumb}
            // a step that only looked: the frame it read, with what it was held by drawn where it is on that screen
            function boxes(s){[].slice.call(frame.querySelectorAll('.evbox')).forEach(function(b){b.remove()});if(!s||!v||!v.videoWidth||!s.boxes||pick==null)return;
              var k=Math.min(frame.clientWidth/v.videoWidth,frame.clientHeight/v.videoHeight),ox=(frame.clientWidth-v.videoWidth*k)/2,oy=(frame.clientHeight-v.videoHeight*k)/2;
              s.boxes.forEach(function(b){if(b.of.indexOf(pick)<0)return;var d=document.createElement('div'),l=document.createElement('b');d.className='evbox'+((b.x0+b.x1)/2>v.videoWidth/2?' r':'')+(b.y0*k<18?' low':'');
                d.style.left=(ox+b.x0*k)+'px';d.style.top=(oy+b.y0*k)+'px';d.style.width=((b.x1-b.x0)*k)+'px';d.style.height=((b.y1-b.y0)*k)+'px';l.textContent=pick;d.appendChild(l);frame.appendChild(d)})}
            // one piece of evidence at a time (a list and its first cell start on one corner, and two names there cover each other): the chip that is
            // picked on the step's line — the first that has a place on the screen, until another is clicked
            function chips(s){return s?[].slice.call(sc.querySelectorAll('.sub[data-step="'+s.n+'"] button.ev,.step[data-step="'+s.n+'"]>.line button.ev')):[]}
            function hold(s,e){[].slice.call(sc.querySelectorAll('button.ev.on')).forEach(function(c){c.classList.remove('on')});held=s;var cs=chips(s);pick=s?(e!=null?e:cs.length?cs[0].textContent:null):null;
              cs.forEach(function(c){c.classList.toggle('on',c.textContent===pick)});if(frame)boxes(s);
              if(heldCap)heldCap.textContent=s?(s.rides>0?T.after[0]+s.rides+T.after[1]:s.rides===0?T.open:T.seen)+' · '+(pick!=null?pick:s.ev&&s.ev.length?'+ '+s.ev.join(', '):T.none):''}
            function seek(ms){v.currentTime=ms/1000;v.play().catch(function(){})}
            function show(s,e){if(s.look||e!=null){v.pause();v.currentTime=Math.max(from,Math.min(s.videoMs+s.durationMs,end()-80))/1000;hold(s,e)}else{hold(null);seek(s.videoMs)}}
            function go(n,e){var s=byN(n);if(!s)return;mark(n);if(!v||s.videoMs==null)return;if(v.readyState>=1)show(s,e);else v.addEventListener('loadedmetadata',function(){show(s,e)},{once:true})}
            rows.forEach(function(r){r.addEventListener('click',function(e){var x=e.target.closest('a,details,code,pre');if(x&&r.contains(x))return;var sub=e.target.closest('.sub[data-step]');if(sub&&sub!==r)return;var chip=e.target.closest('button.ev');chained(false);go(+r.dataset.step,chip&&r.contains(chip)?chip.textContent:null)})});
            segs.forEach(function(s){s.addEventListener('click',function(){chained(false);go(+s.dataset.step)})});
            if(mine.length)mark(mine[0].n);
            if(!v)return;
            videos.push(v);
            var clip={sc:sc,start:function(){sc.scrollIntoView({behavior:'smooth',block:'start'});if(v.readyState>=1)seek(from);else v.addEventListener('loadedmetadata',function(){seek(from)},{once:true})}};
            clips.push(clip);
            function shown(){if(time)time.textContent=fmt(v.currentTime*1000-from)+' / '+fmt(end()-from)}
            function ready(){if(v.currentTime*1000<from)v.currentTime=from/1000;shown()}
            if(v.readyState>=1)ready();else v.addEventListener('loadedmetadata',ready,{once:true});
            v.addEventListener('timeupdate',function(){var t=v.currentTime*1000,cur=null;if(to!=null&&t>=to&&!v.paused){var on=chain;v.pause();if(on)next(clip)}if(held){shown();return}for(var i=0;i<mine.length;i++){if(mine[i].card==mine[i].n&&mine[i].videoMs!=null&&mine[i].videoMs<=t+50)cur=mine[i]}if(cur)mark(cur.n);shown()});
            window.addEventListener('resize',function(){if(held)boxes(held)});
            v.addEventListener('play',function(){hold(null);play.textContent='❚❚';strip(sc,true);videos.forEach(function(o){if(o!==v)o.pause()})});
            v.addEventListener('pause',function(){play.textContent='▶';strip(sc,false)});
            v.addEventListener('ended',function(){if(chain)next(clip)});
            function toggle(){chained(false);if(!v.paused){v.pause();return}var t=v.currentTime*1000;if(t<from-50||t>=end()-100)v.currentTime=from/1000;v.play().catch(function(){})}
            play.addEventListener('click',toggle);v.addEventListener('click',toggle);
          });
          if(chainBtn)chainBtn.addEventListener('click',function(){
            if(chain){chained(false);videos.forEach(function(o){o.pause()});return}
            for(var i=0;i<clips.length;i++)if(clips[i].sc.open!==false){chained(true);clips[i].start();return}
          });
        })();
    """.trimIndent()

    /**
     * What a page's search does with the events, for both pages' scripts: `evFind(s)` lights the ids that match, shows
     * them on the first page's rows ([foundEvents]) and opens the lines they are under ([eventLine]) — closing again
     * what only the search had opened.
     */
    private val EV_JS = """
          document.addEventListener('click',function(e){var m=e.target.closest&&e.target.closest('details.ft>summary');if(m)m.parentNode.removeAttribute('data-by')});
          function evFind(s){
            [].slice.call(document.querySelectorAll('.evs')).forEach(function(g){var hit=false;
              [].slice.call(g.querySelectorAll('.evid')).forEach(function(a){var on=!!s&&(a.dataset.ev===s||a.dataset.name.indexOf(s)>=0);a.classList.toggle('on',on);hit=hit||on});
              if(g.classList.contains('fnd'))g.hidden=!hit});
            [].slice.call(document.querySelectorAll('details.ft')).forEach(function(d){var hit=!!d.querySelector('.evid.on');
              if(hit&&!d.open){d.open=true;d.setAttribute('data-by','q')}
              else if(!hit&&d.getAttribute('data-by')==='q'){d.open=false;d.removeAttribute('data-by')}})}
    """.trimEnd()

    /**
     * The home's table: a screen's row opens its scenarios, `실패만` keeps the failures, and the search narrows it — to
     * the screens whose name it is in, whole, and to the scenarios it finds by name or by a Firebase event they send:
     * the event's id typed whole, or a part of its name. The event found shows beside the scenario, lit (a click on it
     * clears the search). The address keeps what is searched (`#q=530`), so the other pages' ids — and a link passed on — open it.
     */
    val HOME_JS = """
        (function(){
          var q=document.getElementById('q'),of=document.getElementById('onlyfail'),gs=[].slice.call(document.querySelectorAll('tbody.g'));
$EV_JS
          gs.forEach(function(g){g.querySelector('tr.srow').addEventListener('click',function(e){if(e.target.closest('a'))return;g.classList.toggle('open')})});
          function run(){
            var s=q.value.trim().toLowerCase();
            gs.forEach(function(g){
              var whole=!!s&&g.dataset.q.indexOf(s)>=0,some=false;
              [].slice.call(g.querySelectorAll('tr.sub')).forEach(function(r){
                var m=!!s&&(r.dataset.q.indexOf(s)>=0||r.dataset.ev.indexOf(' '+s+' ')>=0);
                r.classList.toggle('m',m);some=some||m;
              });
              g.hidden=!!s&&!whole&&!some;g.classList.toggle('hit',whole);g.classList.toggle('some',!whole&&some);
            });
            evFind(s);
            try{history.replaceState(null,'',s?'#q='+encodeURIComponent(s):location.pathname+location.search)}catch(e){}
          }
          function fromHash(){var m=/^#q=(.*)${'$'}/.exec(location.hash);if(!m||!q)return;q.value=decodeURIComponent(m[1]);run();q.closest('section').scrollIntoView()}
          if(q){
            q.addEventListener('input',run);
            document.addEventListener('click',function(e){var a=e.target.closest('a.evid');if(!a)return;e.preventDefault();q.value=q.value.trim().toLowerCase()===a.dataset.ev?'':a.textContent;run()});
            window.addEventListener('hashchange',fromHash);fromHash();
          }
          if(of)of.addEventListener('click',function(){of.setAttribute('aria-pressed',document.body.classList.toggle('onlyfail'))});
        })();
    """.trimIndent()

    /**
     * A screen page's list of screens, narrowed by the search — by name, or to the screens a scenario of which sends
     * the Firebase event searched for (its id typed whole, a part of its name), whose ids on this page light up, the lines they are under opened — and its tabs: a click opens a tab's panel, the arrow
     * keys move along the row, and a link to something inside a panel (`#s:활동`, a scenario's line) opens the panel
     * it is in before the page goes there.
     */
    val SCREEN_JS = """
        (function(){
          var q=document.getElementById('q'),as=[].slice.call(document.querySelectorAll('.snav a'));
$EV_JS
          if(q)q.addEventListener('input',function(){var s=q.value.trim().toLowerCase();
            as.forEach(function(a){a.hidden=!!s&&a.dataset.q.indexOf(s)<0&&a.dataset.ev.indexOf(' '+s+' ')<0});
            evFind(s)});
          function pick(tab){
            [].slice.call(tab.parentNode.querySelectorAll('[role=tab]')).forEach(function(b){
              var on=b===tab;b.setAttribute('aria-selected',on);document.getElementById(b.getAttribute('aria-controls')).hidden=!on;
            });
          }
          var doc=document.querySelector('.doc[data-mode]'),seg=[].slice.call(document.querySelectorAll('.seg button'));
          function shown(el){var m=el.getAttribute('data-m'),cur=doc.getAttribute('data-mode');return cur==='all'||m===null||m===cur}
          function mode(to){
            doc.setAttribute('data-mode',to);seg.forEach(function(o){o.setAttribute('aria-pressed',o.dataset.set===to)});
            [].slice.call(document.querySelectorAll('[role=tablist]')).forEach(function(l){
              var ts=[].slice.call(l.querySelectorAll('[role=tab]')),on=ts.filter(function(t){return t.getAttribute('aria-selected')==='true'})[0];
              if(on&&!shown(on)){var n=ts.filter(shown)[0];if(n)pick(n)}
            });
          }
          seg.forEach(function(b){b.addEventListener('click',function(){mode(b.dataset.set)})});
          function reveal(){
            var id=decodeURIComponent(location.hash.slice(1)),el=id&&document.getElementById(id);
            if(!el)return;
            if(doc)for(var h=el;h;h=h.parentElement)if(h.getAttribute&&h.hasAttribute('data-m')&&!shown(h)){mode('all');break}
            for(var p=el;p;p=p.parentElement){
              if(p.getAttribute&&p.getAttribute('role')==='tabpanel')pick(document.getElementById(p.getAttribute('aria-labelledby')));
              if(p.tagName==='DETAILS')p.open=true;
            }
            el.scrollIntoView();
            as.forEach(function(a){if(a.classList.contains('k'))a.classList.toggle('cur',a.getAttribute('href').split('#')[1]===location.hash.slice(1)||decodeURIComponent(a.getAttribute('href').split('#')[1]||'')===id)});
          }
          document.addEventListener('click',function(e){var t=e.target.closest('[role=tab]');if(t)pick(t)});
          document.addEventListener('keydown',function(e){
            var t=e.target.closest&&e.target.closest('[role=tab]');
            if(!t||(e.key!=='ArrowRight'&&e.key!=='ArrowLeft'))return;
            var ts=[].slice.call(t.parentNode.querySelectorAll('[role=tab]')),n=ts[(ts.indexOf(t)+(e.key==='ArrowRight'?1:ts.length-1))%ts.length];
            n.focus();pick(n);
          });
          window.addEventListener('hashchange',reveal);reveal();
        })();
    """.trimIndent()

    /**
     * The pages' one stylesheet. Every colour is a token: the palette is the dark one, and the light one where the
     * reader's system asks for light — a rule sets no colour of its own (the video's letterbox aside).
     */
    val CSS = """
        :root{color-scheme:dark;--bg:#161614;--card:#1F1F1D;--fg:#ECECE8;--ink2:#D2D2CC;--dim:#A6A6A0;--faint:#7E7E78;--line:#2C2C29;--line2:#3B3B37;--code:#252523;--panel:#252523;--chipbg:#2C2C29;--hover:#252523;--onfg:#161614;--chg:#E3A552;--chgbg:#2B2416;--onchg:#1E1505;
          --fail:#E0645B;--failfg:#F2A39C;--failbg:#3B1E1B;--onfail:#1B0C0A;--warn:#D9A040;--warnfg:#F0C678;--warnbg:#3A2C12;--info:#7FB0E8;--infobg:#1B2A3D;--ok:#5DB88F;--okfg:#9AD8BA;--okbg:#1C3328;--logbg:#0E0E0D;--logfg:#E6E6E2;--m0:#C3A8F5;--m0bg:#2B2342;--m1:#7FB0E8;--m1bg:#1B2A3D;--m2:#6CC5C9;--m2bg:#17333A}
        @media(prefers-color-scheme:light){:root{color-scheme:light;--bg:#F4F4F1;--card:#FFFFFF;--fg:#1B1B1A;--ink2:#3A3A37;--dim:#5A5A56;--faint:#8A8A84;--line:#E2E2DD;--line2:#D6D6D0;--code:#F4F4F1;--panel:#ECECE7;--chipbg:#E8E8E3;--hover:#FAFAF8;--onfg:#FFFFFF;--chg:#B5650A;--chgbg:#FBF2E4;--onchg:#FFFFFF;
          --fail:#B3261E;--failfg:#8A1C14;--failbg:#FBE9E7;--onfail:#FFFFFF;--warn:#D08A1A;--warnfg:#7A4A00;--warnbg:#FCEFD6;--info:#1F4E8C;--infobg:#E4EEF9;--ok:#2E7D5B;--okfg:#1F5A3C;--okbg:#E3EFE8;--logbg:#1B1B1A;--logfg:#E6E6E2;--m0:#5A3DA6;--m0bg:#EEE9FA;--m1:#1F4E8C;--m1bg:#E4EEF9;--m2:#136A70;--m2bg:#E0F1F2}}
        *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:14px/1.5 'IBM Plex Sans KR',system-ui,-apple-system,'Apple SD Gothic Neo',sans-serif}
        a{color:inherit}main{max-width:1200px;margin:0 auto;padding:28px 24px 48px;display:flex;flex-direction:column;gap:32px}main.detail{gap:24px}
        .topbar{background:var(--card);border-bottom:1px solid var(--line)}.topbar .inner{max-width:1200px;margin:0 auto;padding:0 24px;display:flex;flex-wrap:wrap;align-items:center;gap:24px;min-height:56px}
        .brand{font-weight:600;font-size:16px}.apps a{padding:6px 12px;border-radius:6px;color:var(--dim);text-decoration:none}.apps a.on{background:var(--fg);color:var(--onfg);font-weight:500}
        .crumbs{display:flex;gap:8px;color:var(--dim);font-size:13px}.crumbs b{color:var(--fg);font-weight:500}.right{margin-left:auto;display:flex;gap:12px;align-items:center;color:var(--dim);font-size:13px}
        h1{margin:0;font-size:26px;font-weight:600;letter-spacing:-.01em}h2{margin:0;font-size:17px;font-weight:600}h3{margin:14px 0 4px;font-size:14px}h4{margin:0 0 4px;font-size:11px;color:var(--faint);font-weight:600;letter-spacing:.04em}
        .kicker,.dim{color:var(--dim);font-size:13px}.mono,.code,code,pre{font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace;font-size:12.5px}
        .chip{display:inline-block;font-size:11px;font-weight:600;letter-spacing:.04em;padding:2px 8px;border-radius:4px;white-space:nowrap}.chip.big{font-size:13px;padding:6px 12px;border-radius:6px}
        .chip.failed{color:var(--failfg);background:var(--failbg)}.chip.changed{color:var(--warnfg);background:var(--warnbg)}.chip.rerecord{color:var(--info);background:var(--infobg)}.chip.passed{color:var(--okfg);background:var(--okbg)}.chip.setup{color:var(--dim);background:var(--chipbg)}
        .sh{display:flex;align-items:baseline;gap:12px;flex-wrap:wrap;margin-bottom:12px}
        .strip i{display:inline-block;width:10px;height:10px;border-radius:2px;background:var(--line2)}.strip{display:inline-flex;gap:3px;vertical-align:middle}.strip.wide i{width:16px;height:14px}.strip i.passed{background:var(--ok)}.strip i.changed{background:var(--warn)}.strip i.failed{background:var(--fail)}.strip i.none,.strip i.skipped{background:var(--line2)}
        .reason{color:var(--failfg)}
.osnote{color:var(--faint);font-size:12.5px}.q{font-weight:600}ol.st li .q{color:var(--fg)}ol.st li.failed .q,ol.st li.skipped .q{color:inherit}
        .owner{display:inline-flex;align-items:center;gap:6px}.avatar{width:20px;height:20px;border-radius:50%;background:var(--dim);color:var(--onfg);font-size:10px;display:inline-flex;align-items:center;justify-content:center;font-weight:600}
        .btns{display:flex;gap:8px;flex-wrap:wrap}.btn{flex:1;text-align:center;padding:7px 10px;border-radius:6px;border:1px solid var(--line2);background:var(--card);color:var(--fg);font-size:13px;text-decoration:none;cursor:pointer;white-space:nowrap}.btn.primary{border-color:var(--fg);background:var(--fg);color:var(--onfg);font-weight:500}
        .dot{display:inline-block;width:8px;height:8px;border-radius:50%;background:var(--line2);flex-shrink:0}.dot.failed{background:var(--fail)}.dot.passed{background:var(--ok)}
        main.detail header{display:flex;flex-direction:column;gap:14px}main.detail header .row{display:flex;align-items:center;gap:12px;flex-wrap:wrap}.desc{margin:0;max-width:760px;color:var(--ink2);line-height:1.7}
        .tabs{display:flex;gap:4px;background:var(--chipbg);padding:3px;border-radius:8px}.tabs a{padding:6px 14px;border-radius:6px;color:var(--dim);font-size:13px;display:flex;align-items:center;gap:6px;text-decoration:none}.tabs a[aria-selected=true]{background:var(--card);color:var(--fg);font-weight:500}
        .cols{display:flex;flex-wrap:wrap;gap:20px;align-items:flex-start}section.steps{flex:1 1 560px;min-width:0;display:flex;flex-direction:column;gap:10px}aside.replay{flex:0 1 380px;min-width:300px;display:flex;flex-direction:column;gap:10px;position:sticky;top:12px}
        section.steps h2,aside.replay h2{font-size:13px;color:var(--dim);letter-spacing:.04em;margin-bottom:4px}section.steps h2 .hint{margin-left:12px;font-weight:400;font-size:12px;letter-spacing:0}
        .flow{display:flex;flex-wrap:wrap;align-items:center;gap:6px;font-size:12.5px}.flow>i{font-style:normal;color:var(--faint)}.flow a{display:inline-flex;align-items:baseline;gap:6px;padding:4px 10px;border-radius:6px;border:1px solid var(--line2);background:var(--card);color:var(--dim);text-decoration:none}.flow a b{font-weight:600}.flow a span{font-size:11.5px;opacity:.75}
        .flow a.passed{background:var(--okbg);border-color:transparent;color:var(--okfg)}.flow a.failed{background:var(--failbg);border-color:var(--fail);color:var(--failfg)}.flow a.skipped{background:transparent;border-style:dashed}.flow a.prep.passed{background:var(--chipbg);color:var(--dim)}.flow a.on{outline:2px solid var(--fg);outline-offset:1px}.flow .chain{flex:0 0 auto;margin-left:auto;padding:4px 12px;font-size:12.5px}
        .chip.chgc{color:var(--chg);background:var(--chgbg)}.flow a.chg{background:var(--chgbg);border-color:color-mix(in srgb,var(--chg) 45%,var(--line));color:var(--chg)}.flow a.chg.failed{background:var(--failbg);border-color:var(--fail);color:var(--failfg)}
        .linked{display:flex;flex-direction:column;gap:0}.secgrid.linked{padding-left:0;gap:0}.secgrid.linked::before{display:none}.secgrid.linked .sec>summary .ord{position:static}
        .conn{position:relative;min-height:34px;margin:0 0 6px 23px;border-left:2px solid var(--line2);display:flex;align-items:center}.conn::after{content:'';position:absolute;left:-6px;bottom:-1px;border:5px solid transparent;border-top:7px solid var(--line2);border-bottom:0}
        .conn span{margin-left:14px;padding:6px 0;font-size:12px;color:var(--faint)}.conn span code{font-size:11.5px}.conn.dashed{border-left-style:dashed}
        .csrc{display:grid;grid-template-columns:auto minmax(0,1fr) auto;align-items:center;gap:6px 12px;padding:12px 14px;border-radius:10px;text-decoration:none;color:var(--ink2);background:var(--chgbg);border:1px solid color-mix(in srgb,var(--chg) 35%,var(--line));box-shadow:inset 3px 0 0 var(--chg)}
        .csrc:hover{border-color:var(--chg)}.csrc .cgt{align-self:start;margin-top:1px}.csm{display:flex;flex-direction:column;gap:3px;min-width:0}.csp{display:flex;align-items:center;gap:7px;flex-wrap:wrap;font-size:13.5px}.csp b{color:var(--fg);font-weight:600}
        .csp .ic.passed{background:none;color:var(--ok)}.css{font-size:13px;color:var(--dim)}.csrc.failed{background:var(--failbg);border-color:var(--fail);box-shadow:inset 3px 0 0 var(--fail)}.csrc.failed .csp,.csrc.failed .csp b{color:var(--failfg)}
        .steps.linked{gap:0}.steps.linked>h2{margin-bottom:10px}.csrc.plain{background:var(--card);border-color:var(--line);box-shadow:none}a.csrc.plain:hover{border-color:var(--line2)}.csrc.plain .cgt{background:var(--chipbg);color:var(--ink2)}.csrc.plain code{font-size:12px}
        .cgo{font-size:12px;color:var(--faint);white-space:nowrap}.csrc:hover .cgo,.ckw:hover .cgo{color:var(--fg)}.csrc:focus-visible,.ckw:focus-visible{outline:2px solid var(--fg);outline-offset:2px}
        .ckb{gap:6px;scroll-margin-top:12px}.ckb>h3{display:flex;align-items:center;flex-wrap:wrap;gap:4px 0}.ckh{margin-left:12px;font-weight:400;letter-spacing:0;color:var(--faint)}.ckr{overflow:hidden}
        .ckw{display:grid;grid-template-columns:18px minmax(0,1fr) auto;gap:10px;align-items:start;padding:10px 12px;text-decoration:none;color:var(--ink2)}.ckw+.ckw{border-top:1px solid color-mix(in srgb,var(--chg) 22%,var(--line))}.ckw:hover{background:color-mix(in srgb,var(--chg) 9%,transparent)}
        .ckm{display:flex;flex-wrap:wrap;gap:2px 12px;min-width:0;font-size:13px}.ckp b{color:var(--fg);font-weight:600}.cks{color:var(--dim)}.ckw .reason{flex-basis:100%;font-size:12.5px;color:var(--failfg)}.ckw.failed .ckp,.ckw.failed .ckp b{color:var(--failfg)}
        @media(max-width:560px){.csrc{grid-template-columns:auto minmax(0,1fr)}.csrc .cgo{grid-column:2}.ckw{grid-template-columns:18px minmax(0,1fr)}.ckw .cgo{grid-column:2}}
        .secgrid{position:relative;display:flex;flex-direction:column;gap:12px;padding-left:36px}.secgrid::before{content:'';position:absolute;left:11px;top:18px;bottom:18px;width:2px;background:var(--line2)}
        .secgrid details.sec{position:relative;min-width:0;container:sec/inline-size;scroll-margin-top:12px}.secgrid details.sec+details.sec{margin:0}.secgrid .sec>summary .ord{position:absolute;left:-36px;top:11px}
        .scols{display:flex;gap:16px;align-items:flex-start}.ssteps{flex:1 1 0;min-width:0;display:flex;flex-direction:column;gap:10px}.scols .player{flex:0 0 240px;padding:10px;gap:8px;position:sticky;top:12px}.scols .caption{font-size:10.5px}.scols .play{width:28px;height:28px}
        .sfrom{margin:0 2px;font-size:12.5px;line-height:1.6;color:var(--dim)}
        @container sec (max-width:519.98px){.secgrid .scols{flex-direction:column;align-items:stretch;gap:10px}.secgrid .ssteps{display:contents}.secgrid .scols .sdesc,.secgrid .scols .sfrom,.secgrid .scols .snote{order:-2}.secgrid .scols .player{order:-1;flex:none;position:static}.secgrid .scols .frame{width:min(100%,240px);align-self:center}
          .secgrid .sec .sinfo{margin-left:0;flex-basis:100%;text-align:left;order:9}}
        .whole{display:flex;align-items:center;gap:12px;flex-wrap:wrap;margin-top:4px}.whole .btn{flex:0 0 auto}
        .step{background:var(--card);border:1px solid var(--line);border-radius:8px;padding:12px 14px;cursor:pointer}.step.on{border-color:var(--fg);box-shadow:0 0 0 1px var(--fg)}.step.skipped{opacity:.55;cursor:default;border-style:dashed;border-color:var(--line2)}.step.failed{border-color:var(--fail);box-shadow:0 0 0 3px var(--failbg)}.step.static{cursor:default}
        .step .line{display:flex;gap:12px}.step .icon{flex-shrink:0;width:22px;height:22px;border-radius:50%;display:inline-flex;align-items:center;justify-content:center;font-size:12px;font-weight:700;background:var(--okbg);color:var(--okfg)}.step.failed .icon{background:var(--fail);color:var(--onfail)}.step.skipped .icon{background:var(--chipbg);color:var(--faint)}
        .step .text{flex:1;min-width:0;display:flex;flex-direction:column;gap:3px}.step .n{color:var(--faint)}.criterion{color:var(--dim)}.step .meta{font-size:12px;color:var(--dim)}.step.failed .meta{color:var(--failfg);font-weight:500}
        .fail{margin-top:12px;padding-left:34px;display:flex;flex-direction:column;gap:12px;cursor:auto}.cols2{display:grid;grid-template-columns:1fr 1fr;gap:12px}.cols2>div{display:flex;flex-direction:column;gap:6px}.cols2 .mono{background:var(--code);border-radius:6px;padding:8px 10px;line-height:1.6}.cols2 .mono.actual{background:var(--failbg)}.miss{color:var(--failfg)}.fail .mono.screen{background:var(--code);border-radius:6px;padding:8px 10px;line-height:1.6}
        .film{display:flex;gap:8px;overflow-x:auto;padding:4px 0}.film figure{margin:0;flex:0 0 72px;display:flex;flex-direction:column;gap:3px;font-size:10px;color:var(--dim);text-align:center}.film img{display:block;width:100%;border-radius:6px;border:1px solid var(--line2)}
        .progress{display:flex;align-items:center;gap:10px;flex-wrap:wrap;font-size:12px}
        details.replaysec{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:12px 16px}details.replaysec summary{cursor:pointer;font-weight:500;font-size:13px}details.replaysec .steps{display:flex;flex-direction:column;gap:10px;margin-top:12px}
        .step.setup{cursor:default;border-style:dashed;border-color:var(--line2)}.step.setup .icon{background:var(--chipbg);color:var(--dim)}
        .step .kind{flex-shrink:0;align-self:flex-start;box-sizing:border-box;min-width:40px;padding:0 6px;height:22px;border-radius:5px;display:inline-flex;align-items:center;justify-content:center;font-size:11.5px;font-weight:600;letter-spacing:.02em;border:1px solid var(--line2);color:var(--ink2)}.step.failed>.line .kind{background:var(--fail);border-color:var(--fail);color:var(--onfail)}.step.skipped .kind{color:var(--faint)}.step.unsure>.line .kind{background:var(--warnbg);border-color:var(--warn);color:var(--warnfg)}.step.unsure .meta{color:var(--warnfg)}.step.setup>.line .kind{border-style:dashed;color:var(--dim)}
        .step{overflow:hidden}.step .chk{margin:12px -14px 0;padding:11px 14px 11px 11px;border-top:1px solid var(--line);border-left:3px solid transparent;background:color-mix(in srgb,var(--okbg) 55%,var(--card))}.step .chk+.chk{margin-top:0}.step .chk:last-child{margin-bottom:-12px}.step .chk .kind{background:var(--ok);border-color:var(--ok);color:var(--onfg)}
        .step .sub[data-step]{cursor:pointer}.step .chk:has(.sub.on){background:var(--okbg);border-left-color:var(--ok)}.step>.line:has(.kind)+details.events,.step .chk details.events{margin-left:52px}
        .evbox{position:absolute;box-sizing:border-box;border:3px solid #12C27A;border-radius:4px;pointer-events:none;box-shadow:0 0 0 9999px rgba(0,0,0,.5)}.evbox b{position:absolute;left:-3px;bottom:100%;white-space:nowrap;background:#12C27A;color:#04130C;font:600 11.5px/1.6 'IBM Plex Mono',ui-monospace,Menlo,monospace;padding:0 7px;border-radius:4px 4px 0 0}.evbox.r b{left:auto;right:-3px}.evbox.low b{bottom:auto;top:100%;border-radius:0 0 4px 4px}
        .caption.held{margin-top:-8px;color:var(--okfg)}.caption.held:empty{display:none}
        .sub .meta .ev{display:inline-block;font:inherit;line-height:1.5;color:var(--dim);background:none;border:1px solid var(--line2);border-radius:10px;padding:0 8px;margin:2px 6px 0 0;white-space:nowrap}.sub .meta button.ev{cursor:pointer}.sub .meta button.ev:hover{color:var(--fg)}.sub .meta button.ev.on{border-color:var(--ok);color:var(--okfg);background:var(--okbg)}.sub .meta span.ev{border-style:dashed}
        .step>.line .meta .ev{display:inline-block;font:inherit;line-height:1.5;color:var(--dim);background:none;border:1px solid var(--line2);border-radius:10px;padding:0 8px;margin:4px 6px 0 0;white-space:nowrap}.step>.line .meta button.ev{cursor:pointer}.step>.line .meta button.ev:hover{color:var(--fg)}.step>.line .meta button.ev.on{border-color:var(--ok);color:var(--okfg);background:var(--okbg)}.step>.line .meta span.ev{border-style:dashed}
        .ev.why::before{content:attr(data-k) ' ';color:var(--faint);font-size:11px;margin-right:2px}
        details.events{margin:8px 0 0 34px;cursor:auto}details.events summary{cursor:pointer;overflow-wrap:anywhere;font-size:12px;color:var(--dim);list-style:none;display:flex;gap:8px;align-items:baseline;font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace}details.events summary::-webkit-details-marker{display:none}details.events summary .k{color:var(--faint);flex-shrink:0}details.events summary .k::before{content:'▸ '}details.events[open] summary .k::before{content:'▾ '}
        .evlist{margin-top:6px;background:var(--code);border-radius:6px;padding:8px 10px;display:flex;flex-direction:column;gap:3px}.ev{display:flex;gap:10px;align-items:baseline;font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace;font-size:11.5px;line-height:1.5}.ev .at{color:var(--faint);min-width:44px;text-align:right;flex-shrink:0}.ev b{font-weight:500;flex-shrink:0}.ev b.auto{color:var(--faint);font-weight:400}.ev .params{color:var(--dim);overflow-wrap:anywhere}.ev .params .ga{color:var(--faint)}
        pre.log{margin:0;background:var(--logbg);color:var(--logfg);padding:10px 12px;border-radius:6px;font-size:11.5px;line-height:1.5;overflow:auto;max-height:260px;white-space:pre-wrap}
        .actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.actions code{background:var(--code);padding:6px 10px;border-radius:6px}.actions .btn{flex:0 0 auto}
        .player{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:14px;display:flex;flex-direction:column;gap:12px}.frame{position:relative;width:100%;aspect-ratio:9/16;max-height:560px;border-radius:10px;background:var(--chipbg);border:1px solid var(--line2);overflow:hidden;display:flex;align-items:center;justify-content:center}
        .frame video,.frame img{width:100%;height:100%;object-fit:contain;background:#000}.caption{margin-top:-4px;color:var(--dim);font-family:'IBM Plex Mono',monospace;font-size:11px;line-height:1.5;overflow-wrap:anywhere}
        .controls{display:flex;align-items:center;gap:10px}.play{width:32px;height:32px;border-radius:50%;border:0;background:var(--fg);color:var(--onfg);cursor:pointer;font-size:11px;flex-shrink:0}
        .segments{flex:1;display:flex;gap:3px}.segments i{flex:1;height:8px;border-radius:4px;background:var(--line2);cursor:pointer;min-width:6px}.segments i.passed{background:var(--ok)}.segments i.failed{background:var(--fail)}.segments i.skipped{cursor:default}.segments i.on{outline:2px solid var(--fg);outline-offset:1px}
        .time{font-family:'IBM Plex Mono',monospace;font-size:12px;color:var(--dim)}
        details.sec{background:var(--panel);border:1px solid var(--line2);border-radius:12px;padding:2px 12px}details.sec+details.sec{margin-top:4px}details.sec.failed{border-color:var(--fail)}details.sec.prep{background:transparent;border-style:dashed}
        details.sec>summary{cursor:pointer;list-style:none;display:flex;align-items:center;gap:10px;flex-wrap:wrap;padding:10px 0}details.sec>summary::-webkit-details-marker{display:none}
        details.sec>summary::after{content:'▸';color:var(--dim);font-size:13px;width:12px;flex-shrink:0}details.sec[open]>summary::after{content:'▾'}
        .sec .ord{flex-shrink:0;width:24px;height:24px;border-radius:50%;background:var(--fg);color:var(--onfg);font-size:12px;font-weight:600;display:inline-flex;align-items:center;justify-content:center}.sec.prep .ord{background:var(--line2);color:var(--dim)}.sec.skipped .ord{background:var(--line2);color:var(--dim)}.sec.failed:not(.prep) .ord{background:var(--fail)}
        .sec .stitle{font-weight:600;font-size:15px}.sec.skipped .stitle,.sec.prep .stitle{color:var(--dim)}.sec .sinfo{margin-left:auto;font-size:12px;color:var(--dim);text-align:right}
        .sec .sbody{display:flex;flex-direction:column;gap:10px;padding:0 0 10px}.sec .sdesc{margin:0 2px;color:var(--ink2);font-size:13.5px;line-height:1.6}
        .sec .snote{font-size:12.5px;line-height:1.6;color:var(--dim);margin:0 2px}
        footer{max-width:1200px;margin:0 auto;padding:0 24px 24px;font-size:12px}
        .gate{display:flex;flex-direction:column;gap:10px;background:var(--card);border:1px solid var(--line);border-radius:12px;padding:18px 20px}.gate .grow{display:flex;align-items:center;gap:14px;flex-wrap:wrap}.gate h1{font-size:30px}.gate.failed h1{color:var(--fail)}.gate.passed h1{color:var(--ok)}.gate .chips{display:flex;gap:8px;flex-wrap:wrap}
        .gsum{color:var(--dim);font-size:13px}.gcells{display:flex;flex-wrap:wrap;gap:4px 9px}.gcells i{height:16px}
        .cells{display:inline-flex;flex-wrap:wrap;gap:3px 5px;vertical-align:middle}.cells span{display:inline-flex;gap:1px}.cells i{display:block;width:8px;height:13px;border-radius:2px;background:var(--line2)}.cells i.passed{background:var(--ok)}.cells i.failed{background:var(--fail)}
        .ic{flex-shrink:0;width:18px;height:18px;border-radius:50%;display:inline-flex;align-items:center;justify-content:center;font-size:11px;font-weight:700;font-style:normal;background:var(--okbg);color:var(--okfg)}.ic.failed{background:var(--fail);color:var(--onfail)}.ic.skipped{background:var(--chipbg);color:var(--faint)}.ic.unsure{background:var(--warnbg);color:var(--warnfg)}.chip.unsure{color:var(--warnfg);background:var(--warnbg)}
        .fix{display:flex;flex-direction:column;gap:10px}.fx{display:grid;grid-template-columns:18px minmax(0,1fr);gap:10px;background:var(--card);border:1px solid var(--line);border-radius:8px;padding:10px 14px}.fx a{color:inherit;text-decoration:none}.fx a:hover{text-decoration:underline}.fx .mono{margin-top:4px}.fxw{font-size:12.5px;color:var(--warnfg)}.strip i.unsure,.segments i.unsure{background:var(--warn)}
        code.e{background:var(--code);padding:1px 6px;border-radius:4px;font-size:12px;overflow-wrap:anywhere}.bad{color:var(--failfg);font-weight:600}.note{font-size:13px}
        .todo{background:var(--card);border:1px solid var(--line);border-radius:10px;overflow:hidden}.frow{display:grid;grid-template-columns:52px minmax(0,1fr) auto;gap:14px;padding:12px 16px;border-top:1px solid var(--line);align-items:start}.frow:first-child{border-top:0}
        .frow .shot{display:block;width:52px;border-radius:6px;overflow:hidden;border:1px solid var(--line2);background:var(--chipbg)}.frow .shot img{display:block;width:100%}.frow .shot.empty{aspect-ratio:9/19}.frow .shot.none{border:0;background:none}
        .frow .body{display:flex;flex-direction:column;gap:4px;min-width:0}.frow .mono{overflow-wrap:anywhere}.path{display:flex;align-items:center;gap:6px;flex-wrap:wrap;color:var(--dim);font-size:13px}.path a{text-decoration:none}.path a:hover{text-decoration:underline}.path .title{color:var(--fg);font-weight:600;font-size:14.5px}
        .frow .side{display:flex;flex-direction:column;align-items:flex-end;gap:3px;font-size:12.5px;color:var(--dim);text-align:right}
        .tools{margin-left:auto;display:flex;gap:8px;align-items:center}.tools input,.snav input{font:inherit;font-size:13px;padding:6px 10px;border:1px solid var(--line2);border-radius:6px;background:var(--card);color:var(--fg);width:220px;max-width:100%}
        .tog{font:inherit;font-size:13px;padding:5px 12px;border-radius:14px;border:1px solid var(--line2);background:var(--card);color:var(--dim);cursor:pointer}.tog[aria-pressed=true]{background:var(--fg);border-color:var(--fg);color:var(--onfg)}
        .tw{overflow-x:auto;background:var(--card);border:1px solid var(--line);border-radius:10px}table.scr{border-collapse:collapse;width:100%;font-size:13px}table.scr th{font-size:11px;font-weight:600;letter-spacing:.04em;color:var(--faint);text-align:left;padding:8px 14px;white-space:nowrap}table.scr td{padding:9px 14px;border-top:1px solid var(--line);vertical-align:top}
        table.scr .r{text-align:right;white-space:nowrap;font-variant-numeric:tabular-nums}tbody.g[hidden]{display:none}tr.srow{cursor:pointer}tr.srow:hover td{background:var(--hover)}tr.srow td:first-child{white-space:nowrap;font-weight:600}tr.srow a{text-decoration:none}tr.srow a:hover{text-decoration:underline}
        tr.srow td:first-child::before{content:'▸';color:var(--faint);font-size:11px;display:inline-block;width:16px}tbody.g.open tr.srow td:first-child::before,tbody.g.hit tr.srow td:first-child::before{content:'▾'}
        tr.sub{display:none}tbody.g.open tr.sub,tbody.g.hit tr.sub{display:table-row}tr.sub td{background:var(--bg)}tr.sub td:first-child{padding-left:30px}tr.sub td:first-child .dot{margin-right:8px}tr.sub a{text-decoration:none}tr.sub a:hover{text-decoration:underline}
        tbody.g.some tr.sub.m{display:table-row}tbody.g.some tr.sub:not(.m){display:none}tbody.g.some tr.srow td:first-child::before{content:'▾'}
        .onlyfail tbody.g:not(.failed){display:none}.onlyfail tbody.g.failed tr.sub{display:none}.onlyfail tbody.g.failed tr.sub.failed{display:table-row}.onlyfail tbody.g.some tr.sub:not(.m){display:none}
        .evs{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 6px;min-width:0}.evs[hidden]{display:none}.cl+.evs{margin-top:7px;padding-left:26px}.fb .evs{margin-top:4px}.fnd .evid:not(.on){display:none}
        .evk{font-size:11.5px;line-height:17px;color:var(--faint);white-space:nowrap}
        .evid{font-family:'IBM Plex Mono',ui-monospace,Menlo,monospace;font-size:11.5px;line-height:17px;padding:0 6px;border-radius:4px;background:var(--chipbg);color:var(--ink2);text-decoration:none;white-space:nowrap;font-variant-numeric:tabular-nums}
        .evid:hover{box-shadow:inset 0 0 0 1px var(--dim);color:var(--fg)}.evid.on{background:var(--infobg);color:var(--info);box-shadow:inset 0 0 0 1px var(--info);font-weight:500}
        .cl{display:flex;flex-direction:column;gap:5px}.cl>span{display:grid;grid-template-columns:18px minmax(0,1fr);gap:8px}.cl b{font-weight:600}.cl .failed b{color:var(--failfg)}.cl .skipped{color:var(--dim)}
        main.screen{display:grid;grid-template-columns:220px minmax(0,1fr);gap:28px;align-items:start}.snav{position:sticky;top:12px;max-height:calc(100vh - 24px);overflow:auto;display:flex;flex-direction:column;gap:2px}.snav input{width:100%;margin-bottom:8px}
        .snav a{display:flex;align-items:center;gap:8px;padding:5px 8px;border-radius:6px;text-decoration:none;font-size:13.5px}.snav a[hidden]{display:none}.snav a.on{background:var(--card);box-shadow:inset 0 0 0 1px var(--line2);font-weight:500}.snav .nm{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.snav .c{font-size:12px;color:var(--faint);font-variant-numeric:tabular-nums}
        .doc{min-width:0;max-width:860px;display:flex;flex-direction:column;gap:22px}.shead{display:flex;gap:18px;align-items:flex-start;padding-bottom:18px;border-bottom:1px solid var(--line2)}.shead img{width:96px;border-radius:10px;border:1px solid var(--line2);flex-shrink:0}.shead .b{display:flex;flex-direction:column;gap:6px;min-width:0}
        .eyebrow{font-size:11px;font-weight:600;letter-spacing:.06em;color:var(--faint)}.ents{display:flex;flex-direction:column;gap:3px}.entry{display:inline-flex;flex-wrap:wrap;align-items:center;gap:4px 10px;font-size:12.5px;color:var(--dim)}
        .blk{display:flex;flex-direction:column;gap:8px;min-width:0}.blk>h3{margin:0;font-size:12px;font-weight:600;letter-spacing:.05em;color:var(--faint)}.blk>h3 .hn{font-weight:400;letter-spacing:0;margin-left:8px}.blk>h3 code{letter-spacing:0;font-weight:400}
        .ways{border:1px solid var(--line);border-radius:10px;font-size:13px;color:var(--dim)}.in{display:grid;grid-template-columns:18px minmax(0,280px) minmax(0,1fr);gap:4px 10px;align-items:start;padding:8px 14px;border-top:1px solid var(--line)}.in:first-child{border-top:0}
        .in .ip{color:var(--faint);min-width:0;text-decoration:none}.in a.ip:hover{text-decoration:underline}.in .it{min-width:0}.in.failed{color:var(--fg)}.in.failed .ip{color:var(--failfg);font-weight:600}.in .more{margin-left:8px;font-size:12px;color:var(--faint)}
        .ways .ic.passed{background:none;color:var(--ok)}.ic.none{background:none;color:var(--faint)}.st2{color:var(--faint);margin-left:8px}
        .mn{font-weight:500;text-decoration:underline;text-decoration-color:var(--line2);text-underline-offset:3px;white-space:nowrap}a.mn:hover{text-decoration-color:var(--fg)}.mn.here{text-decoration:none;font-weight:600}
        .to{display:inline-block;margin-left:8px;font-size:12px;font-weight:400;color:var(--dim);background:var(--chipbg);border-radius:4px;padding:1px 7px;white-space:nowrap}code.dl{margin-left:6px;color:var(--dim)}
        .fl{border-top:1px solid var(--line2);border-bottom:1px solid var(--line2)}details.ft{border-top:1px solid var(--line);scroll-margin-top:12px}details.ft:first-child{border-top:0}
        details.ft>summary{cursor:pointer;list-style:none}details.ft>summary::-webkit-details-marker{display:none}
        details.ft>summary{display:grid;grid-template-columns:18px 160px minmax(0,1fr) auto;gap:6px 12px;align-items:start;padding:10px 0}.fn{font-size:14.5px;font-weight:600;min-width:0}.ft.failed .fn{color:var(--failfg)}
        .fs{color:var(--ink2);max-width:64ch;min-width:0}.fs.titles{color:var(--dim)}.fs.titles .failed{color:var(--failfg);font-weight:600}.fs.titles .skipped{color:var(--faint)}.fs .chip{margin-left:8px}
        .fb{padding:0 0 12px 30px;display:flex;flex-direction:column;gap:2px}.fb>ol.st{margin-left:0}.fb p.reason,.fb p.dim{margin:0 0 4px}.fm{font-size:12px;color:var(--faint);margin-top:4px}
        .spd{margin:0 0 4px;color:var(--ink2);max-width:70ch;line-height:1.65}.prep{margin:0 0 4px;font-size:12.5px;color:var(--faint);border-left:2px dashed var(--line2);padding-left:10px}
        .ft.skipped .fn,.ft.skipped .fs{color:var(--dim)}.ckn{font-size:12px;color:var(--faint);white-space:nowrap}.ckn::after{content:' ▸'}details[open]>summary>.ckn::after{content:' ▾'}
        ol.st{margin:4px 0 10px 28px;padding:10px 12px 10px 34px;background:var(--panel);border-radius:8px;font-size:13px;color:var(--dim);display:flex;flex-direction:column;gap:3px}ol.st li.v{color:var(--fg);font-weight:500}ol.st li.failed{color:var(--failfg)}ol.st li.skipped{color:var(--faint)}ol.st li.unsure{color:var(--warnfg)}ol.st .why.unsure{background:var(--warnbg)}
        ol.st .why{display:inline-block;font-weight:400;font-size:12.5px;background:var(--failbg);border-radius:4px;padding:2px 8px;margin-top:2px}
        .grp{border-top:1px solid var(--line);padding:10px 0 12px;display:flex;flex-direction:column;gap:6px;min-width:0;scroll-margin-top:12px}.grp:first-child{border-top:0}
        .gh{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 12px}.gh .ic{align-self:center}.gh .gt{font-size:13px;color:var(--dim)}.grp.failed>.gh .fn{color:var(--failfg)}
        .no{display:inline-block;min-width:19px;height:19px;line-height:19px;margin-right:8px;padding:0 5px;border-radius:10px;background:var(--chipbg);color:var(--ink2);font-size:11.5px;font-weight:600;text-align:center;font-variant-numeric:tabular-nums;vertical-align:1px}
        .ft.failed .no{background:var(--failbg);color:var(--failfg)}.ft.skipped .no{color:var(--faint)}
        .grp>.spd,.grp>.prep,.grp>p,.grp>.fl,.grp>.fm{margin-left:30px}.grp>.fl{border-top-color:var(--line);border-bottom:0}.grp>.fm{margin-top:0}
        .snav .kids{display:flex;flex-direction:column;gap:1px;margin:0 0 6px 11px;padding-left:10px;border-left:1px solid var(--line2)}
        .snav a.k{font-size:13px;color:var(--ink2);padding:4px 8px}.snav a.k .dot{width:6px;height:6px;margin-right:6px}.snav a.k.open .nm::before{content:'↳ ';color:var(--faint)}
        .snav a.k.cur{background:var(--card);box-shadow:inset 0 0 0 1px var(--line2);color:var(--fg)}
        .snav .tg{display:flex;flex-direction:column;gap:1px;margin:3px 0;padding:3px 0;border-top:1px dashed var(--line2);border-bottom:1px dashed var(--line2)}
        .snav .tgl{font-size:10.5px;font-weight:600;letter-spacing:.06em;color:var(--faint);padding:2px 8px 0}
        .part{display:flex;flex-direction:column;gap:14px;min-width:0;scroll-margin-top:12px;background:var(--card);border:1px solid var(--line2);border-radius:12px;padding:0 16px 14px}
        .part .part{background:var(--bg)}.part .ways{background:var(--bg)}.part .part .ways{background:var(--card)}
        .part .fl{border-top:0;border-bottom:0}.part>.blk:last-child>.fl{margin-bottom:-8px}.part>.blk>h3+.fl{margin-top:-6px}.part>.ph+.blk>.fl:first-child{margin-top:-10px}
        .ph{display:flex;flex-wrap:wrap;align-items:center;gap:6px 12px;margin:0 -16px;padding:11px 16px;background:var(--panel);border-bottom:1px solid var(--line2);border-radius:11px 11px 0 0}
        .ph h2{margin:0;font-size:17px;font-weight:600;letter-spacing:-.005em}.ph .dim{margin-left:auto;font-size:13px}
        .pk{font-size:10.5px;font-weight:600;letter-spacing:.06em;color:var(--onfg);background:var(--dim);border-radius:4px;padding:0 6px;line-height:18px}
        .tabrow{display:flex;gap:2px;border-bottom:1px solid var(--line2);overflow-x:auto}.tabpart>.tabrow{margin:-14px -16px 0;padding:0 6px}
        .tabrow button{font:inherit;font-size:14.5px;background:none;border:0;border-bottom:2px solid transparent;margin-bottom:-1px;color:var(--dim);padding:10px 16px 9px;cursor:pointer;display:flex;align-items:baseline;gap:8px;white-space:nowrap}
        .tabrow button:hover{color:var(--fg)}.tabrow button[aria-selected=true]{color:var(--fg);font-weight:600;border-bottom-color:var(--fg)}
        .tabrow .tc{font-size:12px;font-weight:400;color:var(--faint);font-variant-numeric:tabular-nums}.tabrow button.failed .tc{color:var(--failfg);font-weight:600}
        .tabrow button:focus-visible,.oc:focus-visible{outline:2px solid var(--info);outline-offset:2px}
        [role=tabpanel]{display:flex;flex-direction:column;gap:18px;padding-top:4px;min-width:0;scroll-margin-top:12px}[role=tabpanel][hidden]{display:none}
        .tphead{display:flex;flex-wrap:wrap;align-items:baseline;gap:6px 12px;font-size:13px}.tphead b{font-size:15px}
        .opens{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:10px}
        .oc{display:grid;grid-template-columns:18px minmax(0,1fr) auto;gap:2px 8px;align-items:baseline;padding:12px 14px;border:1px solid var(--line);border-radius:10px;text-decoration:none;background:var(--card)}
        .oc:hover{border-color:var(--line2)}.oc b{font-size:14.5px;font-weight:600}.oc .ic{align-self:center}.oc .c{font-size:12px;color:var(--faint);font-variant-numeric:tabular-nums}
        .oc .oh,.oc .on{grid-column:2/-1;font-size:12.5px;color:var(--dim)}.oc .on{color:var(--faint)}
        .sub2{color:var(--faint);margin-right:6px}
        .modeline{display:flex;flex-wrap:wrap;align-items:center;gap:8px 14px;font-size:13.5px;color:var(--ink2);margin-top:4px}
        .seg{display:inline-flex;gap:3px;background:var(--chipbg);padding:3px;border-radius:8px}.seg button{font:inherit;font-size:13px;border:0;background:none;color:var(--dim);padding:5px 14px;border-radius:6px;cursor:pointer}
        .seg button[aria-pressed=true]{background:var(--card);color:var(--fg);font-weight:600;box-shadow:0 0 0 1px var(--line2)}.seg button:focus-visible{outline:2px solid var(--info);outline-offset:2px}
        .mc{display:inline-block;font-style:normal;font-size:11px;font-weight:600;line-height:17px;padding:0 7px;border-radius:4px;white-space:nowrap;margin-right:8px;vertical-align:1px}
        .mc.m0,.sum.m0{color:var(--m0);background:var(--m0bg)}.mc.m1,.sum.m1{color:var(--m1);background:var(--m1bg)}.mc.m2,.sum.m2{color:var(--m2);background:var(--m2bg)}.mc.m3,.sum.m3{color:var(--warnfg);background:var(--warnbg)}
        .sums{display:flex;flex-wrap:wrap;gap:6px}.sum{font-size:12.5px;padding:3px 10px;border-radius:6px;background:var(--chipbg);color:var(--ink2);white-space:nowrap}.sum b{font-weight:600;font-variant-numeric:tabular-nums}
        .ran{display:block;margin-top:2px;font-size:12.5px;color:var(--faint)}.ran .bad{font-weight:500}.ran .off{color:var(--dim)}.grp>.ran{margin-left:30px}
        .doc:not([data-mode=all]) .ran .sep{display:none}.rl{font-weight:400;color:var(--faint)}
        .run{display:flex;flex-direction:column;gap:2px;min-width:0}.run+.run{margin-top:10px}.rv{font-size:12px;color:var(--faint)}
        .doc[data-mode=all] details.ft.cont{border-top:0}.doc[data-mode=all] details.ft.cont>summary{padding-top:0}.doc[data-mode=all] details.ft.cont .fn{visibility:hidden}
        .doc[data-mode=all] details.ft.lead>summary{padding-bottom:5px}
        .gb+.gb{border-top:1px solid var(--line2)}.doc:not([data-mode=all]) .gb[data-m]:first-child+.gb{border-top:0}
        .gl{display:flex;align-items:center;gap:8px;padding-top:12px;font-size:11.5px;font-weight:600;letter-spacing:.04em;color:var(--faint)}.gl .mc{margin-right:0}.gl .gn{font-weight:400;letter-spacing:0}
        .gl+details.ft,.gl+.grp{border-top:0}
        .flw{display:inline-flex;flex-wrap:wrap;align-items:center;gap:4px 8px;vertical-align:middle}.fla{font-weight:600;color:var(--fg)}.fla.skipped{font-weight:400;color:var(--faint)}.fla.failed{color:var(--failfg)}
        .flr{font-style:normal;color:var(--faint)}.flm{display:inline-flex;align-items:center;gap:5px;font-size:12.5px;line-height:21px;padding:0 9px;border-radius:999px;background:var(--chipbg);color:var(--dim);white-space:nowrap}.flm b{font-weight:600;color:var(--fg)}
        .flm.failed{background:var(--fail);color:var(--onfail)}.flm.failed b{color:inherit}
        .awy{display:grid;grid-template-columns:18px 160px minmax(0,1fr);gap:6px 12px;align-items:start;padding:10px 0;border-top:1px solid var(--line)}.awy:first-child{border-top:0}.awy>.flm{grid-column:2;justify-self:start}
        .awl{grid-column:3;display:flex;flex-direction:column;gap:5px;font-size:13.5px;color:var(--ink2);min-width:0}.awl>span{display:flex;align-items:center;gap:8px}.awl a{color:inherit;text-underline-offset:3px}.awl .failed,.awl .failed a{color:var(--failfg)}
        .cgt{display:inline-block;font-size:11px;font-weight:700;letter-spacing:.03em;line-height:19px;padding:0 8px;border-radius:4px;background:var(--chg);color:var(--onchg)}
        .blk.chg>.ways,.part .blk.chg>.ways,.part .part .blk.chg>.ways{background:var(--chgbg);border-color:color-mix(in srgb,var(--chg) 35%,var(--line));box-shadow:inset 3px 0 0 var(--chg)}
        .blk.chg .in{grid-template-columns:18px 149px minmax(0,1fr);color:var(--ink2);border-top-color:color-mix(in srgb,var(--chg) 22%,var(--line))}.blk.chg .it .mn.here{font-weight:inherit;color:inherit}.cgv{display:inline-block;margin-left:8px;font-size:12px;color:var(--faint)}.blk.chg .in .ip{color:var(--ink2)}.blk.chg .in .ip b{color:var(--fg);font-weight:600}.blk.chg .in.failed .ip,.blk.chg .in.failed .ip b{color:var(--failfg)}
        .legend{font-size:12.5px;color:var(--faint);max-width:72ch}.legend .mc{margin:0 4px 0 0}
        .ph .mc,.tabrow .mc,.tphead .mc,.gh .mc{margin-right:0}.in .ip .mc{margin-right:6px}
        .doc[data-mode="0"] [data-m]:not([data-m="0"]),.doc[data-mode="1"] [data-m]:not([data-m="1"]),.doc[data-mode="2"] [data-m]:not([data-m="2"]),.doc[data-mode="3"] [data-m]:not([data-m="3"]){display:none!important}
        .dw{overflow-x:auto;border:1px solid var(--line2);border-radius:10px;background:var(--card)}table.diff{border-collapse:collapse;width:100%;min-width:560px;font-size:13px}
        .diff th{text-align:left;padding:8px 14px;background:var(--panel);border-bottom:1px solid var(--line2);font-size:11.5px;font-weight:600;color:var(--dim);white-space:nowrap}.diff th .mc{margin:0}
        .diff td{padding:9px 14px;border-top:1px solid var(--line);vertical-align:top;color:var(--ink2)}.diff tr:first-child td{border-top:0}.diff td:first-child{width:26%}
        .diff .pl{display:block;font-size:11.5px;color:var(--faint)}.diff .dn{font-weight:600;color:var(--fg);text-decoration:none}.diff .dn:hover{text-decoration:underline}
        .diff .dl{display:grid;grid-template-columns:18px minmax(0,1fr);gap:8px;align-items:start}.diff .dl+.dl{margin-top:6px}.diff .dk{font-size:12px;color:var(--faint);white-space:nowrap}.diff .no0{color:var(--faint)}
        .doc[data-mode="0"] .diff td.dc:not(.dc0),.doc[data-mode="1"] .diff td.dc:not(.dc1),.doc[data-mode="2"] .diff td.dc:not(.dc2),.doc[data-mode="3"] .diff td.dc:not(.dc3){opacity:.4}
        .dnote{margin:0;font-size:13px;color:var(--dim)}
        .mdf{min-width:0}.mdf>summary{display:inline-flex;align-items:baseline;gap:8px;cursor:pointer;list-style:none;padding:2px 0}.mdf>summary::-webkit-details-marker{display:none}
        .mdf>summary h3{margin:0;font-size:12px;font-weight:600;letter-spacing:.05em;color:var(--faint)}.mdf>summary .hn{font-size:12px;color:var(--faint)}.mdf>summary:hover h3,.mdf>summary:hover .hn{color:var(--ink2)}
        .mdf>summary::after{content:"›";color:var(--faint);transition:transform .12s}.mdf[open]>summary::after{transform:rotate(90deg)}.mdf>summary:focus-visible{outline:2px solid var(--info);outline-offset:3px;border-radius:3px}
        .mdf>.dw{margin-top:8px;border:0;border-left:2px solid var(--line2);border-radius:0;background:none}.mdf .diff th{background:none;padding:4px 14px 6px}.mdf .diff td{padding:7px 14px}.mdf>.dnote{margin:8px 0 0 16px;font-size:12.5px}
        @media(max-width:900px){aside.replay{position:static}main.screen{grid-template-columns:minmax(0,1fr)}.snav{position:static;max-height:none}.frow{grid-template-columns:52px minmax(0,1fr)}.frow .side{grid-column:2;align-items:flex-start;text-align:left}.tools{margin-left:0}}
        @media(max-width:640px){main{padding:20px 16px 40px}.secgrid{padding-left:0}.secgrid::before{display:none}.secgrid .sec>summary .ord{position:static}.cols2{grid-template-columns:1fr}.in,.blk.chg .in{grid-template-columns:18px minmax(0,1fr)}.in .it{grid-column:2}
          details.ft>summary{grid-template-columns:18px minmax(0,1fr) auto}details.ft>summary>.fs{grid-column:2/-1;grid-row:2}.awy{grid-template-columns:18px minmax(0,1fr)}.awl{grid-column:2}.fb{padding-left:0}ol.st{margin-left:0}.grp>.spd,.grp>.prep,.grp>p,.grp>.fl,.grp>.fm{margin-left:0}
          .part{padding:0 12px 12px}.ph{margin:0 -12px;padding:10px 12px}.tabpart>.tabrow{margin:-14px -12px 0;padding:0 2px}}
    """.trimIndent()
}
