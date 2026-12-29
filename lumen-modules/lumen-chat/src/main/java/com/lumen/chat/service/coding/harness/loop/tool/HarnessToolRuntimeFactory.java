package com.lumen.chat.service.coding.harness.loop.tool;

import com.lumen.chat.service.coding.harness.model.HarnessRunState;
import com.lumen.chat.service.coding.harness.model.HarnessSessionState;

public interface HarnessToolRuntimeFactory {
    HarnessToolRuntime create(HarnessSessionState session, HarnessRunState run);
}
