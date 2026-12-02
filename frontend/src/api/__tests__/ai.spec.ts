import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import axios from 'axios'
import { readAiEvents, streamAiMessage } from '@/api/ai'
import { ApiError } from '@/api/http'

function stream(text: string, split = false) {
  const bytes = new TextEncoder().encode(text)
  return new ReadableStream<Uint8Array>({ start(controller) {
    if (split) for (const byte of bytes) controller.enqueue(new Uint8Array([byte]))
    else controller.enqueue(bytes)
    controller.close()
  } })
}
function response(text: string, type = 'text/event-stream') {
  return { ok: true, headers: new Headers({ 'content-type': type }), body: stream(text), json: async () => JSON.parse(text) }
}
const completed = 'event:delta\ndata:{"text":"你好"}\n\nevent:done\ndata:{"usageKnown":false}\n\n'

describe('AI 流传输', () => {
  it('支持完整年度运营证据和同包多事件，按单事件限制容量', async () => {
    const events: unknown[] = []
    const result = { partitions: 'x'.repeat(180000) }
    await readAiEvents(stream(`event:tool_result\ndata:${JSON.stringify(result)}\n\nevent:done\ndata:{}\n\n`), event => events.push(event))
    expect(events).toHaveLength(2)
  })
  it('拒绝超过单事件上限的证据和未结束行', async () => {
    for (const text of [`data:${'x'.repeat(524289)}`, `data:${'x'.repeat(524289)}\n\n`])
      await expect(readAiEvents(stream(text), () => {})).rejects.toMatchObject({ code: 'C0002' })
  })
  beforeEach(() => {
    localStorage.clear()
    Object.defineProperty(window, 'location', { value: { href: '' }, writable: true })
  })
  afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

  it('按单字节切分仍能解析中文、CRLF、多行 JSON 和注释', async () => {
    const events: unknown[] = []
    await readAiEvents(stream(': heartbeat\r\nevent:delta\r\ndata:{\r\ndata: "text":"你好"}\r\n\r\nevent:done\r\ndata:{}\r\n\r\n', true), event => events.push(event))
    expect(events).toEqual([{ event: 'delta', data: { text: '你好' } }, { event: 'done', data: {} }])
  })

  it('断流不能当作成功完成', async () => {
    await expect(readAiEvents(stream('event:delta\ndata:{"text":"半条"}\n\n'), () => {})).rejects.toMatchObject({ code: 'C0002' })
  })

  it('流内错误保留业务错误码，且取消读取', async () => {
    await expect(readAiEvents(stream('event:error\ndata:{"code":"C0002","message":"超时","reason":"AI_RESPONSE_TIMEOUT","details":{"timeoutSeconds":60},"fieldErrors":[{"field":"message","reason":"INVALID_VALUE","message":"invalid"}]}\n\n'), () => {}))
      .rejects.toMatchObject({ code: 'C0002', message: '超时', reason: 'AI_RESPONSE_TIMEOUT', details: { timeoutSeconds: 60 }, fieldErrors: [{ field: 'message', reason: 'INVALID_VALUE', message: 'invalid' }] })
  })

  it('HTTP 200 JSON 错误不能当作流处理', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response('{"code":"C0002","message":"尚未启用"}', 'application/json')))
    await expect(streamAiMessage('id', 'hello', new AbortController().signal, () => {})).rejects.toBeInstanceOf(ApiError)
  })

  it('只在流开始前遇到过期令牌时刷新一次并携带新令牌重试', async () => {
    localStorage.setItem('accessToken', 'old'); localStorage.setItem('refreshToken', 'refresh')
    const refresh = vi.spyOn(axios, 'post').mockResolvedValue({ data: { code: '00000', data: { accessToken: 'new', refreshToken: 'new-r' } } })
    const fetch = vi.fn().mockResolvedValueOnce(response('{"code":"A0201"}', 'application/json')).mockResolvedValueOnce(response(completed))
    vi.stubGlobal('fetch', fetch)
    await streamAiMessage('id', 'hello', new AbortController().signal, () => {})
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(fetch).toHaveBeenCalledTimes(2)
    expect(fetch.mock.calls[1]![1].headers.Authorization).toBe('Bearer new')
  })

  it('已开始的流失败不自动重发消息', async () => {
    const fetch = vi.fn().mockResolvedValue(response('event:delta\ndata:{"text":"半条"}\n\n'))
    vi.stubGlobal('fetch', fetch)
    await expect(streamAiMessage('id', 'hello', new AbortController().signal, () => {})).rejects.toMatchObject({ code: 'C0002' })
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('刷新后仍过期会清理认证，不进行第三次请求', async () => {
    localStorage.setItem('accessToken', 'old'); localStorage.setItem('refreshToken', 'refresh')
    vi.spyOn(axios, 'post').mockResolvedValue({ data: { code: '00000', data: { accessToken: 'new', refreshToken: 'r' } } })
    const fetch = vi.fn().mockResolvedValue(response('{"code":"A0201","message":"过期"}', 'application/json'))
    vi.stubGlobal('fetch', fetch)
    await expect(streamAiMessage('id', 'hello', new AbortController().signal, () => {})).rejects.toMatchObject({ code: 'A0201' })
    expect(fetch).toHaveBeenCalledTimes(2)
    expect(localStorage.getItem('accessToken')).toBeNull()
    expect(window.location.href).toBe('/login')
  })

  it('手动停止的信号传递给 fetch', async () => {
    const controller = new AbortController()
    let requestSignal: AbortSignal | undefined
    vi.stubGlobal('fetch', vi.fn((_url, options) => new Promise((_resolve, reject) => {
      requestSignal = options.signal
      requestSignal!.addEventListener('abort', () => reject(new DOMException('Stopped', 'AbortError')))
    })))
    const result = streamAiMessage('id', 'hello', controller.signal, () => {})
    const assertion = expect(result).rejects.toMatchObject({ name: 'AbortError' })
    controller.abort()
    await assertion
    expect(requestSignal?.aborted).toBe(true)
  })
})
