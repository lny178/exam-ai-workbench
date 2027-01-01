<!-- 智能测评答题卡片（原生 Vue 实现）：题号导航可跳转、未答完可提交并校验、交卷后逐题对错与解析 -->
<script setup lang="ts">
import type { ExamQuizPaper, ExamWrongBookSubmitItem } from '@/api/exam';
import { explainExamQuestion } from '@/api/exam';
import { computed, ref, watch } from 'vue';

const props = defineProps<{ paper: ExamQuizPaper | null }>();

/** 交卷时把答错（含未作答）的题目整体抛出，由页面决定是否写入错题本，卡片本身不掺业务副作用 */
const emit = defineEmits<{
  graded: [payload: { total: number; correct: number; wrong: ExamWrongBookSubmitItem[] }];
}>();

const questions = computed(() => props.paper?.questions ?? []);
const total = computed(() => questions.value.length);
const title = computed(() => props.paper?.title || '北京高考真题 · 智能测评');

const currentIndex = ref(0);
/** 客观题存选项下标（number），主观题存作答文本（string），两类用同一个映射便于统一计数 */
const answers = ref<Record<string, number | string>>({});
const submitted = ref(false);
const unansweredVisible = ref(false);

const current = computed(() => questions.value[currentIndex.value] ?? null);

function isSubjective(q: { type?: string } | null | undefined): boolean {
  return q?.type === 'subjective';
}

/** 主观题写没写、客观题选没选，都算已作答 */
function hasAnswer(q: { id: string; type?: string }): boolean {
  const value = answers.value[q.id];
  if (isSubjective(q))
    return typeof value === 'string' && value.trim().length > 0;
  return typeof value === 'number';
}

const objectiveQuestions = computed(() => questions.value.filter(q => !isSubjective(q)));
const subjectiveQuestions = computed(() => questions.value.filter(q => isSubjective(q)));
const answeredCount = computed(() => questions.value.filter(q => hasAnswer(q)).length);
const unansweredNumbers = computed(() =>
  questions.value.reduce<number[]>((acc, q, index) => {
    if (!hasAnswer(q))
      acc.push(index + 1);
    return acc;
  }, []),
);
const correctCount = computed(() =>
  objectiveQuestions.value.filter(q => answers.value[q.id] === q.correctIndex).length,
);
const accuracy = computed(() =>
  objectiveQuestions.value.length
    ? Math.round((correctCount.value / objectiveQuestions.value.length) * 100)
    : 0,
);
/** 当前题的主观作答文本 */
const subjectiveDraft = computed(() => {
  const q = current.value;
  if (!q || !isSubjective(q))
    return '';
  const value = answers.value[q.id];
  return typeof value === 'string' ? value : '';
});

function updateSubjective(value: string) {
  const q = current.value;
  if (!q || submitted.value)
    return;
  answers.value = { ...answers.value, [q.id]: value };
}

// 换一套题：整份卷子重置
watch(() => props.paper, () => {
  currentIndex.value = 0;
  answers.value = {};
  submitted.value = false;
  unansweredVisible.value = false;
  aiExplanations.value = {};
});

/** 原卷没有解析的题：按需补一段 AI 讲解，逐题缓存，不重复请求 */
interface AiExplanationState {
  loading: boolean;
  text: string;
  error: string;
}

const aiExplanations = ref<Record<string, AiExplanationState>>({});
const aiState = computed<AiExplanationState>(() => {
  const id = current.value?.id ?? '';
  return aiExplanations.value[id] ?? { loading: false, text: '', error: '' };
});

async function requestAiExplain() {
  const question = current.value;
  if (!question)
    return;
  const info = question.sourceInfo;
  if (!info?.year || !info?.subject || !info?.questionNo) {
    aiExplanations.value = {
      ...aiExplanations.value,
      [question.id]: { loading: false, text: '', error: '这道题缺少出处信息，无法生成解析' },
    };
    return;
  }
  const id = question.id;
  aiExplanations.value = { ...aiExplanations.value, [id]: { loading: true, text: '', error: '' } };
  try {
    const res = await explainExamQuestion({
      year: info.year,
      subject: info.subject,
      questionNo: info.questionNo,
    });
    aiExplanations.value = {
      ...aiExplanations.value,
      [id]: res.success && res.explanation
        ? { loading: false, text: res.explanation, error: '' }
        : { loading: false, text: '', error: res.error || '生成失败，请稍后再试' },
    };
  }
  catch (error) {
    aiExplanations.value = {
      ...aiExplanations.value,
      [id]: { loading: false, text: '', error: (error as Error).message || '生成失败，请稍后再试' },
    };
  }
}

