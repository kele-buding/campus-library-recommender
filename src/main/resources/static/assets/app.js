/* 角色 D · D-W1-1 公共脚本
 * 职责：登录态校验、按角色渲染菜单、写操作生成 UUID request_id、防重复连点。
 */
(function () {
  'use strict';

  var ROLE_TEXT = {
    student: '学生', librarian: '图书馆管理员', buyer: '采购员', sysadmin: '系统管理员'
  };

  var NAV = [
    { href: 'catalog.html',   text: '馆藏检索',       roles: ['student', 'librarian'] },
    { href: 'my-loans.html',  text: '我的借阅与预约', roles: ['student'] },
    { href: 'recommend.html', text: '专业推荐',       roles: ['student'] },
    { href: 'book-new.html',  text: '新书登记',       roles: ['librarian'] },
    { href: 'proxy-loans.html', text: '代办借还',      roles: ['librarian'] },
    { href: 'ranking.html',   text: '借阅榜',         roles: ['librarian'] },
    { href: 'demo.html',      text: '演示控制台',     roles: ['librarian'] },
    { href: 'purchase.html',  text: '采购建议',       roles: ['buyer'] },
    { href: 'accounts.html',  text: '账号管理',       roles: ['sysadmin'] }
  ];

  /* ---------------- request_id：写操作统一用 UUID v4 ---------------- */
  function newRequestId() {
    if (window.crypto && typeof crypto.randomUUID === 'function') {
      return crypto.randomUUID();
    }
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, function (c) {
      var r = (Math.random() * 16) | 0;
      return (c === 'x' ? r : ((r & 0x3) | 0x8)).toString(16);
    });
  }

  /* ---------------- 错误文案 ----------------
   * 后端返回 { error_code, message }，message 本身已是中文，优先直接用；
   * 这里只补 message 缺失、网络中断、会话失效这几种浏览器端才看得见的情况。 */
  var CODE_TEXT = {
    UNAUTHENTICATED: '登录已失效，请重新登录',
    ACCOUNT_INACTIVE: '账号已停用，请联系管理员',
    INVALID_CREDENTIALS: '账号或密码不正确',
    FORBIDDEN: '当前角色无权执行这个操作',
    ALREADY_BORROWED: '这本书您已借过且尚未归还',
    ALREADY_RESERVED: '您已经预约过这本书了',
    OUT_OF_STOCK: '这本书已没有可借副本',
    INVENTORY_OVERFLOW: '库存数量超出上限，无法继续操作',
    LOAN_NOT_FOUND: '找不到这条借阅记录',
    LOAN_ALREADY_RETURNED: '这条记录已经归还过了',
    BOOK_NOT_FOUND: '找不到这本书',
    RESERVATION_NOT_FOUND: '找不到这条预约记录',
    MAJOR_NOT_SET: '当前账号未设置专业，请联系管理员',
    MAJOR_REQUIRED: '学生账号必须指定专业',
    EXPERIMENTAL_CLOCK_DISABLED: '当前环境未开启模拟日期功能',
    INVALID_ARGUMENT: '提交的内容不合规，请检查后重试',
    INVALID_PAYLOAD: '请求格式不正确'
  };

  function friendlyError(status, data) {
    var code = (data && data.error_code) || '';
    if (status === 401) { return CODE_TEXT.UNAUTHENTICATED; }
    if (data && data.message) { return data.message; }
    if (CODE_TEXT[code]) { return CODE_TEXT[code]; }
    if (status >= 500) { return '服务器暂时不可用（HTTP ' + status + '），请稍后重试'; }
    if (status === 403) { return CODE_TEXT.FORBIDDEN; }
    if (status === 404) { return '找不到请求的接口（HTTP 404）'; }
    return '请求失败（HTTP ' + status + '）';
  }

  /* ---------------- 统一请求封装 ---------------- */
  function api(path, options) {
    options = options || {};
    var init = { method: options.method || 'GET', credentials: 'same-origin', headers: {} };
    if (options.body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(options.body);
    }
    return fetch(path, init).catch(function () {
      /* fetch 本身失败＝根本没连上服务端，此时没有任何响应可解析 */
      var e = new Error('连不上服务器，请确认后端已启动（127.0.0.1:8080）');
      e.status = 0;
      e.code = 'NETWORK';
      throw e;
    }).then(function (res) {
      return res.text().then(function (text) {
        var data = null;
        if (text) { try { data = JSON.parse(text); } catch (e) { data = text; } }
        if (!res.ok) {
          var err = new Error(friendlyError(res.status, data));
          err.status = res.status;
          err.code = (data && data.error_code) || '';
          err.data = data;
          /* 会话失效时提示一次并回登录页，避免用户停在空白表格上反复点 */
          if (res.status === 401 && location.pathname.indexOf('login.html') < 0) {
            toast(err.message, 'err');
            setTimeout(function () { location.href = 'login.html'; }, 1200);
          }
          throw err;
        }
        return data;
      });
    });
  }

  function esc(v) {
    return String(v === null || v === undefined ? '' : v)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  /* 后端列表响应可能是裸数组，也可能包在 items / content / data / list 里
   * （Spring Data 分页返回 content，自定义接口常用 items），这里统一取出来。 */
  function pickList(res) {
    if (Array.isArray(res)) { return res; }
    if (!res || typeof res !== 'object') { return []; }
    var keys = ['items', 'content', 'data', 'list', 'records'];
    for (var i = 0; i < keys.length; i++) {
      if (Array.isArray(res[keys[i]])) { return res[keys[i]]; }
    }
    return [];
  }

  var toastTimer = null;
  function toast(msg, type) {
    var box = document.getElementById('toast');
    if (!box) { return; }
    box.textContent = msg;
    box.className = type === 'err' ? 'err' : 'ok';
    box.style.display = 'block';
    if (toastTimer) { clearTimeout(toastTimer); }
    toastTimer = setTimeout(function () { box.style.display = 'none'; }, 3600);
  }

  /* ---------------- 防重复连点：进入请求即锁定，失败才解锁 ---------------- */
  function lock(btn, busyText) {
    if (!btn) { return null; }
    var state = { text: btn.textContent, html: btn.innerHTML };
    btn.disabled = true;
    if (busyText) { btn.textContent = busyText; }
    return state;
  }

  function unlock(btn, state) {
    if (!btn || !state) { return; }
    btn.disabled = false;
    btn.innerHTML = state.html;
  }

  /* ---------------- 登录态与菜单 ---------------- */
  function homeFor(role) {
    if (role === 'sysadmin') { return 'accounts.html'; }
    if (role === 'buyer') { return 'purchase.html'; }
    return 'catalog.html';
  }

  function renderNav(ctx) {
    var nav = document.getElementById('nav');
    var who = document.getElementById('who');
    if (nav) {
      nav.innerHTML = NAV.filter(function (item) {
        return item.roles.indexOf(ctx.role) >= 0;
      }).map(function (item) {
        var active = location.pathname.indexOf(item.href) >= 0 ? ' class="active"' : '';
        return '<a href="' + item.href + '"' + active + '>' + item.text + '</a>';
      }).join('');
    }
    if (who) {
      who.innerHTML = esc(ctx.login_name) + '（' + (ROLE_TEXT[ctx.role] || ctx.role) + '）' +
        '<a href="#" id="logout">退出</a>';
      var out = document.getElementById('logout');
      if (out) {
        out.addEventListener('click', function (e) {
          e.preventDefault();
          api('/api/auth/logout', { method: 'POST' }).then(function () {
            location.href = 'login.html';
          }, function () {
            location.href = 'login.html';
          });
        });
      }
    }
  }

  /* ---------------- 各页面逻辑 ---------------- */
  var PAGES = {};

  /* 馆藏检索：学生可借出/预约，管理员只读并可进登记页 */
  PAGES.catalog = function (ctx) {
    var state = { keyword: '', category: '', items: [], reserved: {}, ready: true };

    function loadReservations() {
      if (ctx.role !== 'student') { return Promise.resolve(); }
      return api('/api/circulation/reservations').then(function (list) {
        state.reserved = {};
        (list || []).forEach(function (r) {
          if (r.active) { state.reserved[r.book_id] = true; }
        });
      }, function () { /* 预约接口异常不阻塞列表 */ });
    }

    function load() {
      var q = new URLSearchParams();
      if (state.keyword) { q.set('keyword', state.keyword); }
      if (state.category) { q.set('category', state.category); }
      q.set('page', '1');
      q.set('size', '50');
      return api('/api/books?' + q.toString()).then(function (res) {
        state.ready = true;
        state.items = pickList(res);
        render();
      }, function (err) {
        state.ready = false;
        state.items = [];
        render(err);
      });
    }

    function render(err) {
      var host = document.getElementById('list');
      var warn = document.getElementById('warn');
      if (!state.ready) {
        warn.style.display = 'block';
        warn.innerHTML = '馆藏接口加载失败（<code>GET /api/books</code>），请确认已登录且后端服务正常。' +
          '页面已按接口约定写好，可直接重试。' +
          '<button class="sm" id="retry-books" style="margin-left:10px">重试</button>';
        host.innerHTML = '<div class="empty">暂无数据</div>';
        var rb = document.getElementById('retry-books');
        if (rb) {
          rb.addEventListener('click', function () {
            host.innerHTML = '<div class="empty">加载中…</div>';
            load();
          });
        }
        return;
      }
      warn.style.display = 'none';
      if (!state.items.length) {
        host.innerHTML = '<div class="empty">没有符合条件的图书。</div>';
        return;
      }
      var rows = state.items.map(function (b) {
        var avail = b.available_count === undefined ? b.availableCount : b.available_count;
        var canBorrow = avail > 0;
        var actions = '';
        if (ctx.role === 'student') {
          actions += canBorrow
            ? '<button class="sm primary act-borrow" data-id="' + b.book_id + '">借出</button> '
            : '<button class="sm act-borrow" data-id="' + b.book_id + '" disabled>暂无库存</button> ';
          actions += state.reserved[b.book_id]
            ? '<button class="sm act-reserve" data-id="' + b.book_id + '" data-active="false">取消预约</button>'
            : '<button class="sm act-reserve" data-id="' + b.book_id + '" data-active="true">预约</button>';
        }
        var total = (b.total_count === undefined || b.total_count === null) ? '—' : b.total_count;
        /* 角色 C 返回 cover_url（临时签名链接）与 cover_placeholder；
         * 签名过期时浏览器取图会失败，这里回落到占位样式。 */
        var cover = b.cover_url
          ? '<img class="cover-sm" src="' + esc(b.cover_url) + '" alt="" ' +
            'onerror="this.classList.add(\'cover-none\');this.removeAttribute(\'src\');">'
          : '<span class="cover-sm cover-none">无封面</span>';
        return '<tr>' +
          '<td>' + esc(b.book_id) + '</td>' +
          '<td>' + cover + '</td>' +
          '<td>' + esc(b.title) + '</td>' +
          '<td>' + esc(b.category) + '</td>' +
          '<td class="num"><span class="badge' + (canBorrow ? '' : ' zero') + '">' + esc(avail) + '</span></td>' +
          '<td class="num">' + esc(total) + '</td>' +
          '<td>' + actions + '</td>' +
          '</tr>';
      }).join('');
      host.innerHTML = '<table><thead><tr>' +
        '<th class="num">book_id</th><th>封面</th><th>书名</th><th>分类</th>' +
        '<th class="num">可借</th><th class="num">馆藏</th><th>操作</th>' +
        '</tr></thead><tbody>' + rows + '</tbody></table>';

      host.querySelectorAll('.act-borrow').forEach(function (btn) {
        btn.addEventListener('click', function () { borrow(btn); });
      });
      host.querySelectorAll('.act-reserve').forEach(function (btn) {
        btn.addEventListener('click', function () { reserve(btn); });
      });
    }

    function borrow(btn) {
      var bookId = Number(btn.dataset.id);
      var requestId = newRequestId();               /* 每次写操作新生成一个 UUID */
      var saved = lock(btn, '提交中…');
      api('/api/circulation/checkout', {
        method: 'POST',
        body: { bookId: bookId, requestId: requestId }
      }).then(function (r) {
        toast('借出成功：书目 ' + r.book_id + '，当前可借 ' + r.available_count + ' 本，应还 ' + r.due_on, 'ok');
        return loadReservations().then(load);
      }).catch(function (e) {
        unlock(btn, saved);
        toast('借出失败：' + e.message, 'err');
      });
    }

    function reserve(btn) {
      var bookId = Number(btn.dataset.id);
      var active = btn.dataset.active === 'true';
      var requestId = newRequestId();
      var saved = lock(btn, '提交中…');
      api('/api/circulation/reservations', {
        method: 'POST',
        body: { bookId: bookId, active: active, requestId: requestId }
      }).then(function () {
        toast(active ? '预约成功' : '已取消预约', 'ok');
        return loadReservations().then(load);
      }).catch(function (e) {
        unlock(btn, saved);
        toast((active ? '预约' : '取消预约') + '失败：' + e.message, 'err');
      });
    }

    document.getElementById('search').addEventListener('submit', function (e) {
      e.preventDefault();
      state.keyword = document.getElementById('kw').value.trim();
      state.category = document.getElementById('cat').value.trim();
      load();
    });
    document.getElementById('reset').addEventListener('click', function () {
      document.getElementById('kw').value = '';
      document.getElementById('cat').value = '';
      state.keyword = ''; state.category = '';
      load();
    });

    loadReservations().then(load);
  };

  /* 代办借还：图书馆管理员 */
  PAGES['proxy-loans'] = function () {
    var student = document.getElementById('proxy-student');
    var book = document.getElementById('proxy-book');
    var borrow = document.getElementById('proxy-borrow');
    var heading = document.getElementById('proxy-title');
    var records = document.getElementById('proxy-records');
    var loadVersion = 0;
    var submitting = false;

    function status(message) {
      records.innerHTML = '<div class="empty">' + esc(message) + '</div>';
    }

    function canBorrow() {
      return student.selectedOptions[0]?.dataset.borrowAllowed === 'true';
    }

    function loadRecords() {
      var version = ++loadVersion;
      var studentId = student.value;
      borrow.disabled = submitting || !canBorrow();
      heading.textContent = studentId ? '借阅记录 · ' + student.selectedOptions[0].text : '借阅记录';
      if (!studentId) {
        status('请选择学生。');
        return Promise.resolve();
      }

      status('加载中…');
      return api('/api/circulation/loans?studentId=' + encodeURIComponent(studentId)).then(function (loans) {
        if (version !== loadVersion) { return; }
        if (!loans.length) {
          status('该学生暂无借阅记录。');
          return;
        }
        records.innerHTML = '<table><thead><tr><th>书目编号</th><th>借出日</th>' +
          '<th>应还日</th><th>当前状态</th><th>操作</th></tr></thead><tbody>' +
          loans.map(function (loan) {
            var returned = loan.returned_on;
            return '<tr><td>' + esc(loan.book_id) + '</td><td>' + esc(loan.borrowed_on) + '</td><td>' +
              esc(loan.due_on) + '</td><td>' + (returned ? '已归还（' + esc(returned) + '）' : '在借') +
              '</td><td>' + (returned ? '—' : '<button type="button" class="sm" data-loan-id="' +
              esc(loan.loan_id) + '">代办归还</button>') + '</td></tr>';
          }).join('') + '</tbody></table>';
      }).catch(function (err) {
        if (version === loadVersion) { status('借阅记录加载失败：' + err.message); }
      });
    }

    function submit(button, path, payload, action) {
      if (submitting || !student.value) { return; }
      submitting = true;
      student.disabled = true;
      borrow.disabled = true;
      var saved = lock(button, '提交中…');
      payload.requestId = newRequestId();
      api('/api/circulation/' + path, { method: 'POST', body: payload }).then(function (result) {
        toast(action + '成功，当前可借 ' + result.available_count + ' 册。', 'ok');
        return loadRecords();
      }).catch(function (err) {
        toast(action + '失败：' + err.message, 'err');
      }).finally(function () {
        unlock(button, saved);
        submitting = false;
        student.disabled = false;
        borrow.disabled = !canBorrow();
      });
    }

    student.addEventListener('change', loadRecords);
    document.getElementById('proxy-checkout').addEventListener('submit', function (event) {
      event.preventDefault();
      if (!canBorrow() || !book.reportValidity()) { return; }
      submit(borrow, 'checkout', { bookId: book.value, studentId: student.value }, '代办借出');
    });
    records.addEventListener('click', function (event) {
      var button = event.target.closest('button[data-loan-id]');
      if (button) { submit(button, 'checkin', { loanId: button.dataset.loanId }, '代办归还'); }
    });

    api('/api/circulation/students').then(function (students) {
      student.options[0].text = students.length ? '请选择学生' : '暂无可代办的学生';
      students.forEach(function (item) {
        var label = item.display_code || '编号 #' + item.student_id;
        var option = new Option(label + (item.borrow_allowed ? '' : '（仅可归还）'), item.student_id);
        option.dataset.borrowAllowed = String(item.borrow_allowed);
        student.add(option);
      });
      student.disabled = !students.length;
    }).catch(function (err) {
      student.options[0].text = '学生加载失败';
      status('学生加载失败：' + err.message);
    });
  };

  /* 我的借阅与预约：学生本人 */
  PAGES['my-loans'] = function (ctx) {
    var titles = {};
    var simDate = null;          /* 服务端业务日期，用来算"还剩几天" */

    /* 业务日期取自 /health 的 clock.sim_date：
     * 管理员把模拟日期往前调，这里的剩余天数会立即跟着变。 */
    function loadClock() {
      return api('/health').then(function (h) {
        simDate = (h && h.clock && h.clock.sim_date) || null;
      }, function () {
        simDate = null;
      });
    }

    function daysLeft(dueOn) {
      if (!simDate || !dueOn) { return null; }
      var from = new Date(simDate + 'T00:00:00');
      var to = new Date(dueOn + 'T00:00:00');
      if (isNaN(from.getTime()) || isNaN(to.getTime())) { return null; }
      return Math.round((to - from) / 86400000);
    }

    function loadTitleMap() {
      return api('/api/books?page=1&size=50').then(function (res) {
        var items = pickList(res);
        items.forEach(function (b) { titles[b.book_id] = b.title; });
      }, function () { /* 馆藏接口未就绪时退回显示编号 */ });
    }

    function nameOf(bookId) {
      return titles[bookId] ? esc(titles[bookId]) : '书目 #' + esc(bookId);
    }

    function load() {
      return loadClock().then(function () {
        return Promise.all([
          api('/api/circulation/loans'),
          api('/api/circulation/reservations')
        ]);
      }).then(function (out) {
        renderLoans(out[0] || []);
        renderReservations(out[1] || []);
      }).catch(function (e) {
        toast('加载失败：' + e.message, 'err');
      });
    }

    function renderLoans(rows) {
      var host = document.getElementById('loans');
      if (!rows.length) {
        host.innerHTML = '<div class="empty">还没有借阅记录。</div>';
        return;
      }
      var html = rows.map(function (l) {
        var returned = l.returned_on;
        var action = returned
          ? '<span class="badge off">已归还</span>'
          : '<button class="sm primary act-return" data-id="' + l.loan_id + '">归还</button>';

        /* 到期提醒：即将到期（≤3 天，黄）与已逾期（<0 天，红）必须区分开，
         * 需求 3.4 与表 3 都明确要求两种状态在页面上一眼能分开。 */
        var delta = returned ? null : daysLeft(l.due_on);
        var rowClass = '';
        var statusCell;
        if (returned) {
          statusCell = '<span class="badge off">已归还 ' + esc(returned) + '</span>';
        } else if (delta === null) {
          statusCell = '<span class="badge">在借</span>';
        } else if (delta < 0) {
          rowClass = ' class="row-overdue"';
          statusCell = '<span class="badge danger">已逾期 ' + (-delta) + ' 天</span>';
        } else if (delta <= 3) {
          rowClass = ' class="row-due-soon"';
          statusCell = '<span class="badge warn">还剩 ' + delta + ' 天</span>';
        } else {
          statusCell = '<span class="badge">还剩 ' + delta + ' 天</span>';
        }

        return '<tr' + rowClass + '>' +
          '<td>' + nameOf(l.book_id) + '</td>' +
          '<td>' + esc(l.borrowed_on) + '</td>' +
          '<td>' + esc(l.due_on) + '</td>' +
          '<td>' + statusCell + '</td>' +
          '<td>' + action + '</td>' +
          '</tr>';
      }).join('');
      host.innerHTML = '<table><thead><tr>' +
        '<th>书目</th><th>借出日</th><th>应还日</th><th>状态</th><th>操作</th>' +
        '</tr></thead><tbody>' + html + '</tbody></table>';

      host.querySelectorAll('.act-return').forEach(function (btn) {
        btn.addEventListener('click', function () {
          var loanId = Number(btn.dataset.id);
          var requestId = newRequestId();
          var saved = lock(btn, '提交中…');
          api('/api/circulation/checkin', {
            method: 'POST',
            body: { loanId: loanId, requestId: requestId }
          }).then(function (r) {
            toast('归还成功，可借数量已恢复为 ' + r.available_count, 'ok');
            return load();
          }).catch(function (e) {
            unlock(btn, saved);
            toast('归还失败：' + e.message, 'err');
          });
        });
      });
    }

    function renderReservations(rows) {
      var host = document.getElementById('reservations');
      var active = rows.filter(function (r) { return r.active; });
      if (!active.length) {
        host.innerHTML = '<div class="empty">当前没有有效预约。</div>';
        return;
      }
      host.innerHTML = '<table><thead><tr><th>书目</th><th>状态</th><th>操作</th></tr></thead><tbody>' +
        active.map(function (r) {
          return '<tr><td>' + nameOf(r.book_id) + '</td><td><span class="badge">预约中</span></td>' +
            '<td><button class="sm act-cancel" data-id="' + r.book_id + '">取消预约</button></td></tr>';
        }).join('') + '</tbody></table>';

      host.querySelectorAll('.act-cancel').forEach(function (btn) {
        btn.addEventListener('click', function () {
          var bookId = Number(btn.dataset.id);
          var requestId = newRequestId();
          var saved = lock(btn, '提交中…');
          api('/api/circulation/reservations', {
            method: 'POST',
            body: { bookId: bookId, active: false, requestId: requestId }
          }).then(function () {
            toast('已取消预约', 'ok');
            return load();
          }).catch(function (e) {
            unlock(btn, saved);
            toast('取消预约失败：' + e.message, 'err');
          });
        });
      });
    }

    loadTitleMap().then(load);
  };

  /* 借阅榜：图书馆管理员（D-W2-1） */
  PAGES.ranking = function () {
    api('/api/analysis/ranking').then(function (res) {
      var items = pickList(res);
      var host = document.getElementById('list');
      if (!items.length) {
        host.innerHTML = '<div class="empty">还没有借阅数据。</div>';
        return;
      }
      host.innerHTML = '<table><thead><tr>' +
        '<th class="num">名次</th><th class="num">book_id</th><th>书名</th>' +
        '<th class="num">借阅次数</th><th class="num">当前可借</th>' +
        '</tr></thead><tbody>' + items.map(function (b) {
          var rank = (b.rank === undefined || b.rank === null) ? '' : b.rank;
          var rc = (rank !== '' && rank <= 3) ? ' class="row-top"' : '';
          return '<tr' + rc + '>' +
            '<td class="num">' + esc(rank) + '</td>' +
            '<td class="num">' + esc(b.book_id) + '</td>' +
            '<td>' + esc(b.title) + '</td>' +
            '<td class="num">' + esc(b.borrow_count) + '</td>' +
            '<td class="num"><span class="badge' + (b.available_count > 0 ? '' : ' zero') + '">' +
              esc(b.available_count) + '</span></td>' +
            '</tr>';
        }).join('') + '</tbody></table>';
    }, function (e) {
      document.getElementById('list').innerHTML =
        '<div class="empty">加载失败：' + esc(e.message) + '</div>';
    });
  };

  /* 专业推荐：学生本人（D-W2-1） */
  PAGES.recommend = function () {
    api('/api/analysis/major-recommendation').then(function (r) {
      var host = document.getElementById('list');
      var head = document.getElementById('major');
      if (head) {
        head.textContent = r.major_name ? (r.major_name + '（' + (r.major_code || '') + '）') : '';
      }
      var items = pickList(r);
      if (!items.length) {
        host.innerHTML = '<div class="empty">本专业目前还没有借阅记录，暂无推荐。</div>';
        return;
      }
      host.innerHTML = '<table><thead><tr>' +
        '<th class="num">#</th><th class="num">book_id</th><th>书名</th>' +
        '<th class="num">本专业借阅次数</th><th class="num">当前可借</th>' +
        '</tr></thead><tbody>' + items.map(function (b, i) {
          return '<tr>' +
            '<td class="num">' + (i + 1) + '</td>' +
            '<td class="num">' + esc(b.book_id) + '</td>' +
            '<td>' + esc(b.title) + '</td>' +
            '<td class="num">' + esc(b.borrow_count) + '</td>' +
            '<td class="num"><span class="badge' + (b.available_count > 0 ? '' : ' zero') + '">' +
              esc(b.available_count) + '</span></td>' +
            '</tr>';
        }).join('') + '</tbody></table>';
    }, function (e) {
      document.getElementById('list').innerHTML =
        '<div class="empty">加载失败：' + esc(e.message) + '</div>';
    });
  };

  /* 采购建议：采购员（D-W2-1，三态：待同步 / 暂不可用 / 暂无建议）
   * 后端契约（PurchaseAccessController）：
   *   { status: "available" | "pending_sync" | "unavailable",
   *     items: [{ bookId, title, version, suggestedQty, computedAt }] }
   * 字段是驼峰，且不返回预约人数/可借数量——建议量由云端算好后直接给出。 */
  PAGES.purchase = function () {
    api('/api/purchase/suggestions').then(function (res) {
      var items = pickList(res);
      var status = (res && res.status) || 'available';
      var statusMap = {
        available: ['正常', ''],
        pending_sync: ['待同步', 'warn'],
        unavailable: ['暂不可用', 'off']
      };
      var meta = statusMap[status] || [status, 'off'];
      var banner = document.getElementById('status');
      if (banner) {
        banner.innerHTML = '云端建议状态：<span class="badge ' + meta[1] + '">' + esc(meta[0]) + '</span>';
      }

      var host = document.getElementById('list');
      if (!items.length) {
        /* 空列表也是合法业务状态，说明原因而不是留一张空白表 */
        var why = status === 'pending_sync'
          ? '（云端结果待同步，稍后刷新）'
          : (status === 'unavailable' ? '（云端暂不可用，已降级为无建议）' : '');
        host.innerHTML = '<div class="empty">当前没有可显示的采购建议。' + why + '</div>';
        return;
      }

      host.innerHTML = '<table><thead><tr>' +
        '<th class="num">book_id</th><th>书名</th><th class="num">书目版本</th>' +
        '<th>建议采购量</th><th>计算时间</th>' +
        '</tr></thead><tbody>' + items.map(function (b) {
          var qty = b.suggestedQty;
          var cell;
          if (status === 'pending_sync') {
            cell = '<span class="badge warn">待同步</span>';
          } else if (status === 'unavailable') {
            cell = '<span class="badge off">暂不可用</span>';
          } else if (qty === 0 || qty === null || qty === undefined) {
            cell = '<span class="text-muted">暂无建议</span>';
          } else {
            cell = '<strong>' + esc(qty) + '</strong> 本';
          }
          return '<tr>' +
            '<td class="num">' + esc(b.bookId) + '</td>' +
            '<td>' + esc(b.title) + '</td>' +
            '<td class="num">' + esc(b.version) + '</td>' +
            '<td>' + cell + '</td>' +
            '<td>' + esc(b.computedAt || '—') + '</td>' +
            '</tr>';
        }).join('') + '</tbody></table>';
    }, function (e) {
      var host = document.getElementById('list');
      if (host) { host.innerHTML = '<div class="empty">加载失败：' + esc(e.message) + '</div>'; }
      var banner = document.getElementById('status');
      if (banner) { banner.innerHTML = '云端建议状态：<span class="badge off">暂不可用</span>'; }
    });
  };

  /* 演示控制台：图书馆管理员（D-W2-1，模拟日期部分）
   * 接口：GET /api/admin/clock 读当前业务日期；PUT /api/admin/clock 写，
   *       body { sim_date: "YYYY-MM-DD" }，传 null 表示恢复真实日期。 */
  PAGES.demo = function () {
    function show(snap) {
      var host = document.getElementById('clock-now');
      if (!host) { return; }
      var today = snap && snap.today ? snap.today : null;
      var ver = (snap && snap.clock_version !== undefined) ? snap.clock_version : null;
      host.innerHTML = '当前业务日期：<strong>' + esc(today || '（真实日期）') + '</strong>' +
        (ver === null ? '' : '　<span class="badge">clock_version ' + esc(ver) + '</span>');
      var inp = document.getElementById('sim-date');
      if (inp && today) { inp.value = today; }
    }

    function load() {
      return api('/api/admin/clock').then(show, function (e) {
        var host = document.getElementById('clock-now');
        if (host) { host.innerHTML = '读取失败：' + esc(e.message); }
      });
    }

    function putDate(value, btn, okText) {
      var saved = lock(btn, '提交中…');
      return api('/api/admin/clock', {
        method: 'PUT',
        body: { sim_date: value }
      }).then(function (snap) {
        unlock(btn, saved);
        show(snap);
        toast(okText + '：' + (snap.today || '真实日期'), 'ok');
      }).catch(function (e) {
        unlock(btn, saved);
        toast('设置失败：' + e.message, 'err');
      });
    }

    var setBtn = document.getElementById('set-clock');
    var resetBtn = document.getElementById('reset-clock');
    if (setBtn) {
      setBtn.addEventListener('click', function () {
        var v = document.getElementById('sim-date').value;
        if (!v) { toast('请先选择目标日期', 'err'); return; }
        putDate(v, setBtn, '模拟日期已设为');
      });
    }
    if (resetBtn) {
      resetBtn.addEventListener('click', function () {
        putDate(null, resetBtn, '已恢复真实日期');
      });
    }

    /* 手动触发到期提醒：POST /api/reminders/overdue/run
     * 返回 { status: "success", acceptedCount: n }，幂等（同日重复触发不新增）。 */
    var runBtn = document.getElementById('run-reminders');
    if (runBtn) {
      runBtn.addEventListener('click', function () {
        var saved = lock(runBtn, '触发中…');
        api('/api/reminders/overdue/run', { method: 'POST' }).then(function (r) {
          unlock(runBtn, saved);
          var n = (r && r.acceptedCount !== undefined) ? r.acceptedCount : '?';
          var box = document.getElementById('reminder-result');
          if (box) {
            box.innerHTML = '本次写入提醒 <strong>' + esc(n) + '</strong> 条（状态 ' + esc((r && r.status) || '') + '）';
          }
          toast('提醒已触发，本次新增 ' + n + ' 条', 'ok');
        }).catch(function (e) {
          unlock(runBtn, saved);
          var box = document.getElementById('reminder-result');
          if (box) { box.innerHTML = '触发失败：' + esc(e.message); }
          toast('触发失败：' + e.message, 'err');
        });
      });
    }

    load();
  };

  /* 新书登记：图书馆管理员 */
  PAGES['book-new'] = function () {
    var form = document.getElementById('form');
    var btn = document.getElementById('submit');
    form.addEventListener('submit', function (e) {
      e.preventDefault();
      var title = document.getElementById('title').value.trim();
      var category = document.getElementById('category').value.trim();
      var count = Number(document.getElementById('count').value);
      if (!title || !category || !(count >= 0)) {
        toast('书名、分类必填，初始可借数量须为非负数', 'err');
        return;
      }
      var requestId = newRequestId();
      var saved = lock(btn, '登记中…');
      api('/api/books', {
        method: 'POST',
        /* 角色 C 的 BookRegisterRequest 只接收 totalCount：初始可借数量由服务端置为
         * total_count，接口不提供手改可借量的字段（详设 4.2 / 4.7）。 */
        body: {
          title: title,
          category: category,
          totalCount: count,
          requestId: requestId
        }
      }).then(function (r) {
        document.getElementById('result').style.display = 'block';
        document.getElementById('result').innerHTML =
          '登记成功：book_id = <b>' + esc(r.book_id) + '</b>，可借 ' + esc(r.available_count) +
          ' 本，version = ' + esc(r.version);
        form.reset();
        unlock(btn, saved);
      }).catch(function (err) {
        unlock(btn, saved);
        document.getElementById('result').style.display = 'none';
        toast('登记失败：' + err.message, 'err');
      });
    });
  };

  /* 账号管理：系统管理员 */
  PAGES.accounts = function () {
    var majors = [];

    function loadMajors() {
      return api('/api/admin/majors').then(function (list) {
        majors = list || [];
        var sel = document.getElementById('major');
        sel.innerHTML = '<option value="">（无）</option>' + majors.map(function (m) {
          return '<option value="' + m.major_id + '">' + esc(m.code) + ' · ' + esc(m.name) + '</option>';
        }).join('');
      }, function () {});
    }

    function load() {
      return api('/api/admin/accounts').then(function (rows) {
        var host = document.getElementById('list');
        if (!rows || !rows.length) {
          host.innerHTML = '<div class="empty">还没有账号。</div>';
          return;
        }
        host.innerHTML = '<table><thead><tr>' +
          '<th class="num">user_id</th><th>登录名</th><th>角色</th><th>专业</th><th>编号</th><th>状态</th><th>操作</th>' +
          '</tr></thead><tbody>' +
          rows.map(function (a) {
            return '<tr>' +
              '<td class="num">' + esc(a.user_id) + '</td>' +
              '<td>' + esc(a.login_name) + '</td>' +
              '<td>' + esc(ROLE_TEXT[a.role] || a.role) + '</td>' +
              '<td>' + esc(a.major_id === null || a.major_id === undefined ? '—' : a.major_id) + '</td>' +
              '<td>' + esc(a.display_code || '—') + '</td>' +
              '<td>' + (a.is_active ? '<span class="badge">启用</span>' : '<span class="badge off">停用</span>') + '</td>' +
              '<td><button class="sm act-toggle" data-id="' + a.user_id + '" data-active="' + (a.is_active ? 'true' : 'false') + '">' +
              (a.is_active ? '停用' : '启用') + '</button></td>' +
              '</tr>';
          }).join('') + '</tbody></table>';

        host.querySelectorAll('.act-toggle').forEach(function (btn) {
          btn.addEventListener('click', function () {
            var userId = Number(btn.dataset.id);
            var next = btn.dataset.active !== 'true';
            var saved = lock(btn, '…');
            api('/api/admin/accounts/' + userId + '/status', {
              method: 'PATCH',
              body: { isActive: next }
            }).then(function () {
              toast(next ? '账号已启用' : '账号已停用', 'ok');
              return load();
            }).catch(function (e) {
              unlock(btn, saved);
              toast('操作失败：' + e.message, 'err');
            });
          });
        });
      }, function (e) {
        document.getElementById('list').innerHTML =
          '<div class="empty">加载失败：' + esc(e.message) + '</div>';
      });
    }

    var form = document.getElementById('form');
    form.addEventListener('submit', function (e) {
      e.preventDefault();
      var body = {
        loginName: document.getElementById('loginName').value.trim(),
        password: document.getElementById('password').value,
        role: document.getElementById('role').value,
        displayCode: document.getElementById('displayCode').value.trim() || null
      };
      var majorId = document.getElementById('major').value;
      body.majorId = majorId ? Number(majorId) : null;
      if (!body.loginName || !body.password) {
        toast('登录名与密码必填', 'err');
        return;
      }
      var btn = document.getElementById('submit');
      var saved = lock(btn, '创建中…');
      api('/api/admin/accounts', { method: 'POST', body: body }).then(function () {
        toast('账号已创建', 'ok');
        form.reset();
        unlock(btn, saved);
        return load();
      }).catch(function (err) {
        unlock(btn, saved);
        toast('创建失败：' + err.message, 'err');
      });
    });

    loadMajors().then(load);
  };

  /* ---------------- 启动 ---------------- */
  function boot() {
    var page = document.body.dataset.page;
    if (page === 'login') { return; }
    var allowed = (document.body.dataset.roles || '').split(',').filter(Boolean);

    api('/api/auth/me').then(function (ctx) {
      if (allowed.length && allowed.indexOf(ctx.role) < 0) {
        document.querySelector('main').innerHTML =
          '<div class="card"><h1>无权访问</h1>' +
          '<p class="sub">当前角色「' + (ROLE_TEXT[ctx.role] || ctx.role) + '」不能打开这个页面，正在返回可访问页面…</p></div>';
        setTimeout(function () { location.href = homeFor(ctx.role); }, 1200);
        return;
      }
      renderNav(ctx);
      var init = PAGES[page];
      if (init) { init(ctx); }
    }).catch(function () {
      location.href = 'login.html';
    });
  }

  document.addEventListener('DOMContentLoaded', boot);

  window.App = {
    api: api,
    esc: esc,
    toast: toast,
    newRequestId: newRequestId,
    lock: lock,
    unlock: unlock,
    homeFor: homeFor,
    ROLE_TEXT: ROLE_TEXT
  };
})();
