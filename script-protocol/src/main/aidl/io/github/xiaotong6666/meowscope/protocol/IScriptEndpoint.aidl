package io.github.xiaotong6666.meowscope.protocol;

import io.github.xiaotong6666.meowscope.protocol.IControlReply;

// No synchronous transaction is sent into an app which Android may have frozen.
interface IScriptEndpoint {
    oneway void call(String callId, String operation, in Bundle arguments, IControlReply callback);
}
