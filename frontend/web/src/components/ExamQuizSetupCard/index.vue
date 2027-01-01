<!-- 组卷条件卡片：先选学科、年份、题量再出题，避免随机出题没有针对性 -->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import type { ExamQuizAvailability } from '@/api/exam';

interface Props {
  mode: 'assessment' | 'ai';
  subjects: string[];
  years: number[];
  loading?: boolean;
  availability?: ExamQuizAvailability | null;
  initial?: { subject?: string; year?: number | null; count?: number };
}

const props = withDefaults(defineProps<Props>(), { loading: false, availability: null, initial: undefined });

const emit = defineEmits<{
  confirm: [{ subject: string; year: number | null; count: number }];
}>();

/**
 * 学科选择器只列现行单科。
 * 文综/理综 2020 年起已分科、数学文/数学理 2019 年后不再单独成卷，
 * 把它们摆出来只会在 2020—2026 上是一排 0 题，点了也出不了卷；
 * 这些卷子的题已按题号段映射进化学/物理/生物/历史/地理/政治/数学。
 */
const COMPOSITE_SUBJECTS = ['文综', '理综', '数学文', '数学理'];
const subjectOptions = computed(() => props.subjects.filter(s => !COMPOSITE_SUBJECTS.includes(s)));

const subject = ref(props.initial?.subject || subjectOptions.value[0] || '数学');
const year = ref<number | null>(props.initial?.year ?? null);
const count = ref(props.initial?.count ?? 10);

/** 一套北京卷里客观题有限（地理约 13—15 道），其余是主观题；
 *  现在客观题与主观题一起组卷，上限按两者合计算，避免用户选了 20 题却只出 15 题。 */
const maxCount = computed<number | null>(() => {
  const a = props.availability;
  if (!a)
    return null;
  const v = year.value === null
    ? (a.subjectTotalsAll?.[subject.value] ?? a.subjectTotals?.[subject.value] ?? 0)
    : (a.matrixAll?.[`${subject.value}|${year.value}`] ?? a.matrix?.[`${subject.value}|${year.value}`] ?? 0);
  return v > 0 ? v : null;
});

/** 当前范围里客观题 / 主观题各有多少，用于档位下方说明 */
const splitNow = computed<{ objective: number; subjective: number } | null>(() => {
  const a = props.availability;
  if (!a)
    return null;
  const key = `${subject.value}|${year.value}`;
  if (year.value === null)
    return {
      objective: a.objectiveTotalsAll?.[subject.value] ?? a.subjectTotals?.[subject.value] ?? 0,
      subjective: a.subjectiveTotalsAll?.[subject.value] ?? a.subjectiveTotals?.[subject.value] ?? 0,
    };
  return { objective: a.matrix?.[key] ?? 0, subjective: a.matrixSubjective?.[key] ?? 0 };
});

/** 题量选项：只列该范围真能出满的档位；上限不是整档时补一个「全部 N 题」，避免小卷选不满 */
const countOptions = computed<{ value: number; label: string }[]>(() => {
  const cap = maxCount.value;
  if (cap === null)
    return [10, 15, 20].map(n => ({ value: n, label: `${n} 题` }));
  const list = [10, 15, 20].filter(n => n <= cap).map(n => ({ value: n, label: `${n} 题` }));
  if (list.length === 0 || !list.some(o => o.value === cap))
    list.push({ value: cap, label: cap >= 10 ? `全部 ${cap} 题` : `全部 ${cap} 题` });
  return list;
});

const summary = computed(() =>
  [subject.value, year.value ? `${year.value} 年` : '全部年份', `${count.value} 题`].join(' · '),
);

/** 某年份在已选学科下的可用题量（客观 + 主观）；没有可用量数据时返回 null，表示照旧放行 */
function availOfYear(y: number): number | null {
  const a = props.availability;
  if (!a)
    return null;
  if (!a.matrix && !a.matrixAll)
    return null;
  return a.matrixAll?.[`${subject.value}|${y}`] ?? a.matrix?.[`${subject.value}|${y}`] ?? 0;
}