function statusOf(index: number) {
  const question = questions.value[index];
  if (!question)
    return 'blank';
  if (submitted.value) {
    if (!hasAnswer(question))
      return 'blank';
    // 主观题不自动判分，交卷后只标「已答」，不判对错
    if (isSubjective(question))
      return 'answered';
    return answers.value[question.id] === question.correctIndex ? 'right' : 'wrong';
  }
  if (index === currentIndex.value)
    return 'current';
  return hasAnswer(question) ? 'answered' : 'blank';
}

function goTo(index: number) {
  if (index < 0 || index >= total.value)
    return;
  currentIndex.value = index;
  unansweredVisible.value = false;
}

function prev() {
  goTo(currentIndex.value - 1);
}

function next() {
  goTo(currentIndex.value + 1);
}

function selectOption(optionIndex: number) {
  if (submitted.value || !current.value)
    return;
  answers.value = { ...answers.value, [current.value.id]: optionIndex };
}

function requestSubmit() {
  if (!total.value || submitted.value)
    return;
  if (unansweredNumbers.value.length) {
    unansweredVisible.value = true;
    return;
  }
  doSubmit();
}

function doSubmit() {
  unansweredVisible.value = false;
  submitted.value = true;
  currentIndex.value = 0;
  emitGraded();
}

/** 交卷结果上报：只把客观题的错题交给错题本（主观题无法自动判分，硬判会把对的记成错的） */
function emitGraded() {
  const wrong: ExamWrongBookSubmitItem[] = [];
  objectiveQuestions.value.forEach((question) => {
    const chosen = answers.value[question.id];
    if (chosen === question.correctIndex)
      return;
    wrong.push({
      questionKey: question.id,
      year: question.sourceInfo?.year,
      subject: question.sourceInfo?.subject,
      questionNo: question.sourceInfo?.questionNo,
      stem: stemOf(question.question),
      options: question.options,
      chosenIndex: typeof chosen === 'number' ? chosen : null,
      correctIndex: question.correctIndex,
      explanation: question.explanation,
    });
  });
  emit('graded', { total: objectiveQuestions.value.length, correct: correctCount.value, wrong });
}

function continueAnswering() {
  unansweredVisible.value = false;
  goTo(unansweredNumbers.value[0] ? unansweredNumbers.value[0] - 1 : 0);
}

function resetPaper() {
  answers.value = {};
  currentIndex.value = 0;
  submitted.value = false;
  unansweredVisible.value = false;
}

const OPTION_LETTERS = ['A', 'B', 'C', 'D', 'E', 'F'];

/** 原卷题干预置了「8.」这样的序号，题号已单独展示，这里去掉避免重复 */
function stemOf(text: string) {
  return (text || '').replace(/^\s*\d{1,3}\s*[.．、]\s*/, '');
}
</script>

