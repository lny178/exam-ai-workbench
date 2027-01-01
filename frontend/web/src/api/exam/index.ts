import type {
  ExamAskResult,
  ExamPageMatch,
  ExamPageSolveHandlers,
  ExamPaperLink,
  ExamQuestionCard,
  ExamStatus,
  ExamStreamHandlers,
} from './types';
import { useUserStore } from '@/stores';
import { resolveApiUrl, streamSse } from './sse';

export { resolveApiUrl as resolveExamAssetUrl } from './sse';

/** 只做图像转写，不允许模型解题或补全答案，避免绕开真题库产生幻觉 */
export const EXTRACTION_PROMPT = `你是高考试卷照片的高精度信息提取器，只转写、不解题、不推断未出现的内容。
输出长度有限，必须按下面的字段顺序生成 JSON：先通读整页、一次性列全所有题号，再填其余字段，最后只转写少量定位片段。只输出一个 JSON 对象（不要 Markdown 代码块，不要任何解释）：
{
  "questionNos": [1,2,3,4,5,6,7,8],
  "year": "2018",
  "subject": "数学",
  "pageLabel": "选择题、填空题",
  "studentAnswers": [{"no": 1, "answer": ""}],
  "questionNo": null,
  "hasWriting": false,
  "essayAnswer": "",
  "studentAnswer": "",
  "stem": "1. （5分）已知集合 A={x | |x|<2}，B={-2,0,1,2}，则 A∩B=（ ）",
  "hasFormula": true,
  "confidence": "high"
}
字段说明：
- questionNos：通读整页后在页面上实际出现的所有题号，升序排列；单题照片只含该题号；实在看不清则为 []。这是第一个字段，必须在转写任何题干之前先扫完整页列全，不能只列已经转写到的一半；卷面写着「一、选择题共 8 小题」时，1—8 都要列出。
- year / subject：年份数字与科目名称，从页眉、页脚、卷头、水印或标题中读取；看不清则空字符串。
- pageLabel：本页题区名称，多个用顿号连接，如 选择题、填空题、书面表达、解答题。
- studentAnswers：按题号逐题列出手写作答，选择题为 A/B/C/D，主观题为手写文字或句子；空白卷返回 []；模糊时写空字符串并把 confidence 设为 low，不得猜测字母。
- questionNo：单题照片的题号数字；整页多题一律 null。
- hasWriting / essayAnswer：页面是否含书面表达/作文题；若能看到手写作文正文则逐句转写，否则空字符串。
- studentAnswer：手写作答原文；选择题写 A/B/C/D，主观题写手写文字；没有写空字符串。
- stem：印刷体题目原文中 1—2 个最有区分度的题干短片段（例如本页第 1 题与最后一个题区的题干），合计不超过 260 字；公式或图形缺失处写 [公式缺失] 或 [图形缺失]，其余照常转写；不要逐题完整转写，但题区标题与「共 N 小题」字样（如「一、选择题共 8 小题」）必须保留，用于补全题号。
- hasFormula：题干是否包含数学公式或图形；confidence：high / medium / low。
再次强调：题目与标准答案由真题库提供，不需要你抄完整张卷子；绝不能因为长篇转写耗尽输出长度而漏列题号。`;

export function parseJsonObject<T>(text: string): T | null {
  const trimmed = text.trim();
  const fenceStart = trimmed.indexOf('```');
  let candidate = trimmed;
  if (fenceStart >= 0) {
    const firstLineEnd = trimmed.indexOf('\n', fenceStart);
    const bodyStart = firstLineEnd >= 0 ? firstLineEnd + 1 : fenceStart + 3;
    const fenceEnd = trimmed.indexOf('```', bodyStart);
    candidate = (fenceEnd >= 0 ? trimmed.slice(bodyStart, fenceEnd) : trimmed.slice(bodyStart)).trim();
  }
  const start = candidate.indexOf('{');
  const end = candidate.lastIndexOf('}');
  if (start < 0 || end <= start)
    return null;
  try {
    return JSON.parse(candidate.slice(start, end + 1)) as T;
  }
  catch {
    return null;
  }
}

/** 平台 SSE 的文本块可能是 JSON 字符串、{"content":"..."} 或纯文本 */
function decodeTextChunk(data: string): string {
  const trimmed = data.trim();
  if (!trimmed || trimmed === ':connected' || trimmed === ':disconnected')
    return '';
  try {
    const parsed = JSON.parse(trimmed) as unknown;
    if (typeof parsed === 'string')
      return parsed;
    if (parsed && typeof parsed === 'object' && 'content' in parsed)
      return String((parsed as { content?: unknown }).content ?? '');
    return '';
  }
  catch {
    return trimmed;
  }
}

