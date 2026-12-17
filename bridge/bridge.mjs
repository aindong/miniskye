#!/usr/bin/env node
// Lets the phone use the Claude Code and Codex logins already on this computer.
// Speaks the one endpoint MiniSkye needs: streaming POST /v1/chat/completions.
import { execFileSync, spawn } from 'node:child_process'
import { randomBytes, timingSafeEqual } from 'node:crypto'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { homedir, networkInterfaces, tmpdir } from 'node:os'
import { join } from 'node:path'
import { createInterface } from 'node:readline'

const port = Number(process.env.PORT ?? 8765)
const effort = process.env.EFFORT ?? 'low'
const MAX_BODY = 8 * 1024 * 1024
const cwd = mkdtempSync(join(tmpdir(), 'miniskye-')) // empty, so neither CLI picks up project files

const configDir = join(homedir(), '.config', 'miniskye')
const tokenFile = join(configDir, 'token')
if (!existsSync(tokenFile)) {
  mkdirSync(configDir, { recursive: true, mode: 0o700 })
  writeFileSync(tokenFile, randomBytes(16).toString('hex'), { mode: 0o600 })
}
const expected = Buffer.from(`Bearer ${readFileSync(tokenFile, 'utf8').trim()}`)

// A phone screen is untrusted text. Both CLIs run with no tools, so nothing on it can reach this computer.

// --- Claude: one process per request, with the next one already started and waiting on stdin.
const warm = new Map()
function startClaude(model, system) {
  const child = spawn('claude', ['-p', '--model', model, '--effort', effort, '--system-prompt', system,
    '--tools', '', '--safe-mode', '--strict-mcp-config', '--no-session-persistence', '--verbose',
    '--input-format', 'stream-json', '--output-format', 'stream-json', '--include-partial-messages'],
  { cwd, stdio: ['pipe', 'pipe', 'inherit'] })
  child.on('error', () => {}) // reported by askClaude through 'close'
  child.stdin.on('error', () => {})
  return child
}
async function askClaude({ model, system, text, image, signal, onText }) {
  const key = JSON.stringify([model, system])
  const ready = warm.get(key)
  const child = ready && ready.exitCode === null ? ready : startClaude(model, system)
  for (const [k, c] of warm) if (k !== key) { c.kill(); warm.delete(k) }
  warm.set(key, startClaude(model, system))
  signal.addEventListener('abort', () => child.kill())
  const content = [{ type: 'text', text }]
  if (image) {
    const [, media_type, data] = image.match(/^data:([^;]+);base64,(.*)$/s)
    content.unshift({ type: 'image', source: { type: 'base64', media_type, data } })
  }
  child.stdin.end(JSON.stringify({ type: 'user', message: { role: 'user', content } }) + '\n')
  let result
  for await (const line of createInterface({ input: child.stdout })) {
    const event = JSON.parse(line)
    if (event.type === 'stream_event' && event.event.delta?.type === 'text_delta') onText(event.event.delta.text)
    if (event.type === 'result') { result = event; break }
  }
  child.kill()
  if (!result || result.is_error) throw new Error(result?.result || 'claude stopped early. Run `claude` once to check that you are signed in.')
}

