package com.lumen.exam.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuestionCardTest {

    @Test
    @DisplayName("完形填空：整篇原文 + 一行内四个英文选项 + 答案字母")
    void parseCloze() {
        String content = """
                【单题定位｜出处：2026_北京_英语.md｜2026 北京 英语｜第 2 题】
                【题干】
                【原文语境】
                Ivy and Mia were best friends. But as they grew older, there was a shift.

                Mia shone easily in after-school activities. She was a talented singer and won the 1 of all. Ivy felt 2. Mia, however, didn't know it and went her way as usual.


                2. A. taken in B. picked on C. left out D. turned down
                【参考答案与解析】
                2. C
                """;
        QuestionCard card = QuestionCard.parse(content);
        assertNotNull(card);
        assertEquals("2026", card.getYear());
        assertEquals("英语", card.getSubject());
        assertEquals(2, card.getNo());
        assertTrue(card.getPassage().contains("Ivy and Mia were best friends."));
        assertTrue(card.getPassage().contains("Ivy felt 2."));
        assertTrue(card.getStemText().isEmpty());
        assertEquals(4, card.getOptions().size());
        assertEquals("taken in", card.getOptions().get(0).text());
        assertEquals("left out", card.getOptions().get(2).text());
        assertEquals("C", card.getAnswerLetter());
        assertEquals("C", card.getAnswer());
    }

    @Test
    @DisplayName("语文选择题：题干 + 多行选项 + 答案")
    void parseChineseChoice() {
        String content = """
                【单题定位｜出处：2024_北京_语文.md｜2024 北京 语文｜第 3 题】
                【题干】
                3. 根据材料一，关于我国北方地区气候总体变冷、变干的主要原因，下列表述正确的一项是（ ）
                A. 太阳辐射能量持续下降。
                B. 太阳活动、局部火山活动。
                C. 木本植物减少导致地表反射率上升。
                D. 我国古代北方农耕社会文明的发展。
                【参考答案与解析】
                3. A
                """;
        QuestionCard card = QuestionCard.parse(content);
        assertNotNull(card);
        assertEquals(3, card.getNo());
        assertTrue(card.getStemText().startsWith("根据材料一"));
        assertEquals(4, card.getOptions().size());
        assertEquals("太阳辐射能量持续下降。", card.getOptions().get(0).text());
        assertEquals("A", card.getAnswerLetter());
    }

    @Test
    @DisplayName("末尾选项截断下一题组的材料行，不把后续题干材料混进选项 D")
    void lastOptionTruncatesNextGroupMaterial() {
        String content = """
                【单题定位｜出处：2026_北京_地理.md｜2026 北京 地理｜第 10 题】
                【题干】
                10. 图（b）中，功能区Ⅰ、功能区Ⅱ分别为（ ）
                A. 高教区、商业区 B. 商业区、居住区
                C. 居住区、物流区 D. 物流区、高教区

                2025年5月，一艘货轮在下图所示位置沉没，造成油污和塑料颗粒等污染物扩散。一个月后，在特努什戈迪海滩检出该货轮的污染物。读图，回答下面小题。
                【参考答案与解析】
                10. C
                """;
        QuestionCard card = QuestionCard.parse(content);
        assertNotNull(card);
        assertEquals(4, card.getOptions().size());
        assertEquals("物流区、高教区", card.getOptions().get(3).text());
        assertEquals("C", card.getAnswerLetter());
    }

    @Test
    @DisplayName("非单题定位内容（语义命中/整卷）不生成题卡")
    void nonSingleQuestionReturnsNull() {
        assertNull(QuestionCard.parse("【语义命中单题｜出处：2024_北京_数学.md｜2024 北京 数学｜第 4 题｜相似度 0.64】"));
        assertNull(QuestionCard.parse("# 2025 年 北京卷 数学 真题与参考答案"));
    }
}
