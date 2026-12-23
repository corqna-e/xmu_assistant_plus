// 厦大教评助手 v4.7 - 批量自动评价
// 新增: 界面美化、连接修复、高级配色
(function () {
  'use strict';
  console.log('[XMU] v4.7 启动');

  if (window.__xmuEvalPluginLoaded) {
    try {
      // 原生覆盖界面（App）：不再弹 HTML 面板，只刷新数据与状态。
      if (window.__xmuNativeEval) {
        if (window.__xmuEvalNativeRefresh) window.__xmuEvalNativeRefresh();
        return;
      }
      if (window.__xmuEvalShowPanel) window.__xmuEvalShowPanel();
    } catch (e) {}
    return;
  }
  window.__xmuEvalPluginLoaded = true;
  window._xmu_loaded = true;

  // Chrome 扩展 chrome.storage / runtime 的本地等价实现：设置只存于教评站点 localStorage。
  function evalStorageGet(keys) {
    var out = {};
    try {
      for (var i = 0; i < keys.length; i++) {
        var raw = window.localStorage.getItem('xmu_eval_' + keys[i]);
        if (raw !== null) out[keys[i]] = JSON.parse(raw);
      }
    } catch (e) {}
    return out;
  }
  function evalStorageSet(obj) {
    try {
      for (var k in obj) {
        if (Object.prototype.hasOwnProperty.call(obj, k)) {
          window.localStorage.setItem('xmu_eval_' + k, JSON.stringify(obj[k]));
        }
      }
    } catch (e) {}
  }
  const chrome = {
    storage: { local: {
      get: function (keys) { return Promise.resolve(evalStorageGet(keys)); },
      set: function (obj) { evalStorageSet(obj); }
    } },
    runtime: { sendMessage: function () {}, onMessage: { addListener: function () {} } }
  };

  // ==================== 默认配置 ====================
  const DEFAULT_SCORES = [10, 10, 6, 6, 6, 6, 5, 6, 5, 5, 6, 6, 7, 6, 6];
  const MAX_SCORES = [10, 10, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 8, 6, 6];
  const DEFAULT_T16 = '教学认真，收获很大。';
  const DEFAULT_T17 = '无';
  // 旧默认值：仅用于把浏览器里存过的旧默认配置迁移到新默认，用户改过的自定义值保持不动。
  const LEGACY_DEFAULT_SCORES = [10, 10, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 7, 6, 6];
  const LEGACY_T16 = '教学认真负责，讲解清晰易懂，课堂气氛活跃，收获很大。';
  const LEGACY_T17 = '暂无建议，继续保持。';
  const SCORE_TITLES = [
    "教师政治方向正确，坚持正确价值导向",
    "教师师德师风良好，爱岗敬业",
    "教学准备充分，教案完整",
    "教学内容充实，信息量适当",
    "重点突出，难点讲解清晰",
    "教学方法得当，手段多样",
    "课堂互动良好，气氛活跃",
    "语言清晰流畅，板书规范",
    "教学进度合理，时间把控好",
    "因材施教，注重启发思维",
    "教书育人，关心学生发展",
    "作业批改认真，辅导答疑耐心",
    "课程目标达成度高，教学效果好",
    "学习收获大，能力有提升",
    "对教师教学的总体评价"
  ];

  const CFG = {
    scores: [...DEFAULT_SCORES],
    max: MAX_SCORES,
    t16: DEFAULT_T16,
    t17: DEFAULT_T17,
    mode: 'auto',
    delay: {
      beforeFill: 200,
      afterFill: 200,
      beforeSubmit: 200,
      afterSubmit: 200,
      betweenCourses: 100
    }
  };

  // 运行状态
  let isRunning = false;
  let shouldStop = false;
  let coursesData = [];
  let selectedIds = [];
  let popupIsOpen = false;
  let userClosedPanel = false; // 用户手动关闭面板后设为true，阻止自动重开
  let logs = [];
  let evaluatedCount = 0;
  let endedCount = 0;
  // 原生覆盖界面状态：课程勾选按完整课程名保存，列表变化时保持勾选。
  let nativeSelected = null;
  let nativeKnownNames = null;
  let nativeProgress = { current: 0, total: 0, name: '' };
  let nativeTasks = [];

  // ==================== 样式 ====================
  const CSS = `
    :root {--xmu-blue:#003087;--xmu-light:#f0f7ff;--text-main:#1f2937;--text-sub:#6b7280;--bg-hover:#f3f4f6;--border:#e5e7eb;--success:#10b981;--danger:#ef4444}
    #xmu-panel{position:fixed;top:50px;right:20px;width:320px;background:#fff;border-radius:10px;box-shadow:0 8px 30px rgba(0,0,0,0.15);z-index:2147483647;font:12px system-ui,-apple-system,sans-serif;color:var(--text-main);border:1px solid #e2e8f0;overflow:hidden;display:flex;flex-direction:column;max-height:calc(100vh - 8px);box-sizing:border-box}
    #xmu-panel.xmu-sized .xmu-panel.on{flex:1 1 auto;min-height:0;max-height:none;overflow-y:auto}
    #xmu-panel.xmu-min{width:auto !important;height:auto !important;min-width:190px}
    #xmu-panel.xmu-min .xmu-tabs,#xmu-panel.xmu-min .xmu-panel,#xmu-panel.xmu-min .xmu-footer,#xmu-panel.xmu-min .xmu-resize,#xmu-panel.xmu-min .xmu-drag{display:none !important}
    .xmu-h{background:#fff;padding:8px 14px;display:flex;justify-content:space-between;align-items:center;border-bottom:1px solid var(--border);cursor:default;user-select:none;position:relative;flex-shrink:0}
    .xmu-h-controls{display:flex;align-items:center;gap:2px;flex-shrink:0}
    .xmu-drag{position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);width:48px;height:100%;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;cursor:move;touch-action:none;user-select:none;-webkit-user-select:none;z-index:6}
    .xmu-drag span{display:block;width:16px;height:2px;border-radius:2px;background:#9ca3af;pointer-events:none}
    .xmu-resize{position:absolute;z-index:5;touch-action:none;background:transparent}
    .xmu-rs-b{left:20px;right:20px;bottom:0;height:10px;cursor:ns-resize}
    .xmu-rs-br{right:0;bottom:0;width:18px;height:18px;cursor:nwse-resize;background:linear-gradient(135deg,transparent 50%,rgba(0,48,135,0.35) 50%)}
    .xmu-rs-bl{left:0;bottom:0;width:18px;height:18px;cursor:nesw-resize;background:linear-gradient(225deg,transparent 50%,rgba(0,48,135,0.22) 50%)}
    .xmu-h span{font-weight:700;font-size:14px;color:var(--xmu-blue);display:flex;align-items:center;gap:5px}
    .xmu-h .ver{font-size:9px;background:var(--xmu-light);color:var(--xmu-blue);padding:2px 5px;border-radius:99px;font-weight:600}
    .xmu-h button{background:transparent;border:none;color:var(--text-sub);font-size:16px;cursor:pointer;padding:2px;border-radius:4px;line-height:1}
    .xmu-h button:hover{background:var(--bg-hover);color:var(--text-main)}
    
    .xmu-tabs{display:flex;border-bottom:1px solid var(--border);padding:0 12px;background:#fff;flex-shrink:0}
    .xmu-tab{flex:1;text-align:center;padding:6px 0;font-weight:500;color:var(--text-sub);cursor:pointer;position:relative;font-size:12px}
    .xmu-tab:hover{color:var(--xmu-blue)}
    .xmu-tab.on{color:var(--xmu-blue);font-weight:600}
    .xmu-tab.on::after{content:'';position:absolute;bottom:-1px;left:0;width:100%;height:2px;background:var(--xmu-blue)}
    
    .xmu-panel{display:none;padding:10px}
    .xmu-panel.on{display:block}
    .xmu-panel.scrollable{max-height:420px;overflow-y:auto}
    
    .xmu-info{background:var(--xmu-light);padding:5px 10px;border-radius:6px;font-size:11px;color:var(--xmu-blue);margin-bottom:8px;display:flex;align-items:center;gap:6px}
    .xmu-info.score{background:#fffbeb;color:#92400e}
    .xmu-mode{display:flex;background:var(--bg-hover);padding:3px;border-radius:8px;margin-bottom:8px}
    .xmu-mode div{flex:1;padding:5px;text-align:center;border-radius:6px;cursor:pointer;font-size:11px;font-weight:500;color:var(--text-sub);transition:all .2s;display:flex;align-items:center;justify-content:center;gap:4px}
    .xmu-mode div.on{background:#fff;color:var(--xmu-blue);box-shadow:0 1px 3px rgba(0,0,0,0.1)}
    
    .xmu-warn{background:#fffbeb;border:1px solid #fcd34d;color:#92400e;padding:4px 8px;border-radius:6px;font-size:10px;margin-bottom:8px;display:none}
    .xmu-list{border:1px solid var(--border);border-radius:8px;max-height:130px;overflow-y:auto;margin-bottom:8px;background:#fff}
    .xmu-item{padding:5px 10px;border-bottom:1px solid var(--border);display:flex;align-items:center;cursor:pointer;font-size:11px}
    .xmu-item:hover{background:#f9fafb}
    .xmu-item:last-child{border:none}
    .xmu-item input{margin-right:8px;accent-color:var(--xmu-blue);width:13px;height:13px}
    .xmu-item span{flex:1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    
    .xmu-btn{width:100%;padding:10px;background:var(--xmu-blue);color:#fff;border:none;border-radius:8px;font-size:13px;font-weight:600;cursor:pointer;transition:all .2s;display:flex;justify-content:center;align-items:center;gap:5px;box-shadow:0 2px 4px rgba(0,48,135,0.2)}
    .xmu-btn:hover{background:#00266d}
    .xmu-btn:active{transform:translateY(1px)}
    .xmu-btn:disabled{background:#d1d5db;cursor:not-allowed;box-shadow:none}
    .xmu-btn.stop{background:var(--danger);box-shadow:none}
    .xmu-btn.secondary{background:transparent;border:1px solid var(--border);color:var(--text-main);box-shadow:none;padding:8px}
    .xmu-btn.secondary:hover{background:var(--bg-hover)}
    
    .xmu-empty{padding:20px;text-align:center;color:var(--text-sub);display:flex;flex-direction:column;align-items:center;gap:6px;font-size:11px}
    .xmu-progress{height:4px;background:var(--bg-hover);border-radius:2px;margin-bottom:6px;overflow:hidden}
    .xmu-progress .fill{height:100%;background:var(--xmu-blue);transition:width .3s}
    
    .xmu-section{margin-bottom:8px}
    .xmu-label{font-size:11px;font-weight:600;margin-bottom:5px;color:var(--text-main)}
    .xmu-scores-vertical{display:flex;flex-direction:column;gap:0;border:1px solid var(--border);border-radius:6px;overflow:hidden}
    .xmu-score-row{display:flex;align-items:center;padding:3px 8px;border-bottom:1px solid var(--border);background:#fafafa}
    .xmu-score-row:last-child{border-bottom:none}
    .xmu-score-row:nth-child(odd){background:#fff}
    .xmu-score-row .title{flex:1;font-size:11px;color:var(--text-main);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;padding-right:4px}
    .xmu-score-row input{width:38px;text-align:center;padding:3px 2px;border:1px solid var(--border);border-radius:4px;font-weight:600;font-size:12px;color:var(--xmu-blue);margin:0 4px}
    .xmu-score-row input:focus{outline:none;border-color:var(--xmu-blue)}
    .xmu-score-row .max{font-size:11px;color:var(--text-sub);min-width:24px}
    .xmu-text{margin-bottom:6px}
    .xmu-text label{font-size:11px;font-weight:500;margin-bottom:3px;display:block}
    .xmu-text textarea{width:100%;padding:8px;border:1px solid var(--border);border-radius:6px;font-size:12px;min-height:50px;resize:vertical;font-family:inherit;box-sizing:border-box;line-height:1.4}
    .xmu-text textarea:focus{outline:none;border-color:var(--xmu-blue)}
    .xmu-hint{font-size:9px;color:var(--text-sub);margin-top:3px}
    .xmu-btns{display:flex;gap:8px}
    .xmu-btns .xmu-btn{margin-top:0}
    
    .xmu-log{background:#111827;border-radius:6px;padding:8px;max-height:150px;overflow-y:auto;font-family:monospace;font-size:10px;margin-bottom:6px}
    .xmu-log-item{margin-bottom:2px;color:#9ca3af;line-height:1.3}
    .xmu-log-item.info{color:#60a5fa}
    .xmu-log-item.ok{color:#34d399}
    .xmu-log-item.warn{color:#fbbf24}
    .xmu-log-item.err{color:#f87171}
    .xmu-log-clear{font-size:9px;color:var(--xmu-blue);cursor:pointer;float:right}
    .xmu-log-empty{color:#6b7280;text-align:center;padding:12px;font-size:10px}
    
    .xmu-mini-log{background:#1f2937;border-radius:4px;padding:6px 8px;margin-bottom:8px;max-height:50px;overflow-y:auto;font-family:monospace;font-size:9px}
    
    .xmu-footer{padding:6px;background:#fff;border-top:1px solid var(--border);text-align:center;font-size:9px;color:var(--text-sub);flex-shrink:0}
  `;

  // ==================== 工具函数 ====================
  function injectCSS() {
    if (!document.getElementById('xmu-css')) {
      const s = document.createElement('style');
      s.id = 'xmu-css';
      s.textContent = CSS;
      document.head.appendChild(s);
    }
  }

  function sleep(ms) {
    return new Promise(resolve => setTimeout(resolve, ms));
  }

  function getTime() {
    const d = new Date();
    return d.toTimeString().split(' ')[0];
  }

  function addLog(msg, type = 'info') {
    logs.push({ time: getTime(), msg, type });
    if (logs.length > 100) logs.shift();
    updateLogUI();
    console.log('[XMU]', msg);
  }

  function updateLogUI() {
    // 更新完整日志面板
    const logEl = document.getElementById('xmu-log');
    if (logEl) {
      if (logs.length === 0) {
        logEl.innerHTML = '<div class="xmu-log-empty">暂无日志</div>';
      } else {
        logEl.innerHTML = logs.map(l =>
          `<div class="xmu-log-item ${l.type}"><span class="time">${l.time}</span>${l.msg}</div>`
        ).join('');
        logEl.scrollTop = logEl.scrollHeight;
      }
    }

    // 更新迷你日志（主面板底部，只显示最新3条）
    const miniLogEl = document.getElementById('xmu-mini-log');
    if (miniLogEl) {
      const recentLogs = logs.slice(-3);
      if (recentLogs.length === 0) {
        miniLogEl.innerHTML = '<div style="color:#6b7280;font-size:9px">等待操作...</div>';
      } else {
        miniLogEl.innerHTML = recentLogs.map(l =>
          `<div class="xmu-log-item ${l.type}" style="padding:1px 0;border:none">${l.msg}</div>`
        ).join('');
        miniLogEl.scrollTop = miniLogEl.scrollHeight;
      }
    }
  }

  // 检测状态
  function detectState() {
    const dialog = document.querySelector('#pjcz');
    if (dialog && dialog.style.display !== 'none' && dialog.offsetParent !== null) {
      return 'score';
    }

    const courseMatch = document.body.innerText.match(/课程[：:]\s*\S+\s*总得分/);
    if (courseMatch) return 'score';

    const table = document.querySelector('.el-table__body');
    if (table) return 'list';

    // 检测首页（有评教任务卡片）
    if (location.pathname.includes('/xssy') || location.pathname === '/') {
      const evalCards = document.querySelectorAll('[class*="card"], [class*="task"], [class*="item"]');
      if (evalCards.length > 0 || document.body.innerText.includes('评教任务')) {
        return 'home';
      }
    }

    return 'unknown';
  }

  // 获取首页的评教任务（只显示还能点进去的：进行中 / 未开始但未结束）。
  // 站点模板（xssy.js）：每个任务是 <li class="{{zt}}">，zt 为空=进行中、
  // ended=已结束、finished=已完成；状态只写在 li 的 class 上，卡片文字里并没有状态字样。
  function getEvalTasks() {
    const tasks = [];
    const seen = new Set();
    const addTask = (link, name, fullName) => {
      const key = (link && link.href ? link.href : name) + '|' + fullName;
      if (seen.has(key)) return;
      seen.add(key);
      const shortName = name.length > 18 ? name.substring(0, 18) + '...' : name;
      tasks.push({ name: shortName, fullName: fullName || name, href: link ? link.href : '', link });
    };
    const isDeadLi = (li) => {
      if (!li) return false;
      const cls = (' ' + (li.className || '') + ' ').toLowerCase();
      return /\b(ended|finished|yjs|ywc)\b/.test(cls);
    };

    // 1) 评教任务列表：li 的 class 就是状态，已结束 / 已完成的整条跳过。
    //    只看主评教区域，排除信息员 / 班级管理等其它 ul.pjlb。
    document.querySelectorAll('ul.pjlb > li').forEach(li => {
      if (li.closest('.xxygl, .gl_content, .gxbjgl')) return;
      if (isDeadLi(li)) return;
      const link = li.querySelector('a');
      if (!link) return;
      const textEl = li.querySelector('.tooltip__words') || li.querySelector('.tooltip__tip') || link;
      const name = (textEl.innerText || textEl.textContent || link.innerText || '').trim();
      if (!name) return;
      const liText = (li.innerText || '').replace(/\s/g, '');
      if (liText.indexOf('已结束') >= 0 || liText.indexOf('已完成') >= 0) return;
      addTask(link, name, name);
    });
    if (tasks.length > 0) return tasks;

    // 2) 兜底：其它卡片式布局。整块卡片里出现「已结束 / 已完成」的一律跳过。
    document.querySelectorAll('a').forEach(link => {
      const text = (link.innerText || link.textContent || '').trim();
      if (!text || text.length > 80) return;
      if (!(text.includes('评教') || text.includes('期末评') || text.includes('过程性评'))) return;
      const li = link.closest('li');
      if (isDeadLi(li)) return;
      const card = li || link.closest('[class*="card"], [class*="item"], .el-card, tr') || link.parentElement;
      const cardText = (card && card.innerText ? card.innerText : text).replace(/\s/g, '');
      if (cardText.indexOf('已结束') >= 0 || cardText.indexOf('已完成') >= 0) return;
      addTask(link, text, text);
    });

    return tasks;
  }

  function getCurrentCourseName() {
    const match = document.body.innerText.match(/课程[：:]\s*([^\s]+)/);
    return match ? match[1].split('(')[0].trim() : '';
  }

  // 一行课程的评价状态：优先看站点自己的状态标签（.wpj 未评价 / .ypj 已评价 / .tjz 正在提交中）。
  function getCourseRow(el) {
    return (el && (el.closest('tr') || el.closest('.el-table__row'))) || null;
  }

  // 当前评教任务本身是否已结束：站点把任务状态存在 localStorage.xspjUrlData.zt，
  // 加载时拿它把每行 zt 置 yjs（操作列只渲染「查看」不渲染「评价」）。
  // 如果只看操作列链接，遇到任务过期但页面仍渲染「评价」链接（旧 localStorage / 缓存页）会漏判，
  // 所以任务级状态与行级链接两条都看。
  function isTaskEnded() {
    try {
      const raw = localStorage.getItem('xspjUrlData');
      if (raw) {
        const d = JSON.parse(raw);
        if (d && (d.zt === '已结束' || d.currentStatus === '已结束')) return true;
      }
    } catch (e) {}
    try {
      const t = (document.body.innerText || '').replace(/\s/g, '');
      if (t.indexOf('评价已结束') >= 0 || t.indexOf('评教已结束') >= 0 || t.indexOf('评价任务已结束') >= 0) return true;
    } catch (e) {}
    return false;
  }

  // 操作列（最后一列）里的可见链接（排除「授课教师」等其它列的链接）。
  function rowOpLinks(row) {
    try {
      const op = row.querySelector('td:last-child') || row.lastElementChild || row;
      return Array.from(op.querySelectorAll('a, button')).filter(el => el.offsetParent !== null);
    } catch (e) { return []; }
  }

  function rowOpTexts(row) {
    return rowOpLinks(row).map(el => (el.innerText || el.textContent || '').trim());
  }

  // 行状态：evaluated 已评价 / submitting 正在提交中 / ended 已结束（过期不能再评）/
  // unevaluated 未评价可评 / unknown 无状态标签的非课程行。
  function rowStatus(row) {
    if (!row) return 'unknown';
    try {
      if (row.querySelector('.ypj')) return 'evaluated';
      if (row.querySelector('.tjz')) return 'submitting';
      const text = (row.innerText || '').replace(/\s/g, '');
      if (text.indexOf('已评价') >= 0) return 'evaluated';
      if (text.indexOf('正在提交中') >= 0) return 'submitting';
      const isUnevaluated = !!row.querySelector('.wpj') || text.indexOf('未评价') >= 0;
      if (!isUnevaluated) return 'unknown';
      if (isTaskEnded()) return 'ended';
      if (text.indexOf('已结束') >= 0) return 'ended';
      const opTexts = rowOpTexts(row);
      if (opTexts.indexOf('评价') < 0) return 'ended';
      return 'unevaluated';
    } catch (e) {}
    return 'unknown';
  }

  function shortCourseName(name) {
    let shortName = (name || '').split('(')[0].trim();
    if (shortName.length > 14) shortName = shortName.substring(0, 14) + '...';
    return shortName || '课程';
  }

  // 获取待评课程：只认课程表格里的行；已评价 / 正在提交中 / 已结束（过期）都不列入。
  function getCourses() {
    const courses = [];
    const skippedRows = new Set();
    const endedRows = new Set();
    const seenRows = new Set();
    const rows = Array.from(document.querySelectorAll('.el-table__body tbody tr, .el-table__row, table tbody tr'));

    rows.forEach(row => {
      if (seenRows.has(row)) return;
      seenRows.add(row);
      const st = rowStatus(row);
      if (st === 'evaluated' || st === 'submitting') { skippedRows.add(row); return; }
      if (st === 'ended') { endedRows.add(row); return; }
      if (st !== 'unevaluated') return;
      const evalLink = rowOpLinks(row).find(el => (el.innerText || el.textContent || '').trim() === '评价');
      if (!evalLink) { endedRows.add(row); return; }
      const cells = row.querySelectorAll('td .cell, td');
      let name = '课程' + (courses.length + 1);
      if (cells.length > 0) name = (cells[0].innerText || '').trim() || name;
      courses.push({ id: courses.length, name: shortCourseName(name), fullName: name, btn: evalLink, status: 'unevaluated' });
    });

    evaluatedCount = skippedRows.size;
    endedCount = endedRows.size;
    return courses;
  }

  // 设置输入框值
  function setVal(el, v) {
    if (!el) return false;
    try {
      el.focus();
      const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
      if (setter) setter.call(el, v);
      else el.value = v;
      ['focus', 'input', 'change', 'blur'].forEach(e => el.dispatchEvent(new Event(e, { bubbles: true })));
      return true;
    } catch (e) {
      el.value = v;
      return false;
    }
  }

  // 填写评分
  function fillScores() {
    addLog('开始填写评分...', 'info');

    let container = document.querySelector('#pjcz') || document.body;
    let inputs = [];

    const selectors = [
      '.pjlb .yyjzb li input:not([readonly])',
      '.pjlb input:not([readonly])',
      'input.el-input__inner:not([readonly])',
      'input[type="text"]:not([readonly])'
    ];

    for (const sel of selectors) {
      const found = container.querySelectorAll(sel);
      if (found.length >= 10) {
        inputs = Array.from(found).filter(inp => !inp.readOnly && !inp.disabled && inp.offsetParent !== null);
        break;
      }
    }

    if (inputs.length === 0) {
      inputs = Array.from(container.querySelectorAll('input[type="text"]')).filter(inp =>
        !inp.readOnly && !inp.disabled && inp.offsetParent !== null
      );
    }

    if (inputs.length === 0) {
      addLog('未找到输入框', 'err');
      return false;
    }

    let filledCount = 0;
    for (let i = 0; i < Math.min(inputs.length, CFG.scores.length); i++) {
      if (setVal(inputs[i], CFG.scores[i])) filledCount++;
    }
    addLog(`填写了 ${filledCount} 道打分题`, 'ok');

    const textareas = container.querySelectorAll('textarea');
    if (textareas.length >= 2) {
      setVal(textareas[0], CFG.t16);
      setVal(textareas[1], CFG.t17);
      addLog('填写了主观题', 'ok');
    } else if (textareas.length === 1) {
      setVal(textareas[0], CFG.t16);
    }

    return filledCount > 0;
  }

  // 提交评分
  function submitScore() {
    addLog('尝试提交...', 'info');

    const allBtns = document.querySelectorAll('button');
    for (const btn of allBtns) {
      const text = btn.textContent || '';
      if (text.includes('提交') && !text.includes('未') && btn.offsetParent !== null) {
        addLog('点击提交按钮', 'ok');
        btn.click();
        return true;
      }
    }

    addLog('未找到提交按钮', 'err');
    return false;
  }

  async function waitFor(checkFn, timeout = 5000) {
    const start = Date.now();
    while (Date.now() - start < timeout) {
      if (checkFn()) return true;
      await sleep(100);
    }
    return false;
  }

  // ==================== 批量评价 ====================
  async function runBatchEvaluation() {
    isRunning = true;
    shouldStop = false;

    const toEvaluate = coursesData.filter(c => selectedIds.includes(c.id));
    const total = toEvaluate.length;

    addLog(`开始批量评价，共 ${total} 门课程`, 'info');

    for (let i = 0; i < toEvaluate.length; i++) {
      if (shouldStop) {
        addLog('用户停止评价', 'warn');
        break;
      }

      const course = toEvaluate[i];
      updatePanelProgress(i + 1, total, course.name);
      sendProgressToPopup(i + 1, total, course.name);
      addLog(`[${i + 1}/${total}] 开始评价: ${course.name}`, 'info');

      const freshCourses = getCourses();
      const freshCourse = freshCourses.find(c => c.fullName === course.fullName || c.name === course.name);

      if (!freshCourse) {
        addLog(`课程已评价或找不到: ${course.name}`, 'warn');
        continue;
      }

      freshCourse.btn.click();
      addLog('点击评价按钮', 'info');

      const appeared = await waitFor(() => {
        const inputs = document.querySelectorAll('input[type="text"]:not([readonly])');
        return inputs.length > 5 || detectState() === 'score';
      }, 4000);

      if (!appeared) {
        addLog('评分页未出现，跳过', 'err');
        continue;
      }

      await sleep(CFG.delay.beforeFill);
      const filled = fillScores();
      if (!filled) continue;

      await sleep(CFG.delay.afterFill);

      if (CFG.mode === 'auto') {
        await sleep(CFG.delay.beforeSubmit);
        const submitted = submitScore();
        if (submitted) {
          await waitFor(() => detectState() === 'list', 4000);
          addLog(`${course.name} 评价完成`, 'ok');
          await sleep(CFG.delay.afterSubmit);
        } else {
          await waitFor(() => detectState() === 'list', 30000);
        }
      } else {
        addLog('半自动模式：请手动提交', 'warn');
        await waitFor(() => detectState() === 'list', 60000);
        await sleep(CFG.delay.afterSubmit);
      }

      await sleep(CFG.delay.betweenCourses);
    }

    isRunning = false;
    nativeProgress = { current: 0, total: 0, name: '' };

    if (!shouldStop) {
      addLog('全部评价完成', 'ok');
      sendCompleteToPopup();
    }

    setTimeout(() => { if (!popupIsOpen) createPanel(); }, 1500);
  }

  // ==================== 验证设置 ====================
  function validateSettings() {
    let totalDeducted = 0;
    let hasError = false;

    for (let i = 0; i < 15; i++) {
      const input = document.getElementById('cfg-score-' + i);
      if (!input) continue;

      let val = parseInt(input.value) || 0;
      const max = MAX_SCORES[i];

      if (val < 0) val = 0;
      if (val > max) { val = max; hasError = true; }

      input.value = val;
      input.classList.toggle('err', val > max);
      totalDeducted += (max - val);
    }

    return { valid: totalDeducted > 0 && !hasError, totalDeducted };
  }

  function saveSettings() {
    let { valid, totalDeducted } = validateSettings();

    if (totalDeducted === 0) {
      // 与站点规则一致：不能全部满分；自动把第13题扣1分后再保存。
      CFG.scores[12] = MAX_SCORES[12] - 1;
      const q13 = document.getElementById('cfg-score-12');
      if (q13) q13.value = CFG.scores[12];
      totalDeducted = 1;
    }

    for (let i = 0; i < 15; i++) {
      const input = document.getElementById('cfg-score-' + i);
      if (input) CFG.scores[i] = parseInt(input.value) || 0;
    }

    const t16El = document.getElementById('cfg-t16');
    const t17El = document.getElementById('cfg-t17');
    if (t16El) CFG.t16 = t16El.value || DEFAULT_T16;
    if (t17El) CFG.t17 = t17El.value || DEFAULT_T17;

    chrome.storage.local.set({
      xmu_scores: CFG.scores,
      xmu_text16: CFG.t16,
      xmu_text17: CFG.t17
    });

    addLog('设置已保存', 'ok');
    return true;
  }

  function resetSettings() {
    CFG.scores = [...DEFAULT_SCORES];
    CFG.t16 = DEFAULT_T16;
    CFG.t17 = DEFAULT_T17;

    for (let i = 0; i < 15; i++) {
      const input = document.getElementById('cfg-score-' + i);
      if (input) input.value = DEFAULT_SCORES[i];
    }

    const t16El = document.getElementById('cfg-t16');
    const t17El = document.getElementById('cfg-t17');
    if (t16El) t16El.value = DEFAULT_T16;
    if (t17El) t17El.value = DEFAULT_T17;

    chrome.storage.local.set({
      xmu_scores: CFG.scores,
      xmu_text16: CFG.t16,
      xmu_text17: CFG.t17
    });

    addLog('已恢复默认设置', 'info');
  }

  // ==================== 面板 ====================
  function hidePanel() {
    document.querySelectorAll('#xmu-panel').forEach(p => p.remove());
  }

  function createPanel() {
    // 原生覆盖界面：HTML 面板整体不创建（由 App 的 Compose 界面展示）。
    if (window.__xmuNativeEval) { hidePanel(); return; }
    if (popupIsOpen) { hidePanel(); return; }
    if (userClosedPanel) return; // 用户关闭后不再自动重开

    document.querySelectorAll('#xmu-panel').forEach(p => p.remove());
    injectCSS();

    const state = detectState();
    if (state === 'score') {
      createScorePanel();
    } else if (state === 'home') {
      createHomePanel();
    } else {
      createListPanel();
    }
  }

  // 首页面板 - 显示评教任务快捷入口
  function createHomePanel() {
    const tasks = getEvalTasks();

    const panel = document.createElement('div');
    panel.id = 'xmu-panel';

    let tasksHtml = '';
    if (tasks.length > 0) {
      tasksHtml = tasks.map((t, i) => `
        <div class="xmu-item" style="cursor:pointer" data-idx="${i}">
          <span style="color:#1e40af">📋 ${t.name}</span>
          <span style="font-size:9px;color:#059669">进入 →</span>
        </div>
      `).join('');
    } else {
      tasksHtml = `
        <div class="xmu-empty" style="padding:10px 4px;font-size:10px;color:#6b7280">
          暂无可进入的评教任务（已结束 / 已完成的不会列入）
        </div>
      `;
    }

    panel.innerHTML = `
      <div class="xmu-h">
        <span>🎓 厦大教评 <span class="ver">v4.7</span></span>
        <button id="xmu-close">×</button>
      </div>
      <div class="xmu-tabs">
        <div class="xmu-tab on" data-t="main">评价</div>
        <div class="xmu-tab" data-t="settings">设置</div>
        <div class="xmu-tab" data-t="log">日志</div>
      </div>
      <div class="xmu-panel on" id="panel-main">
        <div class="xmu-info" style="background:#fef3c7;color:#92400e;padding:4px 8px;margin-bottom:6px">
          首页 | 请选择评教任务进入
        </div>
        <div class="xmu-section" style="margin-bottom:6px">
          <div class="xmu-label" style="margin-bottom:3px">📚 评教任务</div>
          <div class="xmu-list" id="xmu-tasks" style="max-height:100px">
            ${tasksHtml}
          </div>
        </div>
        <div class="xmu-mini-log" id="xmu-mini-log" style="margin-bottom:6px">
          <div style="color:#6b7280">等待操作...</div>
        </div>
        <button class="xmu-btn" id="xmu-goto-list" style="padding:8px">
          🚀 直接进入课程列表
        </button>
      </div>
      ${createSettingsPanelHtml()}
      ${createLogPanelHtml()}
      <div class="xmu-footer">点击任务进入课程列表页</div>
    `;

    document.body.appendChild(panel);
    makeDrag(panel);

    // 绑定事件 - 关闭按钮设置用户关闭标志
    document.getElementById('xmu-close').addEventListener('click', () => {
      userClosedPanel = true;
      panel.remove();
    });

    // 标签切换
    panel.querySelectorAll('.xmu-tab').forEach(tab => {
      tab.addEventListener('click', () => {
        panel.querySelectorAll('.xmu-tab').forEach(t => t.classList.remove('on'));
        panel.querySelectorAll('.xmu-panel').forEach(p => p.classList.remove('on'));
        tab.classList.add('on');
        document.getElementById('panel-' + tab.dataset.t)?.classList.add('on');
      });
    });

    // 任务点击
    const taskList = document.getElementById('xmu-tasks');
    if (tasks.length > 0) {
      taskList.querySelectorAll('.xmu-item').forEach((item, i) => {
        item.addEventListener('click', () => {
          addLog(`点击进入: ${tasks[i].name}`, 'info');
          tasks[i].link.click();
        });
      });
    }

    document.getElementById('xmu-goto-list').addEventListener('click', () => {
      addLog('跳转到课程列表页', 'info');
      location.href = '/pk/';
    });

    bindSettingsEvents(panel);
    bindLogEvents();

    addLog(`检测到首页，可进入的评教任务 ${tasks.length} 个（已结束/已完成已排除）`, 'info');
  }

  // 生成设置面板HTML
  function createSettingsPanelHtml() {
    let scoresHtml = '';
    for (let i = 0; i < 15; i++) {
      const isFull = CFG.scores[i] === MAX_SCORES[i];
      scoresHtml += `
        <div class="xmu-score-row" style="background:${isFull ? '#f0fdf4' : '#fef3c7'}">
          <span class="title">${i + 1}. 第${i + 1}题</span>
          <input type="number" id="cfg-score-${i}" min="0" max="${MAX_SCORES[i]}" value="${CFG.scores[i]}" style="color:${isFull ? '#16a34a' : '#d97706'}">
          <span class="max" style="color:${isFull ? '#16a34a' : '#d97706'}">/${MAX_SCORES[i]}</span>
        </div>`;
    }

    return `
      <div class="xmu-panel scrollable" id="panel-settings">
        <div class="xmu-section">
          <div class="xmu-label">📊 评分 <span style="font-weight:400;color:var(--text-sub)">(不能全满分)</span></div>
          <div class="xmu-scores-vertical">${scoresHtml}</div>
        </div>
        <div class="xmu-section">
          <div class="xmu-label">✍️ 主观题</div>
          <div class="xmu-text">
            <label>16. 对老师的评价</label>
            <textarea id="cfg-t16" rows="2">${CFG.t16}</textarea>
          </div>
          <div class="xmu-text">
            <label>17. 意见和建议</label>
            <textarea id="cfg-t17" rows="2">${CFG.t17}</textarea>
          </div>
        </div>
        <div class="xmu-btns">
          <button class="xmu-btn secondary" id="xmu-reset">恢复默认</button>
          <button class="xmu-btn" id="xmu-save">💾 保存</button>
        </div>
      </div>
    `;
  }

  // 生成日志面板HTML
  function createLogPanelHtml() {
    const logsHtml = logs.length === 0
      ? '<div class="xmu-log-empty">暂无日志</div>'
      : logs.map(l => `<div class="xmu-log-item ${l.type}"><span class="time">${l.time}</span>${l.msg}</div>`).join('');

    return `
      <div class="xmu-panel scrollable" id="panel-log">
        <div class="xmu-label">
          📝 运行日志
          <span class="xmu-log-clear" id="xmu-log-clear">清空</span>
        </div>
        <div class="xmu-log" id="xmu-log">${logsHtml}</div>
      </div>
    `;
  }

  // 绑定设置事件
  function bindSettingsEvents(panel) {
    document.getElementById('xmu-save')?.addEventListener('click', () => {
      if (saveSettings()) {
        panel.querySelectorAll('.xmu-tab')[0]?.click();
      }
    });

    document.getElementById('xmu-reset')?.addEventListener('click', resetSettings);

    for (let i = 0; i < 15; i++) {
      const input = document.getElementById('cfg-score-' + i);
      if (input) {
        input.addEventListener('input', () => {
          let val = parseInt(input.value) || 0;
          input.classList.toggle('err', val > MAX_SCORES[i]);
        });
      }
    }
  }

  // 绑定日志事件
  function bindLogEvents() {
    document.getElementById('xmu-log-clear')?.addEventListener('click', () => {
      logs = [];
      updateLogUI();
    });
  }

  function createListPanel() {
    coursesData = getCourses();
    selectedIds = coursesData.map(c => c.id);

    const panel = document.createElement('div');
    panel.id = 'xmu-panel';

    const listHtml = coursesData.length > 0
      ? coursesData.map(c => `
          <label class="xmu-item">
            <input type="checkbox" data-id="${c.id}" checked>
            <span title="${c.fullName}">${c.name}</span>
          </label>
        `).join('')
      : `<div class="xmu-empty">🎉 暂无待评课程${evaluatedCount > 0 ? `<br><span style="font-size:10px">已评价 ${evaluatedCount} 门已跳过</span>` : ''}${endedCount > 0 ? `<br><span style="font-size:10px">已结束 ${endedCount} 门（评价已过期）</span>` : ''}</div>`;

    // 生成分数设置HTML - 单列布局，题目标题更贴近原题
    const titles = SCORE_TITLES;

    // 竖向布局的评分HTML
    let scoresHtml = '';
    for (let i = 0; i < 15; i++) {
      const isFull = CFG.scores[i] === MAX_SCORES[i];
      scoresHtml += `
        <div class="xmu-score-row" style="background:${isFull ? '#f0fdf4' : '#fef3c7'}">
          <span class="title" title="${titles[i]}">${i + 1}. ${titles[i].substring(0, 14)}${titles[i].length > 14 ? '..' : ''}</span>
          <input type="number" id="cfg-score-${i}" min="0" max="${MAX_SCORES[i]}" value="${CFG.scores[i]}" style="color:${isFull ? '#16a34a' : '#d97706'}">
          <span class="max" style="color:${isFull ? '#16a34a' : '#d97706'}">/${MAX_SCORES[i]}</span>
        </div>`;
    }

    panel.innerHTML = `
      <div class="xmu-h">
        <span>🎓 厦大教评 <span class="ver">v4.7</span></span>
        <button id="xmu-close">×</button>
      </div>
      <div class="xmu-tabs">
        <div class="xmu-tab on" data-t="main">评价</div>
        <div class="xmu-tab" data-t="settings">设置</div>
        <div class="xmu-tab" data-t="log">日志</div>
      </div>
      <div class="xmu-panel on" id="panel-main">
        <div class="xmu-info">
          📋 待评: <strong>${coursesData.length}</strong> 门${evaluatedCount > 0 ? `<span style="color:#059669"> · 已评 ${evaluatedCount} 门已跳过</span>` : ''}${endedCount > 0 ? `<span style="color:#9ca3af"> · 已结束 ${endedCount} 门</span>` : ''}
          <span style="margin-left:auto;cursor:pointer;text-decoration:underline;font-size:10px" id="xmu-refresh">刷新</span>
        </div>
        <div class="xmu-mode" id="xmu-mode">
          <div class="${CFG.mode === 'auto' ? 'on' : ''}" data-m="auto">🚀 全自动</div>
          <div class="${CFG.mode === 'semi' ? 'on' : ''}" data-m="semi">🔍 半自动</div>
        </div>
        <div class="xmu-warn" id="xmu-warn" style="display:${CFG.mode === 'auto' ? 'block' : 'none'}">
          ⚠️ 全自动将自动提交
        </div>
        <div class="xmu-list" id="xmu-list">${listHtml}</div>
        <div class="xmu-progress" id="xmu-progress" style="display:none">
          <div class="fill" id="xmu-progress-fill" style="width:0%"></div>
        </div>
        <div class="xmu-mini-log" id="xmu-mini-log">
          <div style="color:#6b7280">等待操作...</div>
        </div>
        <button class="xmu-btn" id="xmu-start" ${!coursesData.length ? 'disabled' : ''}>
          ▶ 开始评价
        </button>
      </div>
      <div class="xmu-panel scrollable" id="panel-settings">
        <div class="xmu-section">
          <div class="xmu-label">📊 评分 <span style="font-weight:400;color:var(--text-sub)">(不能全满分)</span></div>
          <div class="xmu-scores-vertical">${scoresHtml}</div>
        </div>
        <div class="xmu-section">
          <div class="xmu-label">✍️ 主观题</div>
          <div class="xmu-text">
            <label>16. 对老师的评价</label>
            <textarea id="cfg-t16" rows="2">${CFG.t16}</textarea>
          </div>
          <div class="xmu-text">
            <label>17. 意见和建议</label>
            <textarea id="cfg-t17" rows="2">${CFG.t17}</textarea>
          </div>
        </div>
        <div class="xmu-btns">
          <button class="xmu-btn secondary" id="xmu-reset">恢复默认</button>
          <button class="xmu-btn" id="xmu-save">💾 保存</button>
        </div>
      </div>
      <div class="xmu-panel scrollable" id="panel-log">
        <div class="xmu-label">
          📝 运行日志
          <span class="xmu-log-clear" id="xmu-log-clear">清空</span>
        </div>
        <div class="xmu-log" id="xmu-log">
          ${logs.length === 0 ? '<div class="xmu-log-empty">暂无日志</div>' :
        logs.map(l => `<div class="xmu-log-item ${l.type}"><span class="time">${l.time}</span>${l.msg}</div>`).join('')}
        </div>
      </div>
      <div class="xmu-footer">第13题扣1分 | 设置可修改</div>
    `;

    document.body.appendChild(panel);
    makeDrag(panel);
    bindListEvents(panel);
    sendCoursesToPopup();

    addLog(`检测到 ${coursesData.length} 门待评课程${evaluatedCount > 0 ? `，已评价 ${evaluatedCount} 门已跳过` : ''}${endedCount > 0 ? `，已结束 ${endedCount} 门（评价已过期）` : ''}`, 'info');
  }

  function createScorePanel() {
    const panel = document.createElement('div');
    panel.id = 'xmu-panel';

    const courseName = getCurrentCourseName();
    let total = 0;
    CFG.scores.forEach(s => total += s);

    panel.innerHTML = `
      <div class="xmu-h">
        <span>📝 评分 <span class="ver">v4.7</span></span>
        <button id="xmu-close">×</button>
      </div>
      <div class="xmu-panel on">
        <div class="xmu-info score">📍 ${courseName || '当前课程'} | 预设${total}分</div>
        <div class="xmu-log" id="xmu-log" style="margin-bottom:10px">
          ${logs.slice(-5).map(l => `<div class="xmu-log-item ${l.type}"><span class="time">${l.time}</span>${l.msg}</div>`).join('') || '<div class="xmu-log-empty">等待操作...</div>'}
        </div>
        <button class="xmu-btn" id="xmu-fill">✏️ 自动填写</button>
      </div>
      <div class="xmu-footer">查看设置请返回列表页</div>
    `;

    document.body.appendChild(panel);
    makeDrag(panel);

    document.getElementById('xmu-close').addEventListener('click', () => {
      userClosedPanel = true;
      panel.remove();
    });
    document.getElementById('xmu-fill').addEventListener('click', () => doFillAndSubmit());
    // 不再自动填写，等待用户点击按钮
  }

  function doFillAndSubmit() {
    const btn = document.getElementById('xmu-fill');

    const success = fillScores();

    if (success) {
      if (btn) { btn.textContent = '✅ 已填写'; btn.disabled = true; }

      if (CFG.mode === 'auto' && !isRunning) {
        setTimeout(() => {
          submitScore();
        }, 800);
      } else if (CFG.mode === 'semi') {
        addLog('半自动模式：请手动提交', 'warn');
      }
    }
  }

  function bindListEvents(panel) {
    // 关闭按钮 - 设置用户关闭标志
    document.getElementById('xmu-close').addEventListener('click', () => {
      userClosedPanel = true;
      panel.remove();
    });

    // 标签切换
    panel.querySelectorAll('.xmu-tab').forEach(tab => {
      tab.addEventListener('click', () => {
        panel.querySelectorAll('.xmu-tab').forEach(t => t.classList.remove('on'));
        panel.querySelectorAll('.xmu-panel').forEach(p => p.classList.remove('on'));
        tab.classList.add('on');
        document.getElementById('panel-' + tab.dataset.t)?.classList.add('on');
      });
    });

    // 模式切换
    document.getElementById('xmu-mode').addEventListener('click', e => {
      const t = e.target.closest('div[data-m]');
      if (!t) return;
      panel.querySelectorAll('#xmu-mode div').forEach(d => d.classList.remove('on'));
      t.classList.add('on');
      CFG.mode = t.dataset.m;
      document.getElementById('xmu-warn').style.display = CFG.mode === 'auto' ? 'block' : 'none';
      chrome.storage.local.set({ xmu_mode: CFG.mode });
    });

    // 课程选择
    panel.querySelectorAll('.xmu-item input').forEach(cb => {
      cb.addEventListener('change', e => {
        const id = parseInt(e.target.dataset.id);
        if (e.target.checked) {
          if (!selectedIds.includes(id)) selectedIds.push(id);
        } else {
          selectedIds = selectedIds.filter(x => x !== id);
        }
      });
    });

    // 开始按钮
    document.getElementById('xmu-start').addEventListener('click', async () => {
      if (isRunning) {
        shouldStop = true;
        isRunning = false;
        document.getElementById('xmu-start').classList.remove('stop');
        document.getElementById('xmu-start').innerHTML = '▶ 开始评价';
        document.getElementById('xmu-progress').style.display = 'none';
        addLog('已停止', 'warn');
        return;
      }

      if (!selectedIds.length) return;

      document.getElementById('xmu-start').classList.add('stop');
      document.getElementById('xmu-start').innerHTML = '⏹ 停止';
      document.getElementById('xmu-progress').style.display = 'block';

      await runBatchEvaluation();

      document.getElementById('xmu-start').classList.remove('stop');
      document.getElementById('xmu-start').innerHTML = '▶ 开始评价';
    });

    // 刷新按钮
    document.getElementById('xmu-refresh')?.addEventListener('click', () => createPanel());

    // 保存设置
    document.getElementById('xmu-save')?.addEventListener('click', () => {
      if (saveSettings()) {
        // 切换到主面板
        panel.querySelectorAll('.xmu-tab')[0]?.click();
      }
    });

    // 恢复默认
    document.getElementById('xmu-reset')?.addEventListener('click', resetSettings);

    // 清空日志
    document.getElementById('xmu-log-clear')?.addEventListener('click', () => {
      logs = [];
      updateLogUI();
    });

    // 分数输入验证
    for (let i = 0; i < 15; i++) {
      const input = document.getElementById('cfg-score-' + i);
      if (input) {
        input.addEventListener('input', () => {
          let val = parseInt(input.value) || 0;
          if (val > MAX_SCORES[i]) input.classList.add('err');
          else input.classList.remove('err');
        });
      }
    }
  }

  function updatePanelProgress(current, total, name) {
    nativeProgress = { current: Number(current) || 0, total: Number(total) || 0, name: name || '' };
    const progressEl = document.getElementById('xmu-progress');
    const fillEl = document.getElementById('xmu-progress-fill');
    if (progressEl) progressEl.style.display = 'block';
    if (fillEl) fillEl.style.width = Math.round((current / total) * 100) + '%';
  }

  function makeDrag(panel) {
    const header = panel.querySelector('.xmu-h');
    if (!header) return;
    // 以面板创建时的自然尺寸为缩放基准：横向最小 80%，纵向最小 100%。
    if (panel._xmuBaseW == null) {
      panel._xmuBaseW = panel.offsetWidth || 320;
      panel._xmuBaseH = panel.offsetHeight || 320;
    }
    if (header.dataset.xmuChrome === '1') return;
    header.dataset.xmuChrome = '1';

    // 右上角：最小化/最大化 + 关闭
    const closeBtn = header.querySelector('#xmu-close');
    const controls = document.createElement('div');
    controls.className = 'xmu-h-controls';
    const minBtn = document.createElement('button');
    minBtn.id = 'xmu-min';
    minBtn.type = 'button';
    minBtn.title = '最小化';
    minBtn.textContent = '—';
    controls.appendChild(minBtn);
    if (closeBtn) controls.appendChild(closeBtn);
    header.appendChild(controls);

    // 标题栏中间的拖动柄
    const handle = document.createElement('div');
    handle.id = 'xmu-drag';
    handle.className = 'xmu-drag';
    handle.title = '按住拖动';
    handle.innerHTML = '<span></span><span></span><span></span>';
    header.appendChild(handle);

    minBtn.addEventListener('click', function (e) {
      e.stopPropagation();
      const mini = panel.classList.toggle('xmu-min');
      minBtn.textContent = mini ? '▢' : '—';
      minBtn.title = mini ? '最大化' : '最小化';
    });

    attachPanelDrag(handle, panel);

    // 底部边缘 + 左下/右下角可拖动缩放
    ['b', 'br', 'bl'].forEach(mode => {
      const grip = document.createElement('div');
      grip.className = 'xmu-resize xmu-rs-' + mode;
      grip.title = '按住拖动调整大小';
      panel.appendChild(grip);
      attachPanelResize(grip, panel, mode);
    });
  }

  function attachPanelDrag(handle, panel) {
    let active = false, sx = 0, sy = 0, rect = null;
    handle.addEventListener('pointerdown', function (e) {
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      if (panel.classList.contains('xmu-min')) return;
      e.preventDefault();
      e.stopPropagation();
      rect = panel.getBoundingClientRect();
      sx = e.clientX; sy = e.clientY;
      active = true;
      try { handle.setPointerCapture(e.pointerId); } catch (err) {}
    });
    handle.addEventListener('pointermove', function (e) {
      if (!active || !rect) return;
      e.preventDefault();
      const dx = e.clientX - sx, dy = e.clientY - sy;
      let nl = rect.left + dx, nt = rect.top + dy;
      nl = Math.max(0, Math.min(nl, Math.max(0, window.innerWidth - panel.offsetWidth)));
      nt = Math.max(0, Math.min(nt, Math.max(0, window.innerHeight - 44)));
      panel.style.left = nl + 'px';
      panel.style.top = nt + 'px';
      panel.style.right = 'auto';
    });
    const end = function (e) {
      if (!active) return;
      active = false; rect = null;
      try { handle.releasePointerCapture(e.pointerId); } catch (err) {}
    };
    handle.addEventListener('pointerup', end);
    handle.addEventListener('pointercancel', end);
  }

  function attachPanelResize(grip, panel, mode) {
    let active = false, sx = 0, sy = 0, rect = null;
    grip.addEventListener('pointerdown', function (e) {
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      if (panel.classList.contains('xmu-min')) return;
      e.preventDefault();
      e.stopPropagation();
      rect = panel.getBoundingClientRect();
      sx = e.clientX; sy = e.clientY;
      active = true;
      panel.style.left = rect.left + 'px';
      panel.style.top = rect.top + 'px';
      panel.style.right = 'auto';
      panel.style.width = rect.width + 'px';
      panel.style.height = rect.height + 'px';
      panel.classList.add('xmu-sized');
      try { grip.setPointerCapture(e.pointerId); } catch (err) {}
    });
    grip.addEventListener('pointermove', function (e) {
      if (!active || !rect) return;
      e.preventDefault();
      const dx = e.clientX - sx, dy = e.clientY - sy;
      const vw = window.innerWidth, vh = window.innerHeight;
      const minW = Math.max(160, Math.round((panel._xmuBaseW || rect.width) * 0.8));
      const baseMinH = Math.round(panel._xmuBaseH || rect.height);
      const maxH = Math.max(80, vh - rect.top - 4);
      const minH = Math.min(baseMinH, maxH);
      let nw = rect.width;
      let nl = rect.left;
      if (mode !== 'b') {
        if (mode === 'br') {
          nw = Math.max(minW, Math.min(rect.width + dx, vw - rect.left - 4));
        } else {
          const rightEdge = rect.right;
          nw = Math.max(minW, Math.min(rect.width - dx, rightEdge - 4));
          nl = rightEdge - nw;
        }
      }
      const nh = Math.max(minH, Math.min(rect.height + dy, maxH));
      panel.style.left = nl + 'px';
      panel.style.width = nw + 'px';
      panel.style.height = nh + 'px';
    });
    const end = function (e) {
      if (!active) return;
      active = false; rect = null;
      try { grip.releasePointerCapture(e.pointerId); } catch (err) {}
    };
    grip.addEventListener('pointerup', end);
    grip.addEventListener('pointercancel', end);
  }

  // ==================== 与Popup通信 ====================
  function sendCoursesToPopup() {
    try {
      chrome.runtime.sendMessage({
        type: 'coursesData',
        courses: coursesData.map(c => ({ id: c.id, name: c.name, fullName: c.fullName })),
        pageState: detectState()
      });
    } catch (e) { }
  }

  function sendProgressToPopup(current, total, name) {
    try { chrome.runtime.sendMessage({ type: 'progress', current, total, name }); } catch (e) { }
  }

  function sendCompleteToPopup() {
    try { chrome.runtime.sendMessage({ type: 'complete' }); } catch (e) { }
  }

  chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (msg.type === 'getCourses') {
      coursesData = getCourses();
      selectedIds = coursesData.map(c => c.id);
      sendCoursesToPopup();
    } else if (msg.type === 'setMode') {
      CFG.mode = msg.mode;
    } else if (msg.type === 'updateSettings') {
      if (msg.scores) CFG.scores = msg.scores;
      if (msg.text16) CFG.t16 = msg.text16;
      if (msg.text17) CFG.t17 = msg.text17;
    } else if (msg.type === 'start') {
      CFG.mode = msg.mode;
      selectedIds = msg.selectedIds;
      runBatchEvaluation();
    } else if (msg.type === 'stop') {
      shouldStop = true;
    } else if (msg.type === 'popupOpened') {
      popupIsOpen = true;
      userClosedPanel = false; // popup打开时重置用户关闭标志
      hidePanel();
      // 立即发送课程数据给popup
      coursesData = getCourses();
      selectedIds = coursesData.map(c => c.id);
      sendCoursesToPopup();
    } else if (msg.type === 'popupClosed') {
      popupIsOpen = false;
      // 不再自动创建面板，尊重用户选择
    }
    return true;
  });

  // ==================== 原生覆盖界面（App 内）桥接 ====================
  // App 用不透明 Compose 界面盖住 WebView，脚本照旧在 DOM 上工作：
  // 原生侧轮询 getState() 渲染界面，通过 cmd(action, arg) 下发操作。
  function syncNativeCourses() {
    const list = getCourses();
    coursesData = list;
    const names = list.map(c => c.fullName);
    if (!nativeSelected || !nativeKnownNames) {
      nativeSelected = new Set(names);
      nativeKnownNames = new Set(names);
    } else {
      // 新出现的课程默认勾选；已不在列表里的课程移除勾选。
      names.forEach(n => { if (!nativeKnownNames.has(n)) nativeSelected.add(n); });
      const nameSet = new Set(names);
      Array.from(nativeSelected).forEach(n => { if (!nameSet.has(n)) nativeSelected.delete(n); });
      nativeKnownNames = new Set(names);
    }
    selectedIds = list.filter(c => nativeSelected.has(c.fullName)).map(c => c.id);
    return list;
  }

  function syncNativeState() {
    const state = detectState();
    let courses = [];
    if (state === 'home') {
      nativeTasks = getEvalTasks();
    } else if (state === 'list') {
      nativeTasks = [];
      courses = syncNativeCourses();
    } else {
      nativeTasks = [];
    }
    return JSON.stringify({
      pageState: state,
      url: location.href,
      tasks: nativeTasks.map(t => ({ name: t.name, fullName: t.fullName })),
      courses: courses.map(c => ({
        id: c.id,
        name: c.name,
        fullName: c.fullName,
        selected: selectedIds.indexOf(c.id) >= 0
      })),
      evaluated: evaluatedCount,
      ended: endedCount,
      mode: CFG.mode,
      scores: CFG.scores,
      max: MAX_SCORES,
      titles: SCORE_TITLES,
      t16: CFG.t16,
      t17: CFG.t17,
      running: isRunning,
      progress: nativeProgress,
      logs: logs.slice(-60),
      courseName: state === 'score' ? getCurrentCourseName() : ''
    });
  }

  window.__xmuEvalNative = {
    getState: function () {
      try { return syncNativeState(); }
      catch (e) { return JSON.stringify({ pageState: 'unknown', error: String(e) }); }
    },
    cmd: function (action, arg) {
      try {
        if (action === 'task') {
          const t = nativeTasks[parseInt(arg, 10) || 0];
          if (t && t.link) t.link.click();
          return 'ok';
        }
        if (action === 'gotoList') { location.href = '/pk/'; return 'ok'; }
        if (action === 'mode') {
          CFG.mode = (arg === 'semi') ? 'semi' : 'auto';
          chrome.storage.local.set({ xmu_mode: CFG.mode });
          return 'ok';
        }
        if (action === 'toggle') {
          const c = coursesData[parseInt(arg, 10) || 0];
          if (c && nativeSelected) {
            if (nativeSelected.has(c.fullName)) nativeSelected.delete(c.fullName);
            else nativeSelected.add(c.fullName);
            selectedIds = coursesData.filter(x => nativeSelected.has(x.fullName)).map(x => x.id);
          }
          return 'ok';
        }
        if (action === 'selectAll') {
          nativeSelected = new Set(arg === '0' ? [] : coursesData.map(c => c.fullName));
          selectedIds = coursesData.filter(x => nativeSelected.has(x.fullName)).map(x => x.id);
          return 'ok';
        }
        if (action === 'refresh') {
          hidePanel();
          if (detectState() === 'list') syncNativeCourses();
          return 'ok';
        }
        if (action === 'start') {
          if (isRunning) return 'ok';
          if (detectState() === 'list') syncNativeCourses();
          if (!selectedIds.length) { addLog('未选择待评课程', 'warn'); return 'no-selection'; }
          nativeProgress = { current: 0, total: selectedIds.length, name: '' };
          runBatchEvaluation();
          return 'ok';
        }
        if (action === 'stop') { shouldStop = true; addLog('已请求停止评价', 'warn'); return 'ok'; }
        if (action === 'fill') { doFillAndSubmit(); return 'ok'; }
        if (action === 'save') {
          const d = JSON.parse(arg || '{}');
          if (Array.isArray(d.scores)) {
            for (let i = 0; i < 15 && i < d.scores.length; i++) {
              let v = parseInt(d.scores[i], 10);
              if (isNaN(v)) v = 0;
              CFG.scores[i] = Math.max(0, Math.min(MAX_SCORES[i], v));
            }
          }
          if (typeof d.t16 === 'string') CFG.t16 = d.t16 || DEFAULT_T16;
          if (typeof d.t17 === 'string') CFG.t17 = d.t17 || DEFAULT_T17;
          // 站点规则：不能全满分，自动把第 13 题扣 1 分后再保存。
          if (CFG.scores.every((s, i) => s >= MAX_SCORES[i])) CFG.scores[12] = MAX_SCORES[12] - 1;
          chrome.storage.local.set({ xmu_scores: CFG.scores, xmu_text16: CFG.t16, xmu_text17: CFG.t17 });
          addLog('设置已保存', 'ok');
          return 'ok';
        }
        if (action === 'reset') { resetSettings(); return 'ok'; }
        if (action === 'clearLogs') { logs = []; updateLogUI(); return 'ok'; }
      } catch (e) {
        try { addLog('操作失败: ' + e, 'err'); } catch (e2) {}
      }
      return 'err';
    }
  };
  window.__xmuEvalNativeRefresh = function () {
    hidePanel();
    if (detectState() === 'list') syncNativeCourses();
  };

  // ==================== 初始化 ====================
  let autoDetectTimer = null;
  let lastCourseCount = -1;
  let panelCreated = false;

  async function init() {
    addLog('插件初始化...', 'info');

    try {
      const data = await chrome.storage.local.get(['xmu_mode', 'xmu_scores', 'xmu_text16', 'xmu_text17']);
      if (data.xmu_mode) CFG.mode = data.xmu_mode;
      if (data.xmu_scores) CFG.scores = data.xmu_scores;
      if (data.xmu_text16) CFG.t16 = data.xmu_text16;
      if (data.xmu_text17) CFG.t17 = data.xmu_text17;
      // 旧默认值迁移：之前存过的还是旧默认（评分旧默认 / 旧评价 / 旧意见）时换成新默认；
      // 用户自己改过的值不动。只迁移一次，结果写回存储。
      let migrated = false;
      const sameArr = (a, b) => Array.isArray(a) && a.length === b.length && a.every((v, i) => Number(v) === b[i]);
      if (data.xmu_scores && sameArr(data.xmu_scores, LEGACY_DEFAULT_SCORES)) {
        CFG.scores = [...DEFAULT_SCORES];
        migrated = true;
      }
      if (data.xmu_text16 === LEGACY_T16) { CFG.t16 = DEFAULT_T16; migrated = true; }
      if (data.xmu_text17 === LEGACY_T17) { CFG.t17 = DEFAULT_T17; migrated = true; }
      if (migrated) {
        try {
          chrome.storage.local.set({ xmu_scores: CFG.scores, xmu_text16: CFG.t16, xmu_text17: CFG.t17 });
        } catch (e) { }
      }
    } catch (e) { }

    // 延迟创建面板
    setTimeout(() => {
      if (!popupIsOpen) {
        createPanel();
        panelCreated = true;
      }
    }, 120);

    // 定时自动检测课程表格（每2秒）
    autoDetectTimer = setInterval(() => {
      if (popupIsOpen || isRunning) return;

      const state = detectState();
      const courses = getCourses();
      const courseCount = courses.length;

      // 如果课程数量变化，或者面板还没创建但已有课程
      if (courseCount !== lastCourseCount) {
        addLog(`检测到课程数变化: ${lastCourseCount} -> ${courseCount} `, 'info');
        lastCourseCount = courseCount;
        createPanel();

        // 通知popup
        try {
          chrome.runtime.sendMessage({
            type: 'coursesData',
            courses: courses.map(c => ({ id: c.id, name: c.name, fullName: c.fullName })),
            pageState: state
          });
        } catch (e) { }
      }

      // 如果表格刚出现，创建面板
      if (state === 'list' && !document.getElementById('xmu-panel') && !popupIsOpen) {
        addLog('检测到课程列表页，创建面板', 'info');
        createPanel();
      }
    }, 2000);

    // MutationObserver 监听页面变化
    let lastState = 'unknown';
    const observer = new MutationObserver(() => {
      if (popupIsOpen || isRunning) return;

      const state = detectState();
      if (state !== lastState) {
        addLog(`页面状态变化: ${lastState} -> ${state} `, 'info');

        // 延迟创建面板，等待页面完全加载
        setTimeout(() => {
          if (!popupIsOpen && !isRunning) {
            createPanel();
            try {
              chrome.runtime.sendMessage({ type: 'pageState', state, courseName: getCurrentCourseName() });
            } catch (e) { }
          }
        }, 500);

        lastState = state;
      }
    });

    observer.observe(document.body, { childList: true, subtree: true, attributes: true });

    // 监听URL变化（SPA导航）
    let lastUrl = location.href;
    setInterval(() => {
      if (location.href !== lastUrl) {
        addLog(`URL变化: ${lastUrl} -> ${location.href} `, 'info');
        lastUrl = location.href;
        lastCourseCount = -1; // 重置计数触发刷新

        // 延迟刷新
        setTimeout(() => {
          if (!popupIsOpen && !isRunning) {
            createPanel();
          }
        }, 1500);
      }
    }, 500);
  }

  // 菜单再次点「教评助手」时由原生侧重新注入脚本：已加载则直接把面板调出来。
  window.__xmuEvalShowPanel = function () {
    if (window.__xmuNativeEval) {
      try { window.__xmuEvalNativeRefresh(); } catch (e) {}
      return;
    }
    userClosedPanel = false;
    popupIsOpen = false;
    createPanel();
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }

})();