function appendTextChunk(data: string, buffer: { text: string }) {
  buffer.text += decodeTextChunk(data);
}

/**
 * 判断主页聊天里的这句话是否应该走高考真题库（而不是平台通用对话）。
 * 只要命中真题/试卷/年份/学科/题号等任一信号就交给 /exam/chat；
 * 纯闲聊（"你好"）或与考试无关的编程/办公问题继续走平台原对话。
 */
const EXAM_QUERY_PATTERNS: RegExp[] = [
  /高考|真题|原卷|试卷|北京卷|一模|二模|模拟题/,
  /第\s*[0-9一二三四五六七八九十百]+\s*题/,
  /(语文|数学|英语|物理|化学|生物|历史|地理|政治|文综|理综)/,
  /(作文|默写|文言文|阅读理解|完形填空|语法填空|书面表达|解答题|选择(题)?|填空(题)?|计算题|实验题|推断题|证明题)/,
  /(20\d{2})[^\n]{0,24}?(卷|题|答案|解析|真题)/,
];

export function isExamQuestion(message: string): boolean {
  // 截断到 2000 字再跑正则：对话输入不会这么长，上限卡死后回溯量固定，正则再怎么写也炸不了
  const text = (message || '').trim().slice(0, 2000);
  if (!text)
    return false;
  return EXAM_QUERY_PATTERNS.some(pattern => pattern.test(text));
}

/**
 * 题库状态接口返回的是纯 JSON Map（没有平台统一的 {code:200} 包装），
 * 不能走 utils/request 的 hookFetch 拦截器，否则会被当成失败弹出空的错误提示。
 */
export async function getExamStatus(): Promise<ExamStatus> {
  const response = await fetch(resolveApiUrl('/exam/status'), {
    headers: { Accept: 'application/json' },
  });
  if (!response.ok)
    throw new Error(`题库状态接口失败（HTTP ${response.status}）`);
  return await response.json() as ExamStatus;
}

export interface ExamPdfPageResult {
  page: number;
  totalPages: number;
  width: number;
  height: number;
  imageBase64: string;
}

/** 上传 PDF 并由后端 PDFBox 渲染指定页为 JPEG（base64），供拍题页视觉识别复用 */
export async function renderExamPdfPage(file: File, page: number): Promise<ExamPdfPageResult> {
  const userStore = useUserStore();
  const form = new FormData();
  form.append('file', file);
  form.append('page', String(page));
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ClientID: import.meta.env.VITE_CLIENT_ID,
  };
  if (userStore.token)
    headers.authorization = `Bearer ${userStore.token}`;

  const response = await fetch(resolveApiUrl('/exam/pdf/page'), {
    method: 'POST',
    headers,
    body: form,
  });
  const rawText = await response.text();
  let data: Record<string, unknown> | null = null;
  try {
    data = JSON.parse(rawText) as Record<string, unknown>;
  }
  catch {
    data = null;
  }
  if (!data)
    throw new Error(`PDF 读取失败（HTTP ${response.status}）`);
  if (!data.imageBase64) {
    const msg = (data.msg || data.message || data.error) as string | undefined;
    throw new Error(msg || `PDF 页面渲染失败（HTTP ${response.status}）`);
  }
  return data as unknown as ExamPdfPageResult;
}

/** 流式问答：题卡/试卷卡事件先回调，解析 token 逐段追加，适合聊天框边出卡边打字 */
export async function streamExamChat(
  message: string,
  sessionId: string,
  handlers: ExamStreamHandlers,
  signal?: AbortSignal,
): Promise<void> {
  const url = `/exam/chat?sessionId=${encodeURIComponent(sessionId)}&message=${encodeURIComponent(message)}`;
  let errorText = '';

  await streamSse(url, undefined, (event) => {
    if (event.event === 'error') {
      errorText = event.data || '题库检索失败';
      handlers.onError?.(errorText);
      return;
    }
    if (event.event === 'question') {
      try {
        handlers.onQuestion?.(JSON.parse(event.data) as ExamQuestionCard);
      }
      catch {
        errorText = '题卡解析失败';
        handlers.onError?.(errorText);
      }
      return;
    }
    if (event.event === 'paper') {
      try {
        handlers.onPaper?.(JSON.parse(event.data) as ExamPaperLink[]);
      }
      catch (error) {
        console.debug('[exam] 试卷卡片解析失败，仅影响展示', error);
      }
      return;
    }
    if (event.event === 'done') {
      handlers.onDone?.();
      return;
    }
    const token = decodeTextChunk(event.data);
    if (token)
      handlers.onToken?.(token);
  }, signal);

  if (errorText)
    throw new Error(errorText);
}