// --- Codex: one app-server, one throwaway thread per request.
let codex
function startCodex() {
  const off = ['shell_tool', 'unified_exec', 'apps', 'plugins', 'hooks', 'browser_use', 'computer_use',
    'image_generation', 'multi_agent', 'goals', 'code_mode_host', 'view_image'].flatMap(f => ['--disable', f])
  // `-c mcp_servers={}` merges instead of replacing, so each configured server is switched off by name.
  const mcpOff = JSON.parse(execFileSync('codex', ['mcp', 'list', '--json', ...off], { cwd, encoding: 'utf8' }))
    .flatMap(s => ['-c', `mcp_servers.${s.name}.enabled=false`])
  const child = spawn('codex', ['app-server', ...off, ...mcpOff, '-c', 'web_search="disabled"',
    '-c', 'project_doc_max_bytes=0', '-c', 'notify=[]'], { cwd, stdio: ['pipe', 'pipe', 'ignore'] })
  const pending = new Map(), threads = new Map()
  let id = 0
  const call = (method, params) => new Promise((resolve, reject) => {
    pending.set(++id, { resolve, reject })
    child.stdin.write(JSON.stringify({ id, method, params }) + '\n')
  })
  const stop = () => {
    codex = undefined
    const error = new Error('codex stopped. Run `codex` once to check that you are signed in.')
    for (const p of pending.values()) p.reject(error)
    for (const t of threads.values()) t.reject(error)
  }
  child.on('error', stop).on('close', stop)
  child.stdin.on('error', () => {})
  createInterface({ input: child.stdout }).on('line', line => {
    const m = JSON.parse(line)
    if (m.id !== undefined && m.method) { // an approval or tool request: always refuse
      child.stdin.write(JSON.stringify({ id: m.id, error: { code: -32601, message: 'not allowed' } }) + '\n')
    } else if (m.id !== undefined) {
      const p = pending.get(m.id)
      pending.delete(m.id)
      m.error ? p?.reject(new Error(m.error.message)) : p?.resolve(m.result)
    } else {
      const t = threads.get(m.params?.threadId)
      if (m.method === 'item/agentMessage/delta') t?.onText(m.params.delta)
      if (m.method === 'item/started' && !['userMessage', 'agentMessage', 'reasoning'].includes(m.params.item.type)) {
        child.kill() // a tool got through the switches above
        t?.reject(new Error(`codex tried to use a tool (${m.params.item.type}), so the request was stopped`))
      }
      if (m.method === 'turn/completed') {
        const { status, error } = m.params.turn
        status === 'completed' ? t?.resolve() : t?.reject(new Error(error?.message ?? `codex turn ${status}`))
      }
    }
  })
  const ready = call('initialize', { clientInfo: { name: 'miniskye', title: null, version: '0.1.0' }, capabilities: null })
  return { call, threads, ready }
}
async function askCodex({ model, system, text, image, signal, onText }) {
  const server = codex ??= startCodex()
  await server.ready
  const { thread } = await server.call('thread/start', {
    model, cwd, ephemeral: true, sandbox: 'read-only', approvalPolicy: 'never', baseInstructions: system,
    serviceTier: process.env.CODEX_TIER ?? null,
  })
  const input = [{ type: 'text', text, text_elements: [] }]
  if (image) input.unshift({ type: 'image', url: image })
  try {
    await new Promise((resolve, reject) => {
      server.threads.set(thread.id, { resolve, reject, onText })
      server.call('turn/start', { threadId: thread.id, input, effort }).then(({ turn }) => {
        const interrupt = () => server.call('turn/interrupt', { threadId: thread.id, turnId: turn.id }).catch(() => {})
        signal.aborted ? interrupt() : signal.addEventListener('abort', interrupt)
      }, reject)
    })
  } finally {
    server.threads.delete(thread.id)
  }
}

/** Flattens chat messages to a system prompt, one text and the last image. */
function parseRequest(body) {
  const { model, messages } = JSON.parse(body)
  if (typeof model !== 'string' || !/^[\w.:-]+$/.test(model) || model.startsWith('-')) throw new Error('model is missing or invalid')
  let system = '', image
  const texts = []
  for (const { role, content } of messages) {
    for (const part of typeof content === 'string' ? [{ type: 'text', text: content }] : content) {
      if (part.type === 'image_url') {
        image = part.image_url.url
        if (!/^data:image\/(jpeg|png|webp);base64,/.test(image)) throw new Error('image must be a data URL')
      } else if (role === 'system') system += part.text
      else texts.push(part.text)
    }
  }
  return { model, system, text: texts.join('\n\n'), image }
}

const server = createServer(async (req, res) => {
  const fail = (status, message) => {
    if (res.headersSent) res.end(`data: ${JSON.stringify({ error: { message } })}\n\n`)
    else res.writeHead(status, { 'content-type': 'application/json' }).end(JSON.stringify({ error: { message } }))
  }
  const given = Buffer.from(req.headers.authorization ?? '')
  if (given.length !== expected.length || !timingSafeEqual(given, expected)) return fail(401, 'wrong bridge token')
  if (req.method !== 'POST' || req.url !== '/v1/chat/completions') return fail(404, 'not found')
  const abort = new AbortController()
  res.on('close', () => abort.abort())
  let request
  try {
    const chunks = []
    let size = 0
    for await (const chunk of req) {
      if ((size += chunk.length) > MAX_BODY) return fail(413, 'request too large')
      chunks.push(chunk)
    }
    request = parseRequest(Buffer.concat(chunks).toString())
  } catch (error) {
    return fail(400, error.message)
  }
  const started = performance.now()
  let first, reply = ''
  const onText = content => {
    reply += content
    first ??= performance.now() - started
    if (!res.headersSent) res.writeHead(200, { 'content-type': 'text/event-stream' })
    res.write(`data: ${JSON.stringify({ choices: [{ index: 0, delta: { content } }] })}\n\n`)
  }
  try {
    await (request.model.startsWith('claude') ? askClaude : askCodex)({ ...request, signal: abort.signal, onText })
    if (!res.headersSent) res.writeHead(200, { 'content-type': 'text/event-stream' })
    res.end('data: [DONE]\n\n')
    if (process.env.VERBOSE) console.log(reply.trim())
    console.log(`${request.model}  first text ${Math.round(first ?? 0)} ms  total ${Math.round(performance.now() - started)} ms`)
  } catch (error) {
    if (!abort.signal.aborted) { console.error(error.message); fail(502, error.message) }
  }
})
server.listen(port, () => {
  const ip = Object.values(networkInterfaces()).flat().find(a => a.family === 'IPv4' && !a.internal)?.address ?? 'localhost'
  console.log(`MiniSkye bridge\n  Server  http://${ip}:${port}/v1\n  Key     ${tokenFile}`)
})
