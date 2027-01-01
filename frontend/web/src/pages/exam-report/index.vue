<!-- 我的学习报告：把判分记录聚合成正确率、科目分布和近期节奏 -->
<script setup lang="ts">
import type { ExamAnalysisResult } from '@/api/exam';
import { ElMessage } from 'element-plus';
import { onMounted, ref } from 'vue';
import { fetchMyExamAnalysis } from '@/api/exam';

const data = ref<ExamAnalysisResult | null>(null);
const loading = ref(false);
const error = ref('');
const days = ref(30);

async function load() {
  loading.value = true;
  error.value = '';
  try {
    data.value = await fetchMyExamAnalysis(days.value);
  }
  catch (err) {
    error.value = (err as Error).message || '学习报告加载失败';
    ElMessage.error(error.value);
  }
  finally {
    loading.value = false;
  }
}

/** 趋势图按当天题量做相对高度，最少 6px 保证看得见 */
function barHeight(total: number) {
  const list = data.value?.daily ?? [];
  const max = Math.max(...list.map(item => item.total), 1);
  return Math.max(6, Math.round((total / max) * 64));
}

onMounted(load);
</script>

<template>
  <div v-loading="loading" class="report-page">
    <header class="report-head">
      <div>
        <h2>我的学习报告</h2>
        <p class="sub">数据来自你每次拍题判分的结果，自动累计。</p>
      </div>
      <el-radio-group v-model="days" size="small" @change="load">
        <el-radio-button :label="7">近 7 天</el-radio-button>
        <el-radio-button :label="30">近 30 天</el-radio-button>
        <el-radio-button :label="90">近 90 天</el-radio-button>
      </el-radio-group>
    </header>

    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <template v-if="data && data.totalQuestions > 0">
      <div class="metrics">
        <div class="metric">
          <span class="label">累计答题</span>
          <strong>{{ data.totalQuestions }}</strong>
          <span class="unit">题</span>
        </div>
        <div class="metric">
          <span class="label">正确率</span>
          <strong>{{ data.accuracy }}<small>%</small></strong>
          <span class="unit">答对 {{ data.correctQuestions }} 题</span>
        </div>
        <div class="metric">
          <span class="label">得分率</span>
          <strong>{{ data.scoreRate }}<small>%</small></strong>
          <span class="unit">{{ data.totalScore }} / {{ data.fullScore }} 分</span>
        </div>
      </div>

      <section class="block">
        <h3>各科表现</h3>
        <div v-for="item in data.subjects" :key="item.subject" class="bar-row">
          <span class="bar-label">{{ item.subject }}</span>
          <el-progress
            :percentage="Number(item.accuracy)"
            :stroke-width="14"
            :format="() => `${item.accuracy}%（${item.correct}/${item.total}）`"
          />
        </div>
      </section>

      <section v-if="data.weakest" class="block">
        <h3>先补这里</h3>
        <p class="tip">
          <strong>{{ data.weakest.subject }}</strong>：{{ data.weakest.accuracy }}% 正确率，
          {{ data.weakest.total }} 题里错了 {{ data.weakest.total - data.weakest.correct }} 道，是当前最该补的一科。
        </p>
      </section>

      <section v-if="data.daily.length" class="block">
        <h3>近期节奏</h3>
        <div class="days">
          <div v-for="item in data.daily" :key="item.date" class="day">
            <div class="day-bar" :style="{ height: `${barHeight(item.total)}px` }"></div>
            <span class="day-count">{{ item.correct }}/{{ item.total }}</span>
            <span class="day-label">{{ item.date.slice(5) }}</span>
          </div>
        </div>
      </section>
    </template>

    <el-empty
      v-else-if="!loading && !error"
      description="还没有答题记录，去拍题判分做一页试卷，这里就会自动统计"
    />
  </div>
</template>

<style scoped lang="scss">
.report-page {
  max-width: 980px;
  margin: 0 auto;
  padding: 28px 24px 48px;
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.report-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;

  h2 {
    margin: 0 0 6px;
    font-size: 22px;
    font-weight: 600;
  }

  .sub {
    margin: 0;
    font-size: 13px;
    color: var(--el-text-color-secondary);
  }
}

.metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: 16px;
}

.metric {
  padding: 20px;
  border-radius: 14px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  display: flex;
  flex-direction: column;
  gap: 6px;

  .label {
    font-size: 13px;
    color: var(--el-text-color-secondary);
  }

  strong {
    font-size: 30px;
    font-weight: 650;
    line-height: 1.1;
  }

  small {
    font-size: 16px;
    margin-left: 2px;
  }

  .unit {
    font-size: 12px;
    color: var(--el-text-color-secondary);
  }
}

.block {
  padding: 20px;
  border-radius: 14px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);

  h3 {
    margin: 0 0 14px;
    font-size: 15px;
    font-weight: 600;
  }
}

.bar-row {
  display: grid;
  grid-template-columns: 68px 1fr;
  align-items: center;
  gap: 12px;
  margin-bottom: 10px;

  .bar-label {
    font-size: 13px;
    color: var(--el-text-color-regular);
  }
}

.tip {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--el-text-color-regular);
}

.days {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  overflow-x: auto;
  padding-bottom: 4px;
}

.day {
  min-width: 38px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;

  .day-bar {
    width: 22px;
    border-radius: 6px 6px 0 0;
    background: var(--el-color-primary-light-3);
  }

  .day-count {
    font-size: 11px;
    color: var(--el-text-color-secondary);
  }

  .day-label {
    font-size: 11px;
    color: var(--el-text-color-placeholder);
  }
}
</style>