/**
 * 整页/整组题目解析：POST SSE。后端按识别文字定位原卷题组，先下发 paper_match（每题标准答案），
 * 再流式下发「整体分析 + 逐题解析（全覆盖）」，不再依赖少量检索片段导致漏题。
 */
export async function streamExamPageSolve(
  payload: { text: string; year?: string; subject?: string; questionNos?: number[] },
  handlers: ExamPageSolveHandlers,
  signal?: AbortSignal,
): Promise<void> {
  let errorText = '';
  await streamSse('/exam/page/solve', payload as unknown as Record<string, unknown>, (event) => {
    if (event.event === 'error') {
      errorText = event.data || '整页解析失败';
      handlers.onError?.(errorText);
      return;
    }
    if (event.event === 'paper_match') {
      try {
        handlers.onMatch?.(JSON.parse(event.data) as ExamPageMatch);
      }
      catch (error) {
        console.debug('[exam] 试卷匹配信息解析失败，仅影响展示', error);
      }
      return;
    }
    if (event.event === 'done') {
      handlers.onDone?.();
      return;
    }
    const token = decodeTextChunk(event.data);
    if (token)
      handlers.onToken?.(token);
  }, signal);
  if (errorText)
    throw new Error(errorText);
}

/** 向真题库发起精确单题检索或答案速查，返回后端下发的题卡（不经过大模型复述） */
export async function askExamQuestion(message: string, signal?: AbortSignal): Promise<ExamAskResult> {
  const url = `/exam/chat?sessionId=${encodeURIComponent(`workbench-${Date.now()}`)}&message=${encodeURIComponent(message)}`;
  let card: ExamQuestionCard | null = null;
  const buffer = { text: '' };
  const paperLinks: ExamPaperLink[] = [];
  let errorText = '';

  await streamSse(url, undefined, (event) => {
    if (event.event === 'error') {
      errorText = event.data || '题库检索失败';
      return;
    }
    if (event.event === 'question') {
      try {
        card = JSON.parse(event.data) as ExamQuestionCard;
      }
      catch {
        errorText = '题卡解析失败';
      }
      return;
    }
    if (event.event === 'paper') {
      try {
        paperLinks.push(...(JSON.parse(event.data) as ExamPaperLink[]));
      }
      catch (error) {
        console.debug('[exam] 试卷卡片解析失败，不影响判分', error);
      }
      return;
    }
    if (event.event === 'done')
      return;
    appendTextChunk(event.data, buffer);
  }, signal);

  if (errorText)
    throw new Error(errorText);
  return { card, text: buffer.text, paperLinks };
}

/** 平台默认视觉模型（chat_model 表中 supports_vision=1 的模型名） */
export const DEFAULT_VISION_MODEL = 'agnes-3.0-flash';

export interface RecognizeExamImageOptions {
  /** 视觉模型名，不传用 DEFAULT_VISION_MODEL */
  model?: string;
  /** 当前登录用户已有的平台会话 ID（/chat/send 强制校验会话归属，必填） */
  sessionId: number | string;
  signal?: AbortSignal;
}

/**
 * 调用平台视觉能力提取题干与手写作答。
 * 注意：平台 /chat/send 要求登录态、已有会话 sessionId，且必须显式传 model（不会自动回落）。
 */
export async function recognizeExamImage(dataBase64: string, options: RecognizeExamImageOptions): Promise<string> {
  const buffer = { text: '' };
  let errorText = '';

  await streamSse('/chat/send', {
    content: EXTRACTION_PROMPT,
    image: { dataBase64 },
    model: options.model || DEFAULT_VISION_MODEL,
    sessionId: options.sessionId,
  }, (event) => {
    if (event.event === 'error') {
      try {
        const parsed = JSON.parse(event.data) as { error?: string; message?: string };
        errorText = parsed.error || parsed.message || '图像识别失败';
      }
      catch {
        errorText = event.data || '图像识别失败';
      }
      return;
    }
    if (event.event === 'done')
      return;
    appendTextChunk(event.data, buffer);
  }, options.signal);

  if (errorText)
    throw new Error(errorText);
  return buffer.text;
}

