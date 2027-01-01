<!-- 高考真题题卡：主页聊天、高考真题助手、拍题判分共用 -->
<script setup lang="ts">
import type { ExamQuestionCard } from '@/api/exam/types';
import { computed } from 'vue';
import { resolveExamAssetUrl } from '@/api/exam';

const props = defineProps<{
  card: ExamQuestionCard;
}>();

const title = computed(() => {
  const label = props.card.no > 0 ? `第 ${props.card.no} 题` : '书面表达';
  return `${props.card.year} 年北京 · ${props.card.subject} · ${label}`;
});
const answerBadge = computed(() => props.card.answerLetter || '');
const answerDetail = computed(() => {
  const raw = (props.card.answer || '').trim();
  if (!raw || raw.includes('开放题：原卷未附参考答案'))
    return '';
  if (props.card.answerLetter && raw === props.card.answerLetter)
    return '';
  return raw;
});
const hasAnswer = computed(() => Boolean(answerBadge.value || answerDetail.value));
const imageUrl = computed(() => resolveExamAssetUrl(props.card.imagePageUrl));
const pdfUrl = computed(() => resolveExamAssetUrl(props.card.pdfUrl));
</script>

<template>
  <div class="exam-card">
    <div class="exam-card__head">
      <span class="exam-card__badge">真题</span>
      <span class="exam-card__title">{{ title }}</span>
      <span v-if="card.figureStatus" class="exam-card__tip">{{ card.figureStatus }}</span>
    </div>

    <details v-if="card.passage" class="exam-card__passage">
      <summary>阅读材料 / 题干背景（点击展开）</summary>
      <div class="exam-card__passage-body">
        {{ card.passage }}
      </div>
    </details>

    <div v-if="card.stemText" class="exam-card__stem">
      {{ card.stemText }}
    </div>

    <ul v-if="card.options?.length" class="exam-card__options">
      <li
        v-for="option in card.options"
        :key="option.label"
        class="exam-card__option"
        :class="{ 'is-answer': card.answerLetter === option.label }"
      >
        <span class="exam-card__label">{{ option.label }}.</span>
        <span class="exam-card__option-text">{{ option.text }}</span>
      </li>
    </ul>

    <div v-if="imageUrl" class="exam-card__figure">
      <el-image :src="imageUrl" :preview-src-list="[imageUrl]" fit="contain" lazy class="exam-card__image" />
      <div class="exam-card__figure-tip">
        原卷题图（点击放大）
      </div>
    </div>

    <div v-if="hasAnswer" class="exam-card__answer">
      <template v-if="answerBadge">
        标准答案：<strong class="exam-card__answer-letter">{{ answerBadge }}</strong>
      </template>
      <details v-if="answerDetail" class="exam-card__answer-detail">
        <summary>{{ answerBadge ? '参考答案详情' : '参考答案' }}</summary>
        <div class="exam-card__answer-body">
          {{ answerDetail }}
        </div>
      </details>
    </div>

    <div v-if="pdfUrl" class="exam-card__foot">
      <a :href="pdfUrl" target="_blank" rel="noopener">查看原卷 PDF</a>
    </div>
  </div>
</template>

<style scoped lang="scss">
.exam-card {
  width: 100%;
  box-sizing: border-box;
  margin-bottom: 10px;
  padding: 12px 14px;
  border: 1px solid #e4e7ed;
  border-radius: var(--lm-radius);
  background: #fafbfc;
  color: #303133;
  font-size: 13px;
  line-height: 1.75;
}

.exam-card__head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
}

.exam-card__badge {
  padding: 1px 8px;
  border-radius: 999px;
  background: #409eff;
  color: #fff;
  font-size: 12px;
  line-height: 1.6;
}

.exam-card__title {
  font-weight: 600;
  font-size: 13px;
}

.exam-card__tip {
  color: #909399;
  font-size: 12px;
}

.exam-card__passage {
  margin-bottom: 8px;
  padding: 6px 10px;
  border-radius: 8px;
  background: #f4f4f5;
  font-size: 12px;

  summary {
    cursor: pointer;
    color: #606266;
  }
}

.exam-card__passage-body {
  margin-top: 6px;
  max-height: 220px;
  overflow-y: auto;
  white-space: pre-wrap;
  color: #606266;
}

.exam-card__stem {
  font-weight: 500;
  white-space: pre-wrap;
  word-break: break-word;
}

.exam-card__options {
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
}

.exam-card__option {
  display: flex;
  gap: 4px;
  padding: 2px 6px;
  border-radius: 6px;

  &.is-answer {
    background: #f0f9eb;
    color: #529b2e;
    font-weight: 600;
  }
}

.exam-card__label {
  flex-shrink: 0;
  font-weight: 600;
}

.exam-card__option-text {
  white-space: pre-wrap;
  word-break: break-word;
}

.exam-card__figure {
  margin-top: 10px;
  text-align: center;
}

.exam-card__image {
  max-width: 100%;
  max-height: 360px;
  border-radius: 8px;
  border: 1px solid #ebeef5;
  background: #fff;
}

.exam-card__figure-tip {
  margin-top: 4px;
  color: #909399;
  font-size: 12px;
}

.exam-card__answer {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed #dcdfe6;
}

.exam-card__answer-letter {
  color: #67c23a;
  font-size: 15px;
}

.exam-card__answer-detail {
  margin-top: 4px;

  summary {
    cursor: pointer;
    color: #606266;
    font-size: 12px;
  }
}

.exam-card__answer-body {
  margin-top: 4px;
  max-height: 200px;
  overflow-y: auto;
  white-space: pre-wrap;
  color: #606266;
  font-size: 12px;
}

.exam-card__foot {
  margin-top: 8px;
  font-size: 12px;

  a {
    color: #409eff;
    text-decoration: none;

    &:hover {
      text-decoration: underline;
    }
  }
}
</style>
