import type { AnswerRecord, GradeStatus, PendingReview, WorkbenchMode } from './types';
import type { CompressedImage } from './utils/image';
import type { ExamPageAnswerItem, ExamPageMatch, ExamQuestionCard, ExamStatus, ImageRecognition } from '@/api/exam/types';
import { computed, onBeforeUnmount, readonly, shallowRef, watch } from 'vue';
import { create_session } from '@/api';
import { askExamQuestion, getExamStatus, parseJsonObject, parseRecognition, recognizeByOcr, recognizeExamImage, reportAnswerRecords, streamExamPageSolve } from '@/api/exam';
import { useUserStore } from '@/stores';
import { buildQuestionQuery, buildReport, gradeObjectiveQuestion } from './utils/grading';
import { compressExamImage, renderPdfPageImage } from './utils/image';

export interface PdfUploadState {
  file: File;
  page: number;
  totalPages: number;
}

export interface BatchProgress {
  page: number;
  total: number;
  questions: number;
}

function isPdfFile(file: File): boolean {
  return file.type === 'application/pdf' || /\.pdf$/i.test(file.name);
}

const RECORDS_KEY = 'lumen-exam-workbench-records-v1';

function loadRecords(): AnswerRecord[] {
  try {
    const raw = localStorage.getItem(RECORDS_KEY);
    const parsed: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed as AnswerRecord[] : [];
  }
  catch {
    return [];
  }
}

function emptyRecognition(): ImageRecognition {
  return { year: '', subject: '', questionNo: null, questionNos: [], pageLabel: '', stem: '', studentAnswer: '', studentAnswers: [], hasFormula: false, confidence: 'medium', rawText: '' };
}

/** 试卷通用说明句（几乎每套卷都有，会和别的年份卷撞语义相似度，检索前要剔除） */
const GENERIC_INSTRUCTION = /阅读下面|阅读下列|阅读短文|根据短文|从每题所给|从每小题所给|选出最佳选项|答题卡|将该项涂黑|在每小题|四个选项中|最佳选项|填写在|注意事项|绝密|启用前|本试卷共|满分|考试用时/;

/** 从整页识别文本里挑出真正有区分度的题干/短文片段，避免通用说明句主导检索 */
function distinctiveStemSnippet(stem: string): string {
  const normalized = stem.replace(/\s+/g, ' ').trim();
  const sentences = normalized
    .split(/(?<=[。！？!?])/)
    .map(item => item.trim())
    .filter(Boolean);
  const contentSentences = sentences.filter(item => !GENERIC_INSTRUCTION.test(item) && item.replace(/\s/g, '').length >= 8);
  const chosen = (contentSentences.length ? contentSentences : sentences).join(' ');
  return chosen.slice(0, 260);
}

/** 整页扫描件缺年份/题号时，用「科目 + 题区 + 题干原文」去真题库按内容检索并生成解析 */
function buildTextQuery(recognition: ImageRecognition): string {
  const snippet = distinctiveStemSnippet(recognition.stem);
  return [recognition.subject.trim(), (recognition.pageLabel || '').trim(), snippet].filter(Boolean).join(' ');
}

// 行首题号：只要「行首 + 数字 + 分隔符」，后面的分值括号不参与匹配（分值由题干单独提取），
// 这样正则里没有嵌套量词，也就不存在回溯放大的可能
const NUMBERED_LINE = /(?:^|\n)[ \t]*(\d{1,3})[ \t]*[.．、]/g;
const SECTION_COUNT = /(?:^|\n)[ \t]*[一二三四五六七八九十][ \t]*[、.．][ \t]*([^\n，。]{0,12})共[ \t]*(\d{1,2})[ \t]*小题/g;

/**
 * 识图模型输出可能被截断，题号数组只列到转写中断处。
 * 这里把 questionNos / studentAnswers / 原始 JSON / 题干行首题号做并集，
 * 再按卷面「第X、…共N小题」把同一题区补齐，避免整页只判前 4 题。
 */
/** 题号补全只依赖这几个字段，识图结果里 year 等字段比 ImageRecognition 更宽松，用结构类型避免类型冲突 */
interface QuestionNumberSource {
  questionNos?: Array<number | string>;
  questionNo?: number | string | null;
  stem?: string;
}

