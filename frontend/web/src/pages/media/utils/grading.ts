import type { AnswerRecord, GradeStatus, ReportSection } from '../types';
import type { ExamQuestionCard, ImageRecognition } from '@/api/exam/types';

const FULLWIDTH_OFFSET = 0xFEE0;

/** 全角转半角并提取单个选项字母；提取不到时返回规范化后的原文 */
export function normalizeAnswer(raw: string): string {
  const half = Array.from(raw || '', (ch) => {
    const code = ch.charCodeAt(0);
    return code >= 0xFF01 && code <= 0xFF5E ? String.fromCharCode(code - FULLWIDTH_OFFSET) : ch;
  }).join('').trim().toUpperCase();
  const standalone = half.match(/(?:^|[^A-Z])([A-D])(?:$|[^A-Z])/);
  if (standalone)
    return standalone[1];
  return half.replace(/[\s.、．,，:：。]+/g, '');
}

/** 从题干中提取分值，如「（5 分）」；提取失败返回 0 */
export function extractScore(stem: string): number {
  const match = (stem || '').match(/[（(][ \t]*([\d.]+)[ \t]*分[ \t]*[)）]/);
  const score = match ? Number(match[1]) : Number.NaN;
  return Number.isFinite(score) ? score : 0;
}

/** 构造与后端精确单题检索对齐的查询串 */
export function buildQuestionQuery(input: {
  year: string;
  subject: string;
  questionNo?: number | string | null;
}): string {
  const year = String(input.year || '').trim();
  const subject = String(input.subject || '').trim();
  const no = String(input.questionNo ?? '').trim();
  return [year, '北京', subject, no ? `第 ${no} 题` : ''].filter(Boolean).join(' ');
}

export interface GradeOutcome {
  status: GradeStatus;
  studentAnswer: string;
  score: number;
  fullScore: number;
  confirmReason?: string;
}

/**
 * 确定性判分：只用真题库下发的标准答案字母比对，不由大模型给分。
 * 低置信度、含公式或作答不在选项内时强制进入人工确认，杜绝静默判错分。
 */
export function gradeObjectiveQuestion(
  card: ExamQuestionCard,
  studentAnswer: string,
  recognition?: Pick<ImageRecognition, 'confidence' | 'hasFormula'>,
): GradeOutcome {
  const fullScore = extractScore(card.stemText);
  const normalized = normalizeAnswer(studentAnswer);
  const options = new Set(card.options.map(item => item.label.toUpperCase()));
  const hasStandard = Boolean(card.answerLetter && /^[A-D]$/.test(card.answerLetter));

  if (!hasStandard) {
    return {
      status: 'unsupported',
      studentAnswer: normalized,
      score: 0,
      fullScore,
      confirmReason: '此题库记录没有客观题标准答案，仅展示原题与解析，不自动给分。',
    };
  }

  if (recognition?.confidence === 'low')
    return { status: 'needs_confirm', studentAnswer: normalized, score: 0, fullScore, confirmReason: '图像识别把握较低，请核对题干与手写作答后再判分。' };
  if (recognition?.hasFormula)
    return { status: 'needs_confirm', studentAnswer: normalized, score: 0, fullScore, confirmReason: '题干含公式或图形，识别可能不完整，请核对原题后再判分。' };
  if (!/^[A-D]$/.test(normalized) || (options.size > 0 && !options.has(normalized)))
    return { status: 'needs_confirm', studentAnswer: normalized, score: 0, fullScore, confirmReason: '未识别到有效的选项字母，请手动填写或将判分结果标记为人工确认。' };

  const correct = normalized === card.answerLetter!.toUpperCase();
  return {
    status: correct ? 'correct' : 'incorrect',
    studentAnswer: normalized,
    score: correct ? fullScore : 0,
    fullScore,
  };
}

/** 由已确认的作答记录生成四块学情报告所需的结构化数据 */
export function buildReport(records: readonly AnswerRecord[]): ReportSection {
  const graded = records.filter(item => item.status === 'correct' || item.status === 'incorrect');
  const correct = graded.filter(item => item.status === 'correct');
  const score = graded.reduce((sum, item) => sum + item.score, 0);
  // 满分按全部命中题目统计（含空白卷未作答），便于判断整页试卷的分值规模
  const fullScore = records.reduce((sum, item) => sum + item.fullScore, 0);
  const mistakes = records.filter(item => item.status === 'incorrect');
  const unanswered = records.filter(item => item.status === 'unsupported' && !item.studentAnswer).length;

  const subjectMap = new Map<string, { total: number; wrong: number }>();
  for (const item of records) {
    const subject = item.card.subject || '未标注科目';
    const entry = subjectMap.get(subject) || { total: 0, wrong: 0 };
    entry.total += 1;
    if (item.status === 'incorrect')
      entry.wrong += 1;
    subjectMap.set(subject, entry);
  }
  const bySubject = Array.from(subjectMap, ([subject, stat]) => ({ subject, ...stat }))
    .sort((a, b) => b.wrong - a.wrong || b.total - a.total);

  const seen = new Set<string>();
  const suggestions: ReportSection['suggestions'] = [];
  for (const item of mistakes) {
    const key = `${item.card.year}-${item.card.subject}`;
    if (seen.has(key))
      continue;
    seen.add(key);
    suggestions.push({
      subject: item.card.subject,
      year: item.card.year,
      no: item.card.no,
      reason: `回看 ${item.card.year} 年${item.card.subject}第 ${item.card.no} 题的原题与解析`,
    });
    if (suggestions.length >= 3)
      break;
  }

  return {
    total: records.length,
    graded: graded.length,
    correct: correct.length,
    score,
    fullScore,
    rate: graded.length ? Math.round(correct.length / graded.length * 100) : 0,
    unanswered,
    mistakes,
    bySubject,
    suggestions,
  };
}
