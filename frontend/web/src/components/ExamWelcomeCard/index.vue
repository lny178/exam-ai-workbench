<script setup lang="ts">
/** 高考真题 AI 助手欢迎页卡片：按公司欢迎页样式（紫色渐变描边 + 顶部横幅 + 双功能入口 + 推荐问题） */
import { onBeforeUnmount, onMounted, ref } from 'vue';

const emit = defineEmits<{
  (e: 'startQuiz', mode: 'assessment' | 'ai'): void;
  (e: 'ask', question: string): void;
}>();

/** 推荐问题池：面向「能力」而非单道题号，覆盖查真题、看解析、出题练、备考方法四类 */
const QUESTION_POOL = [
  '北京卷近十年都考过哪些作文题？',
  '帮我梳理北京卷数学的高频考点',
  '北京卷英语作文一般怎么写才能拿高分？',
  '给我出一套北京卷语文基础题练手',
  '北京卷理综选择题怎么提分？',
  '古诗鉴赏题有没有通用的答题思路？',
  '文言文阅读看不懂，有什么方法？',
  '北京卷数学压轴题常考哪几类模型？',
  '有哪些年份的北京高考原卷可以下载？',
  '圆锥曲线的题一般怎么入手？',
  '英语完形填空老丢分，怎么练？',
  '帮我按知识点整理一份北京卷错题清单',
  '北京卷和新课标卷的命题风格有什么不同？',
  '作文审题立意容易跑偏，怎么避免？',
  '物理实验题怎么快速找到考点？',
  '化学工艺流程题的解题步骤是什么？',
  '生物选择题里的易错概念有哪些？',
  '历史材料题怎么概括才能踩点得分？',
  '政治主观题答题模板能整理一下吗？',
  '地理综合题的区位分析怎么答？',
  '最后一个月复习，怎么安排北京卷真题？',
  '一模二模和高考真题，先刷哪个？',
  '怎么用真题做限时训练？',
  '考场上时间不够，各科怎么分配？',
];

const FAQ_SIZE = 5;

/** 随机抽题：Fisher-Yates 洗牌后取前 N 条，保证同屏不重复 */
function pickQuestions(): string[] {
  const pool = [...QUESTION_POOL];
  for (let i = pool.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [pool[i], pool[j]] = [pool[j], pool[i]];
  }
  return pool.slice(0, FAQ_SIZE);
}

// 每次进入页面（组件挂载）都重新抽一批，换一换也重新抽
const faqList = ref(pickQuestions());
function rotateFaq() {
  faqList.value = pickQuestions();
}

// 停在卡片上阅读时不打扰，离开后每 30 秒自动轮换一批
const hovering = ref(false);
let rotateTimer: ReturnType<typeof setInterval> | undefined;

onMounted(() => {
  rotateTimer = setInterval(() => {
    if (!hovering.value)
      rotateFaq();
  }, 30_000);
});

onBeforeUnmount(() => {
  if (rotateTimer)
    clearInterval(rotateTimer);
  rotateTimer = undefined;
});
</script>

