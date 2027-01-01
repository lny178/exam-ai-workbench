<!-- 学情分析：全站答题概览，看考生整体正确率、科目分布和答题趋势 -->
<script lang="ts" setup>
import { useAccessStore } from '@vben/stores';

import { onMounted, ref } from 'vue';

interface AnalysisBucket {
  total: number;
  correct: number;
  accuracy: number;
  ownerCount?: number;
}

interface AnalysisSubject extends AnalysisBucket {
  subject: string;
}

interface AnalysisDaily extends AnalysisBucket {
  date: string;
}

interface AnalysisResult {
  totalQuestions: number;
  correctQuestions: number;
  accuracy: number;
  totalScore: number;
  fullScore: number;
  scoreRate: number;
  ownerCount?: number;
  subjects: AnalysisSubject[];
  years: { year: number; total: number; correct: number; accuracy: number }[];
  daily: AnalysisDaily[];
  weakest: AnalysisSubject | null;
}

const accessStore = useAccessStore();
const data = ref<AnalysisResult | null>(null);
const loading = ref(false);
const error = ref('');
const days = ref(30);

// 后端接口返回裸 JSON（没有平台的 code/msg 包装），所以直接用 fetch，
// 不走 requestClient 的解包逻辑，免得把正常响应判成异常
const apiBase = import.meta.env.VITE_GLOB_API_URL || '';

async function load() {
  loading.value = true;
  error.value = '';
  try {
    const response = await fetch(`${apiBase}/exam/analysis/overview?days=${days.value}`, {
      headers: accessStore.accessToken
        ? { authorization: `Bearer ${accessStore.accessToken}` }
        : {},
    });
    if (!response.ok)
      throw new Error(`HTTP ${response.status}`);
    data.value = await response.json() as AnalysisResult;
  }
  catch (err) {
    error.value = (err as Error).message || '学情数据加载失败';
  }
  finally {
    loading.value = false;
  }
}

onMounted(load);
</script>

<template>
  <div class="p-5">
    <div class="mb-4 flex items-center justify-between">
      <div>
        <h2 class="m-0 text-xl font-semibold">
          学情分析
        </h2>
        <p class="m-0 mt-1 text-sm text-gray-500">
          数据来自考生每次拍题判分的记录，按科目和日期聚合。
        </p>
      </div>
      <a-radio-group v-model:value="days" size="small" @change="load">
        <a-radio-button :value="7">
          近 7 天
        </a-radio-button>
        <a-radio-button :value="30">
          近 30 天
        </a-radio-button>
        <a-radio-button :value="90">
          近 90 天
        </a-radio-button>
      </a-radio-group>
    </div>

    <a-alert v-if="error" :message="error" type="error" show-icon class="mb-4" />

    <a-spin :spinning="loading">
      <template v-if="data && data.totalQuestions > 0">
        <div class="mb-4 grid grid-cols-1 gap-4 md:grid-cols-3">
          <a-card>
            <a-statistic title="答题人数" :value="data.ownerCount ?? 0" suffix="人" />
          </a-card>
          <a-card>
            <a-statistic title="累计答题" :value="data.totalQuestions" suffix="题" />
          </a-card>
          <a-card>
            <a-statistic
              title="整体正确率"
              :value="data.accuracy"
              :precision="1"
              suffix="%"
            />
          </a-card>
        </div>

        <a-card title="各科表现" class="mb-4">
          <a-table
            :data-source="data.subjects"
            :pagination="false"
            row-key="subject"
            size="small"
          >
            <a-table-column title="科目" data-index="subject" key="subject" />
            <a-table-column title="答题量" data-index="total" key="total" :width="100" />
            <a-table-column title="正确率" key="accuracy">
              <template #default="{ record }">
                <a-progress
                  :percent="Number(record.accuracy)"
                  size="small"
                  :format="() => `${record.accuracy}%`"
                />
              </template>
            </a-table-column>
            <a-table-column title="答题人数" data-index="ownerCount" key="ownerCount" :width="110" />
          </a-table>
        </a-card>

        <a-card v-if="data.weakest" title="最需要补的科目" class="mb-4">
          <p class="m-0">
            <strong>{{ data.weakest.subject }}</strong>
            正确率 {{ data.weakest.accuracy }}%，{{ data.weakest.total }} 题里错了
            {{ data.weakest.total - data.weakest.correct }} 道。
          </p>
        </a-card>

        <a-card title="近期答题趋势" class="mb-4">
          <a-table
            :data-source="data.daily"
            :pagination="false"
            row-key="date"
            size="small"
          >
            <a-table-column title="日期" data-index="date" key="date" :width="130" />
            <a-table-column title="答题量" data-index="total" key="total" :width="100" />
            <a-table-column title="答对" data-index="correct" key="correct" :width="100" />
            <a-table-column title="正确率" key="accuracy">
              <template #default="{ record }">
                {{ record.accuracy }}%
              </template>
            </a-table-column>
            <a-table-column title="答题人数" data-index="ownerCount" key="ownerCount" :width="110" />
          </a-table>
        </a-card>
      </template>

      <a-empty v-else-if="!loading && !error" description="还没有答题记录" />
    </a-spin>
  </div>
</template>
