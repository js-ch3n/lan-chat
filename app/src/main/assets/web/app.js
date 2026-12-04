/* LAN Chat 浏览器客户端：原生 JavaScript，无任何外部依赖。
 * 所有用户文本内容都通过 textContent 渲染，避免 XSS；
 * 图片只加载服务器 /media/ 下的地址，来源不可被用户消息伪造。 */
(function () {
  'use strict';

  // ---------- 常量 ----------
  var RETRY_BASE_MS = 1000;
  var RETRY_MAX_MS = 30000;
  var PING_INTERVAL_MS = 20000;
  var PONG_DEAD_MS = 35000;
  var ACK_TIMEOUT_MS = 10000;
  var HTTP_TIMEOUT_MS = 10000;
  var HISTORY_LIMIT = 50;
  var CATCH_UP_LIMIT = 200;
  var ROOMS_POLL_MS = 5000;

  // 图片：客户端先压缩，再上传原始字节
  var IMAGE_MAX_DIM = 1600;
  var IMAGE_QUALITY = 0.85;
  var IMAGE_MAX_SOURCE_BYTES = 24 * 1024 * 1024;
  var DESKTOP_MIN_WIDTH = 900;

  var SCRAMBLE_POOL = '▓▒░#%&@$*+=<>/\\|ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';
  var reduceMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  // ---------- 工具 ----------
  function $(id) { return document.getElementById(id); }
  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined && text !== null) e.textContent = String(text);
    return e;
  }
  function pad(n) { return (n < 10 ? '0' : '') + n; }
  function fmtTime(sec) {
    if (!sec) return '';
    var d = new Date(sec * 1000);
    return pad(d.getHours()) + ':' + pad(d.getMinutes());
  }
  function nowSec() { return Math.floor(Date.now() / 1000); }
  function uid() { return 'c-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10); }
  function backoff(attempt) {
    var base = Math.min(RETRY_BASE_MS * Math.pow(2, attempt - 1), RETRY_MAX_MS);
    return Math.round(base + Math.random() * base * 0.2);
  }
  function noop() {}
  function isCoarsePointer() { return window.matchMedia && window.matchMedia('(pointer: coarse)').matches; }
  function isDesktop() { return window.innerWidth >= DESKTOP_MIN_WIDTH; }

  var main = $('chat-main');
  function isNearBottom() { return main.scrollHeight - main.scrollTop - main.clientHeight < 80; }
  function scrollToBottom(smooth) {
    main.scrollTo({ top: main.scrollHeight, behavior: smooth ? 'smooth' : 'auto' });
  }

  // ---------- 氛围细节：涟漪 / 乱码解码 ----------
  document.addEventListener('pointerdown', function (ev) {
    var host = ev.target && ev.target.closest ? ev.target.closest('.press') : null;
    if (!host || reduceMotion) return;
    var rect = host.getBoundingClientRect();
    var size = Math.max(rect.width, rect.height) * 2;
    var span = document.createElement('span');
    span.className = 'ripple';
    span.style.width = size + 'px';
    span.style.height = size + 'px';
    span.style.left = (ev.clientX - rect.left - size / 2) + 'px';
    span.style.top = (ev.clientY - rect.top - size / 2) + 'px';
    host.appendChild(span);
    setTimeout(function () { if (span.parentNode) span.parentNode.removeChild(span); }, 700);
  }, { passive: true });

  /** 乱码解码：字符先随机闪现，再自左向右逐位锁定为真实文字 */
  function scrambleText(node, text, duration) {
    if (!node) return;
    text = text == null ? '' : String(text);
    if (reduceMotion) { node.textContent = text; return; }
    if (node._scrambleRaf) cancelAnimationFrame(node._scrambleRaf);
    var len = text.length;
    if (!len) { node.textContent = ''; return; }
    var ms = duration || Math.min(760, 260 + len * 34);
    var start = 0;
    node.classList.add('decoding');
    function frame(now) {
      if (!start) start = now;
      var p = Math.min(1, (now - start) / ms);
      var revealed = Math.floor(p * len);
      var out = '';
      for (var i = 0; i < len; i++) {
        var ch = text.charAt(i);
        if (i < revealed || ch === ' ' || ch === '\n') out += ch;
        else out += SCRAMBLE_POOL.charAt(Math.floor(Math.random() * SCRAMBLE_POOL.length));
      }
      node.textContent = out;
      if (p < 1) node._scrambleRaf = requestAnimationFrame(frame);
      else { node.textContent = text; node.classList.remove('decoding'); node._scrambleRaf = 0; }
    }
    node._scrambleRaf = requestAnimationFrame(frame);
  }

  // ---------- API ----------
  function ApiError(code, message, status) {
    this.name = 'ApiError';
    this.code = code;
    this.message = message;
    this.status = status;
  }
  ApiError.prototype = Object.create(Error.prototype);

  function api(method, path, body, token) {
    var controller = new AbortController();
    var timer = setTimeout(function () { controller.abort(); }, HTTP_TIMEOUT_MS);
    var opts = { method: method, signal: controller.signal, headers: {} };
    if (token) opts.headers['Authorization'] = 'Bearer ' + token;
    if (body !== undefined) {
      opts.headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(body);
    }
    return fetch(path, opts).then(function (res) {
      return res.text().then(function (text) {
        var data = null;
        try { data = text ? JSON.parse(text) : null; } catch (e) { data = null; }
        if (!res.ok) {
          throw new ApiError((data && data.code) || ('HTTP_' + res.status), (data && data.error) || ('请求失败（HTTP ' + res.status + '）'), res.status);
        }
        return data;
      });
    }, function (err) {
      if (err && err.name === 'AbortError') throw new ApiError('TIMEOUT', '请求超时，请检查网络', 0);
      throw new ApiError('NETWORK', '无法连接服务器，请确认已连接主机热点', 0);
    }).finally(function () { clearTimeout(timer); });
  }

  /** 在 token 失效（服务器重启）时自动重建会话并重试一次 */
  function withSession(fn) {
    return fn(state.token).catch(function (e) {
      if (e instanceof ApiError && e.status === 401) {
        return api('POST', '/api/v1/session', { nickname: state.nickname }).then(function (s) {
          state.token = s.token;
          state.userId = s.user_id;
          return fn(state.token);
        });
      }
      throw e;
    });
  }

  // ---------- 状态 ----------
  var state = {
    token: null,
    userId: null,
    nickname: '',
    rooms: [],
    roomId: null,
    roomName: '',
    items: [],           // 聊天项（消息 + 系统消息）
    seenIds: new Set(),  // 已知的服务器 messageId（去重）
    seenSys: new Set(),  // 已知的系统消息 id
    pending: {},         // clientMessageId -> item（等待 ack）
    ackTimers: {},
    seq: 0,
    hasEarlier: false,
    loadingEarlier: false,
    online: [],
    ws: null,
    wsState: 'idle',     // idle | connecting | open | reconnecting
    wsRoomId: null,      // 当前 WebSocket 所在的聊天室
    reconnectAttempt: 0,
    reconnectTimer: null,
    pingTimer: null,
    lastPongAt: 0,
    roomsTimer: null,
    manualClose: false,
    bannerTimer: null,
    uploading: null,     // { previewUrl, url, blob, progress, xhr }
  };

  function isConnected() { return state.ws && state.ws.readyState === WebSocket.OPEN && state.wsState === 'open'; }

  // ---------- 视图切换 ----------
  var views = { entry: $('view-entry'), rooms: $('view-rooms'), chat: $('view-chat') };
  var currentView = 'entry';
  function showView(name) {
    Object.keys(views).forEach(function (k) { views[k].classList.toggle('hidden', k !== name); });
    currentView = name;
    if (name === 'rooms') startRoomsPolling(); else stopRoomsPolling();
    if (name !== 'chat') {
      // 离开聊天页时收起移动端抽屉；桌面端侧栏的显隐由 syncSidebarLayout 决定
      sidebar.classList.remove('open');
      $('sidebar-backdrop').classList.add('hidden');
    }
    syncSidebarLayout();
  }

  // ---------- 横幅 ----------
  function showBanner(text, kind, autoHideMs) {
    var banner = $('conn-banner');
    clearTimeout(state.bannerTimer);
    banner.classList.remove('hidden', 'ok', 'err');
    if (kind) banner.classList.add(kind);
    banner.textContent = text;
    if (autoHideMs) state.bannerTimer = setTimeout(hideBanner, autoHideMs);
  }
  function hideBanner() { $('conn-banner').classList.add('hidden'); }
  function updateConnBanner() {
    if (!state.roomId || currentView !== 'chat') { if (state.wsState === 'idle') hideBanner(); }
    switch (state.wsState) {
      case 'open': hideBanner(); break;
      case 'connecting': showBanner('正在连接聊天服务器…'); break;
      case 'reconnecting': showBanner('连接已断开，正在重连（第 ' + state.reconnectAttempt + ' 次）…'); break;
      default: break;
    }
    renderHeader();
  }

  // ---------- 入口 ----------
  var savedNickname = '';
  try { savedNickname = localStorage.getItem('lanchat.nickname') || ''; } catch (e) { savedNickname = ''; }
  $('nickname').value = savedNickname;

  api('GET', '/health').then(function (h) {
    $('server-info').textContent = '服务器版本 ' + (h && h.version ? h.version : '') + ' · ' + location.host;
  }).catch(function () {
    $('server-info').textContent = '无法连接服务器 (' + location.host + ')';
  });

  // 首屏标题逐个解码
  var entryTitle = document.querySelector('[data-scramble="LAN Chat"]');
  if (entryTitle) scrambleText(entryTitle, 'LAN Chat', 900);

  function enter(nickname) {
    var name = nickname.trim();
    if (!name) { showEntryError('请输入昵称（1-20 个字符）'); return; }
    if (name.length > 20) { showEntryError('昵称不能超过 20 个字符'); return; }
    $('btn-enter').disabled = true;
    api('POST', '/api/v1/session', { nickname: name }).then(function (s) {
      state.token = s.token;
      state.userId = s.user_id;
      state.nickname = s.nickname;
      try { localStorage.setItem('lanchat.nickname', state.nickname); } catch (e) { /* ignore */ }
      return loadRooms();
    }).then(function () {
      $('btn-enter').disabled = false;
      if (state.rooms.length === 1) {
        joinRoom(state.rooms[0].id).catch(function (e) {
          showView('rooms');
          showBanner(e.message || '加入聊天室失败', 'err', 3000);
        });
      } else {
        showView('rooms');
      }
    }).catch(function (e) {
      $('btn-enter').disabled = false;
      showEntryError(e.message || '进入失败');
    });
  }
  function showEntryError(msg) {
    var p = $('entry-error');
    p.textContent = msg;
    p.classList.remove('hidden');
  }
  $('entry-form').addEventListener('submit', function (ev) { ev.preventDefault(); enter($('nickname').value); });

  // ---------- 聊天室列表 ----------
  function loadRooms() {
    return withSession(function (token) { return api('GET', '/api/v1/rooms', undefined, token); }).then(function (r) {
      state.rooms = (r && r.rooms) || [];
      renderRooms();
    });
  }
  function renderRooms() {
    var list = $('rooms-list');
    list.textContent = '';
    if (!state.rooms.length) {
      list.appendChild(el('div', 'muted', '还没有聊天室，在下方创建一个吧'));
    }
    state.rooms.forEach(function (room) {
      var card = el('button', 'room-card press');
      card.type = 'button';
      var avatar = el('div', 'avatar', (room.name || '?').charAt(0).toUpperCase());
      var body = el('div', 'body');
      body.appendChild(el('div', 'name', room.name));
      body.appendChild(el('div', 'meta', (room.member_count || 0) + ' 人加入 · ' + (room.online_count || 0) + ' 人在线'));
      card.appendChild(avatar);
      card.appendChild(body);
      card.appendChild(el('div', 'go', '›'));
      card.addEventListener('click', function () {
        card.disabled = true;
        joinRoom(room.id).catch(function (e) { card.disabled = false; showBanner(e.message || '加入失败', 'err', 3000); });
      });
      list.appendChild(card);
    });
    $('me-badge').textContent = state.nickname;
    $('rooms-sub').textContent = location.host + ' · 以「' + state.nickname + '」身份登录';
  }
  function startRoomsPolling() {
    stopRoomsPolling();
    state.roomsTimer = setInterval(function () {
      if (state.token && currentView === 'rooms') loadRooms().catch(noop);
    }, ROOMS_POLL_MS);
  }
  function stopRoomsPolling() {
    if (state.roomsTimer) { clearInterval(state.roomsTimer); state.roomsTimer = null; }
  }
  $('create-room-form').addEventListener('submit', function (ev) {
    ev.preventDefault();
    var name = $('new-room-name').value.trim();
    if (!name) return;
    withSession(function (token) { return api('POST', '/api/v1/rooms', { name: name }, token); }).then(function (room) {
      $('new-room-name').value = '';
      return loadRooms().then(function () { joinRoom(room.id); });
    }).catch(function (e) { showBanner(e.message || '创建失败', 'err', 3000); });
  });
  $('btn-leave-server').addEventListener('click', leaveServer);

  function leaveServer() {
    disconnectSocket();
    clearUpload();
    state.token = null;
    state.userId = null;
    state.rooms = [];
    state.roomId = null;
    showView('entry');
  }

  // ---------- 加入聊天室 ----------
  function joinRoom(roomId) {
    return withSession(function (token) { return api('POST', '/api/v1/rooms/' + roomId + '/join', {}, token); }).then(function (join) {
      var isDifferentRoom = state.roomId !== join.room.id;
      state.roomId = join.room.id;
      state.roomName = join.room.name;
      if (isDifferentRoom) resetConversation();
      mergeMessages(join.messages || []);
      state.hasEarlier = (join.messages || []).length >= HISTORY_LIMIT;
      renderAll();
      showView('chat');
      scrollToBottom(false);
      ensureSocket();
      return withSession(function (token) { return api('GET', '/api/v1/users/online?roomId=' + join.room.id, undefined, token); })
        .then(function (r) { setOnline((r && r.users) || []); })
        .catch(noop);
    });
  }
  function resetConversation() {
    clearAckTimers();
    clearUpload();
    state.items = [];
    state.seenIds = new Set();
    state.seenSys = new Set();
    state.pending = {};
    state.seq = 0;
    state.hasEarlier = false;
    state.loadingEarlier = false;
    state.online = [];
  }
  $('btn-back').addEventListener('click', function () {
    // 返回列表：断开 WebSocket（在列表页不需要保持在线）
    disconnectSocket();
    clearUpload();
    state.roomId = null;
    state.roomName = '';
    resetConversation();
    showView('rooms');
    loadRooms().catch(noop);
  });

  // ---------- 消息模型 ----------
  function mergeMessages(list) {
    var changed = false;
    list.forEach(function (p) {
      var pendingItem = p.clientMessageId && state.pending[p.clientMessageId];
      if (state.seenIds.has(p.messageId)) {
        if (pendingItem) { promotePending(pendingItem, p); changed = true; }
        return;
      }
      state.seenIds.add(p.messageId);
      if (pendingItem) {
        promotePending(pendingItem, p);
      } else {
        state.items.push({
          kind: 'msg', key: 'm-' + p.messageId, messageId: p.messageId, clientMessageId: p.clientMessageId || null,
          senderId: p.senderId, senderName: p.senderName, content: p.content, imageUrl: p.imageUrl || null,
          createdAt: p.createdAt, mine: p.senderId === state.userId, status: 'sent', error: null, seq: 0,
        });
      }
      changed = true;
    });
    if (changed) resort();
    return changed;
  }
  function promotePending(item, p) {
    item.messageId = p.messageId;
    item.key = 'm-' + p.messageId;
    item.createdAt = p.createdAt;
    item.status = 'sent';
    item.error = null;
    if (p.imageUrl !== undefined) item.imageUrl = p.imageUrl || item.imageUrl;
    delete state.pending[item.clientMessageId];
    clearAck(item.clientMessageId);
  }
  function resort() {
    state.items.sort(function (a, b) {
      var ka = sortKey(a), kb = sortKey(b);
      if (ka[0] !== kb[0]) return ka[0] - kb[0];
      if (ka[1] !== kb[1]) return ka[1] - kb[1];
      return ka[2] - kb[2];
    });
  }
  function sortKey(it) {
    if (it.kind === 'sys') return [it.at, 1, 0];
    if (it.messageId === null) return [Number.MAX_SAFE_INTEGER, 2, it.seq];
    return [it.createdAt, 0, it.messageId];
  }
  function maxServerId() {
    var max = 0;
    for (var i = 0; i < state.items.length; i++) {
      var it = state.items[i];
      if (it.kind === 'msg' && it.messageId !== null && it.messageId > max) max = it.messageId;
    }
    return max;
  }
  function minServerId() {
    var min = null;
    for (var i = 0; i < state.items.length; i++) {
      var it = state.items[i];
      if (it.kind === 'msg' && it.messageId !== null && (min === null || it.messageId < min)) min = it.messageId;
    }
    return min;
  }
  function addSystem(id, text) {
    if (state.seenSys.has(id)) return;
    state.seenSys.add(id);
    state.items.push({ kind: 'sys', key: 's-' + id, id: id, text: text, at: nowSec() });
    resort();
    var near = isNearBottom();
    renderMessages();
    if (near) scrollToBottom(true);
  }
  function findItem(cid) {
    for (var i = 0; i < state.items.length; i++) {
      if (state.items[i].kind === 'msg' && state.items[i].clientMessageId === cid) return state.items[i];
    }
    return null;
  }
  function failPending(reason) {
    var changed = false;
    Object.keys(state.pending).forEach(function (cid) {
      var it = state.pending[cid];
      it.status = 'failed';
      it.error = reason;
      delete state.pending[cid];
      changed = true;
    });
    if (changed) renderMessages();
  }
  function clearAck(cid) {
    if (state.ackTimers[cid]) { clearTimeout(state.ackTimers[cid]); delete state.ackTimers[cid]; }
  }
  function clearAckTimers() {
    Object.keys(state.ackTimers).forEach(clearAck);
  }

  // ---------- 发送 ----------
  function send() {
    var text = $('input').value;
    var upload = state.uploading;
    if (!text.trim() && !(upload && upload.url)) return;
    if (text.length > 2000) { showBanner('消息不能超过 2000 个字符', 'err', 2500); return; }
    if (!state.roomId) return;
    if (upload && !upload.url) { showBanner('图片还在上传，请稍候…', 'ok', 2000); return; }
    var cid = uid();
    var item = {
      kind: 'msg', key: 'c-' + cid, messageId: null, clientMessageId: cid, senderId: state.userId,
      senderName: state.nickname, content: text, imageUrl: upload ? upload.url : null,
      createdAt: nowSec(), mine: true, status: 'pending', error: null, seq: ++state.seq,
    };
    state.pending[cid] = item;
    state.items.push(item);
    $('input').value = '';
    autosize();
    clearUpload();
    updateSendBtn();
    renderMessages();
    scrollToBottom(false);
    deliver(item);
  }
  function deliver(item) {
    if (!isConnected()) {
      item.status = 'failed';
      item.error = '尚未连接服务器';
      delete state.pending[item.clientMessageId];
      renderMessages();
      return;
    }
    try {
      state.ws.send(JSON.stringify({
        type: 'message.send',
        payload: {
          clientMessageId: item.clientMessageId,
          roomId: state.roomId,
          content: item.content || '',
          imageUrl: item.imageUrl || undefined,
        },
      }));
    } catch (e) {
      item.status = 'failed';
      item.error = '发送失败';
      delete state.pending[item.clientMessageId];
      renderMessages();
      return;
    }
    clearAck(item.clientMessageId);
    state.ackTimers[item.clientMessageId] = setTimeout(function () {
      var pending = state.pending[item.clientMessageId];
      if (pending) {
        pending.status = 'failed';
        pending.error = '服务器未确认（超时）';
        delete state.pending[item.clientMessageId];
        renderMessages();
      }
    }, ACK_TIMEOUT_MS);
  }
  function retry(cid) {
    var item = findItem(cid);
    if (!item) return;
    item.status = 'pending';
    item.error = null;
    item.seq = ++state.seq;
    state.pending[cid] = item;
    renderMessages();
    deliver(item);
  }

  // ---------- 图片：选择 / 压缩 / 上传 ----------
  var input = $('input');
  $('send-form').addEventListener('submit', function (ev) { ev.preventDefault(); send(); });

  $('btn-image').addEventListener('click', function () { $('file-image').click(); });
  $('file-image').addEventListener('change', function (ev) {
    var file = ev.target.files && ev.target.files[0];
    ev.target.value = '';
    if (file) acceptImageFile(file);
  });
  $('upload-cancel').addEventListener('click', function (ev) { ev.preventDefault(); ev.stopPropagation(); clearUpload(); });

  function acceptImageFile(file) {
    if (!file.type || file.type.indexOf('image/') !== 0) {
      showBanner('只能发送图片文件', 'err', 2500);
      return;
    }
    if (file.size > IMAGE_MAX_SOURCE_BYTES) {
      showBanner('图片太大（超过 24 MB）', 'err', 3000);
      return;
    }
    clearUpload();
    var upload = {
      previewUrl: URL.createObjectURL(file),
      url: null,
      blob: null,
      progress: 0,
      xhr: null,
      cancelled: false,
    };
    state.uploading = upload;
    $('upload-thumb').src = upload.previewUrl;
    $('upload-preview').classList.remove('hidden');
    $('upload-preview').classList.add('uploading');
    updateSendBtn();

    compressImage(file).then(function (blob) {
      if (upload.cancelled) return;
      if (!blob) throw new Error('图片解码失败');
      upload.blob = blob;
      return startUpload(upload);
    }).catch(function (err) {
      if (upload.cancelled) return;
      showBanner((err && err.message) || '图片处理失败', 'err', 3000);
      clearUpload();
    });
  }

  function compressImage(file) {
    // iPhone 的 HEIC 等浏览器无法解码的格式，直接走原图上传（能解码与否交给 <img>）
    return loadBitmap(file).then(function (bitmap) {
      var w = bitmap.width;
      var h = bitmap.height;
      var scale = Math.min(1, IMAGE_MAX_DIM / Math.max(w, h));
      var cw = Math.max(1, Math.round(w * scale));
      var ch = Math.max(1, Math.round(h * scale));
      var canvas = document.createElement('canvas');
      canvas.width = cw;
      canvas.height = ch;
      var ctx = canvas.getContext('2d');
      if (file.type !== 'image/jpeg') {
        ctx.fillStyle = '#ffffff';
        ctx.fillRect(0, 0, cw, ch);
      }
      ctx.drawImage(bitmap, 0, 0, cw, ch);
      if (bitmap.close) bitmap.close();
      return new Promise(function (resolve) {
        if (!canvas.toBlob) { resolve(file); return; }
        canvas.toBlob(function (blob) { resolve(blob || file); }, 'image/jpeg', IMAGE_QUALITY);
      });
    });
  }

  function loadBitmap(file) {
    if (window.createImageBitmap) {
      return createImageBitmap(file).catch(function () { return loadImageElement(file); });
    }
    return loadImageElement(file);
  }

  function loadImageElement(file) {
    return new Promise(function (resolve, reject) {
      var img = new Image();
      var url = URL.createObjectURL(file);
      img.onload = function () { resolve(img); };
      img.onerror = function () { URL.revokeObjectURL(url); reject(new Error('无法读取该图片')); };
      img.src = url;
    });
  }

  function startUpload(upload) {
    return new Promise(function (resolve, reject) {
      var xhr = new XMLHttpRequest();
      upload.xhr = xhr;
      xhr.open('POST', '/api/v1/uploads');
      xhr.setRequestHeader('Authorization', 'Bearer ' + state.token);
      xhr.setRequestHeader('Content-Type', 'application/octet-stream');
      xhr.upload.onprogress = function (ev) {
        if (ev.lengthComputable) {
          upload.progress = ev.loaded / ev.total;
          updateSendBtn();
        }
      };
      xhr.onload = function () {
        if (upload.cancelled) return;
        if (xhr.status >= 200 && xhr.status < 300) {
          var data = null;
          try { data = JSON.parse(xhr.responseText); } catch (e) { data = null; }
          if (!data || !data.url) { reject(new Error('服务器未返回图片地址')); return; }
          upload.url = data.url;
          upload.progress = 1;
          $('upload-preview').classList.remove('uploading');
          updateSendBtn();
          resolve(data.url);
          return;
        }
        var msg = '图片上传失败';
        try {
          var err = JSON.parse(xhr.responseText);
          if (err && err.error) msg = err.error;
        } catch (e) { /* ignore */ }
        if (xhr.status === 401) {
          // 服务器重启导致会话失效：重建会话后重试一次
          api('POST', '/api/v1/session', { nickname: state.nickname }).then(function (s) {
            state.token = s.token;
            state.userId = s.user_id;
            return startUpload(upload);
          }).then(resolve, reject);
          return;
        }
        reject(new Error(msg));
      };
      xhr.onerror = function () { reject(new Error('图片上传失败，请检查网络')); };
      xhr.send(upload.blob || new Blob([]));
    });
  }

  function clearUpload() {
    var upload = state.uploading;
    if (!upload) return;
    upload.cancelled = true;
    if (upload.xhr) { try { upload.xhr.abort(); } catch (e) { /* ignore */ } }
    if (upload.previewUrl) URL.revokeObjectURL(upload.previewUrl);
    state.uploading = null;
    $('upload-preview').classList.add('hidden');
    $('upload-preview').classList.remove('uploading');
    $('upload-thumb').removeAttribute('src');
    updateSendBtn();
  }

  // 拖拽与粘贴图片
  ['dragenter', 'dragover'].forEach(function (type) {
    document.addEventListener(type, function (ev) {
      if (currentView !== 'chat') return;
      if (!ev.dataTransfer || Array.prototype.indexOf.call(ev.dataTransfer.types || [], 'Files') < 0) return;
      ev.preventDefault();
      $('send-form').classList.add('drag-over');
    });
  });
  document.addEventListener('dragleave', function (ev) {
    if (ev.relatedTarget) return;
    $('send-form').classList.remove('drag-over');
  });
  document.addEventListener('drop', function (ev) {
    if (currentView !== 'chat') return;
    var files = ev.dataTransfer && ev.dataTransfer.files;
    if (!files || !files.length) return;
    ev.preventDefault();
    $('send-form').classList.remove('drag-over');
    acceptImageFile(files[0]);
  });
  document.addEventListener('paste', function (ev) {
    if (currentView !== 'chat') return;
    var items = ev.clipboardData && ev.clipboardData.items;
    if (!items) return;
    for (var i = 0; i < items.length; i++) {
      if (items[i].type && items[i].type.indexOf('image/') === 0) {
        var file = items[i].getAsFile();
        if (file) { ev.preventDefault(); acceptImageFile(file); return; }
      }
    }
  });

  input.addEventListener('keydown', function (ev) {
    // 桌面端 Enter 发送，Shift+Enter 换行；触屏设备保留换行
    if (ev.key === 'Enter' && !ev.shiftKey && !ev.isComposing && !isCoarsePointer()) {
      ev.preventDefault();
      send();
    }
  });
  input.addEventListener('input', function () { autosize(); updateSendBtn(); });
  function autosize() {
    input.style.height = 'auto';
    input.style.height = Math.min(input.scrollHeight, 148) + 'px';
  }
  function updateSendBtn() {
    $('btn-send').disabled = !input.value.trim() && !(state.uploading && state.uploading.url);
  }

  // ---------- 渲染 ----------
  function renderAll() { renderHeader(); renderMessages(); renderUsers(); }

  function renderHeader() {
    var roomNameNode = $('room-name');
    if (roomNameNode.textContent !== state.roomName && !roomNameNode.classList.contains('decoding')) {
      scrambleText(roomNameNode, state.roomName, 620);
    }
    var sub = '';
    if (state.online.length) sub += state.online.length + ' 人在线';
    if (state.wsState === 'reconnecting') sub += (sub ? ' · ' : '') + '正在重连…';
    else if (state.wsState === 'connecting') sub += (sub ? ' · ' : '') + '连接中…';
    $('room-sub').textContent = sub;
    var badge = $('online-badge');
    if (state.online.length) { badge.textContent = state.online.length > 99 ? '99+' : String(state.online.length); badge.classList.remove('hidden'); }
    else badge.classList.add('hidden');
  }

  function buildMessageNode(it) {
    var wrap = el('div', 'msg ' + (it.mine ? 'me' : 'other') + (it.status === 'failed' ? ' failed' : ''));
    wrap.dataset.key = it.key;
    if (!it.mine) wrap.appendChild(el('div', 'sender', it.senderName));
    if (it.imageUrl) {
      var media = el('div', 'bubble media');
      var img = document.createElement('img');
      img.src = it.imageUrl;
      img.alt = '图片消息';
      img.loading = 'lazy';
      img.decoding = 'async';
      img.addEventListener('click', function () { openLightbox(it.imageUrl); });
      media.appendChild(img);
      if (it.content) media.appendChild(el('div', 'caption', it.content));
      wrap.appendChild(media);
    } else {
      wrap.appendChild(el('div', 'bubble', it.content));
    }
    var meta = el('div', 'meta');
    meta.appendChild(el('span', 'time', fmtTime(it.createdAt)));
    if (it.mine) {
      if (it.status === 'pending') meta.appendChild(el('span', 'status pending', '发送中…'));
      else if (it.status === 'failed') {
        var retryBtn = el('span', 'status failed', '发送失败 · 重试');
        retryBtn.title = it.error || '';
        retryBtn.addEventListener('click', function () { retry(it.clientMessageId); });
        meta.appendChild(retryBtn);
      }
    }
    wrap.appendChild(meta);
    return wrap;
  }

  function renderMessages() {
    var near = isNearBottom();
    var prevHeight = main.scrollHeight;
    var prevTop = main.scrollTop;
    var frag = document.createDocumentFragment();
    $('btn-load-earlier').classList.toggle('hidden', !state.hasEarlier);
    if (!state.items.length) {
      var empty = el('div', 'empty-state');
      empty.appendChild(el('strong', null, '这里还很安静'));
      empty.appendChild(document.createTextNode('说点什么，或把图片拖进窗口'));
      frag.appendChild(empty);
    }
    state.items.forEach(function (it) {
      if (it.kind === 'sys') { frag.appendChild(el('div', 'system', it.text)); return; }
      frag.appendChild(buildMessageNode(it));
    });
    var box = $('messages');
    box.textContent = '';
    box.appendChild(frag);
    if (near) scrollToBottom(false);
    else main.scrollTop = prevTop + (main.scrollHeight - prevHeight);
  }

  $('btn-load-earlier').addEventListener('click', function () {
    if (state.loadingEarlier || !state.hasEarlier || !state.roomId) return;
    var before = minServerId();
    if (before === null) return;
    state.loadingEarlier = true;
    var prevHeight = main.scrollHeight;
    withSession(function (token) { return api('GET', '/api/v1/rooms/' + state.roomId + '/messages?beforeId=' + before + '&limit=' + HISTORY_LIMIT, undefined, token); })
      .then(function (r) {
        mergeMessages(r.messages || []);
        state.hasEarlier = !!r.hasMore;
        // 保持当前可见内容位置不变
        var prevTop = main.scrollTop;
        renderMessages();
        main.scrollTop = prevTop + (main.scrollHeight - prevHeight);
        state.loadingEarlier = false;
      })
      .catch(function () { state.loadingEarlier = false; });
  });

  function setOnline(list) {
    var seen = new Set();
    state.online = [];
    list.forEach(function (u) {
      if (seen.has(u.userId)) return;
      seen.add(u.userId);
      state.online.push({ userId: u.userId, nickname: u.nickname });
    });
    state.online.sort(function (a, b) { return a.nickname.localeCompare(b.nickname, 'zh'); });
    renderUsers();
    renderHeader();
  }

  function renderUsers() {
    var list = $('users-list');
    list.textContent = '';
    state.online.forEach(function (u) {
      var li = el('li', u.userId === state.userId ? 'me' : '');
      li.appendChild(el('div', 'avatar', (u.nickname || '?').charAt(0).toUpperCase()));
      li.appendChild(el('span', 'name', u.nickname + (u.userId === state.userId ? '（我）' : '')));
      li.appendChild(el('span', 'dot'));
      list.appendChild(li);
    });
    $('online-count').textContent = state.online.length;
    renderGooStack();
  }

  /** 侧栏顶部的黏性融合头像堆：相邻圆形色块会像液体一样黏在一起 */
  function renderGooStack() {
    var stack = $('online-stack');
    if (!stack) return;
    stack.textContent = '';
    var shown = Math.min(state.online.length, 4);
    for (var i = 0; i < shown; i++) stack.appendChild(el('span', 'goo-dot'));
    if (state.online.length === 0) stack.classList.add('hidden');
    else stack.classList.remove('hidden');
  }

  // ---------- 灯箱 ----------
  var lightbox = $('lightbox');
  function openLightbox(url) {
    if (!url) return;
    $('lightbox-img').src = url;
    lightbox.classList.remove('hidden');
    document.body.style.overflow = 'hidden';
    $('lightbox-close').focus();
  }
  function closeLightbox() {
    lightbox.classList.add('hidden');
    $('lightbox-img').removeAttribute('src');
    document.body.style.overflow = '';
  }
  $('lightbox').addEventListener('click', function (ev) {
    if (ev.target === lightbox) closeLightbox();
  });
  $('lightbox-close').addEventListener('click', closeLightbox);
  document.addEventListener('keydown', function (ev) {
    if (ev.key === 'Escape' && !lightbox.classList.contains('hidden')) closeLightbox();
  });

  // ---------- 侧栏：移动端抽屉 / 桌面端常驻两列 ----------
  var sidebar = $('sidebar');

  /** 桌面端：侧栏显示与否通过 #view-chat.no-side 切换整列网格 */
  function syncSidebarLayout() {
    if (isDesktop()) {
      sidebar.classList.remove('open');
      $('sidebar-backdrop').classList.add('hidden');
      views.chat.classList.toggle('no-side', sidebar.classList.contains('hidden'));
    } else {
      views.chat.classList.remove('no-side');
      if (!sidebar.classList.contains('open')) sidebar.classList.add('hidden');
    }
  }
  function openSidebar() {
    if (isDesktop()) {
      sidebar.classList.remove('hidden');
      syncSidebarLayout();
      return;
    }
    sidebar.classList.remove('hidden');
    sidebar.classList.add('open');
    $('sidebar-backdrop').classList.remove('hidden');
  }
  function closeSidebar() {
    sidebar.classList.remove('open');
    $('sidebar-backdrop').classList.add('hidden');
    if (isDesktop()) {
      sidebar.classList.add('hidden');
      syncSidebarLayout();
    } else {
      sidebar.classList.add('hidden');
    }
  }
  $('btn-users').addEventListener('click', function () {
    if (isDesktop() && !sidebar.classList.contains('hidden')) closeSidebar();
    else openSidebar();
  });
  $('btn-close-sidebar').addEventListener('click', closeSidebar);
  $('sidebar-backdrop').addEventListener('click', closeSidebar);
  window.addEventListener('resize', syncSidebarLayout);

  // ---------- WebSocket ----------
  function wsUrl() {
    var proto = location.protocol === 'https:' ? 'wss://' : 'ws://';
    return proto + location.host + '/ws?token=' + encodeURIComponent(state.token) + '&roomId=' + state.roomId;
  }
  function ensureSocket() {
    if (state.manualClose) state.manualClose = false;
    if (state.ws && (state.ws.readyState === WebSocket.OPEN || state.ws.readyState === WebSocket.CONNECTING)) {
      if (state.wsState === 'open' && state.wsRoomId !== state.roomId) {
        state.wsRoomId = state.roomId;
        state.ws.send(JSON.stringify({ type: 'room.join', payload: { roomId: state.roomId } }));
      }
      return;
    }
    connectSocket();
  }
  function connectSocket() {
    if (!state.token || !state.roomId) return;
    clearTimeout(state.reconnectTimer);
    state.reconnectTimer = null;
    var ws;
    try {
      ws = new WebSocket(wsUrl());
    } catch (e) {
      scheduleReconnect();
      return;
    }
    state.ws = ws;
    state.wsState = 'connecting';
    updateConnBanner();
    ws.onopen = function () {
      if (ws !== state.ws) return;
      state.wsState = 'open';
      state.wsRoomId = state.roomId;
      state.reconnectAttempt = 0;
      state.lastPongAt = Date.now();
      updateConnBanner();
      startPing();
      catchUp();
    };
    ws.onmessage = function (ev) { if (ws === state.ws) handleFrame(ev.data); };
    ws.onclose = function (ev) { if (ws === state.ws) onSocketClosed(ev); };
    ws.onerror = function () { /* 随后会触发 onclose */ };
  }
  function disconnectSocket() {
    state.manualClose = true;
    stopPing();
    clearTimeout(state.reconnectTimer);
    state.reconnectTimer = null;
    var ws = state.ws;
    state.ws = null;
    state.wsState = 'idle';
    clearAckTimers();
    if (ws) {
      try { ws.close(1000, 'leave'); } catch (e) { /* ignore */ }
    }
    updateConnBanner();
  }
  function onSocketClosed(ev) {
    state.ws = null;
    stopPing();
    failPending('连接已断开');
    if (state.manualClose || !state.roomId) {
      state.wsState = 'idle';
      updateConnBanner();
      return;
    }
    state.wsState = 'reconnecting';
    updateConnBanner();
    if (ev && ev.code === 4001) {
      // 会话失效（服务器重启）：重建会话后立即重连
      api('POST', '/api/v1/session', { nickname: state.nickname }).then(function (s) {
        state.token = s.token;
        state.userId = s.user_id;
        scheduleReconnect(true);
      }).catch(function () { scheduleReconnect(false); });
      return;
    }
    scheduleReconnect(false);
  }
  function scheduleReconnect(immediate) {
    if (state.reconnectTimer || !state.roomId) return;
    state.reconnectAttempt++;
    var delay = immediate ? 0 : backoff(state.reconnectAttempt);
    updateConnBanner();
    state.reconnectTimer = setTimeout(function () {
      state.reconnectTimer = null;
      if (!state.roomId || state.manualClose) return;
      connectSocket();
    }, delay);
  }
  function startPing() {
    stopPing();
    state.pingTimer = setInterval(function () {
      if (!isConnected()) return;
      var now = Date.now();
      if (now - state.lastPongAt > PONG_DEAD_MS) {
        try { state.ws.close(); } catch (e) { /* ignore */ }
        return;
      }
      try { state.ws.send(JSON.stringify({ type: 'ping', payload: { t: Math.floor(now / 1000) } })); } catch (e) { /* ignore */ }
    }, PING_INTERVAL_MS);
  }
  function stopPing() {
    if (state.pingTimer) { clearInterval(state.pingTimer); state.pingTimer = null; }
  }
  function catchUp() {
    if (!state.roomId) return;
    var roomId = state.roomId;
    var afterId = maxServerId();
    api('GET', '/api/v1/rooms/' + roomId + '/messages?afterId=' + afterId + '&limit=' + CATCH_UP_LIMIT, undefined, state.token)
      .then(function (r) {
        if (roomId !== state.roomId) return;
        if (r && r.messages && r.messages.length) {
          var near = isNearBottom();
          mergeMessages(r.messages);
          renderMessages();
          if (near) scrollToBottom(true);
        }
      })
      .catch(noop);
  }
  function handleFrame(text) {
    var frame;
    try { frame = JSON.parse(text); } catch (e) { return; }
    var p = frame.payload || {};
    switch (frame.type) {
      case 'message.new':
        if (p.roomId === state.roomId) {
          var near = isNearBottom();
          mergeMessages([p]);
          renderMessages();
          if (near) scrollToBottom(true);
        }
        break;
      case 'message.ack': {
        var item = state.pending[p.clientMessageId];
        clearAck(p.clientMessageId);
        if (item) {
          promotePending(item, { messageId: p.messageId, createdAt: p.createdAt, clientMessageId: p.clientMessageId });
          resort();
          renderMessages();
        }
        break;
      }
      case 'message.error': {
        var failed = state.pending[p.clientMessageId];
        clearAck(p.clientMessageId);
        if (failed) {
          failed.status = 'failed';
          failed.error = p.error || '发送失败';
          delete state.pending[p.clientMessageId];
          renderMessages();
          if (failed.imageUrl) showBanner(p.error || '图片消息发送失败', 'err', 3000);
        }
        break;
      }
      case 'presence.update':
        if (p.roomId === state.roomId) setOnline(p.users || []);
        break;
      case 'presence.online':
        addSystem('join-' + p.userId, p.nickname + ' 加入了聊天室');
        break;
      case 'presence.offline':
        addSystem('leave-' + p.userId, p.nickname + ' 离开了聊天室');
        break;
      case 'room.joined':
        if (p.room) { state.roomName = p.room.name; renderHeader(); }
        break;
      case 'pong':
        state.lastPongAt = Date.now();
        break;
      case 'error':
        if (p.code === 'UNAUTHORIZED') {
          try { state.ws.close(); } catch (e) { /* ignore */ }
        } else if (p.error) {
          showBanner(p.error, 'err', 3000);
        }
        break;
      default:
        break;
    }
  }

  // ---------- 网络事件 ----------
  window.addEventListener('offline', function () {
    showBanner('网络已断开，请检查 Wi-Fi 连接', 'err');
  });
  window.addEventListener('online', function () {
    if (state.roomId && !isConnected()) scheduleReconnect(true);
    else hideBanner();
  });
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden && state.roomId && !state.manualClose && !isConnected() && !state.reconnectTimer) scheduleReconnect(true);
    if (!document.hidden && currentView === 'rooms') loadRooms().catch(noop);
  });

  // 初始视图
  showView('entry');
})();