const availableNow = computed<number | null>(() => {
  const a = props.availability;
  if (!a)
    return null;
  if (year.value === null)
    return a.subjectTotalsAll?.[subject.value] ?? a.subjectTotals?.[subject.value] ?? 0;
  return a.matrixAll?.[`${subject.value}|${year.value}`] ?? a.matrix?.[`${subject.value}|${year.value}`] ?? 0;
});

/**
 * 只列这个学科真的有题的年份。
 * 文综/理综 2020 年起已经分科、数学文/理 2019 年后不再单独成卷，
 * 这些年份该学科本身不存在，列出来只会是一排 0 题，不显示比显示更有意义。
 */
const visibleYears = computed<number[]>(() => {
  const a = props.availability;
  if (!a)
    return props.years;
  const all = a.matrixAll ?? a.matrix;
  if (!all)
    return props.years;
  const list = props.years.filter(y => (all[`${subject.value}|${y}`] ?? 0) > 0);
  // 题库暂时取不到可用量时，不能把年份全清空，退回完整列表
  return list.length ? list : props.years;
});

function confirm() {
  emit('confirm', { subject: subject.value, year: year.value, count: count.value });
}

/** 切学科时若当前年份在该学科下没有题，自动落到最近一个有题的年份，避免停在空范围上 */
watch(subject, () => {
  if (year.value !== null && availOfYear(year.value) === 0) {
    const firstOk = props.years.find(y => (availOfYear(y) ?? 0) > 0);
    year.value = firstOk ?? null;
  }
});

/** 题量不能选超过该范围的客观题总数，否则出卷数会少于所选数；超出时降到最大可出档位 */
watch([maxCount, countOptions], () => {
  if (!countOptions.value.some(o => o.value === count.value)) {
    count.value = countOptions.value[countOptions.value.length - 1]?.value ?? count.value;
  }
}, { immediate: true });
</script>

<template>
  <div class="quiz-setup">
    <header class="quiz-setup__head">
      <div>
        <p class="quiz-setup__title">
          {{ mode === 'ai' ? '智能出题' : '智能测评' }}
        </p>
        <p class="quiz-setup__sub">
          先定范围再出题，测出来的分数才有参考价值
        </p>
      </div>
      <span class="quiz-setup__badge">条件组卷</span>
    </header>

    <section class="quiz-setup__group">
      <p class="quiz-setup__label">
        学科
      </p>
      <div class="quiz-setup__chips">
        <button
          v-for="s in subjectOptions"
          :key="s"
          type="button"
          class="chip"
          :class="{ 'is-on': subject === s }"
          @click="subject = s"
        >
          {{ s }}
        </button>
      </div>
    </section>

    <section class="quiz-setup__group">
      <p class="quiz-setup__label">
        年份
      </p>
      <div class="quiz-setup__chips">
        <button
          type="button"
          class="chip"
          :class="{ 'is-on': year === null }"
          @click="year = null"
        >
          全部
        </button>
        <button
          v-for="y in visibleYears"
          :key="y"
          type="button"
          class="chip"
          :class="{ 'is-on': year === y, 'is-empty': availOfYear(y) === 0 }"
          :disabled="availOfYear(y) === 0"
          @click="year = y"
        >
          {{ y }}
          <em v-if="availOfYear(y) !== null" class="chip__n">{{ availOfYear(y) }}</em>
        </button>
      </div>
    </section>

    <section class="quiz-setup__group">
      <p class="quiz-setup__label">
        题量
      </p>
      <div class="quiz-setup__seg">
        <button
          v-for="opt in countOptions"
          :key="opt.value"
          type="button"
          class="seg"
          :class="{ 'is-on': count === opt.value }"
          @click="count = opt.value"
        >
          {{ opt.label }}
        </button>
      </div>
    </section>

    <footer class="quiz-setup__foot">
      <p class="quiz-setup__summary">
        {{ summary }}
        <span
          v-if="availableNow !== null"
          class="quiz-setup__avail"
          :class="{ 'is-warn': availableNow === 0 }"
        >
          {{ availableNow === 0
            ? '· 该范围暂无可组卷真题'
            : `· 可选 ${availableNow} 道（客观 ${splitNow?.objective ?? 0} / 主观 ${splitNow?.subjective ?? 0}）` }}
        </span>
      </p>
      <button
        type="button"
        class="quiz-setup__go"
        :class="{ 'is-loading': loading }"
        :disabled="loading || !subjects.length || availableNow === 0"
        @click="confirm"
      >
        {{ loading ? '正在组卷…' : `开始${mode === 'ai' ? '出题' : '测评'}` }}
      </button>
    </footer>
  </div>
