<!-- 高考真题 AI 助手：进入即展示欢迎页卡片，点击智能测评/智能出题在同会话内下发独立答题卡片 -->
<script setup lang="ts">
import type { ChatMessageVo } from '@/api/chat/types';
import type { ExamQuizAvailability, ExamQuizPaper, ExamWrongBookEntry, ExamWrongBookStats, ExamWrongBookSubmitItem } from '@/api/exam';
import type { ExamPaperLink, ExamQuestionCard as ExamQuestionCardData, ExamStatus } from '@/api/exam/types';
import { ElMessage } from 'element-plus';
import { nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { addChat, create_session, getChatList } from '@/api';
import {
  deleteWrongBook,
  generateExamQuiz,
  getExamQuizAvailability,
  getExamQuizOptions,
  getExamStatus,
  getWrongBookList,
  getWrongBookStats,
  resolveExamAssetUrl,
  setWrongBookMastered,
  streamExamChat,
  submitWrongBook,
} from '@/api/exam';
import ExamPaperCard from '@/components/ExamPaperCard/index.vue';
import ExamQuestionCard from '@/components/ExamQuestionCard/index.vue';
import ExamQuizCard from '@/components/ExamQuizCard/index.vue';
import ExamQuizSetupCard from '@/components/ExamQuizSetupCard/index.vue';
import ExamWelcomeCard from '@/components/ExamWelcomeCard/index.vue';
import { useUserStore } from '@/stores';
import { useSessionStore } from '@/stores/modules/session';
import { codeXRender } from '@/utils/markdownRenderers';

interface AssistantMessage {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  card?: ExamQuestionCardData | null;
  papers?: ExamPaperLink[];
  quizPaper?: ExamQuizPaper | null;
  quizMode?: 'assessment' | 'ai';
  /** 等待用户选组卷条件 */
  quizSetup?: boolean;
  /** 组卷条件，换一套题时沿用 */
  quizCriteria?: { subject: string; year: number | null; count: number };
  /** 学科与年份可选项，来自 /exam/quiz/options */
  quizOptions?: { subjects: string[]; years: number[] };
  /** 各学科×年份的可用题量，来自 /exam/quiz/availability，用于提前置灰空范围 */
  quizAvailability?: ExamQuizAvailability | null;
  /** 本轮提问原文，失败后可据此重试 */
  question?: string;
  loading?: boolean;
  error?: string;
}

const messages = ref<AssistantMessage[]>([]);
const input = ref('');
const loading = ref(false);
const quizLoading = ref(false);
const status = ref<ExamStatus | null>(null);
const scrollRef = ref<HTMLElement | null>(null);
const userStore = useUserStore();
const sessionStore = useSessionStore();
const router = useRouter();

/** 跳到学习报告页：判分记录会聚合成正确率和科目分布 */
function goReport() {
  void router.push('/exam-report');
}

// 同一个页面生命周期内固定一个 exam 会话 ID，后端按它维护多轮上下文（12 条窗口）
const examSessionId = `exam-page-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
// 登录用户：把本页问答写入平台的会话（chat_session / chat_message），侧栏「最近对话」才能看到
let platformSessionId: string | undefined;
let warnedLogin = false;
let historyLoaded = false;
const sessionStorageKey = computed(() => `lumen-exam-assistant-session-${userStore.userInfo?.userId ?? 0}`);

/** 把一轮回答整理成可回放的 markdown（重开历史会话时能看懂出处、答案与解析） */
function buildReplyMarkdown(item: AssistantMessage): string {
  const parts: string[] = [];
  if (item.quizPaper) {
    const lines = item.quizPaper.questions.map((q, index) => {
      const src = q.sourceInfo;
      const where = src ? `${src.year} 年北京 ${src.subject} 第 ${src.questionNo} 题` : `第 ${index + 1} 题`;
      const letter = q.type === 'subjective' ? '主观题' : (Number.isInteger(q.correctIndex) ? 'ABCD'[q.correctIndex] : '');
      return `${index + 1}. ${where}${letter ? `（${q.type === 'subjective' ? letter : `答案：${letter}`}）` : ''}`;
    });
    parts.push(
      `> **${item.quizPaper.title}**：共 ${item.quizPaper.questionCount} 题，题干、标准答案与逐题解析均取自近十年高考原卷\n`
      + `> ${lines.join('\n> ')}`,
    );
  }
  if (item.card) {
    const options = item.card.options?.length
      ? `\n> ${item.card.options.map(option => `${option.label}. ${option.text}`).join('\n> ')}`
      : '';
    parts.push(`> **真题出处**：${item.card.year} 年北京 ${item.card.subject} · 第 ${item.card.no} 题\n> **题目**：${item.card.stemText.replace(/\s+/g, ' ')}${options}\n> **标准答案**：${item.card.answerLetter || item.card.answer || '见解析'}`);
  }
  if (item.papers?.length)
    parts.push(item.papers.map(paper => `- [${paper.year} 年北京 ${paper.subject}卷 PDF](${resolveExamAssetUrl(paper.downloadUrl)})`).join('\n'));
  if (item.content)
    parts.push(item.content);
  if (item.error)
    parts.push(`> ${item.error}`);
  return parts.join('\n\n');
}

async function ensurePlatformSession(question: string): Promise<string | undefined> {
  const userId = userStore.userInfo?.userId;
  if (!userStore.token || !userId) {
    if (!warnedLogin) {
      warnedLogin = true;
      ElMessage.warning('未登录，本轮问答不会保存到历史会话');
    }
    return undefined;
  }
  if (platformSessionId)
    return platformSessionId;
  try {
    // 同一用户固定复用一条真题会话，重新打开页面时自动续接历史
    const cached = localStorage.getItem(sessionStorageKey.value);
    if (cached) {
      platformSessionId = cached;
      return platformSessionId;
    }
    const res = await create_session({
      userId,
      sessionTitle: '高考真题问答',
      sessionContent: question.slice(0, 200),
      remark: '高考真题助手',
    }) as { data?: unknown } | undefined;
    if (res?.data) {
      platformSessionId = String(res.data);
      localStorage.setItem(sessionStorageKey.value, platformSessionId);
      void sessionStore.requestSessionList(1, true);
    }
    else {
      ElMessage.error('创建历史会话失败，请检查登录状态后重试');
    }
  }
  catch {
    ElMessage.error('创建历史会话失败，请检查登录状态后重试');
    return undefined;
  }
  return platformSessionId;
}

async function persistExamTurn(sessionId: string | undefined, question: string, reply: AssistantMessage) {
  const userId = userStore.userInfo?.userId;
  if (!sessionId || !userId)
    return;
  const modelName = 'exam-kb';
  try {
    await addChat({ sessionId, userId, content: question, role: 'user', modelName });
    const markdown = buildReplyMarkdown(reply);
    if (markdown)
      await addChat({ sessionId, userId, content: markdown, role: 'assistant', modelName });
    void sessionStore.requestSessionList(1, true);
  }
  catch {
    ElMessage.error('历史记录保存失败，请检查登录状态后重试');
  }
}

/** 打开页面时从平台会话表加载历史文字版问答，保证每次进入都能看到之前记录 */
async function loadHistory() {
  const userId = userStore.userInfo?.userId;
  const sessionId = localStorage.getItem(sessionStorageKey.value);
  if (!userStore.token || !userId || !sessionId || historyLoaded)
    return;
  historyLoaded = true;
  platformSessionId = sessionId;
  try {
    const res = await getChatList({
      sessionId,
      userId,
      pageNum: 1,
      pageSize: 100,
      isAsc: 'asc',
      orderByColumn: 'createTime',
    }) as unknown as ChatMessageVo[] | { rows?: ChatMessageVo[]; data?: ChatMessageVo[] } | undefined;
    // 后端这里是分页结构（{ rows }），个别版本直接返回数组，两种都兼容
    const rows: ChatMessageVo[] = Array.isArray(res) ? res : (res?.rows ?? res?.data ?? []);
    messages.value = rows
      .filter(item => item.role === 'user' || item.role === 'assistant')
      .map(item => ({
        id: nextId(`hist-${item.id ?? ''}`),
        role: item.role === 'user' ? 'user' as const : 'assistant' as const,
        content: item.content || '',
      }));
    await nextTick();
    // 进页面不自动滚到底：欢迎页常驻在顶部，滚到底会让用户以为欢迎页没了。
    // 历史消息留在下方，用户往下翻即可；发消息时再滚动跟随。
  }
  catch {
    ElMessage.error('加载历史问答失败，请稍后刷新重试');
  }
}

let controller: AbortController | undefined;
let scrollFrame = 0;
let msgSeq = 0;

function nextId(prefix: string) {
  msgSeq += 1;
  return `${prefix}-${msgSeq}`;
}

function scrollToBottom() {
  if (scrollFrame)
    return;
  scrollFrame = requestAnimationFrame(() => {
    scrollFrame = 0;
    const el = scrollRef.value;
    if (el)
      el.scrollTop = el.scrollHeight;
  });
}

function friendlyError(err: unknown): string {
  if (err instanceof DOMException && err.name === 'AbortError')
    return '';
  if (err instanceof TypeError)
    return '无法连接题库服务：请确认Lumen 后端（端口 6039）已启动且加载了 真题模块。';
  const message = err instanceof Error ? err.message : '';
  // 频控（HTTP 429）：后端 body 是 {code:429,msg:"请求过于频繁，请 N 秒后再试"}
  const raw = err as any;
  if (raw?.result?.code === 429 || raw?.response?.status === 429 || /429|Too Many Requests|请求过于频繁/i.test(message)) {
    const tip = raw?.result?.msg;
    return typeof tip === 'string' && tip ? tip : '操作有点快，等十几秒再试一次。';
  }
  if (message) {
    if (/java\.net|SocketException|Connection reset|Connection closed|socket/i.test(message))
      return '模型服务连接被重置，点「重试」再发一次即可。';
    if (/timeout|timed out|超时/i.test(message))
      return '模型服务响应超时，点「重试」再发一次即可。';
    if (/未配置 exam\.chat\.api-key/.test(message))
      return '还没有配置模型 API Key：请设置环境变量 AGNES_API_KEY（或 DEEPSEEK_API_KEY）后重启后端。';
    return message;
  }
  return '请求失败，请稍后重试。';
}

/** 欢迎页入口：先下发组卷条件卡片，用户选定范围后再真正出题 */
async function startQuiz(mode: 'assessment' | 'ai') {
  if (quizLoading.value || loading.value)
    return;
  const label = mode === 'ai' ? '智能出题' : '智能测评';
  messages.value.push({ id: nextId('user'), role: 'user', content: label });
  const reply = reactive<AssistantMessage>({
    id: nextId('ai'),
    role: 'assistant',
    content: mode === 'ai'
      ? '想练哪一科？选定学科和范围，我按你的条件从真题库里出一套题。'
      : '请问你想做哪一学科的智能测评？选定学科和范围，我按你的条件组一套真题卷。',
    quizMode: mode,
    quizSetup: true,
    loading: false,
  });
  messages.value.push(reply);
  scrollToBottom();

  // 学科与年份走接口拿，拿不到就退回完整清单，不让用户卡在空列表
  try {
    const [options, availability] = await Promise.all([
      getExamQuizOptions(),
      getExamQuizAvailability().catch(() => null),
    ]);
    reply.quizOptions = options;
    reply.quizAvailability = availability;
  }
  catch {
    reply.quizOptions = {
      subjects: ['语文', '数学', '英语', '物理', '化学', '生物', '历史', '地理', '政治'],
      years: [2026, 2025, 2024, 2023, 2022, 2021, 2020, 2019, 2018, 2017],
    };
  }
  scrollToBottom();
}

/** 用户确认条件后组卷 */
async function runQuiz(
  item: AssistantMessage,
  criteria: { subject: string; year: number | null; count: number },
) {
  if (quizLoading.value)
    return;
  quizLoading.value = true;
  item.quizSetup = false;
  item.quizCriteria = criteria;
  item.loading = true;
  item.error = undefined;
  const label = item.quizMode === 'ai' ? '智能出题' : '智能测评';
  scrollToBottom();

  const platformSessionPromise = ensurePlatformSession(label);
  try {
    const result = await generateExamQuiz({
      mode: item.quizMode,
      count: criteria.count,
      subject: criteria.subject,
      year: criteria.year ?? undefined,
      types: 'all',
    });
    if (result.error)
      throw new Error(result.error);
    if (!result.questions?.length)
      throw new Error(`${criteria.subject}${criteria.year ? ` ${criteria.year} 年` : ''}没有可用的题目，换个学科或年份再试。`);
    item.quizPaper = result;
    if (result.notice)
      item.content = result.notice;
  }
  catch (err) {
    // friendlyError 返回空串代表「已提示过、不必再弹」（如用户主动中止）
    const friendly = friendlyError(err);
    item.error = friendly || undefined;
    if (friendly)
      ElMessage.error(friendly);
  }
  finally {
    item.loading = false;
    quizLoading.value = false;
    scrollToBottom();
    const platformSession = await platformSessionPromise.catch(() => undefined);
    await persistExamTurn(platformSession, label, item);
  }
}

/** 在已下发的答题卡片上「换一套题」，只替换当前卡片的题目 */
async function regenerateQuiz(reply: AssistantMessage) {
  if (!reply.quizMode || quizLoading.value)
    return;
  quizLoading.value = true;
  try {
    const criteria = reply.quizCriteria;
    const result = await generateExamQuiz({
      mode: reply.quizMode,
      count: criteria?.count ?? 10,
      subject: criteria?.subject,
      year: criteria?.year ?? undefined,
      seed: Date.now(),
      types: 'all',
    });
    if (result.error)
      throw new Error(result.error);
    if (!result.questions?.length)
      throw new Error('当前真题库暂无符合条件的题目，请稍后重试。');
    reply.quizPaper = result;
    reply.content = result.notice || '';
    reply.error = undefined;
    scrollToBottom();
  }
  catch (err) {
    const friendly = friendlyError(err);
    reply.error = friendly || undefined;
    if (friendly)
      ElMessage.error(friendly);
  }
  finally {
    quizLoading.value = false;
  }
}

async function send(text?: string, options: { skipUserEcho?: boolean } = {}) {
  const question = (text ?? input.value).trim();
  if (!question || loading.value || quizLoading.value)
    return;

  input.value = '';
  if (!options.skipUserEcho)
    messages.value.push({ id: nextId('user'), role: 'user', content: question });
  const reply = reactive<AssistantMessage>({
    id: nextId('ai'),
    role: 'assistant',
    content: '',
    card: null,
    papers: [],
    question,
    loading: true,
  });
  messages.value.push(reply);
  loading.value = true;
  scrollToBottom();

  const platformSessionPromise = ensurePlatformSession(question);
  controller = new AbortController();
  try {
    await streamExamChat(question, examSessionId, {
      onQuestion: (card) => {
        reply.card = card;
        reply.loading = false;
        scrollToBottom();
      },
      onPaper: (papers) => {
        reply.papers = papers;
        reply.loading = false;
        scrollToBottom();
      },
      onToken: (token) => {
        reply.content += token;
        reply.loading = false;
        scrollToBottom();
      },
      onError: (message) => {
        reply.error = message;
      },
    }, controller.signal);
  }
  catch (err) {
    const message = friendlyError(err);
    if (message)
      reply.error = message;
  }
  finally {
    reply.loading = false;
    loading.value = false;
    controller = undefined;
    if (!reply.content && !reply.card && !reply.papers?.length && !reply.error)
      reply.error = '没有收到返回内容，请稍后重试。';
    scrollToBottom();
    const platformSession = await platformSessionPromise.catch(() => undefined);
    await persistExamTurn(platformSession, question, reply);
  }
}

function stop() {
  controller?.abort();
}

/* ------------------------------ 错题本 ------------------------------ */

const wrongDrawer = ref(false);
const wrongLoading = ref(false);
const wrongSaving = ref(false);
const wrongFilter = ref<'all' | 'todo' | 'done'>('all');
const wrongFilters: Array<{ key: 'all' | 'todo' | 'done'; label: string }> = [
  { key: 'all', label: '全部' },
  { key: 'todo', label: '待复习' },
  { key: 'done', label: '已掌握' },
];
const wrongList = ref<ExamWrongBookEntry[]>([]);
const wrongStats = ref<ExamWrongBookStats>({ total: 0, unmastered: 0, mastered: 0, subjects: [] });
const wrongPage = reactive({ pageNum: 1, pageSize: 10, total: 0 });

function wrongMasteredParam(): 0 | 1 | undefined {
  if (wrongFilter.value === 'todo')
    return 0;
  if (wrongFilter.value === 'done')
    return 1;
  return undefined;
}

async function loadWrongStats() {
  try {
    wrongStats.value = await getWrongBookStats();
  }
  catch {
    // 统计失败不影响做题，静默处理，避免每次进页面都弹错误
  }
}

/** page 不传表示沿用当前页；reset 表示回到第 1 页（切筛选/重新打开抽屉时用） */
async function loadWrongList(reset = false, page?: number) {
  if (reset)
    wrongPage.pageNum = 1;
  else if (page)
    wrongPage.pageNum = page;
  wrongLoading.value = true;
  try {
    const res = await getWrongBookList({
      pageNum: wrongPage.pageNum,
      pageSize: wrongPage.pageSize,
      mastered: wrongMasteredParam(),
    });
    wrongList.value = res.records ?? [];
    wrongPage.total = res.total ?? 0;
  }
  catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '错题本加载失败');
  }
  finally {
    wrongLoading.value = false;
  }
}

function openWrongBook() {
  wrongDrawer.value = true;
  void loadWrongStats();
  void loadWrongList(true);
}

function switchWrongFilter(key: 'all' | 'todo' | 'done') {
  if (wrongFilter.value === key)
    return;
  wrongFilter.value = key;
  void loadWrongList(true);
}

/** 交卷回调：答错的题直接进错题本，同时刷新角标；失败只提示、不打断用户看解析 */
async function onQuizGraded(payload: { total: number; correct: number; wrong: ExamWrongBookSubmitItem[] }) {
  if (!payload.wrong.length) {
    void loadWrongStats();
    return;
  }
  if (wrongSaving.value)
    return;
  wrongSaving.value = true;
  try {
    const res = await submitWrongBook(payload.wrong);
    await loadWrongStats();
    if (wrongDrawer.value)
      await loadWrongList(true);
    ElMessage.success(
      res.added === payload.wrong.length
        ? `已收录 ${res.added} 道错题，可在右上角「错题本」复习`
        : `错题本已更新：新增 ${res.added} 道，${res.updated} 道重复答错已累加次数`,
    );
  }
  catch (err) {
    ElMessage.warning(err instanceof Error ? err.message : '错题本保存失败，不影响本次解析');
  }
  finally {
    wrongSaving.value = false;
  }
}

async function toggleWrongMastered(item: ExamWrongBookEntry) {
  try {
    const ok = await setWrongBookMastered(item.id, !item.mastered);
    if (!ok) {
      ElMessage.warning('这条错题已不存在，刷新看看');
      await loadWrongList();
      return;
    }
    item.mastered = !item.mastered;
    await loadWrongStats();
    if (wrongFilter.value !== 'all')
      await loadWrongList(true);
  }
  catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '更新失败');
  }
}

async function removeWrong(item: ExamWrongBookEntry) {
  try {
    const ok = await deleteWrongBook(item.id);
    if (!ok)
      ElMessage.warning('这条错题已不存在');
    wrongList.value = wrongList.value.filter(row => row.id !== item.id);
    wrongPage.total = Math.max(0, wrongPage.total - 1);
    await loadWrongStats();
  }
  catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '删除失败');
  }
}

/** 带着出处直接问 AI：题干太长会把检索带偏，只给「年份 + 科目 + 题号」 */
async function askWrong(item: ExamWrongBookEntry) {
  wrongDrawer.value = false;
  await send(`请讲解 ${item.year} 年北京 ${item.subject} 第 ${item.questionNo} 题的解法`);
}

/** 失败后重试：移除这条失败回答，用同一问题重新发起，避免用户再打一遍 */
async function retry(item: AssistantMessage) {
  if (!item.question || loading.value || quizLoading.value)
    return;
  const index = messages.value.findIndex(message => message.id === item.id);
  if (index >= 0)
    messages.value.splice(index, 1);
  await send(item.question, { skipUserEcho: true });
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault();
    void send();
  }
}

function resetChat() {
  stop();
  messages.value = [];
  input.value = '';
  // 新开一条会话：清掉复用的会话标记，下一句提问会自动创建一个新的历史会话
  localStorage.removeItem(sessionStorageKey.value);
  platformSessionId = undefined;
  historyLoaded = true;
  ElMessage.success('已开启新对话');
}

onMounted(async () => {
  try {
    status.value = await getExamStatus();
  }
  catch {
    status.value = null;
  }
  void loadWrongStats();
  await loadHistory();
  await nextTick();
});

onBeforeUnmount(() => {
  controller?.abort();
  if (scrollFrame)
    cancelAnimationFrame(scrollFrame);
});
</script>

<template>
  <div class="exam-assistant">
    <div class="exam-assistant__header">
      <div class="exam-assistant__title-wrap">
        <div class="exam-assistant__title">
          高考真题 AI 助手
        </div>
        <div class="exam-assistant__subtitle">
          <template v-if="status">
            已收录 {{ status.dbPapers }} 套北京高考真题 · {{ status.dbQuestions }} 道题目，答案与解析来自原卷题库
          </template>
          <template v-else>
            北京高考真题库问答：题卡、原题图、原卷 PDF 与解析
          </template>
        </div>
      </div>
      <div class="exam-assistant__header-actions">
        <el-button text size="small" @click="goReport">
          学习报告
        </el-button>
        <el-button text size="small" @click="openWrongBook">
          错题本<template v-if="wrongStats.unmastered">
            （{{ wrongStats.unmastered }}）
          </template>
        </el-button>
        <el-button text size="small" @click="resetChat">
          新对话
        </el-button>
      </div>
    </div>

    <div ref="scrollRef" class="exam-assistant__body">
      <div class="exam-assistant__welcome-slot">
        <ExamWelcomeCard @start-quiz="startQuiz" @ask="send" />
      </div>

      <div
        v-for="item in messages"
        :key="item.id"
        class="exam-msg"
        :class="item.role === 'user' ? 'is-user' : 'is-assistant'"
      >
        <div v-if="item.role === 'user'" class="exam-msg__user-bubble">
          {{ item.content }}
        </div>
        <div v-else class="exam-msg__assistant">
          <p v-if="item.quizSetup && item.content" class="exam-msg__lead">
            {{ item.content }}
          </p>
          <ExamQuizSetupCard
            v-if="item.quizSetup"
            :mode="item.quizMode || 'assessment'"
            :subjects="item.quizOptions?.subjects || []"
            :years="item.quizOptions?.years || []"
            :loading="item.loading"
            :availability="item.quizAvailability"
            @confirm="criteria => runQuiz(item, criteria)"
          />
          <div v-if="item.quizPaper" class="exam-msg__quiz-frame">
            <div class="exam-msg__quiz-toolbar">
              <span class="exam-msg__quiz-source">{{ item.quizPaper.source }}</span>
              <el-button size="small" text :loading="quizLoading" @click="regenerateQuiz(item)">
                换一套题
              </el-button>
            </div>
            <ExamQuizCard :paper="item.quizPaper" @graded="onQuizGraded" />
          </div>
          <ExamQuestionCard v-if="item.card" :card="item.card" />
          <ExamPaperCard v-if="item.papers?.length" :papers="item.papers" />
          <div v-if="item.content && !item.quizSetup" class="exam-msg__markdown">
            <XMarkdown
              :markdown="item.content"
              :code-x-render="codeXRender"
              :themes="{ light: 'github-light', dark: 'github-dark' }"
              default-theme-mode="light"
            />
          </div>
          <div v-if="item.loading" class="exam-msg__loading">
            <el-icon class="is-loading">
              <Loading />
            </el-icon>
            <span>{{ item.quizMode ? '正在从近十年真题组卷…' : '正在检索真题库…' }}</span>
          </div>
          <div v-if="item.error" class="exam-msg__error">
            <span class="exam-msg__error-text">{{ item.error }}</span>
            <el-button
              v-if="item.question"
              size="small"
              text
              type="primary"
              :disabled="loading"
              @click="retry(item)"
            >
              重试
            </el-button>
          </div>
        </div>
      </div>
    </div>

    <div class="exam-assistant__composer">
      <textarea
        v-model="input"
        class="exam-assistant__textarea"
        rows="2"
        placeholder="输入问题，例如：2026北京语文第11题；回车发送，Shift + 回车换行"
        @keydown="onKeydown"
      />
      <div class="exam-assistant__actions">
        <el-button v-if="loading" type="danger" plain @click="stop">
          停止生成
        </el-button>
        <el-button v-else type="primary" :disabled="!input.trim() || quizLoading" @click="send()">
          发送
        </el-button>
      </div>
    </div>

    <el-drawer
      v-model="wrongDrawer"
      title="我的错题本"
      size="420px"
      append-to-body
      class="exam-wrong-drawer"
    >
      <div class="exam-wrong__summary">
        共 <b>{{ wrongStats.total }}</b> 道，待复习 <b>{{ wrongStats.unmastered }}</b> 道
        <span v-if="wrongStats.subjects.length" class="exam-wrong__subjects">
          {{ wrongStats.subjects.map(item => `${item.subject} ${item.count}`).join(' · ') }}
        </span>
      </div>

      <div class="exam-wrong__filters">
        <button
          v-for="filter in wrongFilters"
          :key="filter.key"
          type="button"
          class="exam-wrong__filter"
          :class="{ 'is-active': wrongFilter === filter.key }"
          @click="switchWrongFilter(filter.key)"
        >
          {{ filter.label }}
        </button>
      </div>

      <div v-if="wrongLoading" class="exam-wrong__empty">
        正在加载…
      </div>
      <div v-else-if="!wrongList.length" class="exam-wrong__empty">
        还没有错题。做一套智能测评，交卷后答错的题会自动收进这里。
      </div>
      <div v-else class="exam-wrong__list">
        <div
          v-for="item in wrongList"
          :key="item.id"
          class="exam-wrong__item"
          :class="{ 'is-mastered': item.mastered }"
        >
          <div class="exam-wrong__item-head">
            <span class="exam-wrong__item-no">{{ item.year }} 北京 {{ item.subject }} · 第 {{ item.questionNo }} 题</span>
            <span class="exam-wrong__item-count">错 {{ item.wrongCount }} 次</span>
          </div>
          <div class="exam-wrong__stem">
            {{ item.stem }}
          </div>
          <div class="exam-wrong__answers">
            <span>我的答案：<b>{{ item.myAnswer || '未作答' }}</b></span>
            <span>正确答案：<b class="is-right">{{ item.correctAnswer || '见解析' }}</b></span>
          </div>
          <el-collapse v-if="item.explanation" class="exam-wrong__detail">
            <el-collapse-item title="看解析" :name="item.id">
              <p>{{ item.explanation }}</p>
            </el-collapse-item>
          </el-collapse>
          <div class="exam-wrong__ops">
            <el-button size="small" text type="primary" @click="askWrong(item)">
              问 AI 讲解
            </el-button>
            <el-button size="small" text @click="toggleWrongMastered(item)">
              {{ item.mastered ? '标记未掌握' : '已掌握' }}
            </el-button>
            <el-button size="small" text type="danger" @click="removeWrong(item)">
              删除
            </el-button>
          </div>
        </div>
      </div>

      <div v-if="wrongPage.total > wrongPage.pageSize" class="exam-wrong__pager">
        <el-button size="small" :disabled="wrongPage.pageNum <= 1" @click="loadWrongList(false, wrongPage.pageNum - 1)">
          上一页
        </el-button>
        <span>{{ wrongPage.pageNum }} / {{ Math.ceil(wrongPage.total / wrongPage.pageSize) }}</span>
        <el-button
          size="small"
          :disabled="wrongPage.pageNum * wrongPage.pageSize >= wrongPage.total"
          @click="loadWrongList(false, wrongPage.pageNum + 1)"
        >
          下一页
        </el-button>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped lang="scss">
.exam-assistant {
  display: flex;
  flex-direction: column;
  width: 100%;
  max-width: 900px;
  height: calc(100vh - 60px);
  margin: 0 auto;
  padding: 0 16px;
  box-sizing: border-box;
  color: #303133;
}

.exam-assistant__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 4px 10px;
  border-bottom: 1px solid #ebeef5;
}

.exam-assistant__title {
  font-size: 18px;
  font-weight: 600;
}

.exam-assistant__subtitle {
  margin-top: 2px;
  color: #909399;
  font-size: 12px;
}

.exam-assistant__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 18px 2px;
}

.exam-assistant__welcome-slot {
  display: flex;
  justify-content: flex-start;
  margin: 2px 0 22px;
}

.exam-msg {
  display: flex;
  margin-bottom: 16px;

  &.is-user {
    justify-content: flex-end;
  }

  &.is-assistant {
    justify-content: flex-start;
  }
}

.exam-msg__user-bubble {
  max-width: 78%;
  padding: 9px 14px;
  border-radius: var(--lm-radius-lg) 14px 2px 14px;
  background: #409eff;
  color: #fff;
  font-size: 14px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.exam-msg__assistant {
  width: 100%;
  max-width: 100%;
  font-size: 14px;
  line-height: 1.75;
}

.exam-msg__lead {
  margin: 0 0 10px;
  font-size: 14px;
  line-height: 1.7;
  color: #2a2440;
}

.exam-msg__quiz-frame {
  width: 452px;
  max-width: 100%;
  padding: 5px;
  box-sizing: border-box;
  border: 4px solid transparent;
  border-image: linear-gradient(180deg, #d8b7ff 0%, #b188ff 55%, #d8b7ff 100%) 1;
  border-radius: var(--lm-radius);
  background: #f4f0ff;
  overflow: hidden;
}

.exam-msg__quiz-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 2px 6px 4px;
}

.exam-msg__quiz-source {
  flex: 1;
  overflow: hidden;
  color: #6b6390;
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.exam-msg__markdown {
  word-break: break-word;

  :deep(p) {
    margin: 6px 0;
  }
}

.exam-msg__loading {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 4px;
  color: #909399;
  font-size: 13px;
}

.exam-msg__error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-radius: 8px;
  background: #fef0f0;
  color: #c45656;
  font-size: 13px;
  line-height: 1.6;
}

.exam-msg__error-text {
  flex: 1;
}

.exam-assistant__composer {
  padding: 10px 0 18px;
  border-top: 1px solid #ebeef5;
}

.exam-assistant__textarea {
  display: block;
  width: 100%;
  min-height: 56px;
  max-height: 160px;
  padding: 10px 12px;
  box-sizing: border-box;
  border: 1px solid #dcdfe6;
  border-radius: 10px;
  outline: none;
  resize: vertical;
  font-family: inherit;
  font-size: 14px;
  line-height: 1.6;
  color: #303133;

  &:focus {
    border-color: #409eff;
  }
}

.exam-assistant__actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 8px;
}

.exam-assistant__header-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

/* ------------------------------- 错题本抽屉 ------------------------------- */
.exam-wrong__summary {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 10px;
  margin-bottom: 12px;
  color: #606266;
  font-size: 13px;

  b {
    color: #5b46c4;
    font-size: 15px;
  }
}

.exam-wrong__subjects {
  color: #a8a2c0;
  font-size: 11.5px;
}

.exam-wrong__filters {
  display: flex;
  gap: 8px;
  margin-bottom: 14px;
}

.exam-wrong__filter {
  padding: 5px 14px;
  border: 1px solid #e0d8f7;
  border-radius: 999px;
  background: #fff;
  color: #7d74a8;
  font-size: 12.5px;
  cursor: pointer;
  transition: all 130ms;

  &.is-active {
    border-color: transparent;
    background: linear-gradient(135deg, #6f5ade 0%, #9a6ce8 100%);
    color: #fff;
    box-shadow: 0 3px 10px rgba(111, 90, 222, 0.28);
  }
}

.exam-wrong__empty {
  padding: 40px 8px;
  color: #a8a2c0;
  font-size: 13px;
  line-height: 1.8;
  text-align: center;
}

.exam-wrong__list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.exam-wrong__item {
  padding: 14px;
  border: 1px solid #ece7fa;
  border-radius: var(--lm-radius);
  background: #fdfcff;
  box-shadow: 0 4px 14px rgba(96, 74, 178, 0.06);

  &.is-mastered {
    background: #f7f9f8;
    border-color: #e2ece6;
  }
}

.exam-wrong__item-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
}

.exam-wrong__item-no {
  color: #4c3f8f;
  font-size: 12.5px;
  font-weight: 700;
}

.exam-wrong__item-count {
  flex-shrink: 0;
  padding: 1px 8px;
  border-radius: 999px;
  background: #fdecec;
  color: #c94a4a;
  font-size: 11px;
  font-weight: 600;
}

.exam-wrong__stem {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 4;
  overflow: hidden;
  color: #2f2a45;
  font-size: 13px;
  line-height: 1.7;
  word-break: break-word;
}

.exam-wrong__answers {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
  margin-top: 8px;
  color: #8b83b3;
  font-size: 12px;

  b {
    color: #c94a4a;

    &.is-right {
      color: #1f8f52;
    }
  }
}

.exam-wrong__detail {
  margin-top: 6px;
  border: none;

  p {
    margin: 0;
    color: #4a4568;
    font-size: 12.5px;
    line-height: 1.8;
    white-space: pre-wrap;
    word-break: break-word;
  }
}

.exam-wrong__ops {
  display: flex;
  justify-content: flex-end;
  gap: 2px;
  margin-top: 6px;
}

.exam-wrong__pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  margin-top: 16px;
  color: #8b83b3;
  font-size: 12px;
}
</style>
