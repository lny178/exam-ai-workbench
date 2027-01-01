/** 后端单选/客观题题卡（与 com.lumen.exam.service.QuestionCard 字段一致） */
export interface ExamQuestionCard {
  source: string;
  year: string;
  subject: string;
  no: number;
  passage?: string;
  stemText: string;
  options: readonly { readonly label: string; readonly text: string }[];
  answer: string;
  answerLetter: string | null;
  imagePageUrl?: string;
  pdfUrl?: string;
  figureStatus?: string;
}

export interface ExamStatus {
  knowledgeIndex: Record<string, unknown>;
  dbPapers: number;
  dbQuestions: number;
  model: string;
}

export interface ExamAskResult {
  card: ExamQuestionCard | null;
  text: string;
  paperLinks: ExamPaperLink[];
}

/** 后端 paper 事件下发的试卷 PDF 卡片（与 PaperFileService.PaperLink 一致） */
export interface ExamPaperLink {
  year: number;
  subject: string;
  fileName: string;
  previewUrl: string;
  downloadUrl: string;
}

/** /exam/chat 流式事件回调：题卡/试卷卡先到，解析 token 随后流式追加 */
export interface ExamStreamHandlers {
  onQuestion?: (card: ExamQuestionCard) => void;
  onPaper?: (papers: ExamPaperLink[]) => void;
  onToken?: (text: string) => void;
  onDone?: () => void;
  onError?: (message: string) => void;
}

/** 整页/整组题目解析：后端定位到的原卷题组与每题完整题卡（供确定性判分） */
export interface ExamPageAnswerItem {
  no: number;
  answer: string;
  answerLetter: string | null;
  stemText?: string;
  options?: readonly { readonly label: string; readonly text: string }[];
  fullScore?: number;
  source?: string;
}

export interface ExamPageMatch {
  year: number;
  subject: string;
  questions: readonly ExamPageAnswerItem[];
}

export interface ExamPageSolveHandlers {
  onMatch?: (match: ExamPageMatch) => void;
  onToken?: (text: string) => void;
  onDone?: () => void;
  onError?: (message: string) => void;
}

/** 视觉模型从作答照片中结构化提取的结果 */
export interface ImageRecognition {
  year: string;
  subject: string;
  questionNo: number | null;
  /** 整页扫描时页面上出现过的所有题号（单题时为空数组） */
  questionNos?: readonly number[];
  /** 题区名称，如 完形填空 / 阅读理解 / 书面表达 */
  pageLabel?: string;
  stem: string;
  studentAnswer: string;
  /** 整页扫描时逐题识别到的手写作答，如 [{no:1, answer:"C"}] */
  studentAnswers?: readonly { readonly no: number; readonly answer: string }[];
  /** 题干是否含公式/图形等无法可靠识别的内容 */
  hasFormula: boolean;
  /** 模型自评或规则判定的置信度：low / medium / high */
  confidence: 'low' | 'medium' | 'high';
  rawText: string;
}
