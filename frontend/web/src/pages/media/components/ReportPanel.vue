<script setup lang="ts">
import type { AnswerRecord, ReportSection, WorkbenchMode } from '../types';
import type { ExamPageMatch, ExamQuestionCard, ExamStatus } from '@/api/exam/types';
import { resolveExamAssetUrl } from '@/api/exam';

const props = defineProps<{
  mode: WorkbenchMode;
  phase: 'idle' | 'recognizing' | 'matching' | 'review' | 'done' | 'error';
  card: ExamQuestionCard | null;
  analysis?: string;
  pageMatch?: ExamPageMatch | null;
  records?: readonly AnswerRecord[];
  report: ReportSection;
  examStatus: ExamStatus | null;
}>();

const emit = defineEmits<{
  openQuestion: [payload: { year: string; subject: string; no: number }];
}>();
function studentAnswerOf(no: number): string {
  const match = props.pageMatch;
  return props.records?.find(item => item.card.no === no
    && (!match || (String(item.card.year) === String(match.year) && item.card.subject === match.subject)))?.studentAnswer || '';
}
const phaseLabels: Record<string, string> = {
  idle: '等待作答',
  recognizing: '正在识别图片',
  matching: '正在匹配真题库',
  review: '待人工核对',
  done: '已完成',
  error: '处理未完成',
};
</script>

<template>
  <section class="report-panel" aria-label="判分结果与学情报告">
    <div class="report-heading">
      <div class="heading-label">
        <span class="step">02</span>
        <h2 class="section-title">
          {{ mode === 'grade' ? '判分与学情报告' : '原题与答案' }}
        </h2>
      </div>
      <el-tag :type="phase === 'done' ? 'success' : phase === 'error' ? 'danger' : phase === 'review' ? 'warning' : 'info'" size="small" effect="light">
        {{ phaseLabels[phase] }}
      </el-tag>
    </div>

    <div class="flow-steps" aria-label="处理流程">
      <span :class="{ active: phase === 'recognizing' || phase === 'matching' || phase === 'review' || phase === 'done', current: phase === 'recognizing' }">1 识别</span>
      <span :class="{ active: phase === 'matching' || phase === 'review' || phase === 'done', current: phase === 'matching' }">2 匹配原题</span>
      <span :class="{ active: phase === 'review' || phase === 'done', current: phase === 'review' }">3 核对确认</span>
      <span :class="{ active: phase === 'done', current: phase === 'done' }">4 学情报告</span>
    </div>

    <div v-if="pageMatch" class="match-block">
      <div class="match-head">
        <span class="match-badge">已匹配原卷</span>
        <strong>{{ pageMatch.year }} 年北京 {{ pageMatch.subject }} · 共 {{ pageMatch.questions.length }} 题</strong>
      </div>
      <div class="match-answers">
        <span v-for="item in pageMatch.questions" :key="item.no" class="answer-chip">
          {{ item.no }}. <strong>{{ item.answer }}</strong>
          <em v-if="studentAnswerOf(item.no)" class="chip-mine">你的 {{ studentAnswerOf(item.no) }}</em>
          <em v-else class="chip-blank">未作答</em>
        </span>
      </div>
    </div>

    <div v-if="analysis" class="analysis-block">
      <div class="analysis-head">
        <h3 class="block-title">
          {{ pageMatch ? 'AI 试卷分析与逐题解析' : '真题库检索与解析' }}
        </h3>
        <span class="analysis-hint">
          {{ phase === 'matching' && analysis ? 'AI 正在逐题分析中…' : pageMatch ? '整体分析 + 逐题解析（标准答案来自真题库）' : '按识别到的题干 / 原题出处检索' }}
        </span>
      </div>
      <div class="analysis-body">
        <XMarkdown
          :markdown="analysis"
          :themes="{ light: 'github-light', dark: 'github-dark' }"
          default-theme-mode="light"
        />
      </div>
    </div>

    <div v-if="mode !== 'grade' && card" class="card-detail">
      <p class="source-tag">
        {{ card.year }} 北京 {{ card.subject }} · 第 {{ card.no }} 题
      </p>
      <p class="stem-text">
        {{ card.stemText }}
      </p>
      <ul v-if="card.options.length" class="options-list">
        <li v-for="option in card.options" :key="option.label">
          <strong>{{ option.label }}.</strong> {{ option.text }}
        </li>
      </ul>
      <div class="answer-box">
        <span>标准答案</span>
        <strong>{{ card.answerLetter || card.answer || '暂无客观题答案' }}</strong>
      </div>
      <a v-if="card.pdfUrl" :href="resolveExamAssetUrl(card.pdfUrl)" target="_blank" rel="noopener" class="pdf-link">查看原卷 PDF</a>
    </div>

    <div v-else-if="mode === 'grade'" class="report-body">
      <div class="score-hero" :class="{ empty: !report.graded }">
        <div class="score-main">
          <span class="score-label">累计得分</span>
          <strong class="score-value">{{ report.score }}<small> / {{ report.fullScore || '—' }}</small></strong>
        </div>
        <div class="score-meta">
          <div><span>已判分</span><strong>{{ report.graded }} / {{ report.total }}</strong></div>
          <div><span>正确率</span><strong>{{ report.rate }}%</strong></div>
        </div>
        <p class="score-note">
          {{ phase === 'idle' && report.total
            ? `已累计 ${report.total} 题；翻页后点击「开始拍题判分」可累加本页结果，或点击「整份 PDF 判分」一次性处理整卷。`
            : report.unanswered
              ? `已命中 ${report.total} 题，其中 ${report.unanswered} 题未作答（不计入对错与正确率），满分仅供参考；有手写作答的题目按题库标准答案判分。`
              : report.graded ? '仅统计已确认的客观题，答案来自真题库。' : '上传作答照片或手动定位题目后，这里将生成结构化分析报告。' }}
        </p>
      </div>

      <div v-if="report.mistakes.length" class="report-block">
        <h3 class="block-title">
          错因清单 <small>{{ report.mistakes.length }} 题</small>
        </h3>
        <div v-for="item in report.mistakes" :key="item.id" class="mistake-row">
          <div class="mistake-head">
            <span class="source-tag">{{ item.card.year }} · {{ item.card.subject }} · 第 {{ item.card.no }} 题</span>
            <span class="wrong-answer">你的答案 {{ item.studentAnswer || '未识别' }} → 标准答案 {{ item.card.answerLetter || item.card.answer }}</span>
          </div>
          <p class="mistake-stem">
            {{ item.card.stemText }}
          </p>
          <button type="button" class="link-button" @click="emit('openQuestion', { year: item.card.year, subject: item.card.subject, no: item.card.no })">
            查看原题精讲
          </button>
        </div>
      </div>

      <div v-if="report.bySubject.length" class="report-block">
        <h3 class="block-title">
          失分分布 <small>按真题出处科目统计</small>
        </h3>
        <div class="distribution-list">
          <div v-for="item in report.bySubject" :key="item.subject" class="distribution-row">
            <span class="dist-name">{{ item.subject }}</span>
            <div class="dist-bar">
              <div class="dist-fill" :style="{ width: `${item.total ? Math.round(item.wrong / item.total * 100) : 0}%` }" />
            </div>
            <span class="dist-value">{{ item.wrong }} / {{ item.total }} 错</span>
          </div>
        </div>
      </div>

      <div v-if="report.suggestions.length" class="report-block">
        <h3 class="block-title">
          训练建议 <small>均附真实题号</small>
        </h3>
        <ul class="suggestion-list">
          <li v-for="item in report.suggestions" :key="`${item.year}-${item.subject}-${item.no}`">
            <span>{{ item.reason }}</span>
            <button type="button" class="link-button" @click="emit('openQuestion', { year: item.year, subject: item.subject, no: item.no })">
              去练习
            </button>
          </li>
        </ul>
      </div>
    </div>

    <div v-else-if="!analysis" class="empty-state">
      <el-icon class="empty-icon">
        <Document />
      </el-icon>
      <p class="empty-title">
        从一道真题开始
      </p>
      <p class="empty-desc">
        拍照上传作答，系统提取题干与手写作答后匹配真题库，按标准答案确定性判分并输出学情报告。
      </p>
    </div>

    <footer v-if="examStatus" class="status-footer">
      题库已加载 {{ examStatus.dbPapers }} 份试卷 · {{ examStatus.dbQuestions }} 道单题
    </footer>
  </section>