</template>

<style scoped>
.quiz-setup {
  width: 452px;
  max-width: 100%;
  box-sizing: border-box;
  padding: 18px 18px 16px;
  border: 1px solid #e8e0ff;
  border-radius: var(--lm-radius, 14px);
  background: #fbf9ff;
  box-shadow: 0 12px 30px -22px rgb(109 63 209 / 55%);
}

.quiz-setup__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.quiz-setup__title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.02em;
  color: #1f1a33;
}

.quiz-setup__sub {
  margin: 4px 0 0;
  font-size: 12px;
  color: #8b83a3;
}

.quiz-setup__badge {
  flex: none;
  padding: 3px 9px;
  font-size: 11px;
  color: #6d3fd1;
  background: #f0e9ff;
  border-radius: 999px;
}

.quiz-setup__group {
  margin-top: 14px;
}

.quiz-setup__label {
  margin: 0 0 7px;
  font-size: 12px;
  color: #8b83a3;
}

.quiz-setup__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip {
  min-width: 44px;
  padding: 5px 11px;
  font-size: 12.5px;
  line-height: 1.3;
  color: #4b4460;
  cursor: pointer;
  background: #fff;
  border: 1px solid #e6dfff;
  border-radius: 999px;
  transition: all 0.15s ease;
}

.chip:hover {
  color: #6d3fd1;
  border-color: #c7b4ff;
}

.chip.is-on {
  color: #fff;
  background: #6d3fd1;
  border-color: #6d3fd1;
  box-shadow: 0 4px 12px -6px rgb(109 63 209 / 80%);
}

.chip.is-empty {
  color: #b9b3c7;
  background: #faf9fc;
  border-color: #efeaf7;
  cursor: not-allowed;
}

.chip:disabled {
  cursor: not-allowed;
  text-decoration: line-through;
  text-decoration-color: #d7d0e4;
}

.chip.is-empty.is-on {
  color: #fff;
  background: #b7a9d9;
  border-color: #b7a9d9;
  box-shadow: none;
}

.chip__n {
  margin-left: 4px;
  font-size: 10px;
  font-style: normal;
  opacity: 0.65;
}

.quiz-setup__avail {
  margin-left: 4px;
  font-size: 12px;
  color: #6d3fd1;
}

.quiz-setup__avail.is-warn {
  color: #c2410c;
}

.quiz-setup__seg {
  display: inline-flex;
  padding: 3px;
  background: #f0ebff;
  border-radius: 999px;
}

.seg {
  padding: 5px 14px;
  font-size: 12.5px;
  color: #6b6383;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 999px;
  transition: all 0.15s ease;
}

.seg.is-on {
  color: #fff;
  background: #6d3fd1;
}

.quiz-setup__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed #e4dbff;
}

.quiz-setup__summary {
  margin: 0;
  font-size: 12.5px;
  color: #4b4460;
}

.quiz-setup__go {
  flex: none;
  padding: 8px 18px;
  font-size: 13px;
  font-weight: 500;
  color: #fff;
  cursor: pointer;
  background: linear-gradient(135deg, #7b4ae0, #5f2fc4);
  border: 0;
  border-radius: 10px;
  box-shadow: 0 10px 22px -14px rgb(109 63 209 / 90%);
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}

.quiz-setup__go:hover:not(:disabled) {
  transform: translateY(-1px);
  box-shadow: 0 14px 26px -14px rgb(109 63 209 / 95%);
}

.quiz-setup__go.is-loading,
.quiz-setup__go:disabled {
  cursor: default;
  opacity: 0.7;
  transform: none;
}
</style>
