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
    { href: 'similar.html',   text: '相似推荐',       roles: ['student'] },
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
   * 后端返回 { error_code, message, request_id }，优先使用服务端文案。
   * 这里只补 message 缺失、网络中断、会话失效这几种浏览器端才看得见的情况。 */
  var CODE_TEXT = {
    UNAUTHENTICATED: '登录已失效，请重新登录',
    ACCOUNT_INACTIVE: '账号已停用，请联系管理员',
    INVALID_CREDENTIALS: '账号或密码不正确',
    FORBIDDEN: '当前角色无权执行这个操作',
    CSRF_INVALID: '页面安全校验失败，请重试',
    ALREADY_BORROWED: '这本书您已借过且尚未归还',
    ALREADY_RESERVED: '您已经预约过这本书了',
    OUT_OF_STOCK: '当前无可借库存',
    INVENTORY_OVERFLOW: '库存数量超出上限，无法继续操作',
    LOAN_NOT_FOUND: '找不到这条借阅记录',
    LOAN_ALREADY_RETURNED: '这条记录已经归还过了',
    BOOK_NOT_FOUND: '找不到这本书',
    RESERVATION_NOT_FOUND: '找不到这条预约记录',
    SNAPSHOT_NOT_FOUND: '推荐查询不存在或已失效，请重新查询',
    SNAPSHOT_FORBIDDEN: '无权导出他人的推荐查询，请重新查询',
    SNAPSHOT_EXPIRED: '推荐查询已过期，请重新查询',
    MAJOR_NOT_SET: '当前账号未设置专业，请联系管理员',
    MAJOR_REQUIRED: '学生账号必须指定专业',
    EXPERIMENTAL_CLOCK_DISABLED: '当前环境未开启模拟日期功能',
    INVALID_ARGUMENT: '提交的内容不合规，请检查后重试',
    INVALID_PAYLOAD: '请求格式不正确'
  };

  function friendlyError(status, data) {
    var code = (data && data.error_code) || '';
    if (data && data.message) {
      return String(data.message).replace(/\b(?:book_id|bookId)\b/g, '书目编号');
    }
    if (CODE_TEXT[code]) { return CODE_TEXT[code]; }
    if (status === 401) { return CODE_TEXT.UNAUTHENTICATED; }
    if (status >= 500) { return '服务器暂时不可用（HTTP ' + status + '），请稍后重试'; }
    if (status === 403) { return CODE_TEXT.FORBIDDEN; }
    if (status === 404) { return '找不到请求的接口（HTTP 404）'; }
    return '请求失败（HTTP ' + status + '）';
  }

  /* ---------------- 统一请求封装 ---------------- */
  function api(path, options) {
    options = options || {};
    var init = {
      method: (options.method || 'GET').toUpperCase(),
      mode: 'same-origin',
      credentials: 'same-origin',
      headers: { 'X-Request-Id': (options.body && options.body.requestId) || newRequestId() }
    };
    if (options.body instanceof FormData) {
      init.body = options.body;
    } else if (options.body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(options.body);
    }
    if (['GET', 'HEAD', 'OPTIONS'].indexOf(init.method) >= 0) {
      return sendRequest(path, init, options.responseType);
    }
    return api('/api/auth/csrf').then(function (data) {
      init.headers['X-CSRF-Token'] = data.csrf_token;
      return sendRequest(path, init);
    });
  }

  function sendRequest(path, init, responseType) {
    return fetch(path, init).catch(function () {
      /* fetch 本身失败＝根本没连上服务端，此时没有任何响应可解析 */
      var e = new Error('无法连接服务器，请检查网络后重试');
      e.status = 0;
      e.code = 'NETWORK';
      throw e;
    }).then(function (res) {
      // CSV 按原字节下载，保留 UTF-8 BOM。失败时仍按统一错误响应处理。
      if (res.ok && responseType === 'csv') {
        if (!/^text\/csv(?:;|$)/i.test(res.headers.get('Content-Type') || '')) {
          throw new Error('未收到 CSV 文件，请重新查询');
        }
        return res.blob();
      }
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

  var BOOK_FILE_TYPES = {
    cover: { label: '封面', formats: 'PNG、JPEG', accept: 'image/png,image/jpeg,.png,.jpg,.jpeg' },
    attachment: { label: '附件', formats: 'PDF', accept: 'application/pdf,.pdf' }
  };

  function bookAssetsPath(bookId) {
    return '/api/books/' + encodeURIComponent(bookId) + '/assets';
  }

  function uploadBookFile(bookId, kind, file) {
    var form = new FormData();
    form.append('kind', kind);
    form.append('file', file);
    return api(bookAssetsPath(bookId), { method: 'POST', body: form });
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
          }, function (err) {
            toast(err.message, 'err');
          });
        });
      }
    }
  }

  /* ---------------- 各页面逻辑 ---------------- */
  var PAGES = {};

  // 各页都使用同一个馆藏编号，不能用筛选后的行号或榜单名次代替。
  var BOOK_NUMBER_HEADER = '<th scope="col" class="book-number">书目编号</th>';
  function bookNumberCell(item) {
    return '<td class="book-number">' + esc(item.book_id) + '</td>';
  }

  PAGES.home = function (ctx) {
    location.replace(homeFor(ctx.role));
  };

  /* 馆藏检索与图书文件 */
  PAGES.catalog = function (ctx) {
    var keywordInput = document.getElementById('kw');
    keywordInput.value = new URLSearchParams(location.search).get('keyword') || '';
    var state = { keyword: keywordInput.value.trim(), category: '', items: [], reserved: {}, ready: true };
    var assetDialog = document.getElementById('asset-dialog');
    var assetList = document.getElementById('asset-list');
    var assetEditor = document.getElementById('asset-editor');
    var assetForm = document.getElementById('asset-upload');
    var assetKind = document.getElementById('asset-kind');
    var assetFile = document.getElementById('asset-file');
    var assetUploadButton = document.getElementById('asset-upload-button');
    var assetFeedback = document.getElementById('asset-feedback');
    var canManageAssets = ctx.role === 'librarian';
    var selectedBook = null;
    assetEditor.hidden = !canManageAssets;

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
        var actions = '<button type="button" class="sm act-assets" data-id="' + esc(b.book_id) + '">文件</button> ';
        if (ctx.role === 'student') {
          actions += canBorrow
            ? '<button class="sm primary act-borrow" data-id="' + b.book_id + '">借出</button> '
            : '<button class="sm act-borrow" data-id="' + b.book_id + '" disabled>暂无库存</button> ';
          actions += state.reserved[b.book_id]
            ? '<button class="sm act-reserve" data-id="' + b.book_id + '" data-active="false">取消预约</button>'
            : '<button class="sm act-reserve" data-id="' + b.book_id + '" data-active="true">预约</button>';
        }
        var total = (b.total_count === undefined || b.total_count === null) ? '—' : b.total_count;
        var cover = '<span class="cover-sm">无封面' + (b.cover_url
          ? '<img src="' + esc(b.cover_url) + '" alt="" referrerpolicy="no-referrer" loading="lazy" decoding="async" ' +
            'onload="this.classList.add(\'cover-loaded\');">'
          : '') + '</span>';
        return '<tr>' +
          bookNumberCell(b) +
          '<td>' + cover + '</td>' +
          '<td>' + esc(b.title) + '</td>' +
          '<td>' + esc(b.category) + '</td>' +
          '<td class="num"><span class="badge' + (canBorrow ? '' : ' zero') + '">' + esc(avail) + '</span></td>' +
          '<td class="num">' + esc(total) + '</td>' +
          '<td>' + actions + '</td>' +
          '</tr>';
      }).join('');
      host.innerHTML = '<table><thead><tr>' +
        BOOK_NUMBER_HEADER + '<th>封面</th><th>书名</th><th>分类</th>' +
        '<th class="num">可借</th><th class="num">馆藏</th><th>操作</th>' +
        '</tr></thead><tbody>' + rows + '</tbody></table>';

      host.querySelectorAll('.act-borrow').forEach(function (btn) {
        btn.addEventListener('click', function () { borrow(btn); });
      });
      host.querySelectorAll('.act-reserve').forEach(function (btn) {
        btn.addEventListener('click', function () { reserve(btn); });
      });
      host.querySelectorAll('.act-assets').forEach(function (btn) {
        btn.addEventListener('click', function () { openAssets(btn.dataset.id); });
      });
    }

    function setAssetFeedback(text, isError) {
      assetFeedback.textContent = text;
      assetFeedback.classList.toggle('error', isError);
    }

    function updateAssetChooser() {
      var type = BOOK_FILE_TYPES[assetKind.value];
      assetFile.value = '';
      assetFile.accept = type.accept;
      assetForm.querySelector('label[for="asset-file"]').textContent = '文件（' + type.formats + '）';
    }

    function openAssets(bookId) {
      var item = state.items.find(function (candidate) { return String(candidate.book_id) === bookId; });
      selectedBook = { id: bookId, request: 0 };
      document.getElementById('asset-title').textContent = item ? item.title + ' · 文件' : '图书文件';
      assetForm.reset();
      assetUploadButton.textContent = '上传';
      assetUploadButton.disabled = false;
      assetKind.disabled = false;
      assetFile.disabled = false;
      updateAssetChooser();
      setAssetFeedback('', false);
      assetList.innerHTML = '<div class="empty">加载中…</div>';
      assetDialog.showModal();
      loadAssets(selectedBook);
    }

    function loadAssets(book) {
      var request = ++book.request;
      return api(bookAssetsPath(book.id)).then(function (res) {
        if (book !== selectedBook || request !== book.request) { return; }
        var items = pickList(res);
        if (!items.length) {
          assetList.innerHTML = '<div class="empty">暂无封面和附件。</div>';
          return;
        }
        assetList.innerHTML = '<table><thead><tr><th>文件名</th><th>类型</th><th>操作</th></tr></thead><tbody>' +
          items.map(function (item) {
            var type = BOOK_FILE_TYPES[item.kind];
            var label = item.current_cover ? '当前封面' : (type ? type.label : '文件');
            return '<tr data-id="' + esc(item.asset_id) + '"><td>' + esc(item.original_name) + '</td><td>' +
              esc(label) + '</td><td><button type="button" class="sm act-asset-access">获取链接</button> ' +
              (canManageAssets ? '<button type="button" class="sm act-asset-delete">删除</button> ' : '') +
              '<span class="asset-link"></span></td></tr>';
          }).join('') + '</tbody></table>';
      }).catch(function (err) {
        if (book !== selectedBook || request !== book.request) { return; }
        assetList.innerHTML = '<button type="button" class="sm act-asset-retry">重新加载</button>';
        setAssetFeedback(err.message, true);
      });
    }

    assetDialog.addEventListener('close', function () { selectedBook = null; });
    assetKind.addEventListener('change', updateAssetChooser);

    assetList.addEventListener('click', async function (event) {
      var button = event.target.closest('button');
      var book = selectedBook;
      if (!button || !book) { return; }
      if (button.classList.contains('act-asset-retry')) {
        setAssetFeedback('', false);
        await loadAssets(book);
        return;
      }
      var row = button.closest('tr');
      var path = bookAssetsPath(book.id) + '/' + encodeURIComponent(row.dataset.id);
      var deleting = button.classList.contains('act-asset-delete');
      if (deleting && !window.confirm('删除文件“' + row.cells[0].textContent + '”？')) { return; }
      var saved = lock(button, deleting ? '删除中…' : '签发中…');
      setAssetFeedback('', false);
      try {
        if (deleting) {
          await api(path, { method: 'DELETE' });
          if (book === selectedBook) {
            setAssetFeedback('文件已删除', false);
          }
          if (selectedBook && selectedBook.id === book.id) { await loadAssets(selectedBook); }
          await load();
        } else {
          var access = await api(path + '/access');
          if (book !== selectedBook || !row.isConnected) { return; }
          var url = new URL(access.url);
          var loopback = url.hostname === 'localhost' || url.hostname === '127.0.0.1';
          if (url.protocol !== 'https:' && !(url.protocol === 'http:' && loopback)) {
            throw new Error('文件链接无效，请重新获取');
          }
          var link = document.createElement('a');
          link.href = url.href;
          link.target = '_blank';
          link.rel = 'noopener noreferrer';
          link.textContent = '打开文件';
          link.addEventListener('click', function (e) {
            if (Date.now() >= Date.parse(access.expires_at)) {
              e.preventDefault();
              setAssetFeedback('文件链接已过期，请重新获取', true);
              link.remove();
            }
          });
          row.querySelector('.asset-link').replaceChildren(link);
        }
      } catch (err) {
        if (book === selectedBook) { setAssetFeedback(err.message, true); }
      } finally {
        unlock(button, saved);
      }
    });

    assetForm.addEventListener('submit', async function (event) {
      event.preventDefault();
      var book = selectedBook;
      var file = assetFile.files[0];
      if (!book || !file || !canManageAssets || assetUploadButton.disabled) { return; }
      var saved = lock(assetUploadButton, '上传中…');
      assetKind.disabled = true;
      assetFile.disabled = true;
      setAssetFeedback('', false);
      try {
        await uploadBookFile(book.id, assetKind.value, file);
        if (book === selectedBook) {
          assetFile.value = '';
          setAssetFeedback('文件上传成功', false);
        }
        if (selectedBook && selectedBook.id === book.id) { await loadAssets(selectedBook); }
        await load();
      } catch (err) {
        if (book === selectedBook) { setAssetFeedback(err.message, true); }
      } finally {
        if (book === selectedBook) {
          unlock(assetUploadButton, saved);
          assetKind.disabled = false;
          assetFile.disabled = false;
        }
      }
    });

    function borrow(btn) {
      var bookId = Number(btn.dataset.id);
      var requestId = newRequestId();               /* 每次写操作新生成一个 UUID */
      var saved = lock(btn, '提交中…');
      api('/api/circulation/checkout', {
        method: 'POST',
        body: { bookId: bookId, requestId: requestId }
      }).then(function (r) {
        toast('借出成功，书目编号 ' + r.book_id + '，当前可借 ' + r.available_count + ' 本，应还 ' + r.due_on, 'ok');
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
      state.keyword = keywordInput.value.trim();
      state.category = document.getElementById('cat').value.trim();
      load();
    });
    document.getElementById('reset').addEventListener('click', function () {
      keywordInput.value = '';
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
        records.innerHTML = '<table><thead><tr>' + BOOK_NUMBER_HEADER + '<th>借出日</th>' +
          '<th>应还日</th><th>当前状态</th><th>操作</th></tr></thead><tbody>' +
          loans.map(function (loan) {
            var returned = loan.returned_on;
            return '<tr>' + bookNumberCell(loan) + '<td>' + esc(loan.borrowed_on) + '</td><td>' +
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

    function loadTitleMap() {
      return api('/api/books?page=1&size=50').then(function (res) {
        var items = pickList(res);
        items.forEach(function (b) { titles[b.book_id] = b.title; });
      }, function () { /* 馆藏接口未就绪时退回显示编号 */ });
    }

    function nameOf(bookId) {
      return titles[bookId] ? esc(titles[bookId]) : '书目编号 ' + esc(bookId);
    }

    function load() {
      return Promise.all([
        api('/api/circulation/loans'),
        api('/api/circulation/reservations')
      ]).then(function (out) {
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
        var delta = Number.isInteger(l.days_until_due) ? l.days_until_due : null;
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
        '<th class="num">名次</th>' + BOOK_NUMBER_HEADER + '<th>书名</th>' +
        '<th class="num">借阅次数</th><th class="num">当前可借</th>' +
        '</tr></thead><tbody>' + items.map(function (b) {
          var rank = (b.rank === undefined || b.rank === null) ? '' : b.rank;
          var rc = (rank !== '' && rank <= 3) ? ' class="row-top"' : '';
          return '<tr' + rc + '>' +
            '<td class="num">' + esc(rank) + '</td>' +
            bookNumberCell(b) +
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
        host.innerHTML = '<div class="empty">暂无符合条件的专业推荐。</div>';
        return;
      }
      host.innerHTML = '<table><thead><tr>' +
        '<th class="num">顺序</th>' + BOOK_NUMBER_HEADER + '<th>书名</th>' +
        '<th class="num">本专业借阅次数</th><th class="num">当前可借</th>' +
        '</tr></thead><tbody>' + items.map(function (b, i) {
          return '<tr>' +
            '<td class="num">' + (i + 1) + '</td>' +
            bookNumberCell(b) +
            '<td>' + esc(b.title) + '</td>' +
            '<td class="num">' + esc(b.borrow_count) + '</td>' +
            '<td class="num"><span class="badge' + (b.available_count > 0 ? '' : ' zero') + '">' +
              esc(b.available_count) + (b.available_count === 0 ? '（不可借）' : '') + '</span></td>' +
            '</tr>';
        }).join('') + '</tbody></table>';
    }, function (e) {
      document.getElementById('list').innerHTML =
        '<div class="empty">加载失败：' + esc(e.message) + '</div>';
    });
  };

  /* 相似借阅推荐：学生本人（D-W3-1）
   * 接口：GET /api/recommendations/similar
   *   → { snapshot_id, expires_at,
   *       items: [{ book_id, title, available_count, support_count, max_overlap,
   *                 evidence: [{ display_code, common_books: [{book_id, title}] }] }] }
   * 导出：GET /api/recommendations/similar/{snapshotId}/export（同一次快照） */
  PAGES.similar = function () {
    var path = '/api/recommendations/similar';
    var snapBox = document.getElementById('snapshot');
    var host = document.getElementById('list');
    var refreshButton = document.getElementById('refresh-similar');
    var exportButton = document.getElementById('export-csv');
    var feedback = document.getElementById('export-feedback');
    var snap = '';

    function render(res) {
      var items = pickList(res);
      if (!res || !res.snapshot_id) { throw new Error('未生成快照，请重新查询'); }
      snap = res.snapshot_id;
      snapBox.innerHTML = '本次快照 <code>' + esc(snap) + '</code>　有效期至 ' +
        esc(String(res.expires_at || '').replace('T', ' ').slice(0, 19)) + '（北京时间）';

      if (!items.length) {
        host.innerHTML = '<div class="empty">暂无相似推荐。</div>';
        return;
      }

      host.innerHTML = items.map(function (it) {
        var evidence = it.evidence || [];
        var rows = evidence.map(function (e) {
          var books = (e.common_books || []).map(function (b) { return esc(b.title); })
            .join('、') || '—';
          return '<tr><td>' + esc(e.display_code) + '</td><td>' + books + '</td></tr>';
        }).join('');
        return '<div class="card">' +
          '<div class="row" style="align-items:center;justify-content:space-between;margin-bottom:8px">' +
            '<span><span class="text-muted">书目编号 ' + esc(it.book_id) + ' · </span><strong>' + esc(it.title) + '</strong></span>' +
            '<span>' +
              '<span class="badge' + (it.available_count > 0 ? '' : ' zero') + '">可借 ' +
                esc(it.available_count) + '</span> ' +
              '<span class="badge">支持 ' + esc(it.support_count) + ' 人</span> ' +
              '<span class="badge">最多共同借阅 ' + esc(it.max_overlap) + ' 本</span>' +
            '</span>' +
          '</div>' +
          '<details' + (rows ? '' : ' open') + '>' +
            '<summary class="sub">展开依据（参照学生代号与共同书目）</summary>' +
            '<table><thead><tr><th>参照学生代号</th><th>共同借阅书目</th></tr></thead>' +
            '<tbody>' + (rows || '<tr><td colspan="2" class="text-muted">无依据明细</td></tr>') +
            '</tbody></table>' +
          '</details>' +
          '</div>';
      }).join('');
    }

    function query() {
      var saved = lock(refreshButton, '查询中…');
      exportButton.disabled = true;
      feedback.hidden = true;
      snap = '';
      snapBox.textContent = '正在生成快照…';
      host.innerHTML = '<div class="empty">加载中…</div>';
      api(path).then(render).catch(function (e) {
        snap = '';
        snapBox.textContent = '快照生成失败';
        host.innerHTML = '<div class="empty">加载失败：' + esc(e.message) + '</div>';
      }).finally(function () {
        unlock(refreshButton, saved);
        exportButton.disabled = !snap;
      });
    }

    // 仅翻译网页下载的列名，保留接口约定、UTF-8 BOM 和原始 CSV 数据行。
    async function readerCsv(blob) {
      var labels = {
        book_id: '书目编号', title: '书名', available_count: '可借册数',
        support_count: '支持人数', max_overlap: '最多共同借阅册数',
        reference_students: '参照学生代号', evidence: '推荐依据'
      };
      var prefix = new Uint8Array(await blob.slice(0, 1024).arrayBuffer());
      var end = prefix.indexOf(10);
      if (end < 0) { throw new Error('无法读取导出表头，请重新查询'); }
      var columns = new TextDecoder().decode(prefix.subarray(0, end)).trim().split(',');
      var header = columns.map(function (key) { return labels[key] || key; }).join(',');
      return new Blob(['\uFEFF', header, '\r\n', blob.slice(end + 1)], { type: blob.type });
    }

    refreshButton.addEventListener('click', query);
    exportButton.addEventListener('click', function () {
      if (!snap || exportButton.disabled) { return; }
      var saved = lock(exportButton, '导出中…');
      refreshButton.disabled = true;
      feedback.hidden = true;
      api(path + '/' + encodeURIComponent(snap) + '/export', { responseType: 'csv' }).then(async function (blob) {
        if (!blob.size) { throw new Error('导出文件为空，请重新查询'); }
        var link = document.createElement('a');
        var url = URL.createObjectURL(await readerCsv(blob));
        link.href = url;
        link.download = 'similar-recommendation-' + snap + '.csv';
        document.body.appendChild(link);
        try {
          link.click();
        } finally {
          link.remove();
          // 等浏览器取走文件后再释放地址。
          setTimeout(function () { URL.revokeObjectURL(url); }, 60000);
        }
      }).catch(function (e) {
        if ([401, 403, 404, 410].indexOf(e.status) >= 0) {
          snap = '';
          if (e.status === 401 || e.status === 403) {
            // 其他标签页可能已切换账号，隐藏原账号的数据并刷新身份。
            host.textContent = '';
            snapBox.textContent = '当前账号无法访问该快照';
            if (e.status === 403) { api('/api/auth/me').then(renderNav).catch(function () {}); }
          }
        }
        feedback.textContent = '导出失败：' + (e instanceof TypeError ? '请检查网络后重试' : e.message);
        feedback.hidden = false;
      }).finally(function () {
        unlock(exportButton, saved);
        exportButton.disabled = !snap;
        refreshButton.disabled = false;
      });
    });
    query();
  };

  /* 采购建议：采购员（D-W2-1，三态：待同步 / 暂不可用 / 暂无建议） */
  PAGES.purchase = function () {
    var refreshButton = document.getElementById('refresh-purchase');
    var banner = document.getElementById('status');
    var host = document.getElementById('list');
    var nextPoll = null;

    function syncState(item) {
      if (item.sync_state === 'PENDING' || item.sync_state === 'pending_sync') { return 'pending_sync'; }
      if (item.sync_state === 'UNAVAILABLE' || item.sync_state === 'unavailable' || item.suggested_qty == null) {
        return 'unavailable';
      }
      return 'ok';
    }

    function render(res) {
      var items = pickList(res).filter(function (item) {
        return syncState(item) !== 'ok' || item.suggested_qty > 0;
      });
      var status = (res && res.status) || 'ok';
      var statusMap = {
        pending_sync: ['待同步', 'warn'],
        unavailable: ['暂不可用', 'off'],
        error: ['暂不可用', 'off'],
        ok: ['正常', '']
      };
      var meta = statusMap[status] || [status, 'off'];
      banner.innerHTML = '云端建议状态：<span class="badge ' + meta[1] + '">' + esc(meta[0]) + '</span>';

      if (!items.length) {
        var emptyText = status === 'ok' ? '暂无采购建议。' : meta[0] + '，请稍后刷新。';
        host.innerHTML = '<div class="empty">' + esc(emptyText) + '</div>';
        return;
      }
      host.innerHTML = '<table><thead><tr>' +
        BOOK_NUMBER_HEADER + '<th>书名</th><th class="num">预约人数</th>' +
        '<th class="num">当前可借</th><th>建议采购量</th><th>书目版本</th><th>计算时间（北京时间）</th>' +
        '</tr></thead><tbody>' + items.map(function (b) {
          var state = syncState(b);
          var cell;
          if (state === 'pending_sync') {
            cell = '<span class="badge warn">待同步</span>';
          } else if (state === 'unavailable') {
            cell = '<span class="badge off">暂不可用</span>';
          } else {
            cell = '<strong>' + esc(b.suggested_qty) + '</strong> 本';
          }
          return '<tr>' +
            bookNumberCell(b) +
            '<td>' + esc(b.title) + '</td>' +
            '<td class="num">' + esc(b.reservation_count === undefined ? b.reservations : b.reservation_count) + '</td>' +
            '<td class="num">' + esc(b.available_count) + '</td>' +
            '<td>' + cell + '</td>' +
            '<td class="num">' + esc(b.version) + '</td>' +
            '<td>' + (b.computed_at ? esc(new Date(b.computed_at).toLocaleString('zh-CN', {
              timeZone: 'Asia/Shanghai', hour12: false
            })) : '—') + '</td>' +
            '</tr>';
        }).join('') + '</tbody></table>';
    }

    function load(attemptsLeft) {
      clearTimeout(nextPoll);
      var saved = lock(refreshButton, '刷新中…');
      api('/api/purchase/suggestions').then(function (res) {
        render(res);
        var stillPending = res.status === 'pending_sync' || pickList(res).some(function (item) {
          return syncState(item) === 'pending_sync';
        });
        if (stillPending && attemptsLeft > 0) {
          nextPoll = setTimeout(function () { load(attemptsLeft - 1); }, 1000);
        }
      }).catch(function (e) {
        host.innerHTML = '<div class="empty">加载失败：' + esc(e.message) + '</div>';
        banner.innerHTML = '云端建议状态：<span class="badge off">暂不可用</span>';
      }).finally(function () {
        unlock(refreshButton, saved);
      });
    }

    refreshButton.addEventListener('click', function () { load(8); });
    load(8);
  };

  /* 演示控制台：图书馆管理员（D-W2-1）
   * 接口：GET /api/admin/clock 读当前业务日期；PUT /api/admin/clock 写，
   *       body { sim_date: "YYYY-MM-DD" }，传 null 表示恢复真实日期。 */
  PAGES.demo = function () {
    var reminderButton = document.getElementById('trigger-reminders');
    var reminderResult = document.getElementById('reminder-result');

    function show(snap) {
      var host = document.getElementById('clock-now');
      if (!host) { return; }
      var today = snap && snap.today ? snap.today : null;
      var ver = (snap && snap.clock_version !== undefined) ? snap.clock_version : null;
      host.innerHTML = '当前业务日期：<strong>' + esc(today || '（真实日期）') + '</strong>' +
        (ver === null ? '' : '　<span class="badge">日期版本 ' + esc(ver) + '</span>');
      var inp = document.getElementById('sim-date');
      if (inp && today) { inp.value = today; }
    }

    function load() {
      return api('/api/admin/clock').then(show, function (e) {
        var host = document.getElementById('clock-now');
        if (host) { host.innerHTML = '读取失败：' + esc(e.message); }
        if (e.code === 'EXPERIMENTAL_CLOCK_DISABLED') {
          reminderButton.disabled = true;
          reminderResult.textContent = e.message;
        }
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
    reminderButton.addEventListener('click', function () {
      var saved = lock(reminderButton, '触发中…');
      reminderResult.textContent = '';
      api('/api/admin/reminders/trigger', { method: 'POST' }).then(function (result) {
        reminderResult.textContent = '本次处理 ' + result.accepted_count + ' 条到期提醒。';
        toast(reminderResult.textContent, 'ok');
      }).catch(function (e) {
        reminderResult.textContent = '触发失败：' + e.message;
        toast(reminderResult.textContent, 'err');
      }).finally(function () {
        unlock(reminderButton, saved);
      });
    });

    var panel = document.getElementById('demo-reset-panel');
    if (panel) {
      var path = '/api/admin/demo/reset';
      var dialog = document.getElementById('demo-reset-dialog');
      var restore = document.getElementById('reset-demo');
      var resultBox = document.getElementById('demo-reset-result');
      api(path).then(function (status) {
        panel.hidden = !status.enabled;
      }).catch(function (e) {
        toast('无法读取演示恢复权限：' + e.message, 'err');
      });
      restore.addEventListener('click', function () { dialog.showModal(); });
      document.getElementById('cancel-demo-reset').addEventListener('click', function () {
        dialog.close();
      });
      document.getElementById('confirm-demo-reset').addEventListener('click', async function () {
        if (!dialog.open || restore.disabled) { return; }
        dialog.close();
        var saved = lock(restore, '正在恢复…');
        var controls = [setBtn, resetBtn, reminderButton].filter(function (b) { return !b.disabled; });
        controls.forEach(function (b) { b.disabled = true; });
        resultBox.hidden = true;
        resultBox.classList.remove('success');
        try {
          var result = await api(path, { method: 'POST', body: { confirm: true } });
          reminderResult.textContent = '';
          show({ today: result.checks.sim_date, clock_version: 1 });
          resultBox.classList.add('success');
          resultBox.textContent = '已恢复初始数据。《人工智能概论》可借 ' +
            result.checks.book_115_available + ' 册，已有 ' + result.checks.book_115_active_reservations +
            ' 人预约。请刷新其他演示窗口。';
        } catch (e) {
          resultBox.textContent = '未能确认恢复结果。' + e.message;
        } finally {
          resultBox.hidden = false;
          controls.forEach(function (b) { b.disabled = false; });
          unlock(restore, saved);
        }
      });
    }
    load();
  };

  /* 新书登记：图书馆管理员 */
  PAGES['book-new'] = function () {
    var form = document.getElementById('form');
    var btn = document.getElementById('submit');
    var fields = document.getElementById('book-fields');
    var nextBook = document.getElementById('book-new-reset');
    var result = document.getElementById('result');
    var resultText = document.getElementById('book-result-text');
    var resultLink = document.getElementById('book-result-link');
    var title = document.getElementById('title');
    var uploads = [
      { kind: 'cover', input: document.getElementById('book-cover') },
      { kind: 'attachment', input: document.getElementById('book-attachment') }
    ];
    var book = null;
    var draft = null;

    function resetForm() {
      book = null;
      draft = null;
      form.reset();
      fields.disabled = false;
      btn.textContent = '登记';
      nextBook.hidden = true;
    }

    nextBook.addEventListener('click', function () {
      resetForm();
      title.focus();
    });

    form.addEventListener('submit', async function (e) {
      e.preventDefault();
      if (btn.disabled) { return; }
      var bookTitle = title.value.trim();
      var category = document.getElementById('category').value.trim();
      var count = Number(document.getElementById('count').value);
      if (!book && (!bookTitle || !category || !Number.isInteger(count) || count < 0)) {
        toast('书名、分类必填，初始可借数量须为非负整数', 'err');
        return;
      }
      btn.disabled = true;
      btn.textContent = book ? '上传中…' : '登记中…';
      nextBook.disabled = true;
      fields.disabled = true;
      uploads.forEach(function (entry) { entry.input.disabled = true; });
      try {
        if (!book) {
          if (!draft || draft.title !== bookTitle || draft.category !== category || draft.totalCount !== count) {
            draft = { title: bookTitle, category: category, totalCount: count, requestId: newRequestId() };
          }
          book = await api('/api/books', { method: 'POST', body: draft });
        }
        btn.textContent = '上传中…';
        var summary = '登记成功，书目编号 ' + book.book_id + '，可借 ' + book.available_count + ' 本，版本 ' + book.version + '。';
        resultLink.href = 'catalog.html?keyword=' + encodeURIComponent(book.title);
        var failures = [];
        var uploaded = [];
        for (var entry of uploads) {
          var file = entry.input.files[0];
          if (!file) { continue; }
          var label = BOOK_FILE_TYPES[entry.kind].label;
          try {
            await uploadBookFile(book.book_id, entry.kind, file);
            entry.input.value = '';
            uploaded.push(label);
          } catch (err) {
            failures.push(label + '上传失败（' + err.message + '）');
          }
        }
        if (uploaded.length) { summary += uploaded.join('、') + '已上传。'; }
        if (failures.length) {
          summary += failures.join('。') + '。可重试或从馆藏补传。';
          btn.textContent = '重试上传';
          nextBook.hidden = false;
        } else {
          resetForm();
        }
        resultText.textContent = summary;
        result.classList.toggle('success', !failures.length);
        result.hidden = false;
      } catch (err) {
        toast('登记失败：' + err.message, 'err');
        btn.textContent = '登记';
        fields.disabled = false;
        result.hidden = true;
      } finally {
        btn.disabled = false;
        nextBook.disabled = false;
        uploads.forEach(function (entry) { entry.input.disabled = false; });
      }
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
          '<th class="num">账号编号</th><th>登录名</th><th>角色</th><th>专业</th><th>学生代号</th><th>状态</th><th>操作</th>' +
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
