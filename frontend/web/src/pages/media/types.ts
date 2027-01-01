import type { ExamQuestionCard, ImageRecognition } from '@/api/exam/types';

export type WorkbenchMode = 'grade' | 'explain' | 'answer';

export type GradeStatus = 'correct' | 'incorrect' | 'unsupported' | 'needs_confirm';

export interface AnswerRecord {
  id: string;
  createdAt: number;
  card: ExamQuestionCard;
  studentAnswer: string;
  status: GradeStatus;
  /** 是否经过人工确认或人工改判 */
  confirmedByUser: boolean;
  score: number;
  fullScore: number;
  /** 触发人工确认的原因，便于用户理解为何不直接给分 */
  confirmReason?: string;
}

export interface PendingReview {
  recognition: ImageRecognition;
  card: ExamQuestionCard;
  suggestedAnswer: string;
  confirmReason: string;
}

export interface ReportSection {
  total: number;
  graded: number;
  correct: number;
  score: number;
  fullScore: number;
  rate: number;
  /** 已命中原题但没有手写作答、未计入对错的题数 */
  unanswered: number;
  mistakes: AnswerRecord[];
  /** 按科目聚合的失分分布，来源是真题出处而非臆造的考点标签 */
  bySubject: Array<{ subject: string; total: number; wrong: number }>;
  suggestions: Array<{ subject: string; year: string; no: number; reason: string }>;
}