/** 本地 OCR 服务返回的结构化结果（题目文字 + 年份/科目/题号 + 手写答案） */
export interface OcrExtractResult {
  success: boolean;
  stem: string;
  year: string;
  subject: string;
  questionNos: number[];
  studentAnswers: Array<{ no: number; answer: string }>;
  elapsedMs: number;
  error: string | null;
}

/**
 * 本地 OCR 识别：Java 侧转调独立部署的 Python RapidOCR 服务。
 * 失败返回 success=false 而不是抛异常——调用方据此降级回多模态模型，用户无感。
 */
export async function recognizeByOcr(dataBase64: string, signal?: AbortSignal): Promise<OcrExtractResult> {
  const empty: OcrExtractResult = {
    success: false,
    stem: '',
    year: '',
    subject: '',
    questionNos: [],
    studentAnswers: [],
    elapsedMs: 0,
    error: '请求失败',
  };
  try {
    const response = await fetch('/exam/page/ocr', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ image: dataBase64 }),
      signal,
    });
    if (!response.ok)
      return { ...empty, error: `HTTP ${response.status}` };
    return await response.json() as OcrExtractResult;
  }
  catch (err) {
    return { ...empty, error: (err as Error)?.message || String(err) };
  }
}

export function parseRecognition(rawText: string) {
  return parseJsonObject<{
    year?: string | number;
    subject?: string;
    questionNo?: number | string | null;
    questionNos?: Array<number | string>;
    pageLabel?: string;
    stem?: string;
    studentAnswer?: string;
    studentAnswers?: Array<{ no?: number | string; answer?: string | null }>;
    hasFormula?: boolean;
    confidence?: string;
  }>(rawText);
}

/** 智能测评组卷题目（与既有 React 答题卡片入参结构一致） */
export interface ExamQuizQuestion {
  id: string;
  /** single/multiple 为客观题；subjective 为主观题（填空、简答、计算、论述），由学生自由作答后对照参考答案 */
  type: 'single' | 'multiple' | 'subjective';
  question: string;
  options: string[];
  correctIndex: number;
  explanation: string | null;
  /** subjective 专用：原卷参考答案 */
  referenceAnswer?: string;
  /** subjective 专用：题干标注的分值 */
  score?: number | null;
  explanationSource?: 'original' | 'pending';
  sourceInfo?: { year: number; subject: string; questionNo: number };
}

export interface ExamQuizPaper {
  title: string;
  source: string;
  mode: string;
  types?: 'all' | 'objective' | 'subjective';
  questionCount: number;
  objectiveCount?: number;
  subjectiveCount?: number;
  availableCount: number;
  availableSubjective?: number;
  availableAll?: number;
  notice?: string;
  error?: string;
  questions: ExamQuizQuestion[];
}

/** 直接 fetch，避免平台全局拦截器对非 {code:200} 响应弹空红叉 */
export async function generateExamQuiz(params: {
  mode?: 'assessment' | 'ai';
  year?: number;
  subject?: string;
  count?: number;
  seed?: number;
  types?: 'all' | 'objective' | 'subjective';
} = {}): Promise<ExamQuizPaper> {
  const query = new URLSearchParams();
  query.set('mode', params.mode || 'assessment');
  if (params.year)
    query.set('year', String(params.year));
  if (params.subject)
    query.set('subject', params.subject);
  if (params.count)
    query.set('count', String(params.count));
  if (params.seed)
    query.set('seed', String(params.seed));
  if (params.types)
    query.set('types', params.types);
  const response = await fetch(resolveApiUrl(`/exam/quiz/generate?${query.toString()}`));
  if (!response.ok)
    throw new Error(`组卷服务异常（HTTP ${response.status}）`);
  return await response.json() as ExamQuizPaper;
}

export async function getExamQuizOptions(): Promise<{ years: number[]; subjects: string[] }> {
  const response = await fetch(resolveApiUrl('/exam/quiz/options'));
  if (!response.ok)
    throw new Error(`筛选条件加载失败（HTTP ${response.status}）`);
  return await response.json() as { years: number[]; subjects: string[] };
}

