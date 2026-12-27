package io.github.xiaotong6666.meowscope.protocol;

interface IControlReply {
    oneway void onReply(String callId, in Bundle reply);
}