</template>

<style scoped lang="scss">
.report-panel { min-width: 0; overflow: hidden; background: var(--el-bg-color); border: 1px solid var(--el-border-color-light); border-radius: var(--lm-radius-lg); }
.report-heading { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; justify-content: space-between; padding: var(--workspace-panel-padding) var(--workspace-panel-padding) 0; }
.heading-label { display: flex; gap: 10px; align-items: center; }
.step { font: 600 11px/24px monospace; color: var(--el-color-primary); }
.section-title { margin: 0; font-size: 16px; font-weight: 600; }
.flow-steps { display: flex; flex-wrap: wrap; gap: 8px; padding: 14px var(--workspace-panel-padding); border-bottom: 1px solid var(--el-border-color-lighter); }
.flow-steps span { padding: 5px 10px; font-size: 11px; color: var(--el-text-color-placeholder); background: var(--el-fill-color-lighter); border-radius: 999px; }
.flow-steps span.active { color: var(--el-color-primary); background: var(--el-color-primary-light-9); }
.flow-steps span.current { font-weight: 600; }
.report-body, .card-detail, .empty-state { padding: var(--workspace-panel-padding); }
.analysis-block { padding: var(--workspace-panel-padding); border-bottom: 1px solid var(--el-border-color-lighter); }
.match-block { padding: var(--workspace-panel-padding) var(--workspace-panel-padding) 0; }
.match-head { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; font-size: 13px; }
.match-badge { padding: 2px 8px; font-size: 11px; font-weight: 600; color: var(--el-color-success); background: var(--el-color-success-light-9); border-radius: 999px; }
.match-answers { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 10px; }
.answer-chip { padding: 3px 9px; font-size: 12px; color: var(--el-text-color-regular); background: var(--el-fill-color-lighter); border-radius: 6px; }
.answer-chip strong { color: var(--el-color-success); }
.answer-chip em { margin-left: 6px; font-style: normal; font-size: 11px; }
.chip-mine { color: var(--el-color-primary); }
.chip-blank { color: var(--el-text-color-placeholder); }
.analysis-head { display: flex; flex-wrap: wrap; gap: 8px; align-items: baseline; margin-bottom: 10px; }
.analysis-head .block-title { margin: 0; }
.analysis-hint { font-size: 11px; color: var(--el-text-color-secondary); }
.analysis-body { max-height: 420px; overflow-y: auto; padding: 12px 14px; font-size: 13px; line-height: 1.85; background: var(--el-fill-color-lighter); border-radius: 10px; overflow-wrap: anywhere; }
.analysis-body :deep(p) { margin: 6px 0; }
.analysis-body :deep(strong) { color: var(--el-text-color-primary); }
.empty-state { display: flex; flex-direction: column; gap: 8px; align-items: center; padding: 64px 24px; text-align: center; }
.empty-icon { font-size: 36px; color: var(--el-color-primary-light-5); }
.empty-title { margin: 4px 0 0; font-size: 15px; font-weight: 600; }
.empty-desc { max-width: 340px; margin: 0; font-size: 12px; line-height: 1.8; color: var(--el-text-color-secondary); }
.score-hero { display: flex; flex-wrap: wrap; gap: 18px; align-items: center; padding: 18px 20px; margin-bottom: 18px; background: linear-gradient(135deg, var(--el-color-primary-light-9), var(--el-fill-color-lighter)); border-radius: var(--lm-radius); }
.score-hero.empty { background: var(--el-fill-color-lighter); }
.score-main { display: grid; gap: 4px; }
.score-label { font-size: 12px; color: var(--el-text-color-secondary); }
.score-value { font-size: 30px; font-weight: 700; letter-spacing: -0.03em; }
.score-value small { font-size: 14px; font-weight: 500; color: var(--el-text-color-secondary); }
.score-meta { display: flex; gap: 22px; }
.score-meta > div { display: grid; gap: 4px; font-size: 12px; }
.score-meta span { color: var(--el-text-color-secondary); }
.score-meta strong { font-size: 15px; }
.score-note { flex-basis: 100%; margin: 0; font-size: 11px; color: var(--el-text-color-secondary); }
.report-block { padding-top: 16px; margin-top: 16px; border-top: 1px solid var(--el-border-color-lighter); }
.block-title { margin: 0 0 12px; font-size: 14px; font-weight: 600; }
.block-title small { margin-left: 6px; font-size: 11px; font-weight: 400; color: var(--el-text-color-secondary); }
.mistake-row { padding: 12px 14px; margin-bottom: 10px; background: var(--el-fill-color-lighter); border-radius: 10px; }
.mistake-head { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; justify-content: space-between; }
.source-tag { margin: 0; font-size: 11px; font-weight: 600; color: var(--el-color-primary); }
.wrong-answer { font-size: 12px; color: var(--el-color-danger); }
.mistake-stem { margin: 8px 0; font-size: 12px; line-height: 1.7; overflow-wrap: anywhere; }
.link-button { padding: 0; font-size: 12px; color: var(--el-color-primary); cursor: pointer; background: none; border: 0; }
.link-button:hover { text-decoration: underline; }
.distribution-list { display: grid; gap: 10px; }
.distribution-row { display: grid; grid-template-columns: 84px 1fr 64px; gap: 10px; align-items: center; font-size: 12px; }
.dist-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.dist-bar { height: 7px; overflow: hidden; background: var(--el-fill-color); border-radius: 999px; }
.dist-fill { height: 100%; background: var(--el-color-danger); border-radius: 999px; }
.dist-value { text-align: right; color: var(--el-text-color-secondary); }
.suggestion-list { display: grid; gap: 8px; padding-left: 18px; margin: 0; font-size: 12px; line-height: 1.7; }
.suggestion-list li { display: flex; flex-wrap: wrap; gap: 8px; justify-content: space-between; }
.card-detail .source-tag { margin-bottom: 12px; }
.stem-text { margin: 0; font-size: 14px; line-height: 1.9; overflow-wrap: anywhere; white-space: pre-wrap; }
.options-list { padding-left: 18px; margin: 12px 0; font-size: 13px; line-height: 2; }
.answer-box { display: flex; gap: 12px; align-items: center; padding: 12px 14px; margin-top: 14px; background: var(--el-color-success-light-9); border-radius: 10px; font-size: 13px; }
.answer-box span { color: var(--el-text-color-secondary); }
.answer-box strong { color: var(--el-color-success); }
.pdf-link { display: inline-block; margin-top: 12px; font-size: 12px; color: var(--el-color-primary); text-decoration: none; }
.status-footer { padding: 12px var(--workspace-panel-padding); font-size: 11px; color: var(--el-text-color-placeholder); border-top: 1px solid var(--el-border-color-lighter); }
</style>
