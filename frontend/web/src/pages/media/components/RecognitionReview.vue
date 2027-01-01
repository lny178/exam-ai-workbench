<script setup lang="ts">
import type { PendingReview } from '../types';
import { ref, watch } from 'vue';

const props = defineProps<{
  pending: PendingReview | null;
  error: string;
}>();
const emit = defineEmits<{
  confirm: [answer: string];
  cancel: [];
}>();

const answer = ref('');
watch(() => props.pending, (value) => {
  answer.value = value?.suggestedAnswer || '';
}, { immediate: true });
</script>

<template>
  <section class="review-panel" aria-label="人工核对">
    <div class="review-heading">
      <el-icon class="review-icon">
        <WarningFilled />
      </el-icon>
      <div>
        <h2 class="section-title">
          核对后再判分
        </h2>
        <p class="review-reason">
          {{ pending?.confirmReason || error || '未匹配到原题，请核对识别条件。' }}
        </p>
      </div>
    </div>

    <template v-if="pending">
      <div class="review-block">
        <p class="block-label">
          识别到的题干
        </p>
        <p class="block-text">
          {{ pending.recognition.stem || '（未提取到题干）' }}
        </p>
      </div>

      <div class="review-block original">
        <p class="block-label">
          匹配到的真题 · {{ pending.card.year }} 北京 {{ pending.card.subject }} 第 {{ pending.card.no }} 题
        </p>
        <p class="block-text">
          {{ pending.card.stemText }}
        </p>
        <ul v-if="pending.card.options.length" class="options-list">
          <li v-for="option in pending.card.options" :key="option.label">
            <strong>{{ option.label }}.</strong> {{ option.text }}
          </li>
        </ul>
        <p class="standard-answer">
          标准答案：<strong>{{ pending.card.answerLetter || pending.card.answer || '无客观题答案' }}</strong>
        </p>
      </div>

      <div class="review-block">
        <p class="block-label">
          确认手写作答（选择题可点击下方选项，或手动输入）
        </p>
        <div v-if="pending.card.options.length" class="option-picker" role="group" aria-label="手写作答选项">
          <button
            v-for="option in pending.card.options" :key="option.label" type="button" class="option-chip"
            :class="{ active: answer === option.label }" :aria-pressed="answer === option.label"
            @click="answer = option.label"
          >
            {{ option.label }}
          </button>
        </div>
        <el-input v-model="answer" placeholder="输入识别到的作答字母或文本" class="answer-input" />
      </div>

      <div class="review-actions">
        <el-button type="primary" :disabled="!answer.trim()" @click="emit('confirm', answer.trim())">
          确认并写入成绩
        </el-button>
        <el-button plain @click="emit('cancel')">
          取消
        </el-button>
      </div>
    </template>
    <p v-else class="review-tip">
      可在左侧修正年份、科目、题号后重新检索。
    </p>
  </section>
</template>

<style scoped lang="scss">
.review-panel { padding: var(--workspace-panel-padding); background: var(--el-bg-color); border: 1px solid var(--el-color-warning-light-5); border-radius: var(--lm-radius-lg); }
.review-heading { display: flex; gap: 12px; align-items: flex-start; margin-bottom: 16px; }
.review-icon { margin-top: 2px; font-size: 20px; color: var(--el-color-warning); }
.section-title { margin: 0; font-size: 16px; font-weight: 600; }
.review-reason { margin: 6px 0 0; font-size: 12px; line-height: 1.7; color: var(--el-text-color-secondary); }
.review-block { padding: 12px 14px; margin-bottom: 12px; background: var(--el-fill-color-lighter); border-radius: 10px; }
.review-block.original { background: var(--el-color-primary-light-9); }
.block-label { margin: 0 0 8px; font-size: 12px; font-weight: 600; color: var(--el-text-color-secondary); }
.block-text { margin: 0; font-size: 13px; line-height: 1.8; overflow-wrap: anywhere; white-space: pre-wrap; }
.options-list { padding-left: 18px; margin: 8px 0; font-size: 12px; line-height: 1.9; }
.standard-answer { margin: 8px 0 0; font-size: 12px; color: var(--el-color-primary); }
.option-picker { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.option-chip { min-width: 36px; height: 32px; font-size: 13px; font-weight: 600; cursor: pointer; background: var(--el-bg-color); border: 1px solid var(--el-border-color); border-radius: 8px; }
.option-chip.active { color: var(--el-color-primary); background: var(--el-color-primary-light-9); border-color: var(--el-color-primary); }
.answer-input { max-width: 260px; }
.review-actions { display: flex; flex-wrap: wrap; gap: 10px; margin-top: 16px; }
.review-tip { margin: 0; font-size: 12px; color: var(--el-text-color-secondary); }
</style>