/** 各学科×年份真正能组卷的题量（客观题 + 主观题），供组卷卡片提前置灰没有数据的范围 */
export interface ExamQuizAvailability {
  subjects: string[];
  years: number[];
  /** 只算能自动判分的客观题 */
  matrix: Record<string, number>;
  /** 只算主观题 */
  matrixSubjective?: Record<string, number>;
  /** 客观 + 主观合计，前端选年份和题量档位按这个口径 */
  matrixAll?: Record<string, number>;
  subjectTotals: Record<string, number>;
  subjectTotalsAll?: Record<string, number>;
  /** 映射后（含 2017—2019 综合卷题号段）的单科客观 / 主观合计 */
  objectiveTotalsAll?: Record<string, number>;
  subjectiveTotalsAll?: Record<string, number>;
  subjectiveTotals?: Record<string, number>;
  yearTotals: Record<string, number>;
  total: number;
  totalAll?: number;
}

export async function getExamQuizAvailability(): Promise<ExamQuizAvailability> {
  const response = await fetch(resolveApiUrl('/exam/quiz/availability'));
  if (!response.ok)
    throw new Error(`可用题量加载失败（HTTP ${response.status}）`);
  return await response.json() as ExamQuizAvailability;
}

/** 原卷未附解析的真题，按需让后端补一段 AI 解析 */
export interface ExamQuizExplainResult {
  success: boolean;
  explanation?: string;
  source?: string;
  cached?: boolean;
  error?: string;
}

export async function explainExamQuestion(params: {
  year: number;
  subject: string;
  questionNo: number;
}): Promise<ExamQuizExplainResult> {
  const response = await fetch(resolveApiUrl('/exam/quiz/explain'), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(params),
  });
  if (!response.ok)
    throw new Error(`解析生成失败（HTTP ${response.status}）`);
  return await response.json() as ExamQuizExplainResult;
}

/* ------------------------------------------------------------------ *
 * 错题本
 * 后端按「访问者标识」隔离（登录用户取令牌摘要，匿名取 IP+UA 摘要），
 * 所以这里必须带上与聊天一致的令牌，否则登录用户换设备会看成另一个人的错题。
 * ------------------------------------------------------------------ */

/** 交卷后上报的一道错题（与 ExamQuizQuestion 对齐，另带我的选择） */
export interface ExamWrongBookSubmitItem {
  questionKey: string;
  year?: number;
  subject?: string;
  questionNo?: number;
  stem?: string;
  options?: string[];
  chosenIndex?: number | null;
  correctIndex?: number;
  explanation?: string | null;
}

export interface ExamWrongBookEntry {
  id: number;
  questionKey: string;
  year: number;
  subject: string;
  questionNo: number;
  stem: string;
  options: string[];
  myAnswer: string | null;
  correctAnswer: string | null;
  explanation: string | null;
  wrongCount: number;
  mastered: boolean;
  lastWrongTime: string;
}

export interface ExamWrongBookStats {
  total: number;
  unmastered: number;
  mastered: number;
  subjects: Array<{ subject: string; count: number }>;
}

function examAuthHeaders(withJson = false): Record<string, string> {
  const userStore = useUserStore();
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ClientID: import.meta.env.VITE_CLIENT_ID,
  };
  if (withJson)
    headers['Content-Type'] = 'application/json';
  if (userStore.token)
    headers.authorization = `Bearer ${userStore.token}`;
  return headers;
}

/**
 * 错题本接口需要登录，未登录时后端会返回 HTTP 200 + {"code":401,"msg":"请先登录"}，
 * 这里统一解包，避免把 401 当成"成功但字段为空"。
 */
async function readExamJson<T>(response: Response, fallbackMsg: string): Promise<T> {
  if (!response.ok)
    throw new Error(`${fallbackMsg}（HTTP ${response.status}）`);
  const data = await response.json() as (T & { code?: number; msg?: string });
  if (typeof data?.code === 'number' && data.code !== 200)
    throw new Error(data.msg || '请先登录后再使用错题本');
  return data as T;
}

/** 交卷后批量上报错题；后端对同一题只累加次数，不会重复入库 */
export async function submitWrongBook(items: ExamWrongBookSubmitItem[]): Promise<{ added: number; submitted: number; updated: number }> {
  if (!items.length)
    return { added: 0, submitted: 0, updated: 0 };
  const response = await fetch(resolveApiUrl('/exam/wrong-book/submit'), {
    method: 'POST',
    headers: examAuthHeaders(true),
    body: JSON.stringify({ items }),
  });
  return await readExamJson<{ added: number; submitted: number; updated: number }>(response, '错题本保存失败');
}