<template>
  <div class="exam-welcome-card" @mouseenter="hovering = true" @mouseleave="hovering = false">
    <div class="exam-welcome-card__banner">
      <svg class="exam-welcome-card__art" viewBox="0 0 96 96" aria-hidden="true">
        <defs>
          <linearGradient id="ewc-book" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stop-color="#ffe07d" />
            <stop offset="100%" stop-color="#ff9d6c" />
          </linearGradient>
          <linearGradient id="ewc-pen" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stop-color="#8cf2ff" />
            <stop offset="100%" stop-color="#6b8cff" />
          </linearGradient>
        </defs>
        <circle cx="48" cy="48" r="42" fill="rgba(255,255,255,.14)" />
        <circle cx="48" cy="48" r="32" fill="rgba(255,255,255,.1)" />
        <path d="M20 64 L44 56 L44 76 L20 82 Z" fill="url(#ewc-book)" />
        <path d="M76 64 L52 56 L52 76 L76 82 Z" fill="#ffd1a9" />
        <path d="M44 56 L52 56 L52 76 L44 76 Z" fill="#fff" opacity=".85" />
        <path d="M64 20 L70 26 L48 48 L42 48 L42 42 Z" fill="url(#ewc-pen)" />
        <path d="M42 48 L48 48 L42 54 Z" fill="#fff" />
        <circle cx="26" cy="28" r="3" fill="#ffd86b" />
        <circle cx="76" cy="38" r="2.5" fill="#9af0ff" />
        <path d="M32 18 L34 23 L39 25 L34 27 L32 32 L30 27 L25 25 L30 23 Z" fill="#fff" opacity=".9" />
        <path d="M74 14 L75.5 18 L79.5 19.5 L75.5 21 L74 25 L72.5 21 L68.5 19.5 L72.5 18 Z" fill="#ffe58f" />
      </svg>
      <div class="exam-welcome-card__banner-text">
        高考真题 AI 助手，汇聚 2017—2026 北京高考原卷、逐题解析与智能测评，助你精准备考。
      </div>
    </div>

    <div class="exam-welcome-card__body">
      <div class="exam-welcome-card__section-label">
        快看看！这些宝藏能力我只告诉你：
      </div>

      <div class="exam-welcome-card__features">
        <button type="button" class="exam-welcome-card__feature is-assessment" @click="emit('startQuiz', 'assessment')">
          <span class="exam-welcome-card__feature-copy">
            <span class="exam-welcome-card__feature-name">智能测评</span>
            <span class="exam-welcome-card__feature-link">立即查看</span>
          </span>
          <svg class="exam-welcome-card__feature-icon" viewBox="0 0 48 48" aria-hidden="true">
            <rect x="8" y="6" width="32" height="36" rx="5" fill="#bfece8" />
            <rect x="13" y="13" width="22" height="3" rx="1.5" fill="#72c8be" />
            <rect x="13" y="20" width="16" height="3" rx="1.5" fill="#9adbd2" />
            <rect x="13" y="27" width="20" height="3" rx="1.5" fill="#9adbd2" />
            <circle cx="31" cy="34" r="6" fill="#5abdb2" />
            <path d="M28 34 L30 36 L34 31" fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
        </button>

        <button type="button" class="exam-welcome-card__feature is-ai" @click="emit('startQuiz', 'ai')">
          <span class="exam-welcome-card__feature-copy">
            <span class="exam-welcome-card__feature-name">智能出题</span>
            <span class="exam-welcome-card__feature-link">立即查看</span>
          </span>
          <svg class="exam-welcome-card__feature-icon" viewBox="0 0 48 48" aria-hidden="true">
            <rect x="9" y="7" width="30" height="34" rx="5" fill="#ffe6bb" />
            <path d="M24 13 L26.5 19.5 L33 22 L26.5 24.5 L24 31 L21.5 24.5 L15 22 L21.5 19.5 Z" fill="#e8a54c" />
            <circle cx="32" cy="33" r="2.5" fill="#f2c179" />
            <circle cx="16" cy="32" r="2" fill="#f2c179" />
          </svg>
        </button>
      </div>

      <div class="exam-welcome-card__section-label is-with-action">
        <span>快瞧！我还有这些能力帮你提升！</span>
        <button type="button" class="exam-welcome-card__refresh" @click="rotateFaq">
          换一换
        </button>
      </div>

      <div class="exam-welcome-card__faq-list">
        <button
          v-for="item in faqList"
          :key="item"
          type="button"
          class="exam-welcome-card__faq-item"
          @click="emit('ask', item)"
        >
          <span class="exam-welcome-card__faq-dot" aria-hidden="true">·</span>
          <span class="exam-welcome-card__faq-text">{{ item }}</span>
          <span class="exam-welcome-card__faq-arrow" aria-hidden="true">→</span>
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.exam-welcome-card {
  width: 440px;
  max-width: 100%;
  padding: 5px;
  box-sizing: border-box;
  border: 4px solid transparent;
  border-image: linear-gradient(180deg, #d8b7ff 0%, #b188ff 55%, #d8b7ff 100%) 1;
  border-radius: var(--lm-radius);
  background: linear-gradient(135deg, #f0e8ff 0%, #e6e9ff 100%);
  box-shadow: 0 6px 20px rgba(126, 91, 224, 0.12);
  overflow: hidden;
  color: #2b2b3c;
}

.exam-welcome-card__banner {
  position: relative;
  display: flex;
  align-items: center;
  gap: 12px;
  height: 100px;
  padding: 12px 16px 28px;
  box-sizing: border-box;
  background: linear-gradient(120deg, #5b4bd6 0%, #8c6be8 45%, #cf7bc4 100%);
  overflow: hidden;
}

.exam-welcome-card__art {
  width: 66px;
  height: 66px;
  flex-shrink: 0;
}

.exam-welcome-card__banner-text {
  color: #fff;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.75;
  letter-spacing: 0.2px;
}

.exam-welcome-card__body {
  margin: -10px 6px 6px;
  padding: 22px 14px 14px;
  background: #fff;
  border-radius: 10px;
  box-shadow: 0 -2px 10px rgba(80, 60, 160, 0.08);
}

.exam-welcome-card__section-label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
  font-size: 12.5px;
  font-weight: 700;
  line-height: 1.6;
  color: #2b2b3c;

  &.is-with-action {
    margin-top: 20px;
    margin-bottom: 10px;
  }
}

.exam-welcome-card__refresh {
  padding: 0;
  border: none;
  background: transparent;
  color: #2f6bff;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;

  &:hover {
    text-decoration: underline;
  }
}

.exam-welcome-card__features {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.exam-welcome-card__feature {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 96px;
  padding: 12px 12px 12px 16px;
  box-sizing: border-box;
  border: 1px solid transparent;
  border-radius: 9px;
  text-align: left;
  cursor: pointer;
  transition: transform 150ms, box-shadow 150ms, border-color 150ms;

  &.is-assessment {
    background: #eafaf7;
    border-color: #d4f0ec;
  }

  &.is-ai {
    background: #fff8ec;
    border-color: #f7e8cd;
  }

  &:hover {
    transform: translateY(-2px);
    border-color: #b188ff;
    box-shadow: 0 6px 16px rgba(122, 92, 231, 0.14);
  }
}

.exam-welcome-card__feature-copy {
  display: flex;
  flex-direction: column;
  gap: 22px;
}

.exam-welcome-card__feature-name {
  font-size: 13px;
  font-weight: 700;
  color: #2b2b3c;
}

.exam-welcome-card__feature-link {
  font-size: 13px;
  font-weight: 700;
  color: #2f6bff;
}

.exam-welcome-card__feature-icon {
  width: 40px;
  height: 40px;
  flex-shrink: 0;
  opacity: 0.92;
}

.exam-welcome-card__faq-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.exam-welcome-card__faq-item {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 40px;
  padding: 0 12px;
  box-sizing: border-box;
  border: 1px solid transparent;
  border-radius: 6px;
  background: #f8f9ff;
  color: #3b3f5c;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
  transition: background 150ms, border-color 150ms;

  &:nth-child(2n) {
    background: #fffaf5;
  }

  &:hover {
    background: #eef1ff;
    border-color: #d9d2ff;
  }
}

.exam-welcome-card__faq-dot {
  color: #b6b9cf;
  font-size: 16px;
  line-height: 1;
}

.exam-welcome-card__faq-text {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.exam-welcome-card__faq-arrow {
  color: #3b74ff;
  font-size: 15px;
  font-weight: 700;
}
</style>