function completeQuestionNumbers(parsed: QuestionNumberSource, raw: string): number[] {
  const rawObj = parseJsonObject<Record<string, unknown>>(raw) ?? {};
  const set = new Set<number>();
  const push = (value: unknown) => {
    const no = Number(value);
    if (Number.isInteger(no) && no > 0 && no <= 200)
      set.add(no);
  };
  for (const value of parsed.questionNos ?? [])
    push(value);
  for (const value of Array.isArray(rawObj.questionNos) ? rawObj.questionNos : [])
    push(value);
  push(parsed.questionNo ?? rawObj.questionNo);
  const stem = String(parsed.stem ?? rawObj.stem ?? '');
  for (const match of stem.matchAll(NUMBERED_LINE))
    push(match[1]);
  for (const match of raw.matchAll(/"no"\s*:\s*"?(\d{1,3})"?/g))
    push(match[1]);

  const sections = [...stem.matchAll(SECTION_COUNT)].map(match => Number(match[2]));
  if (sections.length) {
    let start = 1;
    for (const count of sections) {
      const end = start + count - 1;
      if ([...set].some(no => no >= start && no <= end)) {
        for (let no = start; no <= end; no++)
          set.add(no);
      }
      start = end + 1;
    }
  }
  return [...set].sort((a, b) => a - b).slice(0, 40);
}

function mergeMatches(matches: readonly ExamPageMatch[]): ExamPageMatch | null {
  if (!matches.length)
    return null;
  const byNo = new Map<number, ExamPageAnswerItem>();
  for (const match of matches) {
    for (const item of match.questions)
      byNo.set(item.no, item);
  }
  return {
    year: matches[0].year,
    subject: matches[0].subject,
    questions: [...byNo.values()].sort((a, b) => a.no - b.no),
  };
}

/** hook-fetch 在非 200 时可能 reject 响应对象而非 Error，这里统一提取可读文案 */
function errorMessage(err: unknown): string {
  if (err instanceof Error)
    return err.message;
  if (err && typeof err === 'object') {
    const value = err as { status?: number; message?: string; result?: { msg?: string } };
    if (value.result?.msg)
      return value.result.msg;
    if (value.status === 404)
      return '请求地址不存在（404）';
    if (value.message)
      return value.message;
  }
  return '';
}