export async function getWrongBookList(params: {
  pageNum?: number;
  pageSize?: number;
  mastered?: 0 | 1;
} = {}): Promise<{ records: ExamWrongBookEntry[]; total: number; pageNum: number; pageSize: number; pages: number }> {
  const query = new URLSearchParams();
  query.set('pageNum', String(params.pageNum ?? 1));
  query.set('pageSize', String(params.pageSize ?? 10));
  if (params.mastered !== undefined)
    query.set('mastered', String(params.mastered));
  const response = await fetch(resolveApiUrl(`/exam/wrong-book/list?${query.toString()}`), {
    headers: examAuthHeaders(),
  });
  return await readExamJson<{ records: ExamWrongBookEntry[]; total: number; pageNum: number; pageSize: number; pages: number }>(
    response,
    '错题本加载失败',
  );
}

export async function getWrongBookStats(): Promise<ExamWrongBookStats> {
  const response = await fetch(resolveApiUrl('/exam/wrong-book/stats'), { headers: examAuthHeaders() });
  return await readExamJson<ExamWrongBookStats>(response, '错题本统计加载失败');
}

export async function setWrongBookMastered(id: number, mastered: boolean): Promise<boolean> {
  const response = await fetch(
    resolveApiUrl(`/exam/wrong-book/${id}/mastered?mastered=${mastered ? 'true' : 'false'}`),
    { method: 'POST', headers: examAuthHeaders() },
  );
  const data = await readExamJson<{ success?: boolean }>(response, '更新错题状态失败');
  return Boolean(data.success);
}

export async function deleteWrongBook(id: number): Promise<boolean> {
  const response = await fetch(resolveApiUrl(`/exam/wrong-book/${id}`), {
    method: 'DELETE',
    headers: examAuthHeaders(),
  });
  const data = await readExamJson<{ success?: boolean }>(response, '删除错题失败');
  return Boolean(data.success);
}

// ---------- 答题分析 ----------

/** 一条待上报的判分结果，字段与判分卡 AnswerRecord 对齐 */
export interface ExamAnswerReportItem {
  year: string;
  subject: string;
  no: number;
  studentAnswer: string;
  correctAnswer: string;
  status: string;
  score: number;
  fullScore: number;
}

export interface ExamAnalysisBucket {
  total: number;
  correct: number;
  accuracy: number;
  /** 该科目/日期下的答题人数，只有全站视角才有 */
  ownerCount?: number;
}

export interface ExamAnalysisSubject extends ExamAnalysisBucket {
  subject: string;
}

export interface ExamAnalysisYear extends ExamAnalysisBucket {
  year: number;
}

export interface ExamAnalysisDaily extends ExamAnalysisBucket {
  date: string;
}

export interface ExamAnalysisResult {
  totalQuestions: number;
  correctQuestions: number;
  accuracy: number;
  totalScore: number;
  fullScore: number;
  scoreRate: number;
  ownerCount?: number;
  subjects: ExamAnalysisSubject[];
  years: ExamAnalysisYear[];
  daily: ExamAnalysisDaily[];
  weakest: ExamAnalysisSubject | null;
}

/**
 * 上报判分结果。整页判完调一次，失败只打日志不影响判分展示——
 * 学习记录是附带产物，不能因为它失败让用户看不到成绩。
 */
export async function reportAnswerRecords(items: ExamAnswerReportItem[]): Promise<number> {
  if (!items.length)
    return 0;
  try {
    const response = await fetch(resolveApiUrl('/exam/analysis/report'), {
      method: 'POST',
      headers: examAuthHeaders(true),
      body: JSON.stringify(items),
    });
    const data = await readExamJson<{ success?: boolean; saved?: number }>(response, '学习记录上报失败');
    return Number(data.saved ?? 0);
  }
  catch {
    return 0;
  }
}

/** 个人学习报告：总体正确率 + 科目分布 + 年份分布 + 最近趋势 */
export async function fetchMyExamAnalysis(days = 30): Promise<ExamAnalysisResult> {
  const response = await fetch(resolveApiUrl(`/exam/analysis/me?days=${days}`), {
    headers: examAuthHeaders(),
  });
  return await readExamJson<ExamAnalysisResult>(response, '学习报告加载失败');
}

/** 全站学情概览：答题人数、总体正确率、科目分布、趋势 */
export async function fetchExamOverview(days = 30): Promise<ExamAnalysisResult> {
  const response = await fetch(resolveApiUrl(`/exam/analysis/overview?days=${days}`), {
    headers: examAuthHeaders(),
  });
  return await readExamJson<ExamAnalysisResult>(response, '学情概览加载失败');
}
