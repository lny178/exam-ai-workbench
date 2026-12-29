package com.lumen.workflow.workflow.node.answer;

import dev.langchain4j.data.message.SystemMessage;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import com.lumen.workflow.entity.WorkflowComponent;
import com.lumen.workflow.entity.WorkflowNode;
import com.lumen.workflow.util.SpringUtil;
import com.lumen.workflow.util.WorkflowMessageUtil;
import com.lumen.workflow.workflow.NodeProcessResult;
import com.lumen.workflow.workflow.WfNodeState;
import com.lumen.workflow.workflow.WfState;
import com.lumen.workflow.workflow.WorkflowUtil;
import com.lumen.workflow.workflow.node.AbstractWfNode;
import com.lumen.workflow.workflow.node.enmus.NodeMessageTemplateEnum;

import java.util.List;

/**
 * 【节点】LLM生成回答 <br/>
 * 节点内容固定格式：LLMAnswerNodeConfig
 */
@Slf4j
public class LLMAnswerNode extends AbstractWfNode {

    public LLMAnswerNode(WorkflowComponent wfComponent, WorkflowNode nodeDef, WfState wfState, WfNodeState nodeState) {
        super(wfComponent, nodeDef, wfState, nodeState);
    }

    /**
     * nodeConfig格式：<br/>
     * {"prompt": "将以下内容翻译成英文：{input}","model_platform":"deepseek","model_name":"deepseek-chat"}<br/>
     *
     * @return LLM的返回内容
     */
    @Override
    public NodeProcessResult onProcess() {
        LLMAnswerNodeConfig nodeConfigObj = checkAndGetConfig(LLMAnswerNodeConfig.class);
        String inputText = getFirstInputText();
        log.info("LLM answer node config:{}", nodeConfigObj);
        String prompt = inputText;
        if (StringUtils.isNotBlank(nodeConfigObj.getPrompt())) {
            prompt = WorkflowUtil.renderTemplate(nodeConfigObj.getPrompt(), state.getInputs());
        }
        log.info("LLM prompt:{}", prompt);
        // 调用LLM
        WorkflowUtil workflowUtil = SpringUtil.getBean(WorkflowUtil.class);
        String modelName = nodeConfigObj.getModelName();
        // 获取节点模板提示词信息
        String nodeMessageTemplate = WorkflowMessageUtil.getNodeMessageTemplate(NodeMessageTemplateEnum.LLM_RESPONSE.getValue());
        // 发送SSE驱动事件消息
        WorkflowMessageUtil.sendEmitterMessage(wfState.getSseEmitter(), node, nodeMessageTemplate);
        workflowUtil.streamingInvokeLLM(wfState, state, node, modelName, prompt, nodeMessageTemplate);
        return new NodeProcessResult();
    }
}
