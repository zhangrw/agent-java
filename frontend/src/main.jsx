import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { Bubble, Conversations, Sender, XProvider } from '@ant-design/x';
import { Alert, Button, Dropdown, Input, Modal, Popover, Select, Space, Tag } from 'antd';
import { createParser } from 'eventsource-parser';
import './style.css';

async function connect(path, token, payload, signal, onEvent, cursor) {
  const response = await fetch(path, {
    method: 'POST', signal,
    headers: { ...(cursor ? { 'Last-Event-ID': cursor } : {}), Authorization: 'Bearer ' + token, 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify(payload),
  });
  if (!response.ok) throw Object.assign(new Error('请求失败（HTTP ' + response.status + '）'), { status: response.status });
  const parser = createParser({ onEvent: event => onEvent(JSON.parse(event.data), event.id) });
  for await (const chunk of response.body.pipeThrough(new TextDecoderStream())) parser.feed(chunk);
}

function App() {
  const [account, setAccount] = useState(null);
  const [token, setToken] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function login(value) {
    setBusy(true);
    setError('');
    try {
      const response = await fetch('/api/me', { headers: { Authorization: 'Bearer ' + value } });
      if (!response.ok) throw new Error(response.status === 401 ? '个人令牌无效或已停用' : '无法连接服务');
      const { username } = await response.json();
      sessionStorage.setItem('agent-account-token', value);
      setAccount({ username, token: value });
      setToken('');
    } catch (failure) {
      sessionStorage.removeItem('agent-account-token');
      setError(failure.message);
    } finally { setBusy(false); }
  }
  function logout() {
    sessionStorage.removeItem('agent-account-token');
    setAccount(null);
  }
  useEffect(() => {
    sessionStorage.removeItem('agent-token');
    const saved = sessionStorage.getItem('agent-account-token');
    if (saved) login(saved);
  }, []);
  if (account) return <Workbench key={account.username} {...account} logout={logout} />;
  return <Modal title="登录 Agent 工作台" open closable={false} footer={null}>
    <form className="connection-form" onSubmit={event => { event.preventDefault(); login(token.trim()); }}>
      <label>个人访问令牌<Input.Password value={token} onChange={event => setToken(event.target.value)} /></label>
      {error && <Alert type="error" title={error} />}
      <Button type="primary" htmlType="submit" disabled={!token.trim() || busy} loading={busy}>登录</Button>
    </form>
  </Modal>;
}

function Workbench({ username, token, logout }) {
  const sessionKey = 'agent-session:' + username;
  const listKey = 'agent-sessions:' + username;
  const [session, setSession] = useState(localStorage.getItem(sessionKey) || 'default');
  const [connection, setConnection] = useState(null);
  const activeConnection = useRef(null);
  const [connectionError, setConnectionError] = useState('');
  const [settings, setSettings] = useState(false);
  const [sessionAction, setSessionAction] = useState(null);
  const [sessions, setSessions] = useState(() => {
    try { return JSON.parse(localStorage.getItem(listKey)) || [{ key: 'default', label: '默认会话' }]; }
    catch { return [{ key: 'default', label: '默认会话' }]; }
  });
  const [state, setState] = useState(null);
  const [model, setModel] = useState();
  const [skills, setSkills] = useState([]);
  const [effort, setEffort] = useState('default');
  const [attachments, setAttachments] = useState([]);
  const picker = useRef(null);
  const [value, setValue] = useState('');
  const [error, setError] = useState('');
  const anchor = useRef(null);

  useEffect(() => {
    if (!connection) return;
    const controller = new AbortController();
    let timer;
    let cursor;
    async function watch() {
      try {
        await connect(connection.path, connection.token, { action: 'watch' }, controller.signal, (result, id) => {
          if (activeConnection.current !== connection) return;
          cursor = id;
          setState(result);
          setConnectionError('');
        }, cursor);
        if (!controller.signal.aborted && activeConnection.current === connection) {
          setConnectionError('连接已断开，正在重连。');
        }
      } catch (failure) {
        if (!controller.signal.aborted && activeConnection.current === connection) {
          if (failure.status === 401) { logout(); return; }
          setConnectionError(failure.message);
        }
      }
      if (!controller.signal.aborted) timer = setTimeout(watch, 1500);
    }
    watch();
    return () => { controller.abort(); clearTimeout(timer); };
  }, [connection]);
  useEffect(() => { anchor.current?.scrollIntoView({ block: 'nearest' }); }, [state?.text, state?.history?.length]);

  function remember(id, title, existingOnly = false) {
    setSessions(previous => {
      const existing = previous.find(item => item.key === id);
      if (existingOnly && !existing) return previous;
      const next = existing
        ? previous.map(item => item.key === id && title ? { ...item, label: title } : item)
        : [{ key: id, label: title || '新会话' }, ...previous];
      localStorage.setItem(listKey, JSON.stringify(next));
      return next;
    });
  }
  function open(id = session, accessToken = token) {
    if (!/^[\w-]{1,64}$/.test(id)) return setError('会话 ID 只能包含字母、数字、下划线和连字符');
    localStorage.setItem(sessionKey, id);
    remember(id);
    setSession(id); setSettings(false); setError('');
    setState(null); setModel(undefined); setSkills([]); setAttachments([]); setEffort('default'); setValue('');
    setConnectionError('');
    const next = { id, token: accessToken, path: '/api/workbench/' + encodeURIComponent(username) + '/' + encodeURIComponent(id) };
    activeConnection.current = next;
    setConnection(next);
  }
  useEffect(() => {
    open(session);
    return () => { activeConnection.current = null; };
  }, []);
  function newSession() {
    open(crypto.randomUUID());
  }
  function removeSession(id) {
    const remaining = sessions.filter(item => item.key !== id);
    setSessions(remaining);
    localStorage.setItem(listKey, JSON.stringify(remaining));
    if (id !== (connection?.id || session)) return;
    if (remaining.length && connection) {
      open(remaining[0].key, connection.token);
      return;
    }
    activeConnection.current = null;
    setConnection(null);
    setConnectionError('');
    setState(null);
    setModel(undefined);
    setSkills([]);
    setAttachments([]);
    setEffort('default');
    setValue('');
    setError('');
    setSession(remaining[0]?.key || '');
    if (remaining.length) localStorage.setItem(sessionKey, remaining[0].key);
    else localStorage.removeItem(sessionKey);
  }
  async function action(payload) {
    if (!connection) return;
    const controller = new AbortController();
    try {
      await connect(connection.path, connection.token, payload, controller.signal, () => controller.abort());
      return activeConnection.current === connection;
    } catch (failure) {
      if (activeConnection.current !== connection) return false;
      if (controller.signal.aborted) return true;
      setError(failure.message);
    }
  }
  async function submit(message) {
    if (!message.trim()) return;
    if (!state) return;
    const id = connection.id;
    if (await action({ action: 'send', message, model: model || state.models[0], skills, effort: effort === 'default' ? null : effort, attachments })) {
      if (!state.current && !state.history.length && !state.pending.length) remember(id, message.trim().slice(0, 26), true);
      setValue(previous => previous === message ? '' : previous);
      setAttachments(previous => previous.filter(file => !attachments.includes(file)));
    }
  }
  function approve(confirmed) {
    const { replyId, toolCalls } = state.approval;
    return action({ action: 'approve', approval: { replyId, decisions: Object.fromEntries(toolCalls.map(tool => [tool.id, confirmed])) } });
  }
  async function addFiles(event) {
    const files = Array.from(event.target.files || []);
    event.target.value = '';
    if (files.some(file => !/\.(txt|md|csv|json|yaml|yml|log)$/i.test(file.name)) ||
        files.length + attachments.length > 4 || files.some(file => file.size > 64000)) {
      setError('请选择最多 4 个文本文件，总内容不超过 64,000 字符。');
      return;
    }
    try {
      const loaded = await Promise.all(files.map(async file => ({ name: file.name, text: await file.text() })));
      setAttachments(previous => {
        const combined = [...previous, ...loaded];
        return combined.length <= 4 && combined.reduce((length, file) => length + file.text.length, 0) <= 64000
          ? combined : previous;
      });
      if ([...attachments, ...loaded].reduce((length, file) => length + file.text.length, 0) > 64000)
        setError('附件总内容不能超过 64,000 字符。');
    } catch { setError('无法读取附件。'); }
  }
  function renderTurn(instruction, text, tools, status, failure, thinking) {
    return <article key={instruction.id}>
      <Bubble placement="end" content={instruction.message} />
      <div className="meta"><Tag>{instruction.model}</Tag>{status}{instruction.skills.length ? ' · ' + instruction.skills.join('、') : ''}</div>
      {tools.length > 0 && <details><summary>工具调用（{tools.length}）</summary>{tools.join('、')}</details>}
      {instruction.files?.length > 0 && <div className="meta">{instruction.files.map((file, index) => <Tag key={index}>{file}</Tag>)}</div>}
      {thinking && <details className="thinking" open={status === '执行中' ? true : undefined}>
        <summary>{status === '执行中' && !text ? '模型正在思考' : '模型思考'}</summary>
        <div>{thinking}</div>
      </details>}
      {text && <Bubble content={<div className="answer">{text}</div>} />}
      {failure && <Alert type="error" title={failure} />}
    </article>;
  }
  const hasTurns = Boolean(state?.history.length || state?.current || state?.pending.length);
  const suggestions = [
    ['计算与工具', '用工具计算 238 × 46，并说明结果。'],
    ['生成报告', '使用报告助手 Skill，列出一份项目周报提纲。'],
    ['拆解任务', '给我一份 Java Web 项目的上线检查清单。'],
  ];
  return <XProvider theme={{ token: { colorPrimary: '#3858d9', borderRadius: 10 } }}>
    <div className="workbench">
      <aside className="sidebar" aria-label="会话列表">
        <div className="brand"><span className="brand-mark" aria-hidden="true">✦</span><strong>Agent 工作台</strong></div>
        <Button block type="primary" onClick={newSession}>＋ 新会话</Button>
        <div className="side-label">最近会话</div>
        <Conversations items={sessions.map(item => ({
          ...item,
          label: <span className="session-row">
            <span className="session-title" title={item.label}>{item.label}</span>
            <Dropdown trigger={['click']} menu={{
              items: [{ key: 'rename', label: '重命名' }, { key: 'remove', label: '从列表移除', danger: true }],
              onClick: ({ key, domEvent }) => {
                domEvent.stopPropagation();
                setSessionAction({ type: key, id: item.key, title: item.label, draft: item.label });
              },
            }}>
              <Button type="text" size="small" className="session-menu"
                aria-label={`管理会话 ${item.label}`} title="会话操作"
                onKeyDown={event => {
                  if (event.key === 'Enter' || event.key === ' ') event.stopPropagation();
                }}
                onClick={event => event.stopPropagation()}>⋯</Button>
            </Dropdown>
          </span>,
        }))} activeKey={connection?.id || session} onActiveChange={id => open(id)} />
        <Button className="connection-button" type="text" onClick={() => setSettings(true)}>连接设置</Button>
      </aside>
      <main className="chat-panel">
        <header className="topbar">
          <strong>{sessions.find(item => item.key === (connection?.id || session))?.label || '会话'}</strong>
          <Space>
            {state?.pending.length > 0 && <Tag color="blue">排队 {state.pending.length}</Tag>}
            <Tag color={connectionError ? 'orange' : state ? 'green' : 'default'}>
              {connectionError ? '正在重连' : state ? '已连接' : '未连接'}
            </Tag>
            <Button type="text" onClick={() => setSettings(true)}>设置</Button>
          </Space>
        </header>
        <section className="transcript" aria-label="对话记录">
          <div className="chat-content">
            {error && !settings && <Alert type="error" title={error} closable onClose={() => setError('')} />}
            {connectionError && !settings && <Alert type="warning" title={connectionError} />}
            {!hasTurns && <div className="welcome">
              <span className="welcome-mark" aria-hidden="true">✦</span>
              <h1>今天想完成什么？</h1>
              <p>{state ? '选择一个示例，或输入你自己的指令。' : '连接后端后，即可开始对话和执行任务。'}</p>
              {!state && <Button type="primary" onClick={() => setSettings(true)}>连接后端</Button>}
              <div className="suggestions">
                {suggestions.map(([title, prompt]) => <button key={title} type="button" onClick={() => {
                  setValue(prompt);
                  if (!state) setSettings(true);
                }}><strong>{title}</strong><span>{prompt}</span></button>)}
              </div>
            </div>}
            {state?.history.map(turn => renderTurn(turn.instruction, turn.text, turn.tools, turn.status, turn.error, turn.thinking))}
            {state?.current && renderTurn(state.current, state.text, state.tools, state.approval ? '等待审批' : '执行中', state.error, state.thinking)}
            {state?.pending.map(turn => renderTurn(turn, '', [], '排队中'))}
            <div ref={anchor} />
          </div>
        </section>
        <footer className="composer">
          {state?.approval && <section className="approval">
            <strong>工具调用等待审批</strong>
            <pre>{JSON.stringify(state.approval.toolCalls, null, 2)}</pre>
            <Space><Button type="primary" onClick={() => approve(true)}>批准</Button><Button onClick={() => approve(false)}>拒绝</Button></Space>
          </section>}
          <div className="quick-actions" aria-label="快捷指令">
            {suggestions.map(([label, prompt]) => <Button size="small" key={label} onClick={() => setValue(prompt)}>{label}</Button>)}
          </div>
          <input hidden ref={picker} type="file" multiple accept=".txt,.md,.csv,.json,.yaml,.yml,.log" onChange={addFiles} />
          <Sender className="message-box" autoSize={{ minRows: 2, maxRows: 8 }} value={value}
            onChange={setValue} onSubmit={submit} disabled={!state} suffix={false}
            placeholder="输入指令，运行期间也可以继续发送"
            footer={<>
              {attachments.length > 0 && <div className="attachment-list">
                {attachments.map((file, index) => <Tag key={index} closable onClose={() =>
                  setAttachments(previous => previous.filter(item => item !== file))}>{file.name}</Tag>)}
              </div>}
              <div className="message-tools">
                <div className="message-options">
                  <Button shape="circle" aria-label="添加文本附件" title="添加文本附件" disabled={!state}
                    onClick={() => picker.current?.click()}>＋</Button>
                  <Popover trigger="click" title="选择 Skill" content={
                    <Select aria-label="技能" mode="multiple" placeholder="选择 Skill" value={skills}
                      style={{ minWidth: 220 }} options={state?.skills.map(item => ({ value: item, label: item }))} onChange={setSkills} />
                  }><Button shape="round" disabled={!state}>Skill{skills.length ? ` · ${skills.length}` : ''}</Button></Popover>
                  <Select aria-label="推理强度" title="仅在模型支持时调整推理强度" value={effort} disabled={!state} onChange={setEffort}
                    options={[{value:'default',label:'推理 · 默认'},{value:'low',label:'推理 · 低'},{value:'medium',label:'推理 · 中'},{value:'high',label:'推理 · 高'}]} />
                  <Select className="composer-model" aria-label="模型" placeholder="模型" value={model || state?.models[0]} disabled={!state}
                    options={state?.models.map(item => ({ value: item, label: item }))} onChange={setModel} />
                </div>
                <div className="message-actions">
                  {state?.paused
                    ? <Button shape="circle" aria-label="继续队列" title="继续队列" onClick={() => action({ action: 'resume' })}>▶</Button>
                    : state?.current && !state.approval && <Button shape="circle" aria-label="中断执行" title="中断执行"
                      onClick={() => action({ action: 'interrupt' })}>■</Button>}
                  <Button type="primary" shape="circle" className="send-button" aria-label="发送指令" title="发送指令"
                    disabled={!state || !value.trim()} onClick={() => submit(value)}>↑</Button>
                </div>
              </div>
            </>} />
        </footer>
      </main>
    </div>
    <Modal
      title={sessionAction?.type === 'rename' ? '重命名会话' : '从历史列表移除会话'}
      open={Boolean(sessionAction)}
      okText={sessionAction?.type === 'rename' ? '保存' : '移除'}
      cancelText="取消"
      okButtonProps={{
        danger: sessionAction?.type === 'remove',
        disabled: sessionAction?.type === 'rename' && !sessionAction.draft.trim(),
      }}
      onCancel={() => setSessionAction(null)}
      onOk={() => {
        if (sessionAction.type === 'rename') remember(sessionAction.id, sessionAction.draft.trim(), true);
        else removeSession(sessionAction.id);
        setSessionAction(null);
      }}>
      {sessionAction?.type === 'rename'
        ? <Input aria-label="会话名称" maxLength={80} value={sessionAction.draft}
            onChange={event => setSessionAction({ ...sessionAction, draft: event.target.value })} />
        : <p>将「{sessionAction?.title}」从此浏览器的列表移除。服务端会话和任务会保留。</p>}
    </Modal>
    <Modal title="连接 Agent 服务" open={settings} onCancel={() => setSettings(false)} onOk={() => open()} okText="连接" cancelText="取消" okButtonProps={{ disabled: !token.trim() }}>
      <div className="connection-form">
        <label>会话 ID<Input value={session} onChange={event => setSession(event.target.value)} /></label>
        <Button onClick={() => { activeConnection.current = null; logout(); }}>退出账户 {username}</Button>
        {error && <Alert type="error" title={error} />}
      </div>
    </Modal>
  </XProvider>;
}
createRoot(document.getElementById('root')).render(<App />);
