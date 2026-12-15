import { createElement, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { Icon } from '../../renderer/components'
import { storageRead, storageWrite } from '../native-bridge'
import { imageUrl, request, uuid, type Device } from './api'
import { speak } from './speech'
import './quiz.css'

interface Option {
  id: string
  type: 'text' | 'image' | 'color'
  value: string
  label?: string
}

interface Question {
  kind: 'single' | 'multiple' | 'english' | 'poem'
  stem: string
  options: Option[]
  explanation?: string
  blank_length?: number
  columns?: number
}

interface Task {
  id: string
  status: 'passed' | 'overridden' | 'pending'
  issue: { id: string; remaining_ms?: number; question: Question } | null
  message?: string
}

interface Props {
  config: Device
  eventId: string
  hidden?: boolean
  onPassed: () => Promise<void>
  onParent: (taskId?: string) => void
}

const titles = { single: '单选题', multiple: '多选题', english: '英文背诵', poem: '古诗背诵' }

// 按点击顺序写入，避免较慢的旧请求覆盖最后一次选字。
let saved = Promise.resolve()
const draftKey = 'kids-selection'

export function Quiz({ config, eventId, hidden, onPassed, onParent }: Props) {
  const [task, setTask] = useState<Task>()
  const [error, setError] = useState('')
  const [warning, setWarning] = useState('')
  const [busy, setBusy] = useState(false)
  const [selected, setSelected] = useState<string[]>([])
  const [deadline, setDeadline] = useState<number>()
  const [seconds, setSeconds] = useState(0)
  const lock = useRef(false)
  const issue = task?.issue
  const q = issue?.question
  const study = q && (q.kind === 'english' || q.kind === 'poem') && deadline === undefined

  async function perform(action: 'start' | 'recall' | 'answer') {
    if (lock.current) return
    lock.current = true
    setBusy(true)
    setError('')
    setWarning('')
    try {
      let next: Task
      if (action === 'start') {
        next = await request<Task>(config, '/tasks', { event_id: eventId, reselect_on_wrong: true })
      } else if (action === 'recall') {
        next = await request<Task>(config, `/tasks/${encodeURIComponent(task!.id)}/recall`, { issue_id: issue!.id })
      } else {
        const result = await request<{ task: Task }>(config, `/tasks/${encodeURIComponent(task!.id)}/answers`, {
          issue_id: issue!.id, request_id: uuid(), selected_ids: selected,
        })
        next = result.task
        if (next.status === 'pending') setWarning('这次没答对，再试一道题')
      }
      if (next.status === 'passed' || next.status === 'overridden') {
        await onPassed()
        return
      }
      if (next.status !== 'pending') throw new Error('题库返回的答题状态无效')
      setTask(next)
      const current = next.issue
      if (!current) throw new Error(next.message || '暂无可用题目，请家长检查题库')
      const ms = current.remaining_ms
      setDeadline(ms === undefined ? undefined : Date.now() + ms)
      setSeconds(Math.ceil((ms ?? 0) / 1000))
      let ids: string[] = []
      if (action === 'start') {
        await saved
        try {
          const draft = JSON.parse(await storageRead(draftKey) || 'null')
          if (draft?.issue === current.id && Array.isArray(draft.ids)) {
            ids = draft.ids.filter((id: string) => current.question.options.some(item => item.id === id))
          }
        } catch {
          setWarning('未能恢复上次选择，请重新填写')
        }
      }
      setSelected(ids)
    } catch (cause) {
      setError(cause instanceof Error && /[\u4e00-\u9fff]/.test(cause.message)
        ? cause.message : '未能读取题目，请检查题库地址和网络')
    } finally {
      lock.current = false
      setBusy(false)
    }
  }

  useEffect(() => {
    let mounted = true
    queueMicrotask(() => { if (mounted) void perform('start') })
    return () => { mounted = false }
  }, [eventId])

  useEffect(() => {
    if (deadline === undefined || error || busy) return
    function tick() {
      const left = Math.max(0, deadline! - Date.now())
      setSeconds(Math.ceil(left / 1000))
      if (!left) void perform('answer')
    }
    tick()
    const timer = window.setInterval(tick, 200)
    document.addEventListener('visibilitychange', tick)
    return () => {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', tick)
    }
  }, [deadline, selected, error, busy])

  function select(ids: string[]) {
    if (lock.current || !issue || (deadline !== undefined && Date.now() >= deadline)) return
    setSelected(ids)
    setWarning('')
    saved = saved.then(() => storageWrite(draftKey, JSON.stringify({ issue: issue.id, ids })))
      .catch(() => setWarning('未能保存选择，重启后需重新填写'))
  }

  return <section className="kids-quiz" aria-label="答题后继续观看">
    <header>
      <h1>{q && !error ? titles[q.kind] : '答题后继续观看'}</h1>
      {deadline !== undefined && !error && <span role="timer" data-urgent={seconds <= 5}>
        <Icon name="clock" />{seconds} 秒
      </span>}
      <button type="button" onClick={() => onParent(task?.id)}><Icon name="lock" size="sm" />家长解除</button>
    </header>
    {warning && !error && <p className="kq-notice" role="status">{warning}</p>}
    {error ? <div className="kq-state">
      <p role="alert">{error}</p>
      <button className="kq-primary" onClick={() => void perform('start')}><Icon name="refresh" />重新加载</button>
    </div> : busy || !task || !issue || !q ? <div className="kq-state" role="status">{task ? '正在提交…' : '正在获取题目…'}</div>
      : study ? !hidden && <Study key={issue.id} config={config} taskId={task.id} issueId={issue.id} q={q} start={() => void perform('recall')} />
        : <Answer key={issue.id} config={config} q={q} selected={selected} select={select}
          submit={() => void perform('answer')} retry={() => void perform('start')} />}
  </section>
}

function Study({ config, taskId, issueId, q, start }: {
  config: Device; taskId: string; issueId: string; q: Question; start: () => void
}) {
  const speech = useRef<AbortController | null>(null)
  const [failed, setFailed] = useState(false)
  function read() {
    speech.current?.abort()
    const { signal } = speech.current = new AbortController()
    setFailed(false)
    void speak(config, taskId, issueId, q.stem, signal).catch(() => {
      if (!signal.aborted) setFailed(true)
    })
  }
  useEffect(() => {
    const timer = window.setTimeout(() => { if (!document.hidden) read() }, 0)
    const stop = () => { if (document.hidden) speech.current?.abort() }
    document.addEventListener('visibilitychange', stop)
    return () => {
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', stop)
      speech.current?.abort()
    }
  }, [issueId])
  return <>
    <div className="kq-study">
      <Passage q={q} />
      {failed && <p role="alert" className="kq-notice">未能播放朗读，请点重读</p>}
    </div>
    <footer>
      <button onClick={read}><Icon name="volume" />重读</button>
      <button className="kq-primary" onClick={start}>记住了<Icon name="arrow-right" /></button>
    </footer>
  </>
}

function Passage({ q, selected }: { q: Question; selected?: string[] }) {
  const poem = q.kind === 'poem'
  const text = poem ? q.stem.replace(/([，。！？；、])\s*/g, '$1\n').trim() : q.stem
  const [before, after] = text.split('___')
  const blank = useRef<HTMLSpanElement>(null)
  useEffect(() => {
    blank.current?.scrollIntoView({ block: 'nearest' })
  }, [q])
  const hint = <p className="kq-hint">{q.explanation}</p>
  return <div className="kq-passage" data-poem={poem}>
    {poem && hint}
    <div lang={poem ? 'zh' : 'en'}>{before}{selected && <span ref={blank} className="kq-blank" aria-live="polite">
      {Array.from({ length: q.blank_length! }, (_, index) =>
        <span key={index}>{q.options.find(item => item.id === selected[index])?.value || '\u00a0'}</span>)}
    </span>}{after}</div>
    {!poem && hint}
  </div>
}

// 仅重建题库允许的节点。用惰性模板解析，避免浏览器直接请求题干里的图片地址。
function richText(html: string, picture: (path: string, alt: string, key: number) => ReactNode) {
  const template = document.createElement('template')
  template.innerHTML = html
  function render(node: Node, key: number): ReactNode {
    if (node.nodeType === Node.TEXT_NODE) return node.textContent
    if (!(node instanceof Element)) return null
    const tag = node.localName
    if (tag === 'img') return picture(node.getAttribute('src') || '', node.getAttribute('alt') || '题目图片', key)
    if (tag === 'br') return <br key={key} />
    if (['p', 'strong', 'em', 'ul', 'ol', 'li'].includes(tag)) {
      return createElement(tag, { key }, Array.from(node.childNodes, render))
    }
    return null
  }
  return Array.from(template.content.childNodes, render)
}

function Picture({ config, path, alt, onLoad, onError }: {
  config: Device; path: string; alt: string; onLoad: () => void; onError: () => void
}) {
  const [url, setUrl] = useState('')
  useEffect(() => {
    let active = true
    let blob = ''
    imageUrl(config, path).then(src => {
      if (!active) return URL.revokeObjectURL(src)
      blob = src
      setUrl(src)
    }, () => { if (active) onError() })
    return () => {
      active = false
      if (blob) URL.revokeObjectURL(blob)
    }
  }, [path, config.baseUrl, config.token])
  return url ? <img src={url} alt={alt} onLoad={onLoad} onError={onError} /> : null
}

function Answer({ config, q, selected, select, submit, retry }: {
  config: Device; q: Question; selected: string[]; select: (ids: string[]) => void; submit: () => void; retry: () => void
}) {
  const [failed, setFailed] = useState(false)
  const [loaded, setLoaded] = useState(0)
  const recall = q.kind === 'english' || q.kind === 'poem'
  const full = selected.length === q.blank_length
  const images = useMemo(() => {
    let count = 0
    function picture(path: string, alt: string, key: number) {
      count++
      return <Picture key={key} config={config} path={path} alt={alt}
        onLoad={() => setLoaded(value => value + 1)} onError={() => setFailed(true)} />
    }
    const stem = recall ? null : richText(q.stem, picture)
    const options = q.options.map((option, index) => option.type === 'image' && picture(option.value, '', index))
    return { stem, options, count }
  }, [q, config, recall])
  function pick(id: string) {
    if (recall) select([...selected, id])
    else if (q.kind === 'single') select([id])
    else select(selected.includes(id) ? selected.filter(item => item !== id) : [...selected, id])
  }
  return <>
    <div className="kq-answer">
      {recall ? <Passage q={q} selected={selected} /> : <div className="kq-stem">{images.stem}</div>}
      <div className={recall ? 'kq-tiles' : 'kq-options'}
        style={recall ? { gridTemplateColumns: `repeat(${q.columns}, minmax(0, 1fr))` } : undefined}>
        {q.options.map((item, index) => <button key={item.id} disabled={recall && full}
          aria-pressed={recall ? undefined : selected.includes(item.id)} onClick={() => pick(item.id)}>
          {images.options[index]}
          {item.type === 'color' && <span className="kq-swatch" style={{ backgroundColor: item.value }} />}
          {item.type === 'text' ? item.value : item.label}
          {!recall && selected.includes(item.id) && <Icon name="check" size="sm" />}
        </button>)}
      </div>
    </div>
    {failed && <p className="kq-notice" role="alert">图片加载失败，请重新加载</p>}
    <footer>
      {recall && <button disabled={!selected.length} onClick={() => select(selected.slice(0, -1))}>
        <Icon name="arrow-left" />删除</button>}
      {failed && <button onClick={retry}>重新加载</button>}
      <button className="kq-primary" disabled={recall ? !full : failed || loaded < images.count || !selected.length}
        onClick={submit}>{recall ? '确认答案' : '提交答案'}<Icon name="check" /></button>
    </footer>
  </>
}
