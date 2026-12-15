import { Switch } from '@base-ui/react/switch'
import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Icon } from '../../renderer/components'
import { ApiError, normalizeUrl, request, type Config, type Device } from './api'
import { pinStatus, savePin, verifyPin } from './parent-pin'
import './parent.css'

interface Props {
  config: Config
  onSave: (config: Config) => Promise<void>
  onClose: () => void
  onOverride?: () => Promise<void>
}

type Phase = 'loading' | 'failed' | 'setup' | 'unlock' | 'manage' | 'change'
type Pairing = { id: string; poll_token: string; code: string; expires_at: number }
type Result = { status: 'pending' | 'paired'; token?: string; account?: string }

function Password({ name, label }: { name: string; label: string }) {
  return <label>{label}
    <input type="password" name={name} autoComplete="off" inputMode="numeric" pattern="[0-9]{6}" maxLength={6}
      required placeholder="6 位数字" enterKeyHint={name === 'newPin' ? 'next' : 'done'} />
  </label>
}

export function Parent({ config, onSave, onClose, onOverride }: Props) {
  const [phase, setPhase] = useState<Phase>('loading')
  const [retryAt, setRetryAt] = useState(0)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [status, setStatus] = useState('')
  const [pairing, setPairing] = useState<{ device: Device; info: Pairing; settings: Config }>()
  const [url, setUrl] = useState(config.device?.baseUrl ?? '')
  const [enabled, setEnabled] = useState(config.enabled)
  const [interval, setIntervalText] = useState(String(config.intervalSeconds))
  const session = useRef(0)
  const activity = useRef(Date.now())
  const header = useRef<HTMLHeadingElement>(null)

  function go(view: Phase) {
    setPhase(view)
    setError('')
    setStatus('')
    activity.current = Date.now()
  }

  useEffect(() => {
    if (phase !== 'loading') return
    let active = true
    void pinStatus().then(({ configured, retryAt }) => {
      if (!active) return
      if (!configured && (onOverride || config.enabled || config.device)) {
        go('failed')
        setError('未找到家长密码记录，无法进入管理。')
        return
      }
      setRetryAt(retryAt)
      go(configured ? 'unlock' : 'setup')
    }).catch(() => {
      if (active) {
        go('failed')
        setError('无法读取家长密码，请检查设备存储后重试。')
      }
    })
    return () => { active = false }
  }, [phase, config, onOverride])

  useEffect(() => {
    const lock = () => {
      session.current++
      setBusy(false)
      go('loading')
    }
    const visibility = () => { if (document.hidden) lock() }
    document.addEventListener('visibilitychange', visibility)
    const timer = window.setInterval(() => {
      if (Date.now() - activity.current >= 900_000) lock()
    }, 5000)
    return () => {
      session.current++
      clearInterval(timer)
      document.removeEventListener('visibilitychange', visibility)
    }
  }, [])

  useEffect(() => {
    header.current?.focus()
  }, [phase])

  useEffect(() => {
    if (!retryAt) return
    const timer = window.setTimeout(() => setRetryAt(0), Math.max(0, retryAt - Date.now()))
    return () => clearTimeout(timer)
  }, [retryAt])

  useEffect(() => {
    if (!pairing || phase !== 'manage') return
    let active = true
    let timer: number
    const { device, info, settings } = pairing
    async function poll() {
      if (Date.now() >= info.expires_at * 1000) {
        setPairing(undefined)
        setError('配对码已过期，请重新获取。')
        return
      }
      try {
        const result = await request<Result>(device, '/pairings/' + info.id + '/poll', { poll_token: info.poll_token })
        if (!active) return
        if (result.status === 'pending') {
          timer = window.setTimeout(poll, 3000)
          setError('')
          return
        }
        if (result.status !== 'paired' || !result.token || !/^[!-~]+$/.test(result.token)) {
          setPairing(undefined)
          setError('题库未返回有效凭证，请重新配对。')
          return
        }
        setBusy(true)
        const paired = { ...device, token: result.token, account: typeof result.account === 'string' ? result.account : '' }
        await onSave({ ...settings, device: paired })
        if (active) {
          setUrl(device.baseUrl)
          setPairing(undefined)
          setError('')
          setStatus('题库已配对')
        }
      } catch (problem) {
        if (active) {
          if (problem instanceof ApiError && [401, 404].includes(problem.status)) {
            setPairing(undefined)
            setError(problem.message)
            return
          }
          setError('暂时无法完成配对，正在重试。')
          timer = window.setTimeout(poll, 5000)
        }
      } finally {
        if (active) setBusy(false)
      }
    }
    timer = window.setTimeout(poll, 2000)
    return () => { active = false; clearTimeout(timer) }
  }, [pairing, phase, onSave])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy || retryAt || pairing && phase === 'manage') return
    const current = session.current
    const form = event.currentTarget
    const data = new FormData(form)
    setError('')
    setStatus('')
    setBusy(true)
    try {
      if (phase === 'manage') {
        if (form.name === 'pair') {
          const device = { baseUrl: normalizeUrl(url), token: '', account: '' }
          const info = await request<Pairing>(device, '/pairings', { name: 'PandaTV Kids 移动版' })
          if (current !== session.current) return
          if (!/^[a-zA-Z0-9_-]{1,128}$/.test(info.id ?? '') || !/^[a-zA-Z0-9]{6,12}$/.test(info.code ?? '') ||
              !info.poll_token || !Number.isFinite(info.expires_at)) throw new Error('配对码无效，请检查题库地址。')
          setPairing({ device, info, settings: config })
        } else {
          if (url.trim() !== (config.device?.baseUrl ?? '')) {
            throw new Error('地址已更改，请先配对新题库或恢复原地址。')
          }
          const seconds = Number(interval)
          if (!Number.isSafeInteger(seconds) || seconds < 10) throw new Error('出题间隔至少为 10 秒，请输入整数。')
          await onSave({ ...config, enabled, intervalSeconds: seconds })
          if (current === session.current) setStatus('设置已保存')
        }
        return
      }
      const pin = String(data.get('newPin') ?? data.get('pin'))
      form.reset()
      if (phase === 'unlock') {
        const result = await verifyPin(pin)
        if (current !== session.current) return
        if (!result.valid) {
          setRetryAt(result.retryAt)
          if (!result.retryAt) setError('家长密码错误，请重新输入。')
          return
        }
        if (onOverride) return await onOverride()
      } else if (phase === 'setup' || phase === 'change') {
        if (pin !== data.get('confirm')) throw new Error('两次输入的密码不一致，请重新输入。')
        await savePin(pin, phase === 'change')
        if (current !== session.current) return
      } else return
      go('manage')
      if (phase === 'change') setStatus('家长密码已修改')
    } catch (problem) {
      if (current === session.current) setError(problem instanceof Error ? problem.message : '操作失败，请重试。')
    } finally {
      if (current === session.current) setBusy(false)
    }
  }

  const heading = onOverride ? '解除本次答题' : phase === 'change' ? '修改家长密码' : '家长设置'
  const remember = () => { activity.current = Date.now() }
  return <div className="kids-parent" onPointerDown={remember} onInput={remember}>
    <section aria-busy={busy}>
      <header>
        {phase === 'change' && <button className="icon-btn" aria-label="返回" disabled={busy} onClick={() => go('manage')}><Icon name="arrow-left" /></button>}
        <h2 ref={header} tabIndex={-1}>{heading}</h2>
        <button className="icon-btn" aria-label="关闭" disabled={busy} onClick={onClose}><Icon name="close" /></button>
      </header>
      {phase === 'loading' && <p role="status">正在读取设置…</p>}
      {phase === 'failed' && <button className="btn" onClick={() => go('loading')}>重试</button>}
      {phase === 'manage' ? <>
        <form name="pair" onSubmit={submit}>
          <label>题库服务地址
            <input value={url} inputMode="url" autoCapitalize="none" spellCheck={false} autoComplete="off" placeholder="https://"
              required disabled={busy || !!pairing} onChange={e => { setUrl(e.target.value); setStatus('') }} />
          </label>
          {pairing ? <div className="kids-pairing">
            <p>在题库后台打开「设备」，输入配对码</p>
            <strong>{pairing.info.code}</strong>
            <button type="button" className="btn" disabled={busy} onClick={() => { setPairing(undefined); setError('') }}>取消配对</button>
          </div> : <div className="kids-parent-row">
            <p>{config.device ? '已配对 ' + (config.device.account || config.device.baseUrl) : '请先配对题库'}</p>
            <button className="btn" disabled={busy}>{config.device ? '重新配对' : '获取配对码'}</button>
          </div>}
        </form>
        <form name="settings" onSubmit={submit}>
          <div className="kids-parent-row">
            <span>儿童模式</span>
            <Switch.Root className="switch" aria-label="儿童模式" checked={enabled} disabled={busy || !!pairing || !config.device}
              onCheckedChange={value => { setEnabled(value); setStatus('') }}><Switch.Thumb className="switch__thumb" /></Switch.Root>
          </div>
          <label className="kids-parent-row">出题间隔（秒）
            <input type="number" inputMode="numeric" min={10} step={1} required value={interval}
              disabled={busy || !!pairing} onChange={e => { setIntervalText(e.target.value); setStatus('') }} />
          </label>
          <p>按实际播放时间累计，至少 10 秒。</p>
          <button className="btn btn--primary" disabled={busy || !!pairing}>保存设置</button>
          <button className="btn btn--ghost" type="button" disabled={busy || !!pairing} onClick={() => go('change')}>修改家长密码</button>
        </form>
      </> : phase !== 'failed' && phase !== 'loading' && <form key={phase} onSubmit={submit} autoComplete="off">
        {phase === 'unlock' ? <Password name="pin" label="家长密码" /> : <>
          <Password name="newPin" label={phase === 'setup' ? '设置家长密码' : '新密码'} />
          <Password name="confirm" label="确认家长密码" />
          <p>请记好密码，忘记后无法找回。</p>
        </>}
        <button className="btn btn--primary" disabled={busy || !!retryAt}>
          {busy ? '请稍候…' : phase === 'change' ? '保存新密码' : phase === 'setup' ? '设置并进入' : onOverride ? heading : '进入管理'}
        </button>
      </form>}
      {retryAt > 0 && <p role="alert">连续输错 5 次，已锁定 1 分钟。</p>}
      {error && <p role="alert">{error}</p>}
      {status && <p role="status">{status}</p>}
    </section>
  </div>
}