<template>
  <div class="exam-quiz">
    <div class="exam-quiz__head">
      <span class="exam-quiz__badge">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M4 8.5A2.5 2.5 0 0 1 6.5 6H11v11.5H6.5A2.5 2.5 0 0 0 4 20V8.5Z" fill="currentColor" opacity=".85" />
          <path d="M20 8.5A2.5 2.5 0 0 0 17.5 6H13v11.5h4.5A2.5 2.5 0 0 1 20 20V8.5Z" fill="currentColor" opacity=".55" />
        </svg>
        AI 智能测评
      </span>
      <div class="exam-quiz__title">
        {{ title }}
      </div>
    </div>

    <div v-if="!total" class="exam-quiz__empty">
      这套卷子暂时没有可用题目，换一套试试。
    </div>

    <template v-else>
      <div class="exam-quiz__meta">
        <span class="exam-quiz__meta-item">总题数：<b>{{ total }}</b></span>
        <span class="exam-quiz__meta-item">已答：<b>{{ answeredCount }}</b> / {{ total }}</span>
        <span class="exam-quiz__meta-item">当前：第 <b>{{ currentIndex + 1 }}</b> 题</span>
      </div>

      <div class="exam-quiz__nav" role="tablist" aria-label="题号导航">
        <button
          v-for="(question, index) in questions"
          :key="question.id || index"
          type="button"
          class="exam-quiz__nav-item"
          :class="`is-${statusOf(index)}`"
          :aria-current="index === currentIndex ? 'true' : 'false'"
          @click="goTo(index)"
        >
          {{ index + 1 }}
        </button>
      </div>

      <div class="exam-quiz__legend">
        <span class="exam-quiz__legend-item"><i class="is-current" /> 当前</span>
        <span class="exam-quiz__legend-item"><i class="is-answered" /> 已答</span>
        <span class="exam-quiz__legend-item"><i class="is-blank" /> 未答</span>
        <span class="exam-quiz__legend-hint">点题号可直接跳到该题</span>
      </div>

      <div v-if="submitted" class="exam-quiz__result">
        <div class="exam-quiz__result-score">
          <span class="exam-quiz__result-num">{{ correctCount }}</span>
          <span class="exam-quiz__result-total">/ {{ objectiveQuestions.length }}</span>
        </div>
        <div class="exam-quiz__result-copy">
          客观题答对 <b>{{ correctCount }}</b> 题，正确率 <b>{{ accuracy }}%</b>
          <span v-if="subjectiveQuestions.length">；主观题 {{ subjectiveQuestions.length }} 道，按参考答案自查</span>
          <span v-if="unansweredNumbers.length">，其中 {{ unansweredNumbers.length }} 题未作答</span>
        </div>
        <button type="button" class="exam-quiz__result-reset" @click="resetPaper">
          重新作答
        </button>
      </div>

      <div v-if="current" class="exam-quiz__question">
        <div class="exam-quiz__question-head">
          <span class="exam-quiz__type">{{ isSubjective(current) ? '主观题' : (current.type === 'multiple' ? '多选题' : '单选题') }}</span>
          <span class="exam-quiz__number">第 {{ currentIndex + 1 }} 题</span>
          <span v-if="isSubjective(current) && current.score" class="exam-quiz__meta-item">本题 {{ current.score }} 分</span>
          <span v-if="current.sourceInfo" class="exam-quiz__source">
            {{ current.sourceInfo.year }} 年北京 {{ current.sourceInfo.subject }} · 第 {{ current.sourceInfo.questionNo }} 题
          </span>
        </div>

        <div class="exam-quiz__stem">
          {{ stemOf(current.question) }}
        </div>

        <div v-if="isSubjective(current)" class="exam-quiz__subjective">
          <textarea
            class="exam-quiz__textarea"
            :value="subjectiveDraft"
            :disabled="submitted"
            rows="6"
            placeholder="在这里写出你的解答过程或答案，交卷后可对照原卷参考答案"
            @input="updateSubjective(($event.target as HTMLTextAreaElement).value)"
          />
          <p class="exam-quiz__textarea-hint">
            主观题按原卷参考答案人工对照，不参与自动判分
          </p>
        </div>

        <div v-else class="exam-quiz__options">
          <button
            v-for="(option, optionIndex) in current.options"
            :key="optionIndex"
            type="button"
            class="exam-quiz__option"
            :class="{
              'is-selected': answers[current.id] === optionIndex && !submitted,
              'is-right': submitted && optionIndex === current.correctIndex,
              'is-wrong': submitted && answers[current.id] === optionIndex && optionIndex !== current.correctIndex,
            }"
            :disabled="submitted"
            @click="selectOption(optionIndex)"
          >
            <span class="exam-quiz__option-letter">{{ OPTION_LETTERS[optionIndex] }}</span>
            <span class="exam-quiz__option-text">{{ option }}</span>
            <span v-if="submitted && optionIndex === current.correctIndex" class="exam-quiz__option-flag">正确答案</span>
            <span v-else-if="submitted && answers[current.id] === optionIndex" class="exam-quiz__option-flag is-wrong">你的选择</span>
          </button>
        </div>

        <div v-if="submitted" class="exam-quiz__analysis">
          <template v-if="isSubjective(current)">
            <div class="exam-quiz__analysis-head">
              <span class="exam-quiz__analysis-tag is-subjective">主观题 · 参考答案</span>
              <span v-if="subjectiveDraft.trim()" class="exam-quiz__analysis-answer">
                你的作答：{{ subjectiveDraft.trim().length > 20 ? subjectiveDraft.trim().slice(0, 20) + '…' : subjectiveDraft.trim() }}
              </span>
              <span v-else class="exam-quiz__analysis-answer is-wrong">未作答</span>
            </div>
            <div v-if="current.referenceAnswer" class="exam-quiz__reference">
              <span class="exam-quiz__reference-label">原卷参考答案</span>
              {{ current.referenceAnswer }}
            </div>
            <div v-if="current.explanation" class="exam-quiz__analysis-body">
              <span class="exam-quiz__reference-label">解析</span>{{ current.explanation }}
            </div>
            <div v-else class="exam-quiz__analysis-body is-pending">
              <template v-if="aiState.text">
                <span class="exam-quiz__ai-tag">AI 解析</span>{{ aiState.text }}
              </template>
              <template v-else>
                <span>本题原卷未附解析，可对照上方参考答案自查。</span>
                <button type="button" class="exam-quiz__ai-btn" :disabled="aiState.loading" @click="requestAiExplain">
                  {{ aiState.loading ? '正在生成…' : '用 AI 讲一遍' }}
                </button>
                <span v-if="aiState.error" class="exam-quiz__ai-err">{{ aiState.error }}</span>
              </template>
            </div>
          </template>
          <template v-else>
            <div class="exam-quiz__analysis-head">
              <span
                class="exam-quiz__analysis-tag"
                :class="answers[current.id] === current.correctIndex ? 'is-right' : 'is-wrong'"
              >
                {{ answers[current.id] === undefined ? '未作答' : (answers[current.id] === current.correctIndex ? '回答正确' : '回答错误') }}
              </span>
              <span class="exam-quiz__analysis-answer">
                正确答案：{{ OPTION_LETTERS[current.correctIndex] || '见解析' }}
              </span>
            </div>
            <div v-if="current.explanation" class="exam-quiz__analysis-body">
              {{ current.explanation }}
            </div>
            <div v-else class="exam-quiz__analysis-body is-pending">
              <template v-if="aiState.text">
                <span class="exam-quiz__ai-tag">AI 解析</span>{{ aiState.text }}
              </template>
              <template v-else>
                <span>本题原卷未附逐题解析，正确答案为 {{ OPTION_LETTERS[current.correctIndex] || '见原卷' }}。</span>
                <button type="button" class="exam-quiz__ai-btn" :disabled="aiState.loading" @click="requestAiExplain">
                  {{ aiState.loading ? '正在生成…' : '用 AI 讲一遍' }}
                </button>
                <span v-if="aiState.error" class="exam-quiz__ai-err">{{ aiState.error }}</span>
              </template>
            </div>
          </template>
        </div>
      </div>

      <div class="exam-quiz__footer">
        <button type="button" class="exam-quiz__btn is-ghost" :disabled="currentIndex === 0" @click="prev">
          上一题
        </button>
        <div class="exam-quiz__footer-center">
          <span v-if="!submitted && unansweredNumbers.length" class="exam-quiz__footer-hint">
            还有 {{ unansweredNumbers.length }} 题未作答
          </span>
          <span v-else-if="!submitted" class="exam-quiz__footer-hint is-done">
            已全部作答，可以交卷了
          </span>
        </div>
        <button
          v-if="currentIndex < total - 1"
          type="button"
          class="exam-quiz__btn is-primary"
          @click="next"
        >
          下一题
        </button>
        <button
          v-else
          type="button"
          class="exam-quiz__btn is-submit"
          :disabled="submitted"
          @click="requestSubmit"
        >
          {{ submitted ? '已交卷' : '提交试卷' }}
        </button>
      </div>

      <button
        v-if="!submitted && currentIndex < total - 1"
        type="button"
        class="exam-quiz__submit-inline"
        @click="requestSubmit"
      >
        提交试卷
      </button>
    </template>

    <el-dialog
      v-model="unansweredVisible"
      title="还有题目没有作答"
      width="360px"
      append-to-body
      class="exam-quiz__dialog"
    >
      <p class="exam-quiz__dialog-text">
        还有 <b>{{ unansweredNumbers.length }}</b> 题没答，未作答的题目按 0 分计。点下面的题号可以直接回到该题补答。
      </p>
      <div class="exam-quiz__dialog-numbers">
        <button
          v-for="number in unansweredNumbers"
          :key="number"
          type="button"
          class="exam-quiz__dialog-number"
          @click="goTo(number - 1)"
        >
          {{ number }}
        </button>
      </div>
      <template #footer>
        <button type="button" class="exam-quiz__btn is-ghost" @click="continueAnswering">
          继续答题
        </button>
        <button type="button" class="exam-quiz__btn is-submit" @click="doSubmit">
          仍然提交
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.exam-quiz {
  width: 100%;
  padding: 18px 20px 16px;
  box-sizing: border-box;
  border-radius: var(--lm-radius-lg);
  background:
    radial-gradient(120% 80% at 12% 0%, rgba(255, 214, 240, 0.55) 0%, rgba(255, 214, 240, 0) 55%),
    radial-gradient(90% 70% at 92% 8%, rgba(204, 214, 255, 0.55) 0%, rgba(204, 214, 255, 0) 60%),
    linear-gradient(160deg, #f7efff 0%, #f2ecff 46%, #fff1f8 100%);
  color: #363050;
}

.exam-quiz__head {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.exam-quiz__badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  border-radius: 999px;
  background: linear-gradient(135deg, #6f5ade 0%, #9a6ce8 100%);
  box-shadow: 0 4px 12px rgba(111, 90, 222, 0.28);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.4px;

  svg {
    width: 14px;
    height: 14px;
  }
}

.exam-quiz__title {
  color: #4c3f8f;
  font-size: 15px;
  font-weight: 700;
  text-align: center;
}

.exam-quiz__empty {
  padding: 28px 0;
  color: #8b83b3;
  font-size: 13px;
  text-align: center;
}

.exam-quiz__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin-top: 12px;
  color: #6f679c;
  font-size: 12px;

  b {
    color: #5b46c4;
    font-weight: 700;
  }
}

.exam-quiz__nav {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  margin-top: 10px;
  padding: 10px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(180, 165, 230, 0.35);
}

.exam-quiz__nav-item {
  width: 30px;
  height: 30px;
  padding: 0;
  border: 1px solid #e0d8f7;
  border-radius: 8px;
  background: #fff;
  color: #7d74a8;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1;
  cursor: pointer;
  transition: transform 130ms, border-color 130ms, background 130ms, color 130ms;

  &:hover {
    transform: translateY(-1px);
    border-color: #b39bf3;
    color: #5b46c4;
  }

  &.is-answered {
    border-color: #cdbcff;
    background: #efe9ff;
    color: #5b46c4;
  }

  &.is-current {
    border-color: transparent;
    background: linear-gradient(135deg, #6f5ade 0%, #9a6ce8 100%);
    box-shadow: 0 3px 9px rgba(111, 90, 222, 0.35);
    color: #fff;
  }

  &.is-right {
    border-color: #b7e3c8;
    background: #e9f9ef;
    color: #1f8f52;
  }

  &.is-wrong {
    border-color: #f6c3c3;
    background: #fdeeee;
    color: #c94a4a;
  }
}

.exam-quiz__legend {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 12px;
  margin-top: 8px;
  color: #8b83b3;
  font-size: 11.5px;
}

.exam-quiz__legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;

  i {
    width: 9px;
    height: 9px;
    border: 1px solid #e0d8f7;
    border-radius: 3px;
    background: #fff;

    &.is-current {
      border-color: transparent;
      background: linear-gradient(135deg, #6f5ade 0%, #9a6ce8 100%);
    }

    &.is-answered {
      border-color: #cdbcff;
      background: #efe9ff;
    }
  }
}

.exam-quiz__legend-hint {
  margin-left: auto;
  color: #a49dc4;
  white-space: nowrap;
}

.exam-quiz__result {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
  padding: 10px 14px;
  border: 1px solid rgba(180, 165, 230, 0.45);
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.85);
}

.exam-quiz__result-score {
  display: flex;
  align-items: baseline;
  color: #5b46c4;
  font-weight: 700;
}

.exam-quiz__result-num {
  font-size: 26px;
  line-height: 1;
}

.exam-quiz__result-total {
  font-size: 13px;
  color: #8b83b3;
}

.exam-quiz__result-copy {
  flex: 1;
  color: #5c5580;
  font-size: 12.5px;
}

.exam-quiz__result-reset {
  flex-shrink: 0;
  padding: 5px 12px;
  border: 1px solid #cdbcff;
  border-radius: 999px;
  background: #fff;
  color: #5b46c4;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.exam-quiz__question {
  margin-top: 14px;
  padding: 14px 15px 15px;
  border-radius: var(--lm-radius);
  background: rgba(255, 255, 255, 0.9);
  box-shadow: 0 6px 18px rgba(96, 74, 178, 0.08);
}

.exam-quiz__question-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.exam-quiz__type {
  padding: 2px 8px;
  border-radius: 4px;
  background: #ffe8ef;
  color: #e8467c;
  font-size: 11px;
  font-weight: 700;
}

.exam-quiz__number {
  color: #4c3f8f;
  font-size: 12.5px;
  font-weight: 700;
}

.exam-quiz__source {
  color: #9c95bd;
  font-size: 11.5px;
}

.exam-quiz__stem {
  margin-bottom: 14px;
  color: #2f2a45;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
}

.exam-quiz__options {
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.exam-quiz__option {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  padding: 10px 12px;
  box-sizing: border-box;
  border: 1px solid #e9e3f8;
  border-radius: 10px;
  background: #fff;
  color: #3f3a5c;
  font-size: 13px;
  line-height: 1.6;
  text-align: left;
  cursor: pointer;
  transition: border-color 130ms, background 130ms, box-shadow 130ms;

  &:hover:not(:disabled) {
    border-color: #b39bf3;
    box-shadow: 0 4px 12px rgba(111, 90, 222, 0.12);
  }

  &:disabled {
    cursor: default;
  }

  &.is-selected {
    border-color: #8f74e8;
    background: #f4efff;
  }

  &.is-right {
    border-color: #7fd3a2;
    background: #eefaf3;
  }

  &.is-wrong {
    border-color: #f0a9a9;
    background: #fdf0f0;
  }
}

.exam-quiz__option-letter {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  flex-shrink: 0;
  border: 1px solid #ded6f6;
  border-radius: 50%;
  background: #f7f4ff;
  color: #6b5fbd;
  font-size: 12px;
  font-weight: 700;
}

.exam-quiz__option.is-selected .exam-quiz__option-letter {
  border-color: transparent;
  background: linear-gradient(135deg, #6f5ade 0%, #9a6ce8 100%);
  color: #fff;
}

.exam-quiz__option.is-right .exam-quiz__option-letter {
  border-color: transparent;
  background: #35b06d;
  color: #fff;
}

.exam-quiz__option.is-wrong .exam-quiz__option-letter {
  border-color: transparent;
  background: #e06060;
  color: #fff;
}

.exam-quiz__option-text {
  flex: 1;
  word-break: break-word;
}

.exam-quiz__option-flag {
  flex-shrink: 0;
  color: #35a86a;
  font-size: 11px;
  font-weight: 600;

  &.is-wrong {
    color: #d15656;
  }
}

.exam-quiz__analysis {
  margin-top: 14px;
  padding: 12px;
  border-radius: 10px;
  background: #faf8ff;
  border: 1px dashed #d8cdf6;
}

.exam-quiz__analysis-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}

.exam-quiz__analysis-tag {
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 700;

  &.is-right {
    background: #e6f8ee;
    color: #1f8f52;
  }

  &.is-wrong {
    background: #fdecec;
    color: #c94a4a;
  }
}

.exam-quiz__analysis-answer {
  color: #5c5580;
  font-size: 12px;
  font-weight: 600;
}

.exam-quiz__analysis-body {
  color: #4a4568;
  font-size: 12.5px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}

.exam-quiz__subjective {
  margin-top: 12px;
}

.exam-quiz__textarea {
  width: 100%;
  box-sizing: border-box;
  min-height: 118px;
  padding: 11px 13px;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.75;
  color: #1f1b33;
  background: #fdfcff;
  border: 1px solid #ddd4f4;
  border-radius: 10px;
  resize: vertical;
  outline: none;
  transition: border-color 0.2s;

  &:focus {
    border-color: #a98bea;
    box-shadow: 0 0 0 3px rgb(109 63 209 / 8%);
  }

  &:disabled {
    color: #6a6482;
    background: #f7f5fc;
    cursor: not-allowed;
  }
}

.exam-quiz__textarea-hint {
  margin: 7px 0 0;
  font-size: 11.5px;
  color: #9a93ae;
}

.exam-quiz__analysis-tag.is-subjective {
  background: #f1ecff;
  color: #6d3fd1;
}

.exam-quiz__reference {
  margin-top: 4px;
  padding: 10px 12px;
  font-size: 12.5px;
  line-height: 1.8;
  color: #2f7d51;
  background: #f2fbf6;
  border: 1px solid #d7f0e2;
  border-radius: 9px;
  white-space: pre-wrap;
  word-break: break-word;
}

.exam-quiz__reference-label {
  display: inline-block;
  margin-right: 6px;
  padding: 0 6px;
  font-size: 10.5px;
  line-height: 16px;
  color: #1f8f52;
  background: #e2f6ea;
  border-radius: 4px;
}

.exam-quiz__analysis-body.is-pending {
  color: #8b84a0;
}

.exam-quiz__ai-tag {
  display: inline-block;
  margin-right: 6px;
  padding: 0 6px;
  font-size: 10.5px;
  line-height: 16px;
  color: #6d3fd1;
  background: #f3edff;
  border-radius: 4px;
  vertical-align: 1px;
}

.exam-quiz__ai-btn {
  margin-left: 8px;
  padding: 1px 8px;
  font-size: 11.5px;
  color: #6d3fd1;
  cursor: pointer;
  background: #fff;
  border: 1px solid #d9cbf7;
  border-radius: 10px;
}

.exam-quiz__ai-btn:disabled {
  color: #a79bc4;
  cursor: default;
  border-color: #e7def8;
}

.exam-quiz__ai-err {
  margin-left: 8px;
  color: #d05a5a;
  font-size: 11.5px;
}

.exam-quiz__footer {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 16px;
}

.exam-quiz__footer-center {
  flex: 1;
  text-align: center;
}

.exam-quiz__footer-hint {
  color: #9a92bd;
  font-size: 11.5px;

  &.is-done {
    color: #35a86a;
  }
}

.exam-quiz__btn {
  padding: 8px 16px;
  border-radius: 9px;
  border: 1px solid transparent;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.4;
  cursor: pointer;
  transition: filter 130ms, opacity 130ms;

  &:hover:not(:disabled) {
    filter: brightness(1.05);
  }

  &:disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }

  &.is-ghost {
    border-color: #ded6f6;
    background: #fff;
    color: #6b5fbd;
  }

  &.is-primary {
    background: linear-gradient(135deg, #6f5ade 0%, #9a6ce8 100%);
    color: #fff;
    box-shadow: 0 4px 12px rgba(111, 90, 222, 0.28);
  }

  &.is-submit {
    background: linear-gradient(135deg, #4b3fb0 0%, #7a4fd6 100%);
    color: #fff;
    box-shadow: 0 4px 12px rgba(75, 63, 176, 0.3);
  }
}

.exam-quiz__submit-inline {
  display: block;
  width: 100%;
  margin-top: 9px;
  padding: 8px 0;
  border: 1px dashed #cfc2f2;
  border-radius: 9px;
  background: rgba(255, 255, 255, 0.72);
  color: #5b46c4;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;

  &:hover {
    border-color: #a78bf0;
    background: #fff;
  }
}

.exam-quiz__dialog-text {
  margin: 0 0 12px;
  color: #5c5580;
  font-size: 13px;
  line-height: 1.7;

  b {
    color: #5b46c4;
  }
}

.exam-quiz__dialog-numbers {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 4px;
}

.exam-quiz__dialog-number {
  width: 32px;
  height: 32px;
  padding: 0;
  border: 1px solid #f0c4c4;
  border-radius: 8px;
  background: #fdf2f2;
  color: #c94a4a;
  font-size: 13px;
  font-weight: 700;
  cursor: pointer;

  &:hover {
    border-color: #e08c8c;
    background: #fdeaea;
  }
}
</style>
