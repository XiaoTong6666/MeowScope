package io.github.xiaotong6666.meowscope.editor;

import io.github.xiaotong6666.meowscope.editor.ICompilerReply;

interface ICompilerService {
    boolean compile(String jobId, String language, String entry, String source, ICompilerReply reply);
    oneway void cancel();
}
