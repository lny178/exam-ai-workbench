<!-- 高考真题试卷 PDF 卡片：/exam/chat 的 paper 事件渲染 -->
<script setup lang="ts">
import type { ExamPaperLink } from '@/api/exam/types';
import { computed } from 'vue';
import { resolveExamAssetUrl } from '@/api/exam';

const props = defineProps<{
  papers: ExamPaperLink[];
}>();

const items = computed(() => props.papers.map(paper => ({
  ...paper,
  previewHref: resolveExamAssetUrl(paper.previewUrl),
  downloadHref: resolveExamAssetUrl(paper.downloadUrl),
})));
</script>

<template>
  <div class="paper-card">
    <div class="paper-card__head">
      <span class="paper-card__badge">试卷</span>
      <span>已找到 {{ papers.length }} 套北京高考真题</span>
    </div>
    <div class="paper-card__list">
      <div v-for="item in items" :key="`${item.year}-${item.subject}`" class="paper-card__item">
        <span class="paper-card__name">{{ item.year }} 年北京 {{ item.subject }}卷</span>
        <span class="paper-card__actions">
          <a :href="item.previewHref" target="_blank" rel="noopener">预览</a>
          <a :href="item.downloadHref" target="_blank" rel="noopener">下载 PDF</a>
        </span>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.paper-card {
  width: 100%;
  box-sizing: border-box;
  margin-bottom: 10px;
  padding: 12px 14px;
  border: 1px solid #e4e7ed;
  border-radius: var(--lm-radius);
  background: #fafbfc;
  color: #303133;
  font-size: 13px;
}

.paper-card__head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  font-weight: 600;
}

.paper-card__badge {
  padding: 1px 8px;
  border-radius: 999px;
  background: #67c23a;
  color: #fff;
  font-size: 12px;
  line-height: 1.6;
}

.paper-card__list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.paper-card__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 6px 10px;
  border-radius: 8px;
  background: #fff;
  border: 1px solid #ebeef5;
}

.paper-card__actions {
  display: flex;
  gap: 12px;
  flex-shrink: 0;

  a {
    color: #409eff;
    text-decoration: none;

    &:hover {
      text-decoration: underline;
    }
  }
}
</style>