export function useExamWorkbench() {
  const userStore = useUserStore();
  const mode = shallowRef<WorkbenchMode>('grade');
  const phase = shallowRef<'idle' | 'recognizing' | 'matching' | 'review' | 'done' | 'error'>('idle');
  const image = shallowRef<CompressedImage | null>(null);
  /** 上传的是 PDF 时记录原文件与页码，支持翻页重新渲染 */
  const pdf = shallowRef<PdfUploadState | null>(null);
  const pdfLoading = shallowRef(false);
  const recognition = shallowRef<ImageRecognition>(emptyRecognition());
  const card = shallowRef<ExamQuestionCard | null>(null);
  /** 真题库返回的解析文字（整页扫描/匹配到原题时展示） */
  const analysis = shallowRef('');
  /** 整页/整组题目解析时，定位到的原卷与每题标准答案 */
  const pageMatch = shallowRef<ExamPageMatch | null>(null);
  const pending = shallowRef<PendingReview | null>(null);
  const records = shallowRef<AnswerRecord[]>(loadRecords());
  const selectedId = shallowRef('');
  const examStatus = shallowRef<ExamStatus | null>(null);
  const examAvailable = shallowRef(true);
  const statusChecking = shallowRef(false);
  const batchProgress = shallowRef<BatchProgress | null>(null);
  const error = shallowRef('');
  const batchRunning = computed(() => batchProgress.value !== null);
  const busy = computed(() => statusChecking.value || pdfLoading.value || batchRunning.value || phase.value === 'recognizing' || phase.value === 'matching');
  const loggedIn = computed(() => Boolean(userStore.token));
  const report = computed(() => buildReport(records.value));
  const selectedRecord = computed(() => records.value.find(item => item.id === selectedId.value) || null);
  let controller: AbortController | undefined;
  let batchController: AbortController | undefined;
  // 平台 /chat/send 强制校验会话归属；识图会话按用户固定复用，且侧栏「最近对话」隐藏，不再反复刷屏
  let visionSessionId: string | undefined;
  const visionSessionKey = `lumen-exam-vision-session-${userStore.userInfo?.userId ?? 0}`;

  async function ensureVisionSessionId(): Promise<string> {
    if (visionSessionId)
      return visionSessionId;
    const cached = localStorage.getItem(visionSessionKey);
    if (cached) {
      visionSessionId = cached;
      return cached;
    }
    const res = await create_session({
      userId: userStore.userInfo?.userId as number,
      sessionTitle: '拍题识别',
      sessionContent: '拍题判分自动创建的识图会话',
      remark: '拍题判分',
    });
    if (!res.data)
      throw new Error('无法创建识图会话，请退出后重新登录再试。');
    visionSessionId = String(res.data);
    localStorage.setItem(visionSessionKey, visionSessionId);
    return visionSessionId;
  }
  let disposed = false;

  watch(records, (value) => {
    try {
      localStorage.setItem(RECORDS_KEY, JSON.stringify(value.slice(0, 80)));
    }
    catch (error) {
      console.debug('[exam] 判分记录本地缓存失败，仅保留内存状态', error);
    }
  }, { deep: true });

  function clearImage() {
    if (image.value?.previewUrl)
      URL.revokeObjectURL(image.value.previewUrl);
    image.value = null;
  }

  function clearPageDisplay() {
    card.value = null;
    analysis.value = '';
    pageMatch.value = null;
    pending.value = null;
    phase.value = 'idle';
  }

  async function selectImage(file: File) {
    error.value = '';
    if (isPdfFile(file)) {
      // PDF 上传：先渲染第 1 页，图片走同一个视觉识别流程
      pdfLoading.value = true;
      try {
        const result = await renderPdfPageImage(file, 1);
        clearImage();
        image.value = result.image;
        pdf.value = { file, page: result.page, totalPages: result.totalPages };
        records.value = [];
        recognition.value = emptyRecognition();
        clearPageDisplay();
      }
      catch (err) {
        error.value = err instanceof Error ? err.message : 'PDF 读取失败';
      }
      finally {
        pdfLoading.value = false;
      }
      return;
    }
    clearImage();
    pdf.value = null;
    records.value = [];
    recognition.value = emptyRecognition();
    clearPageDisplay();
    try {
      image.value = await compressExamImage(file);
    }
    catch (err) {
      error.value = err instanceof Error ? err.message : '图片处理失败';
    }
  }

  async function selectPdfPage(page: number) {
    const current = pdf.value;
    if (!current || pdfLoading.value || batchRunning.value)
      return;
    const target = Math.min(Math.max(1, Math.round(page)), current.totalPages);
    if (target === current.page)
      return;
    error.value = '';
    pdfLoading.value = true;
    try {
      const result = await renderPdfPageImage(current.file, target);
      clearImage();
      image.value = result.image;
      pdf.value = { ...current, page: result.page, totalPages: result.totalPages };
      // 翻页后必须清掉上一页的识别结果与报告，避免「第 2 页还显示第 1 页的 1~4 题」；
      // 已判分记录保留，支持整卷逐页累加。
      recognition.value = { ...emptyRecognition(), year: recognition.value.year, subject: recognition.value.subject };
      clearPageDisplay();
    }
    catch (err) {
      error.value = err instanceof Error ? err.message : 'PDF 翻页失败';
    }
    finally {
      pdfLoading.value = false;
    }
  }

  function updateRecognition<K extends keyof ImageRecognition>(key: K, value: ImageRecognition[K]) {
    recognition.value = { ...recognition.value, [key]: value };
  }

  async function checkExamBackend(): Promise<boolean> {
    if (statusChecking.value)
      return false;
    if (!loggedIn.value) {
      error.value = '请先登录后再使用拍题判分。';
      return false;
    }
    statusChecking.value = true;
    try {
      const status = await getExamStatus();
      examStatus.value = status;
      examAvailable.value = true;
      return true;
    }
    catch (err) {
      const message = errorMessage(err);
      examAvailable.value = false;
      error.value = message.includes('404') || message.includes('不存在')
        ? '后端真题模块尚未加载，请重启 Lumen 后端（加载 真题模块）后重试。'
        : `题库服务不可用：${message || '请检查后端服务'}`;
      phase.value = 'error';
      return false;
    }
    finally {
      statusChecking.value = false;
    }
  }

  function buildRecord(cardValue: ExamQuestionCard, studentAnswer: string, status: GradeStatus, confirmedByUser: boolean, confirmReason?: string): AnswerRecord {
    const outcome = gradeObjectiveQuestion(cardValue, studentAnswer);
    return {
      id: crypto.randomUUID(),
      createdAt: Date.now(),
      card: cardValue,
      studentAnswer,
      status,
      confirmedByUser,
      score: status === 'correct' ? outcome.fullScore : 0,
      fullScore: outcome.fullScore,
      confirmReason,
    };
  }

  /** 整页命中原卷后，按题库标准答案逐题写入判分记录；空白卷记「未作答」，并保留已判分的其他页记录 */
  function addPageRecords(match: ExamPageMatch) {
    const answers = new Map<number, string>();
    for (const item of recognition.value.studentAnswers ?? []) {
      const no = Number(item.no);
      const answer = String(item.answer ?? '').trim();
      if (Number.isInteger(no) && no > 0 && answer)
        answers.set(no, answer);
    }
    // 单题手写答案回填到首个题号，兼容视觉模型只返回 studentAnswer 的情况
    if (!answers.size && recognition.value.studentAnswer.trim() && match.questions.length)
      answers.set(match.questions[0].no, recognition.value.studentAnswer.trim());

    const next = [...records.value];
    const recordKey = (card: ExamQuestionCard) => `${card.year}|${card.subject}|${card.no}`;
    for (const item of match.questions) {
      const cardValue: ExamQuestionCard = {
        source: item.source || `${match.year}_北京_${match.subject}`,
        year: String(match.year),
        subject: match.subject,
        no: item.no,
        stemText: item.stemText || '',
        options: item.options || [],
        answer: item.answer,
        answerLetter: item.answerLetter ?? null,
      };
      const handwritten = answers.get(item.no) || '';
      let record: AnswerRecord;
      if (!handwritten) {
        // 空白卷或未识别到作答：按 0 分记错，而不是「不计分」——用户上传了试卷就是要一份成绩
        record = buildRecord(cardValue, '', 'incorrect', false, '未识别到该题作答，按 0 分记；可点该题手动填写答案后重新判分');
      }
      else {
        // 题干来自题库原文，hasFormula 只影响手写字迹判断，这里不因公式题直接跳过判分
        const outcome = gradeObjectiveQuestion(cardValue, handwritten, { confidence: recognition.value.confidence, hasFormula: false });
        record = buildRecord(cardValue, outcome.studentAnswer, outcome.status, false, outcome.confirmReason);
      }
      const index = next.findIndex(existing => recordKey(existing.card) === recordKey(record.card));
      if (index >= 0)
        next.splice(index, 1, record);
      else
        next.unshift(record);
    }
    records.value = next.slice(0, 80);
    selectedId.value = records.value[0]?.id || '';

    // 判分结果上报后端：学习报告的正确率、科目分布都靠这份数据。
    // 用 void 异步发，失败只丢学习记录，绝不能因为它挡住用户看成绩。
    const reported = match.questions
      .map(item => next.find(existing =>
        existing.card.year === String(match.year) && existing.card.subject === match.subject && existing.card.no === item.no))
      .filter((item): item is AnswerRecord => Boolean(item));
    if (reported.length) {
      void reportAnswerRecords(reported.map(item => ({
        year: item.card.year,
        subject: item.card.subject,
        no: item.card.no,
        studentAnswer: item.studentAnswer ?? '',
        correctAnswer: item.card.answer ?? '',
        status: item.status,
        score: item.score ?? 0,
        fullScore: item.fullScore ?? 0,
      })));
    }
  }

  function addRecord(cardValue: ExamQuestionCard, studentAnswer: string, status: GradeStatus, confirmedByUser: boolean, confirmReason?: string) {
    const record = buildRecord(cardValue, studentAnswer, status, confirmedByUser, confirmReason);
    records.value = [record, ...records.value].slice(0, 80);
    selectedId.value = record.id;
    return record;
  }

  /** 对当前图片做视觉提取，并把题号补全到整页范围 */
  async function extractFromImage(target: CompressedImage, signal: AbortSignal): Promise<boolean> {
    phase.value = 'recognizing';

    // 1. 先走本地 OCR：免费、单题约 4 秒，能拿到题干和题号就直接用，省掉一次多模态看图。
    //    OCR 只认印刷体，学生手写作答这里拿不到——判分卡上可以手动填答案重新判（overrideRecord）。
    const ocr = await recognizeByOcr(target.dataBase64, signal);
    if (disposed || signal.aborted)
      return false;
    if (ocr.success && ocr.stem.trim()) {
      const questionNos = completeQuestionNumbers({ questionNos: ocr.questionNos, stem: ocr.stem }, ocr.stem);
      recognition.value = {
        year: ocr.year || recognition.value.year,
        subject: ocr.subject || recognition.value.subject,
        questionNo: questionNos[0] ?? recognition.value.questionNo,
        questionNos,
        pageLabel: recognition.value.pageLabel || '',
        stem: ocr.stem,
        studentAnswer: ocr.studentAnswers?.[0]?.answer ?? '',
        studentAnswers: (ocr.studentAnswers ?? []).filter(item => Number.isInteger(item.no) && item.no > 0 && Boolean(item.answer)),
        hasFormula: false,
        confidence: 'medium',
        rawText: ocr.stem,
      };
      return true;
    }

    // 2. OCR 服务没起、超时或没认出字 → 降级回多模态大模型看图（保留手写答案识别）
    const visionSession = await ensureVisionSessionId();
    const raw = await recognizeExamImage(target.dataBase64, { sessionId: visionSession, signal });
    if (disposed || signal.aborted)
      return false;
    const parsed = parseRecognition(raw);
    if (parsed) {
      const questionNos = completeQuestionNumbers(parsed, raw);
      const parsedNo = parsed.questionNo != null && parsed.questionNo !== ''
        ? Number(parsed.questionNo)
        : null;
      const firstNo = parsedNo && Number.isInteger(parsedNo) ? parsedNo : (questionNos[0] ?? null);
      recognition.value = {
        year: String(parsed.year ?? '').replace(/\D/g, '').slice(0, 4) || recognition.value.year,
        subject: String(parsed.subject ?? '').trim() || recognition.value.subject,
        questionNo: firstNo ?? recognition.value.questionNo,
        questionNos,
        pageLabel: String(parsed.pageLabel ?? '').trim() || recognition.value.pageLabel || '',
        stem: String(parsed.stem ?? '').trim() || recognition.value.stem,
        studentAnswer: String(parsed.studentAnswer ?? '').trim(),
        studentAnswers: (Array.isArray(parsed.studentAnswers) ? parsed.studentAnswers : [])
          .map(item => ({ no: Number(item.no), answer: String(item.answer ?? '').trim() }))
          .filter(item => Number.isInteger(item.no) && item.no > 0),
        hasFormula: Boolean(parsed.hasFormula) || String(parsed.stem || '').includes('[公式缺失]'),
        confidence: (['low', 'medium', 'high'].includes(String(parsed.confidence)) ? parsed.confidence : 'medium') as ImageRecognition['confidence'],
        rawText: raw,
      };
    }
    else {
      recognition.value = { ...recognition.value, studentAnswer: '', confidence: 'low', rawText: raw };
    }
    return true;
  }

  /** 调用整页解析接口并返回匹配结果与解析文本；失败时不抛异常，交由调用方决定降级或提示 */
  async function solveWholePage(signal: AbortSignal): Promise<{ match: ExamPageMatch | null; streamed: string; pageError: string }> {
    phase.value = 'matching';
    let streamed = '';
    let pageError = '';
    let match: ExamPageMatch | null = null;
    try {
      // 题干保留完整识别内容（最多 2000 字），让后端能读到题区「共 N 小题」与靠后的题号
      await streamExamPageSolve({
        text: recognition.value.stem.replace(/\s+/g, ' ').trim().slice(0, 2000),
        year: recognition.value.year.trim() || undefined,
        subject: recognition.value.subject.trim() || undefined,
        questionNos: recognition.value.questionNos?.length ? [...recognition.value.questionNos] : undefined,
      }, {
        onMatch: (value) => {
          if (disposed || signal.aborted)
            return;
          match = value;
          pageMatch.value = value;
          card.value = null;
        },
        onToken: (token) => {
          if (disposed || signal.aborted)
            return;
          streamed += token;
          analysis.value = streamed;
        },
        onError: (message) => {
          pageError = message;
        },
      }, signal);
    }
    catch (err) {
      if (!streamed.trim())
        pageError = errorMessage(err) || pageError;
    }
    return { match, streamed: streamed.trim(), pageError };
  }

  async function run() {
    if (busy.value)
      return;
    controller?.abort();
    controller = new AbortController();
    const signal = controller.signal;
    error.value = '';
    pending.value = null;
    card.value = null;
    analysis.value = '';
    pageMatch.value = null;

    if (!await checkExamBackend())
      return;

    if (mode.value === 'grade' && !image.value && !recognition.value.stem.trim() && !recognition.value.questionNo) {
      error.value = '请上传作答照片，或手动填写年份、科目与题号。';
      return;
    }
    if (mode.value !== 'grade' && !recognition.value.questionNo) {
      error.value = '请输入题号后再检索。';
      return;
    }

    try {
      if (mode.value === 'grade' && image.value)
        await extractFromImage(image.value, signal);
      if (disposed || signal.aborted)
        return;

      phase.value = 'matching';
      let matchedCard: ExamQuestionCard | null = card.value;
      let matchedText: string = analysis.value;

      // 整页扫描件通常没有年份/题号，或一页有多道题：直接拿识别到的题干原文，
      // 让真题库按内容找出处、答案与解析（否则只能匹配到其中一道题）
      const questionCount = recognition.value.questionNos?.length ?? 0;
      const hasStructuredTarget = Boolean(recognition.value.year.trim())
        && recognition.value.questionNo != null
        && questionCount <= 1;
      if (!hasStructuredTarget && recognition.value.stem.trim().length >= 10) {
        const { streamed, pageError } = await solveWholePage(signal);
        if (disposed || signal.aborted)
          return;
        if (streamed) {
          card.value = null;
          analysis.value = streamed;
          if (pageMatch.value)
            addPageRecords(pageMatch.value);
          phase.value = 'done';
          return;
        }
        if (pageError) {
          error.value = pageError;
          phase.value = 'error';
          return;
        }
        // 新接口未返回内容时退回旧的按题干检索
        const textResult = await askExamQuestion(buildTextQuery(recognition.value), signal);
        if (disposed || signal.aborted)
          return;
        if (textResult.card) {
          matchedCard = textResult.card;
          matchedText = textResult.text.trim();
        }
        else if (textResult.text.trim()) {
          card.value = null;
          analysis.value = textResult.text.trim();
          phase.value = 'done';
          return;
        }
      }

      if (!matchedCard) {
        const query = buildQuestionQuery(recognition.value);
        const result = await askExamQuestion(query, signal);
        if (disposed || signal.aborted)
          return;
        matchedCard = result.card;
        if (result.text.trim())
          matchedText = result.text.trim();
        if (!matchedCard) {
          if (matchedText) {
            card.value = null;
            analysis.value = matchedText;
            phase.value = 'done';
            return;
          }
          error.value = `未匹配到真题原题（检索：${query}）。请核对年份、科目、题号后重试。`;
          phase.value = 'review';
          return;
        }
      }

      card.value = matchedCard;
      analysis.value = matchedText;

      if (mode.value !== 'grade') {
        phase.value = 'done';
        return;
      }

      const outcome = gradeObjectiveQuestion(matchedCard, recognition.value.studentAnswer, recognition.value);
      if (outcome.status === 'needs_confirm' || outcome.status === 'unsupported') {
        pending.value = {
          recognition: { ...recognition.value },
          card: matchedCard,
          suggestedAnswer: outcome.studentAnswer,
          confirmReason: outcome.confirmReason || '请核对后人工确认。',
        };
        phase.value = 'review';
        return;
      }

      addRecord(matchedCard, outcome.studentAnswer, outcome.status, false);
      phase.value = 'done';
    }
    catch (err) {
      if (disposed || signal.aborted)
        return;
      error.value = errorMessage(err) || '处理失败，请重试。';
      phase.value = 'error';
    }
  }

  /** 整份 PDF 逐页识别、逐页判分，最终汇总为一份完整学情报告 */
  async function batchGradePdf() {
    const current = pdf.value;
    if (!current || busy.value)
      return;
    if (!await checkExamBackend())
      return;
    const { file, totalPages } = current;
    batchController?.abort();
    batchController = new AbortController();
    const signal = batchController.signal;
    error.value = '';
    records.value = [];
    recognition.value = emptyRecognition();
    clearPageDisplay();
    const sections: string[] = [];
    const matches: ExamPageMatch[] = [];
    try {
      for (let page = 1; page <= Math.min(totalPages, 30); page++) {
        if (disposed || signal.aborted)
          return;
        batchProgress.value = { page, total: totalPages, questions: records.value.length };
        const rendered = await renderPdfPageImage(file, page);
        if (disposed || signal.aborted)
          return;
        clearImage();
        image.value = rendered.image;
        pdf.value = { file, page, totalPages };
        const shouldSolve = await extractFromImage(rendered.image, signal);
        if (!shouldSolve || !recognition.value.stem.trim())
          continue;
        const result = await solveWholePage(signal);
        if (disposed || signal.aborted)
          return;
        if (result.match) {
          matches.push(result.match);
          addPageRecords(result.match);
        }
        if (result.streamed)
          sections.push(`### 第 ${page} 页\n\n${result.streamed}`);
      }
      pageMatch.value = mergeMatches(matches);
      analysis.value = sections.join('\n\n');
      phase.value = sections.length ? 'done' : 'error';
      if (!sections.length)
        error.value = '整份 PDF 未在真题库中定位到题目，请确认上传的是北京高考真题卷。';
    }
    catch (err) {
      if (disposed || signal.aborted)
        return;
      error.value = errorMessage(err) || '整份判分失败，请重试。';
      phase.value = 'error';
    }
    finally {
      batchProgress.value = null;
    }
  }

  function cancelBatch() {
    batchController?.abort();
    batchProgress.value = null;
  }

  function confirmReview(finalAnswer: string) {
    if (!pending.value)
      return;
    const { card: target, confirmReason } = pending.value;
    const outcome = gradeObjectiveQuestion(target, finalAnswer);
    const status: GradeStatus = outcome.status === 'unsupported' || outcome.status === 'needs_confirm'
      ? 'incorrect'
      : outcome.status;
    addRecord(target, finalAnswer, status, true, status === 'incorrect' ? confirmReason : undefined);
    pending.value = null;
    error.value = '';
    phase.value = 'done';
  }

  function cancelReview() {
    pending.value = null;
    phase.value = 'idle';
  }

  function overrideRecord(id: string, answer: string) {
    const record = records.value.find(item => item.id === id);
    if (!record)
      return;
    const outcome = gradeObjectiveQuestion(record.card, answer);
    const status: GradeStatus = outcome.status === 'unsupported' || outcome.status === 'needs_confirm' ? 'incorrect' : outcome.status;
    records.value = records.value.map(item => item.id === id
      ? { ...item, studentAnswer: answer, status, confirmedByUser: true, score: status === 'correct' ? outcome.fullScore : 0, confirmReason: undefined }
      : item);
  }

  function removeRecord(id: string) {
    records.value = records.value.filter(item => item.id !== id);
    if (selectedId.value === id)
      selectedId.value = '';
  }

  function reset() {
    controller?.abort();
    cancelBatch();
    clearImage();
    pdf.value = null;
    pdfLoading.value = false;
    records.value = [];
    recognition.value = emptyRecognition();
    clearPageDisplay();
    error.value = '';
  }

  watch(mode, () => {
    controller?.abort();
    cancelBatch();
    clearPageDisplay();
    error.value = '';
  });

  onBeforeUnmount(() => {
    disposed = true;
    controller?.abort();
    cancelBatch();
    clearImage();
  });

  return {
    mode,
    phase,
    image: readonly(image),
    pdf: readonly(pdf),
    pdfLoading: readonly(pdfLoading),
    recognition: readonly(recognition),
    card: readonly(card),
    analysis: readonly(analysis),
    pageMatch: readonly(pageMatch),
    pending: readonly(pending),
    records: readonly(records),
    selectedId,
    selectedRecord,
    examStatus: readonly(examStatus),
    examAvailable: readonly(examAvailable),
    error: readonly(error),
    batchProgress: readonly(batchProgress),
    batchRunning,
    busy,
    loggedIn,
    report,
    selectImage,
    selectPdfPage,
    updateRecognition,
    checkExamBackend,
    run,
    batchGradePdf,
    cancelBatch,
    confirmReview,
    cancelReview,
    overrideRecord,
    removeRecord,
    reset,
    selectRecord: (id: string) => { selectedId.value = id; },
  };
}
