import { nextTick, onUnmounted, ref, type Ref } from 'vue'
import { askStream } from '../api'
import type {
  AskKnowledgeHits,
  AskKnowledgeMatch,
  AskMetadataReport,
  AskOntologyContext,
  AskRating,
  AskRunView,
  AskSqlItem
} from '../types'

export const SAMPLES = [
  '哪些已启用的日志对象还没有配置任何解析规则？各缺几条、对象名称是什么？',
  '近 30 天解析规则变更失败的有哪些？失败原因、涉及的规则名称和所属规则组分别是什么？',
  '哪些解析规则组挂载的规则最多？各组分别有多少条内置规则和自定义规则？',
  '缺少「事件名称」或「威胁等级」字段参数映射的解析规则有哪些？按规则组汇总各缺几条？',
  '标了规则问题说明、或开了预过滤但仍有未刷新成功变更记录的解析规则有哪些？对应哪个日志对象？'
]

export const STAGE_LABEL: Record<string, string> = {
  ontology: '本体',
  metadata: '元数据',
  insight: '分析',
  knowledge: '知识'
}
export const SOURCE_LABEL: Record<string, string> = { ontology: '本体定义', inferred: '推断', user: '用户指定' }
export const SQL_STATUS: Record<string, string> = { executed: '已执行', rejected: '校验拒绝', failed: '执行失败' }

export type AskStage = {
  message?: string
  [key: string]: unknown
}

/** 单节点一次运行的详情（node_start / node_finish SSE）。 */
export type AskNodeRun = {
  nodeId: string
  title: string
  type: string
  status: 'running' | 'ok' | 'error'
  outcome?: string
  durationMs?: number
  error?: string
  inputs: Record<string, unknown>
  outputs: Record<string, unknown>
}

export type AskTurn = {
  question: string
  /** 网关给这次问数的记录号；流一开始就下发，评价和建议靠它指回这次问数。 */
  runId: string
  conversationId: string
  rating: AskRating | null
  stages: AskStage[]
  knowledge: AskKnowledgeHits | null
  ontology: AskOntologyContext | null
  answerability: Record<string, unknown> | null
  metadata: AskMetadataReport | null
  sqls: AskSqlItem[]
  results: unknown[]
  filterChecks: Record<string, unknown>[]
  answer: Record<string, unknown> | null
  clarify: Record<string, unknown> | null
  /** ChatFlow 变量池快照（vars SSE）。 */
  vars: Array<{ nodeId: string; outputs: Record<string, unknown>; paths: string[] }>
  /** DAG 节点运行详情（预览与正式问数同源）。 */
  nodeRuns: AskNodeRun[]
  error: string
  done: boolean
  showTrace: boolean
}

export type ChatHistoryItem = { role: 'user' | 'assistant'; content: string }

export function cell(value: unknown): string {
  if (value === null || value === undefined) {
    return 'NULL'
  }
  return typeof value === 'object' ? JSON.stringify(value) : String(value)
}

export function lastStage(turn: Pick<AskTurn, 'stages'>): string {
  const stage = turn.stages[turn.stages.length - 1]
  return stage ? String(stage.message ?? '提交中…') : '提交中…'
}

export function emptyTurn(question: string): AskTurn {
  return {
    question,
    runId: '',
    conversationId: '',
    rating: null,
    stages: [],
    knowledge: null,
    ontology: null,
    answerability: null,
    metadata: null,
    sqls: [],
    results: [],
    filterChecks: [],
    answer: null,
    clarify: null,
    vars: [],
    nodeRuns: [],
    error: '',
    done: false,
    showTrace: true
  }
}

/** 把落库的问数记录还原成对话页上的一回合（过程轨迹不回放，只恢复问答与评价）。 */
export function turnFromRunView(view: AskRunView): AskTurn {
  const run = view.run
  const evidence = run.evidence || {}
  const turn = emptyTurn(run.question)
  turn.runId = run.id
  turn.conversationId = run.conversationId
  turn.rating = view.rating
  turn.done = true
  turn.showTrace = false
  turn.error = run.error || ''
  if (run.sql) {
    turn.sqls = [{ status: 'executed', sql: run.sql }]
  } else if (Array.isArray(evidence.sqls)) {
    turn.sqls = evidence.sqls as AskSqlItem[]
  }
  if (Array.isArray(evidence.rows) && evidence.rows.length) {
    turn.results = [
      {
        columns: Array.isArray(evidence.columns) ? evidence.columns : [],
        rows: evidence.rows,
        rowCount: typeof evidence.rowCount === 'number' ? evidence.rowCount : evidence.rows.length
      }
    ]
  }
  if (run.status === 'answered' && run.answer) {
    turn.answer = {
      answer: run.answer,
      sql: run.sql ?? undefined,
      caliber: evidence.caliber,
      steps: evidence.steps,
      columns: evidence.columns,
      rowCount: evidence.rowCount,
      rows: evidence.rows
    }
  } else if (run.status === 'clarify') {
    const clarify = evidence.clarify
    turn.clarify =
      clarify && typeof clarify === 'object'
        ? (clarify as Record<string, unknown>)
        : { question: run.answer || '需要补充信息', options: [] }
  }
  return turn
}

/** 与网关 federation.ask.history-window-turns 对齐的默认窗口（消息条数）。 */
export const DEFAULT_HISTORY_WINDOW = 12

function buildHistory(turns: AskTurn[], window = DEFAULT_HISTORY_WINDOW): ChatHistoryItem[] {
  const items: ChatHistoryItem[] = []
  for (const turn of turns) {
    items.push({ role: 'user', content: turn.question })
    const reply =
      (typeof turn.answer?.answer === 'string' ? turn.answer.answer : undefined) ||
      (typeof turn.clarify?.question === 'string' ? turn.clarify.question : undefined)
    if (reply) {
      items.push({ role: 'assistant', content: reply })
    }
  }
  if (window <= 0 || items.length <= window) {
    return items
  }
  return items.slice(items.length - window)
}

function asRecord(data: unknown): Record<string, unknown> {
  return data && typeof data === 'object' ? (data as Record<string, unknown>) : {}
}

export function applyEvent(turn: AskTurn, name: string, data: unknown): void {
  const payload = asRecord(data)
  switch (name) {
    case 'run':
      turn.runId = typeof payload.runId === 'string' ? payload.runId : ''
      turn.conversationId = typeof payload.conversationId === 'string' ? payload.conversationId : ''
      break
    case 'stage':
      turn.stages.push(payload as AskStage)
      break
    case 'knowledge': {
      const raw = payload.matches
      const matches = Array.isArray(raw) ? (raw as AskKnowledgeMatch[]) : []
      turn.knowledge = { matches }
      break
    }
    case 'ontology':
      turn.ontology = {
        ...asRecord(payload.context),
        mode: payload.mode as string | undefined,
        recovery: payload.recovery as boolean | undefined
      } as AskOntologyContext
      break
    case 'answerability':
      turn.answerability = payload
      break
    case 'metadata':
      turn.metadata = {
        ...asRecord(payload.report),
        recovery: payload.recovery as boolean | undefined
      } as AskMetadataReport
      break
    case 'sql':
      turn.sqls.push(asRecord(data) as AskSqlItem)
      break
    case 'result':
      turn.results.push(data)
      break
    case 'filter_check':
      turn.filterChecks = turn.filterChecks ?? []
      turn.filterChecks.push(payload)
      break
    case 'answer':
      turn.answer = payload
      break
    case 'clarify':
      turn.clarify = payload
      break
    case 'vars': {
      const nodeId = typeof payload.nodeId === 'string' ? payload.nodeId : ''
      const outputs = asRecord(payload.outputs)
      const paths = Array.isArray(payload.paths)
        ? payload.paths.filter((item): item is string => typeof item === 'string')
        : []
      turn.vars = [...(turn.vars || []), { nodeId, outputs, paths }]
      if (nodeId) {
        const runs = [...(turn.nodeRuns || [])]
        const idx = runs.findIndex((run) => run.nodeId === nodeId && run.status === 'running')
        if (idx >= 0) {
          runs[idx] = { ...runs[idx], outputs }
          turn.nodeRuns = runs
        }
      }
      break
    }
    case 'node_start': {
      const nodeId = typeof payload.nodeId === 'string' ? payload.nodeId : ''
      if (!nodeId) {
        break
      }
      const run: AskNodeRun = {
        nodeId,
        title: typeof payload.title === 'string' ? payload.title : nodeId,
        type: typeof payload.type === 'string' ? payload.type : '',
        status: 'running',
        inputs: asRecord(payload.inputs),
        outputs: {}
      }
      turn.nodeRuns = [...(turn.nodeRuns || []), run]
      break
    }
    case 'node_finish': {
      const nodeId = typeof payload.nodeId === 'string' ? payload.nodeId : ''
      if (!nodeId) {
        break
      }
      const outcome = typeof payload.outcome === 'string' ? payload.outcome : 'default'
      const error = typeof payload.error === 'string' ? payload.error : undefined
      const durationMs =
        typeof payload.durationMs === 'number'
          ? payload.durationMs
          : typeof payload.durationMs === 'string'
            ? Number(payload.durationMs)
            : undefined
      const outputs = asRecord(payload.outputs)
      const runs = [...(turn.nodeRuns || [])]
      const idx = [...runs]
        .map((run, i) => ({ run, i }))
        .reverse()
        .find(({ run }) => run.nodeId === nodeId)?.i
      if (idx != null && idx >= 0) {
        runs[idx] = {
          ...runs[idx],
          status: error || outcome === 'error' ? 'error' : 'ok',
          outcome,
          error,
          durationMs: Number.isFinite(durationMs) ? durationMs : runs[idx].durationMs,
          outputs: Object.keys(outputs).length ? outputs : runs[idx].outputs
        }
        turn.nodeRuns = runs
      } else {
        turn.nodeRuns = [
          ...(turn.nodeRuns || []),
          {
            nodeId,
            title: typeof payload.title === 'string' ? payload.title : nodeId,
            type: typeof payload.type === 'string' ? payload.type : '',
            status: error || outcome === 'error' ? 'error' : 'ok',
            outcome,
            error,
            durationMs: Number.isFinite(durationMs) ? durationMs : undefined,
            inputs: {},
            outputs
          }
        ]
      }
      break
    }
    case 'error':
      turn.error = typeof payload.message === 'string' ? payload.message : String(payload.message ?? '')
      break
    default:
      break
  }
}

/**
 * SSE ask flow: turns, draft, busy, send/stop, and scroll.
 * @param appId 已发布应用 id；空则走网关内置「智能问数」
 */
export function useAskStream(appId?: Ref<string>) {
  const turns = ref<AskTurn[]>([])
  const draft = ref('')
  const busy = ref(false)
  const scroller = ref<HTMLElement | null>(null)
  let controller: AbortController | null = null

  function scrollDown() {
    nextTick(() => {
      if (scroller.value) {
        scroller.value.scrollTop = scroller.value.scrollHeight
      }
    })
  }

  function onEvent(turn: AskTurn, name: string, data: unknown) {
    applyEvent(turn, name, data)
    scrollDown()
  }

  async function send(text?: string) {
    const question = (text ?? draft.value).trim()
    if (!question || busy.value) {
      return
    }
    const prior = buildHistory(turns.value)
    const conversationId = turns.value.find((turn) => turn.conversationId)?.conversationId
    draft.value = ''
    turns.value.push(emptyTurn(question))
    const live = turns.value[turns.value.length - 1]
    busy.value = true
    controller = new AbortController()
    scrollDown()
    try {
      const body: Record<string, unknown> = { question, history: prior, conversationId }
      const selectedApp = appId?.value?.trim()
      if (selectedApp) {
        body.appId = selectedApp
      }
      await askStream(body, (name, data) => onEvent(live, name, data), controller.signal)
    } catch (e) {
      live.error = e instanceof Error ? e.message : String(e)
    } finally {
      live.done = true
      busy.value = false
      controller = null
      if (live.answer) {
        live.showTrace = false
      }
      scrollDown()
    }
  }

  function stop() {
    controller?.abort()
  }

  function clearTurns() {
    controller?.abort()
    turns.value = []
  }

  /** 用一段已落库的对话替换当前回合，之后追问会带上同一 conversationId。 */
  function restoreConversation(views: AskRunView[]) {
    controller?.abort()
    busy.value = false
    controller = null
    turns.value = views.map(turnFromRunView)
    scrollDown()
  }

  function onKey(event: KeyboardEvent) {
    if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
      event.preventDefault()
      void send()
    }
  }

  onUnmounted(() => controller?.abort())

  return {
    turns: turns as Ref<AskTurn[]>,
    draft,
    busy,
    scroller,
    send,
    stop,
    clearTurns,
    restoreConversation,
    onKey,
    scrollDown
  }
}
